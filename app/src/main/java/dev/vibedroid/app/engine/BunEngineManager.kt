package dev.vibedroid.app.engine

import android.content.Context
import android.content.res.AssetManager
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.vibedroid.app.BuildConfig
import dev.vibedroid.app.data.prefs.AppPreferences
import dev.vibedroid.app.util.ArchiveExtractor
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Layer A: native Bun runtime (libbun.so) + OpenCode server.
 *
 * libbun.so is compiled for Android Bionic and runs directly on the device (not inside
 * PRoot). Shell-ish tools that OpenCode invokes (sh, bash, git, python, node, uv, ...) are
 * wrapper scripts in filesDir/bin that forward into the Alpine PRoot sandbox.
 */
@Singleton
class BunEngineManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val sandbox: LinuxSandboxManager,
) {
    private val filesDir: File get() = context.filesDir

    val homeDir: File get() = File(context.filesDir, "home")
    val opencodeDir: File get() = File(context.filesDir, "opencode")
    val bunTmpDir: File get() = File(context.cacheDir, "bun-tmp")
    val bunGlobalDir: File get() = File(context.filesDir, "bun-global")
    val binDir: File get() = File(context.filesDir, "bin")
    val routerDir: File get() = File(context.filesDir, "router")
    val xdgConfigHome: File get() = File(homeDir, ".config")
    val xdgDataHome: File get() = File(homeDir, ".local/share")
    val xdgCacheHome: File get() = File(homeDir, ".cache")

    private val assetsVersionMarker: File get() = File(context.filesDir, ".opencode-assets-version")

    fun bunBinary(): File = File(sandbox.resolveNativeRuntimeDir(), "libbun.so")

    fun isBunAvailable(): Boolean = bunBinary().exists()

    /**
     * Creates the HOME/XDG layout, copies the OpenCode bundle and router proxy from assets
     * and (re)generates PRoot wrapper scripts. Safe to call repeatedly.
     */
    fun prepareEnvironment() {
        ensureDir(homeDir)
        ensureDir(opencodeDir)
        ensureDir(bunTmpDir)
        ensureDir(bunGlobalDir)
        ensureDir(File(bunGlobalDir, "bin"))
        ensureDir(binDir)
        ensureDir(routerDir)
        ensureDir(xdgConfigHome)
        ensureDir(xdgDataHome)
        ensureDir(xdgCacheHome)
        ensureDir(File(homeDir, ".local/bin"))
        ensureDir(File(homeDir, ".config/opencode"))
        ensureDir(File(homeDir, ".local/share"))
        copyRouterProxy()
        copyOpencodeAssetsIfNeeded()
        writeSandboxWrappers()
    }

    private fun ensureDir(dir: File) {
        if (!dir.exists()) dir.mkdirs()
    }

    private fun copyRouterProxy() {
        val target = File(routerDir, "proxy.ts")
        runCatching {
            context.assets.open("router/proxy.ts").use { input ->
                FileOutputStream(target).use { output -> input.copyTo(output) }
            }
        }.onFailure {
            if (!target.exists()) throw IOException("Missing asset router/proxy.ts", it)
        }
    }

    private fun copyOpencodeAssetsIfNeeded() {
        val marker = assetsVersionMarker
        val version = "${BuildConfig.VERSION_CODE}:${BuildConfig.VERSION_NAME}"
        val existingEntry = resolveOpencodeEntry()
        if (marker.exists() && marker.readText().trim() == version && existingEntry != null) return

        val assetFiles = listAssets("opencode")
        if (assetFiles.isEmpty()) return
        // Do not delete user's runtime state; only refresh the bundle directory.
        if (opencodeDir.exists()) opencodeDir.deleteRecursively()
        copyAssetDir("opencode", opencodeDir)
        marker.writeText(version)
    }

    private fun listAssets(path: String): List<String> {
        val assets: AssetManager = context.assets
        return runCatching { assets.list(path)?.toList() }.getOrNull().orEmpty()
    }

    private fun copyAssetDir(assetPath: String, targetDir: File) {
        val assets = context.assets
        val children = runCatching { assets.list(assetPath)?.toList() }.getOrNull().orEmpty()
        if (children.isEmpty()) {
            // Leaf file.
            val target = File(targetDir.parentFile, targetDir.name)
            target.parentFile?.mkdirs()
            runCatching {
                assets.open(assetPath).use { input ->
                    FileOutputStream(target).use { output -> input.copyTo(output) }
                }
            }
            return
        }
        targetDir.mkdirs()
        for (child in children) {
            val childAssetPath = "$assetPath/$child"
            val childTarget = File(targetDir, child)
            val grandChildren = runCatching { assets.list(childAssetPath)?.toList() }.getOrNull().orEmpty()
            if (grandChildren.isEmpty()) {
                runCatching {
                    assets.open(childAssetPath).use { input ->
                        FileOutputStream(childTarget).use { output -> input.copyTo(output) }
                    }
                }
            } else {
                copyAssetDir(childAssetPath, childTarget)
            }
        }
    }

    /** Finds the OpenCode CLI entry point inside filesDir/opencode. */
    fun resolveOpencodeEntry(): File? {
        val candidates = listOf(
            "entrypoint.js",
            "dist/index.js",
            "index.js",
            "index.ts",
            "src/index.ts",
            "opencode.js",
            "packages/opencode/dist/index.js",
            "packages/opencode/src/index.ts",
        )
        return candidates.map { File(opencodeDir, it) }.firstOrNull { it.isFile }
    }

    // -----------------------------------------------------------------------
    // PRoot wrapper scripts
    // -----------------------------------------------------------------------

    private fun writeSandboxWrappers() {
        ensureDir(binDir)
        val runtime = sandbox.resolveNativeRuntimeDir()
        val sandboxExec = """
            #!/system/bin/sh
            # VibeDroid PRoot wrapper: forwards a command into the Alpine sandbox.
            pwd_sb="/root"
            case "${'$'}PWD" in
              "${'$'}VIBE_FILES_DIR") pwd_sb="/app-data" ;;
              "${'$'}VIBE_FILES_DIR"/*) pwd_sb="/app-data${'$'}{PWD#${'$'}VIBE_FILES_DIR}" ;;
              "${'$'}VIBE_CACHE_DIR") pwd_sb="/tmp" ;;
              "${'$'}VIBE_CACHE_DIR"/*) pwd_sb="/tmp" ;;
              /storage/emulated/0) pwd_sb="/sdcard" ;;
              /storage/emulated/0/*) pwd_sb="/sdcard${'$'}{PWD#/storage/emulated/0}" ;;
            esac
            exec "${'$'}VIBE_PROOT_BIN" --link2symlink -0 -r "${'$'}VIBE_PROOT_ROOTFS" \
              -b /dev -b /proc -b /sys \
              -b "${'$'}VIBE_CACHE_DIR:/tmp" \
              -b "${'$'}VIBE_FILES_DIR:/app-data" \
              -b /storage/emulated/0:/sdcard \
              -w "${'$'}pwd_sb" \
              /usr/bin/env -i HOME=/root PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin TERM=xterm-256color "${'$'}@"
        """.trimIndent() + "\n"
        writeExecutable(File(binDir, "sandbox-exec.sh"), sandboxExec)

        val askpass = """
            #!/bin/sh
            # Git credential helper used inside PRoot by GitReleaseRepository.
            case "${'$'}1" in
              *Username*|*username*) printf '%s\n' "${'$'}{VIBE_GIT_USER:-x-access-token}" ;;
              *) printf '%s\n' "${'$'}{VIBE_GIT_TOKEN:-}" ;;
            esac
        """.trimIndent() + "\n"
        writeExecutable(File(binDir, "git-askpass.sh"), askpass)

        val wrappers = mapOf(
            "sh" to "/bin/sh",
            "bash" to "/bin/bash",
            "ash" to "/bin/ash",
            "git" to "/usr/bin/git",
            "python" to "/usr/bin/python3",
            "python3" to "/usr/bin/python3",
            "pip" to "/usr/bin/pip3",
            "pip3" to "/usr/bin/pip3",
            "node" to "/usr/bin/node",
            "npm" to "/usr/bin/npm",
            "npx" to "/usr/bin/npx",
            "uv" to "/usr/bin/uv",
            "uvx" to "/usr/bin/uvx",
            "curl" to "/usr/bin/curl",
            "wget" to "/usr/bin/wget",
            "apk" to "/sbin/apk",
        )
        for ((name, program) in wrappers) {
            val script = "#!/system/bin/sh\nexec \"\$VIBE_FILES_DIR/bin/sandbox-exec.sh\" $program \"\$@\"\n"
            writeExecutable(File(binDir, name), script)
        }
        // Keep the runtime directory referenced so lint does not flag it as unused.
        if (!runtime.exists()) Unit
    }

    private fun writeExecutable(file: File, content: String) {
        file.writeText(content, Charsets.UTF_8)
        ArchiveExtractor.applyMode(file, 0b111_101_101)
        file.setExecutable(true, false)
    }

    // -----------------------------------------------------------------------
    // Process launching
    // -----------------------------------------------------------------------

    /** Environment for the native Bun process. */
    fun bunEnvironment(): Map<String, String> {
        val runtime = sandbox.resolveNativeRuntimeDir()
        // Start from the PRoot environment (PROOT_LOADER, PROOT_TMP_DIR, LD_LIBRARY_PATH,
        // ANDROID_*), then overlay the Bun/OpenCode specific variables. The overlay must
        // happen last so HOME, XDG_* and PATH are not overwritten by the sandbox defaults.
        val env = HashMap<String, String>(sandbox.prootEnvironment())
        env["HOME"] = homeDir.absolutePath
        env["TMPDIR"] = bunTmpDir.absolutePath
        env["BUN_INSTALL"] = bunGlobalDir.absolutePath
        env["XDG_CONFIG_HOME"] = xdgConfigHome.absolutePath
        env["XDG_DATA_HOME"] = xdgDataHome.absolutePath
        env["XDG_CACHE_HOME"] = xdgCacheHome.absolutePath
        env["XDG_STATE_HOME"] = File(homeDir, ".local/state").absolutePath
        env["PATH"] = listOf(
            binDir.absolutePath,
            File(bunGlobalDir, "bin").absolutePath,
            "/system/bin",
            "/system/xbin",
            "/vendor/bin",
        ).joinToString(":")
        env["VIBE_FILES_DIR"] = context.filesDir.absolutePath
        env["VIBE_CACHE_DIR"] = context.cacheDir.absolutePath
        env["VIBE_PROOT_BIN"] = File(runtime, "libproot.so").absolutePath
        env["VIBE_PROOT_ROOTFS"] = sandbox.rootfsDir.absolutePath
        return env
    }

    private fun launchBun(entry: File, args: List<String>, workingDir: File): Process {
        val bun = bunBinary()
        if (!bun.exists()) throw IOException("libbun.so is missing from nativeLibraryDir")
        ensureDir(workingDir)
        val command = ArrayList<String>()
        command.add(bun.absolutePath)
        command.add("run")
        command.add(entry.absolutePath)
        command.addAll(args)
        val builder = ProcessBuilder(command)
        builder.directory(workingDir)
        builder.redirectErrorStream(true)
        val env = builder.environment()
        env.clear()
        env.putAll(bunEnvironment())
        return builder.start()
    }

    /** Starts the Smart Fallback Proxy on 127.0.0.1:4097. */
    fun startRouter(): Process {
        val script = File(routerDir, "proxy.ts")
        if (!script.exists()) copyRouterProxy()
        val env = bunEnvironment()
        val builder = ProcessBuilder(listOf(bunBinary().absolutePath, "run", script.absolutePath))
        builder.directory(routerDir)
        builder.redirectErrorStream(true)
        val processEnv = builder.environment()
        processEnv.clear()
        processEnv.putAll(env)
        processEnv["VIBEDROID_ROUTER_CONFIG"] = File(xdgConfigHome, "opencode/router.json").absolutePath
        processEnv["VIBEDROID_ROUTER_PORT"] = AppPreferences.ROUTER_PORT.toString()
        processEnv["VIBEDROID_OPENCODE_PORT"] = AppPreferences.OPENCODE_PORT.toString()
        return builder.start()
    }

    /** Starts `opencode serve` on 127.0.0.1:4096 using the resolved JS/TS entry. */
    fun startOpencode(entry: File): Process = launchBun(
        entry = entry,
        args = listOf(
            "serve",
            "--hostname", "127.0.0.1",
            "--port", AppPreferences.OPENCODE_PORT.toString(),
        ),
        workingDir = opencodeDir,
    )

    companion object {
        /** Opens the router log for debugging from tests/scripts. */
        fun shellQuote(value: String): String = "'" + value.replace("'", "'\"'\"'") + "'"
    }
}
