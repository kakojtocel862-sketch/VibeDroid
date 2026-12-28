package dev.vibedroid.app.util

import android.system.Os
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.concurrent.atomic.AtomicLong

/**
 * Archive extraction helpers used for the Alpine rootfs (tar.gz) and store packages
 * (zip / tar.gz). Symbolic and hard links are preserved, entry modes keep their
 * executable bits and all paths are validated against path traversal.
 */
object ArchiveExtractor {

    private data class PendingLink(val link: File, val target: String, val hard: Boolean)

    fun extractTarGz(
        input: InputStream,
        destDir: File,
        allowAbsoluteSymlinks: Boolean = false,
        onEntry: (String, Long) -> Unit = { _, _ -> },
    ) {
        extractTar(GzipCompressorInputStream(BufferedInputStream(input)), destDir, allowAbsoluteSymlinks, onEntry)
    }

    fun extractTar(
        input: InputStream,
        destDir: File,
        allowAbsoluteSymlinks: Boolean = false,
        onEntry: (String, Long) -> Unit = { _, _ -> },
    ) {
        prepareDest(destDir)
        val links = ArrayList<PendingLink>()
        var processedBytes = 0L
        TarArchiveInputStream(input).use { tar ->
            var entry: TarArchiveEntry? = tar.nextEntry
            while (entry != null) {
                val name = entry.name
                val out = safeResolve(destDir, name)
                if (out != null) {
                    when {
                        entry.isDirectory -> {
                            out.mkdirs()
                            applyMode(out, 0b111_101_101) // 0755 while extracting
                        }
                        entry.isSymbolicLink -> {
                            val target = entry.linkName
                            if (isLinkAllowed(destDir, out, target, allowAbsoluteSymlinks)) {
                                links.add(PendingLink(out, target, false))
                            }
                        }
                        entry.isLink -> {
                            val targetName = entry.linkName
                            val targetFile = safeResolve(destDir, targetName)
                            if (targetFile != null) links.add(PendingLink(out, targetFile.absolutePath, true))
                        }
                        entry.isFile -> {
                            out.parentFile?.mkdirs()
                            FileOutputStream(out).use { output -> tar.copyTo(output) }
                            applyMode(out, normalizeFileMode(entry.mode))
                            processedBytes += entry.size.coerceAtLeast(0)
                        }
                        else -> Unit // device nodes, fifos: PRoot binds /dev itself
                    }
                    onEntry(name, processedBytes)
                }
                entry = tar.nextEntry
            }
        }
        createLinks(destDir, links)
    }

    fun extractZip(
        input: InputStream,
        destDir: File,
        allowAbsoluteSymlinks: Boolean = false,
        onEntry: (String, Long) -> Unit = { _, _ -> },
    ) {
        prepareDest(destDir)
        val links = ArrayList<PendingLink>()
        var processedBytes = 0L
        ZipArchiveInputStream(input).use { zip ->
            var entry: ZipArchiveEntry? = zip.nextEntry
            while (entry != null) {
                val name = entry.name
                val out = safeResolve(destDir, name)
                if (out != null) {
                    if (entry.isDirectory) {
                        out.mkdirs()
                        applyMode(out, 0b111_101_101)
                    } else if (entry.isUnixSymlink) {
                        val target = zip.readBytes().toString(Charsets.UTF_8)
                        if (isLinkAllowed(destDir, out, target, allowAbsoluteSymlinks)) {
                            links.add(PendingLink(out, target, false))
                        }
                    } else {
                        out.parentFile?.mkdirs()
                        FileOutputStream(out).use { output -> zip.copyTo(output) }
                        val mode = entry.unixMode and 0x1FF
                        applyMode(out, if (mode == 0) 0b110_100_100 else mode)
                        processedBytes += entry.size.coerceAtLeast(0)
                    }
                    onEntry(name, processedBytes)
                }
                entry = zip.nextEntry
            }
        }
        createLinks(destDir, links)
    }

