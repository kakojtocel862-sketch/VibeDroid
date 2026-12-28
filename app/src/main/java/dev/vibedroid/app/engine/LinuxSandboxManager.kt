package dev.vibedroid.app.engine

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.system.Os
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.vibedroid.app.data.model.InstallStep
import dev.vibedroid.app.util.ArchiveExtractor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Layer B: isolated Alpine Linux runtime running under PRoot (no root required).
 *
 * The rootfs is downloaded from the official Alpine CDN, unpacked with symlink and
 * permission preservation, and executed through libproot.so with the Termux loader.
 */
@Singleton
class LinuxSandboxManager @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val okHttp: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    val filesDir: File get() = context.filesDir
    val cacheDir: File get() = context.cacheDir
    val nativeLibraryDir: File get() = File(context.applicationInfo.nativeLibraryDir)
    val rootfsDir: File get() = File(context.filesDir, "alpine-rootfs")
    val runtimeDir: File get() = File(context.filesDir, "proot-runtime")
    private val baseMarker: File get() = File(context.filesDir, ".base-packages-installed")

    fun isRootfsInstalled(): Boolean = hasRootfsLayout(rootfsDir)

    /**
     * The Alpine minirootfs stores /bin/sh as an absolute symlink to /bin/busybox.
     * On the host filesystem that link is dangling (there is no /bin/busybox), so
     * File.exists() would always return false after extraction. Validate the real
     * busybox binary and accept the sh symlink via a non-following link check.
     */
    private fun hasRootfsLayout(root: File): Boolean {
        val busybox = File(root, "bin/busybox")
        if (!busybox.isFile || busybox.length() == 0L) return false
        val sh = File(root, "bin/sh")
        return sh.exists() || Files.isSymbolicLink(sh.toPath())
    }

    fun isBasePackagesInstalled(): Boolean = baseMarker.exists() && isRootfsInstalled()

    fun missingNativeLibs(): List<String> = REQUIRED_NATIVE_LIBS.filterNot { File(nativeLibraryDir, it).exists() }

    fun areNativeLibsReady(): Boolean = missingNativeLibs().isEmpty()

    /**
     * Returns the directory containing executable libproot.so, loader, talloc, shmem and bun.
     *
     * Native libraries must be executed from nativeLibraryDir: on Android 10+ apps
     * targeting API 29+ cannot execute files from the writable app home directory
     * (W^X), even after chmod. libproot.so is patched at build time to depend on
     * libtalloc.so (instead of libtalloc.so.2), so nativeLibraryDir alone is enough
     * and no symlink needs to be created in the read-only native library directory.
     */
    fun resolveNativeRuntimeDir(): File {
        val native = nativeLibraryDir
        val allPresent = REQUIRED_NATIVE_LIBS.all { File(native, it).isFile }
        if (allPresent) {
            for (name in REQUIRED_NATIVE_LIBS) {
                val file = File(native, name)
                if (!file.canExecute()) {
                    runCatching { file.setExecutable(true, false) }
                }
            }
            return native
        }
        // On Android 10+ the app home directory is not executable; keep returning
        // nativeLibraryDir so callers fail with a clear missing-library error rather
        // than copying binaries to a location the kernel will refuse to execute.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) return native
        // Fallback for API 28 where executing from app-private storage is still allowed.
        val target = runtimeDir
        target.mkdirs()
        for (name in REQUIRED_NATIVE_LIBS) {
            val src = File(native, name)
            if (!src.exists()) continue
            val dst = File(target, name)
            if (!dst.exists() || dst.length() != src.length()) {
                src.copyTo(dst, overwrite = true)
            }
            ArchiveExtractor.applyMode(dst, 0b111_101_101)
        }
        return target
    }

    /** Native exec wrapper packaged in jniLibs (needed for W^X-safe PATH wrappers). */
    val execWrapperFile: File get() = File(nativeLibraryDir, "libvibedroid-exec.so")

    // -----------------------------------------------------------------------
    // Rootfs installation
    // -----------------------------------------------------------------------

    data class AlpineRelease(val url: String, val sha256: String?, val fileName: String)

    /**
     * Downloads and unpacks the official alpine-minirootfs archive for aarch64.
     * [onState] receives (step, percent or null, detail).
     */
    suspend fun installRootfs(onState: (InstallStep, Int?, String) -> Unit): Result<Unit> = withContext(Dispatchers.IO) {
        val archive = File(cacheDir, "alpine-minirootfs.tar.gz")
        val staging = File(filesDir, "alpine-rootfs.staging")
        try {
            onState(InstallStep.DOWNLOADING, 0, "")
            val release = resolveAlpineRelease()
            downloadFile(release.url, archive) { percent, _, _ ->
                onState(InstallStep.DOWNLOADING, percent, release.fileName)
            }
            if (!release.sha256.isNullOrBlank()) {
                onState(InstallStep.VERIFYING, null, "")
                val actual = sha256(archive)
                if (!actual.equals(release.sha256, ignoreCase = true)) {
                    archive.delete()
                    throw IOException("Checksum mismatch: expected ${release.sha256}, got $actual")
                }
            }
            onState(InstallStep.EXTRACTING, null, "")
            if (staging.exists()) staging.deleteRecursively()
            staging.mkdirs()
            var counter = 0
            var lastReport = 0L
            archive.inputStream().use { input ->
                ArchiveExtractor.extractTarGz(
                    input = input,
                    destDir = staging,
                    allowAbsoluteSymlinks = true,
                    onEntry = { name, _ ->
                        counter++
                        val now = System.currentTimeMillis()
                        if (now - lastReport > 120) {
                            lastReport = now
                            onState(InstallStep.EXTRACTING, null, name)
                        }
                    },
                )
            }
            configureRootfs(staging)
            if (!hasRootfsLayout(staging)) {
                throw IOException("Alpine rootfs is incomplete: /bin/busybox or /bin/sh is missing")
            }
            if (rootfsDir.exists()) rootfsDir.deleteRecursively()
            if (!staging.renameTo(rootfsDir)) {
                staging.copyRecursively(rootfsDir, overwrite = true)
                staging.deleteRecursively()
            }
            if (!isRootfsInstalled()) {
                rootfsDir.deleteRecursively()
                throw IOException("Alpine rootfs validation failed after installation")
            }
            baseMarker.delete()
            archive.delete()
            onState(InstallStep.DONE, 100, "")
            Result.success(Unit)
        } catch (t: Throwable) {
            staging.deleteRecursively()
            Result.failure(t)
        }
    }

    private fun configureRootfs(root: File) {
        for (dir in listOf("etc", "root", "tmp", "dev", "proc", "sys", "app-data", "sdcard", "root/.config", "root/.local/share")) {
            File(root, dir).mkdirs()
        }
        File(root, "etc/resolv.conf").writeText("nameserver 1.1.1.1\nnameserver 8.8.8.8\n")
        File(root, "etc/hosts").writeText("127.0.0.1 localhost\n::1 localhost ip6-localhost ip6-loopback\n")
        runCatching { Os.chmod(File(root, "tmp").absolutePath, 0b1_111_111_111) } // 01777 sticky
        runCatching { Os.chmod(File(root, "root").absolutePath, 0b111_000_000) } // 0700
        ArchiveExtractor.applyMode(File(root, "etc/resolv.conf"), 0b110_100_100)
        ArchiveExtractor.applyMode(File(root, "etc/hosts"), 0b110_100_100)
        // DNS + apk needs ca-certificates; they are part of alpine-minirootfs.
        if (!File(root, "etc/apk/repositories").exists()) {
            File(root, "etc/apk").mkdirs()
            File(root, "etc/apk/repositories").writeText(
                "https://dl-cdn.alpinelinux.org/alpine/latest-stable/main\n" +
                    "https://dl-cdn.alpinelinux.org/alpine/latest-stable/community\n"
            )
        }
    }

    fun resolveAlpineRelease(): AlpineRelease {
        val yamlUrl = "https://dl-cdn.alpinelinux.org/alpine/latest-stable/releases/aarch64/latest-releases.yaml"
        runCatching {
            val request = Request.Builder().url(yamlUrl).build()
            okHttp.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                val text = response.body?.string().orEmpty()
                // latest-releases.yaml is a list of entries that start with "- ". Split the
                // document into those entries and pick the alpine-minirootfs one.
                val blocks = text.split(Regex("(?m)^-\\s+")).filter { it.isNotBlank() }
                val block = blocks.firstOrNull { it.contains("flavor: alpine-minirootfs") }
                if (block != null) {
                    val branch = Regex("branch:\\s*(\\S+)").find(block)?.groupValues?.get(1)
                    val file = Regex("file:\\s*(\\S+)").find(block)?.groupValues?.get(1)
                    val sha = Regex("sha256:\\s*([0-9a-fA-F]{64})").find(block)?.groupValues?.get(1)
                    if (branch != null && file != null && file.contains("alpine-minirootfs")) {
                        return AlpineRelease(
                            url = "https://dl-cdn.alpinelinux.org/alpine/$branch/releases/aarch64/$file",
                            sha256 = sha,
                            fileName = file,
                        )
                    }
                }
            }
        }
        return AlpineRelease(FALLBACK_ALPINE_URL, FALLBACK_ALPINE_SHA256, "alpine-minirootfs-3.25.1-aarch64.tar.gz")
    }

    private fun downloadFile(url: String, target: File, onProgress: (Int?, Long, Long) -> Unit) {
        val tmp = File(target.parentFile, target.name + ".part")
        val request = Request.Builder().url(url).build()
        okHttp.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code} while downloading $url")
            val body = response.body ?: throw IOException("Empty response body")
            val total = body.contentLength()
            var downloaded = 0L
            var lastPercent = -1
            body.byteStream().use { input ->
                FileOutputStream(tmp).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        val percent = if (total > 0) ((downloaded * 100) / total).toInt() else null
                        if (percent != lastPercent) {
                            lastPercent = percent ?: -1
                            onProgress(percent, downloaded, total)
                        }
                    }
                }
            }
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    // -----------------------------------------------------------------------
    // Base packages
    // -----------------------------------------------------------------------

    /** Runs apk update && apk add ... inside Alpine; the exit code 0 marks packages as installed. */
    suspend fun installBasePackages(onLine: (String) -> Unit): Result<Int> = withContext(Dispatchers.IO) {
        if (!isRootfsInstalled()) {
            return@withContext Result.failure(IOException("Alpine rootfs is not installed"))
        }
        try {
            val exit = execStreaming(BASE_PACKAGES_COMMAND, "/root", onLine)
            if (exit == 0) {
                baseMarker.writeText("installed=${System.currentTimeMillis()}\n")
            }
            Result.success(exit)
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    suspend fun execStreaming(cmd: String, workDir: String = "/root", onLine: (String) -> Unit): Int =
        withContext(Dispatchers.IO) {
            val process = execInSandbox(cmd, workDir)
            try {
                process.inputStream.bufferedReader().use { reader ->
                    while (true) {
                        val line = reader.readLine() ?: break
                        onLine(line)
                    }
                }
                process.waitFor()
            } finally {
                if (process.isAlive) process.destroy()
            }
        }

    // -----------------------------------------------------------------------
    // PRoot execution
    // -----------------------------------------------------------------------

    /**
     * Builds the PRoot command line:
     * libproot.so --link2symlink -0 -r <rootfs> -b /dev -b /proc -b /sys
     *   -b <cacheDir>:/tmp -b <filesDir>:/app-data -b /storage/emulated/0:/sdcard
     *   -w <workDir> /usr/bin/env -i HOME=/root PATH=... TERM=xterm-256color /bin/sh -c "<cmd>"
     */
    fun sandboxCommand(cmd: String, workDir: String = "/root"): List<String> {
        val runtime = resolveNativeRuntimeDir()
        val proot = File(runtime, "libproot.so")
        return buildList {
            add(proot.absolutePath)
            add("--link2symlink")
            add("-0")
            add("-r")
            add(rootfsDir.absolutePath)
            add("-b")
            add("/dev")
            add("-b")
            add("/proc")
            add("-b")
            add("/sys")
            add("-b")
            add("${cacheDir.absolutePath}:/tmp")
            add("-b")
            add("${filesDir.absolutePath}:/app-data")
            add("-b")
            add("/storage/emulated/0:/sdcard")
            add("-w")
            add(workDir)
            add("/usr/bin/env")
            add("-i")
            add("HOME=/root")
            add("PATH=$SANDBOX_PATH")
            add("TERM=xterm-256color")
            add("/bin/sh")
            add("-c")
            add(cmd)
        }
    }

    fun prootEnvironment(): Map<String, String> {
        val runtime = resolveNativeRuntimeDir()
        val env = HashMap<String, String>()
        env["PROOT_LOADER"] = File(runtime, "libproot-loader.so").absolutePath
        env["PROOT_TMP_DIR"] = cacheDir.absolutePath
        env["LD_LIBRARY_PATH"] = runtime.absolutePath
        env["PROOT_NO_SECCOMP"] = "1"
        env["HOME"] = filesDir.absolutePath
        env["TMPDIR"] = cacheDir.absolutePath
        env["PATH"] = "/system/bin:/system/xbin:/vendor/bin"
        env["ANDROID_ROOT"] = System.getenv("ANDROID_ROOT") ?: "/system"
        env["ANDROID_DATA"] = System.getenv("ANDROID_DATA") ?: "/data"
        env["ANDROID_ART_ROOT"] = System.getenv("ANDROID_ART_ROOT") ?: "/apex/com.android.art"
        env["ANDROID_I18N_ROOT"] = System.getenv("ANDROID_I18N_ROOT") ?: "/apex/com.android.i18n"
        env["ANDROID_TZDATA_ROOT"] = System.getenv("ANDROID_TZDATA_ROOT") ?: "/apex/com.android.tzdata"
        env["VIBE_FILES_DIR"] = filesDir.absolutePath
        env["VIBE_CACHE_DIR"] = cacheDir.absolutePath
        return env
    }

    fun execInSandbox(cmd: String, workDir: String = "/root"): Process {
        val command = sandboxCommand(cmd, workDir)
        val builder = ProcessBuilder(command)
        builder.directory(cacheDir)
        builder.redirectErrorStream(true)
        val env = builder.environment()
        env.clear()
        env.putAll(prootEnvironment())
        return builder.start()
    }

    // -----------------------------------------------------------------------
    // Path mapping helpers
    // -----------------------------------------------------------------------

    /** Maps a host path into the sandbox. Falls back to /root for unmapped locations. */
    fun hostToSandboxPath(hostPath: String): String {
        val canonical = runCatching { File(hostPath).canonicalPath }.getOrDefault(hostPath)
        val files = runCatching { filesDir.canonicalPath }.getOrDefault(filesDir.absolutePath)
        val cache = runCatching { cacheDir.canonicalPath }.getOrDefault(cacheDir.absolutePath)
        return when {
            canonical == files -> "/app-data"
            canonical.startsWith("$files/") -> "/app-data" + canonical.removePrefix(files)
            canonical == cache -> "/tmp"
            canonical.startsWith("$cache/") -> "/tmp" + canonical.removePrefix(cache)
            canonical == "/storage/emulated/0" -> "/sdcard"
            canonical.startsWith("/storage/emulated/0/") -> "/sdcard" + canonical.removePrefix("/storage/emulated/0")
            canonical == "/sdcard" -> "/sdcard"
            canonical.startsWith("/sdcard/") -> "/sdcard" + canonical.removePrefix("/sdcard")
            else -> "/root"
        }
    }

    /** Maps a host working folder to the sandbox path that PRoot should start in. */
    fun sandboxWorkDir(hostWorkDir: String, fallback: String = "/root"): String {
        val mapped = hostToSandboxPath(hostWorkDir)
        return if (mapped == "/root" && !File(hostWorkDir).absolutePath.startsWith("/root")) fallback else mapped
    }

    /** True when the app can read and write /sdcard paths. */
    fun hasStorageAccess(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return Environment.isExternalStorageManager()
        }
        return ContextCompat.checkSelfPermission(context, android.Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED
    }

    companion object {
        const val SANDBOX_PATH = "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
        const val BASE_PACKAGES_COMMAND =
            "apk update && apk add --no-cache git python3 py3-pip nodejs npm uv"
        val REQUIRED_NATIVE_LIBS = listOf(
            "libbun.so",
            "libproot.so",
            "libproot-loader.so",
            "libtalloc.so",
            "libandroid-shmem.so",
            "libvibedroid-exec.so",
        )
        private const val FALLBACK_ALPINE_URL =
            "https://dl-cdn.alpinelinux.org/alpine/v3.25/releases/aarch64/alpine-minirootfs-3.25.1-aarch64.tar.gz"
        private const val FALLBACK_ALPINE_SHA256 =
            "ec3045bc27d4fdb0a6f4405f7f8a71058477832225c03f853f062e949d442964"
    }
}