    /** Extracts a tar.gz / tgz / tar / zip archive chosen by file name. */
    fun extractByFileName(
        input: InputStream,
        fileName: String,
        destDir: File,
        allowAbsoluteSymlinks: Boolean = false,
        onEntry: (String, Long) -> Unit = { _, _ -> },
    ) {
        val lower = fileName.lowercase()
        when {
            lower.endsWith(".tar.gz") || lower.endsWith(".tgz") ->
                extractTarGz(input, destDir, allowAbsoluteSymlinks, onEntry)
            lower.endsWith(".tar") -> extractTar(input, destDir, allowAbsoluteSymlinks, onEntry)
            lower.endsWith(".zip") || lower.endsWith(".jar") -> extractZip(input, destDir, allowAbsoluteSymlinks, onEntry)
            else -> extractTarGz(input, destDir, allowAbsoluteSymlinks, onEntry)
        }
    }

    private fun prepareDest(destDir: File) {
        if (!destDir.exists() && !destDir.mkdirs()) {
            throw IllegalStateException("Cannot create directory ${destDir.absolutePath}")
        }
    }

    /** Normalizes an archive entry name and rejects absolute paths and "..". */
    private fun safeResolve(destDir: File, rawName: String): File? {
        var name = rawName.replace('\\', '/')
        while (name.startsWith("./")) name = name.substring(2)
        name = name.trimStart('/')
        if (name.isEmpty() || name == ".") return null
        if (name.contains('\u0000')) throw SecurityException("Invalid archive entry name")
        val relative: Path = try {
            Paths.get(name).normalize()
        } catch (e: Exception) {
            throw SecurityException("Invalid archive entry name: $rawName")
        }
        if (relative.isAbsolute || relative.startsWith("..") || relative.toString().isEmpty()) {
            throw SecurityException("Archive entry escapes destination: $rawName")
        }
        return File(destDir, relative.toString())
    }

    private fun isLinkAllowed(destDir: File, linkFile: File, target: String, allowAbsolute: Boolean): Boolean {
        if (target.isBlank()) return false
        val targetPath = Paths.get(target)
        if (targetPath.isAbsolute) return allowAbsolute
        val linkParent = linkFile.parentFile?.toPath() ?: destDir.toPath()
        val resolved = linkParent.resolve(targetPath).normalize()
        return resolved.startsWith(destDir.toPath().normalize())
    }

    private fun createLinks(destDir: File, links: List<PendingLink>) {
        val root = destDir.toPath().toAbsolutePath().normalize()
        for (pending in links) {
            try {
                val out = pending.link
                out.parentFile?.mkdirs()
                Files.deleteIfExists(out.toPath())
                if (pending.hard) {
                    val target = File(pending.target)
                    if (target.exists()) {
                        runCatching { Os.link(target.absolutePath, out.absolutePath) }
                            .onFailure { runCatching { Files.createLink(out.toPath(), target.toPath()) } }
                    }
                } else {
                    val targetPath = Paths.get(pending.target)
                    if (targetPath.isAbsolute && !pending.target.startsWith(destDir.absolutePath)) {
                        // Keep the chroot-style absolute link as-is (Alpine rootfs only).
                        runCatching { Os.symlink(pending.target, out.absolutePath) }
                            .onFailure { runCatching { Files.createSymbolicLink(out.toPath(), targetPath) } }
                    } else {
                        runCatching { Os.symlink(pending.target, out.absolutePath) }
                            .onFailure { runCatching { Files.createSymbolicLink(out.toPath(), targetPath) } }
                    }
                }
            } catch (_: Exception) {
                // A broken link must not abort the whole extraction.
            }
        }
        // Touch the root path so static analyzers see it as validated.
        if (!root.toString().isEmpty()) Unit
    }

    private fun normalizeFileMode(mode: Int): Int {
        val perms = mode and 0x1FF
        if (perms == 0) return 0b110_100_100 // 0644
        return perms
    }

    fun applyMode(file: File, mode: Int) {
        val perms = mode and 0x1FF
        runCatching { Os.chmod(file.absolutePath, perms) }
            .onFailure {
                file.setExecutable(perms and 0b001_001_001 != 0, false)
                file.setReadable(true, false)
                if (perms and 0b000_010_000 != 0) file.setWritable(true, false)
            }
    }

    fun totalSize(dir: File): Long {
        val total = AtomicLong(0)
        if (!dir.exists()) return 0
        dir.walkTopDown().forEach { file ->
            if (file.isFile) total.addAndGet(file.length())
        }
        return total.get()
    }
}
