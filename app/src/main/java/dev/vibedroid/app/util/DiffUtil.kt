package dev.vibedroid.app.util

import dev.vibedroid.app.data.model.DiffLine
import dev.vibedroid.app.data.model.DiffLineType

object DiffUtil {

    fun splitLines(text: String): List<String> {
        if (text.isEmpty()) return emptyList()
        return text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
    }

    /** Classic LCS line diff, good enough for agent edit previews. */
    fun computeLineDiff(oldText: String, newText: String): List<DiffLine> {
        val oldLines = splitLines(oldText)
        val newLines = splitLines(newText)
        if (oldLines == newLines) {
            return oldLines.mapIndexed { index, line ->
                DiffLine(DiffLineType.CONTEXT, line, index + 1, index + 1)
            }
        }
        val n = oldLines.size
        val m = newLines.size
        // Guard against huge edits: fall back to a plain replace preview.
        if (n.toLong() * m.toLong() > 4_000_000L) {
            val removed = oldLines.mapIndexed { i, l -> DiffLine(DiffLineType.REMOVED, l, i + 1, null) }
            val added = newLines.mapIndexed { i, l -> DiffLine(DiffLineType.ADDED, l, null, i + 1) }
            return removed + added
        }
        val lcs = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) {
            for (j in m - 1 downTo 0) {
                lcs[i][j] = if (oldLines[i] == newLines[j]) {
                    lcs[i + 1][j + 1] + 1
                } else {
                    maxOf(lcs[i + 1][j], lcs[i][j + 1])
                }
            }
        }
        val result = ArrayList<DiffLine>(n + m)
        var i = 0
        var j = 0
        while (i < n && j < m) {
            when {
                oldLines[i] == newLines[j] -> {
                    result.add(DiffLine(DiffLineType.CONTEXT, oldLines[i], i + 1, j + 1))
                    i++
                    j++
                }
                lcs[i + 1][j] >= lcs[i][j + 1] -> {
                    result.add(DiffLine(DiffLineType.REMOVED, oldLines[i], i + 1, null))
                    i++
                }
                else -> {
                    result.add(DiffLine(DiffLineType.ADDED, newLines[j], null, j + 1))
                    j++
                }
            }
        }
        while (i < n) {
            result.add(DiffLine(DiffLineType.REMOVED, oldLines[i], i + 1, null))
            i++
        }
        while (j < m) {
            result.add(DiffLine(DiffLineType.ADDED, newLines[j], null, j + 1))
            j++
        }
        return result
    }

    /** Parses a unified diff (git style) into displayable lines. */
    fun parseUnifiedDiff(diff: String): List<DiffLine> {
        if (diff.isBlank()) return emptyList()
        val result = ArrayList<DiffLine>()
        var oldNo: Int? = null
        var newNo: Int? = null
        val hunkRegex = Regex("^@@\\s+-(\\d+)(?:,\\d+)?\\s+\\+(\\d+)(?:,\\d+)?\\s+@@(.*)$")
        for (rawLine in diff.replace("\r\n", "\n").split('\n')) {
            val line = rawLine.trimEnd('\r')
            if (line.startsWith("diff --git") || line.startsWith("index ") ||
                line.startsWith("--- ") || line.startsWith("+++ ") || line.startsWith("\\ No newline")
            ) {
                if (line.startsWith("diff --git") || line.startsWith("--- ") || line.startsWith("+++ ")) {
                    result.add(DiffLine(DiffLineType.HEADER, line.trim()))
                }
                continue
            }
            val hunk = hunkRegex.matchEntire(line)
            if (hunk != null) {
                oldNo = hunk.groupValues[1].toIntOrNull() ?: 1
                newNo = hunk.groupValues[2].toIntOrNull() ?: 1
                val header = line.substringBefore(" @@") + " @@" + hunk.groupValues[3]
                result.add(DiffLine(DiffLineType.HEADER, header.trim()))
                continue
            }
            when {
                line.startsWith("+") -> {
                    result.add(DiffLine(DiffLineType.ADDED, line.substring(1), null, newNo))
                    if (newNo != null) newNo = newNo + 1
                }
                line.startsWith("-") -> {
                    result.add(DiffLine(DiffLineType.REMOVED, line.substring(1), oldNo, null))
                    if (oldNo != null) oldNo = oldNo + 1
                }
                line.startsWith(" ") || line.isEmpty() -> {
                    result.add(DiffLine(DiffLineType.CONTEXT, if (line.isEmpty()) "" else line.substring(1), oldNo, newNo))
                    if (oldNo != null) oldNo = oldNo + 1
                    if (newNo != null) newNo = newNo + 1
                }
                else -> {
                    // Some providers return already-trimmed diff lines without the leading space.
                    result.add(DiffLine(DiffLineType.CONTEXT, line, oldNo, newNo))
                }
            }
        }
        return result
    }

    fun countAdded(lines: List<DiffLine>): Int = lines.count { it.type == DiffLineType.ADDED }

    fun countRemoved(lines: List<DiffLine>): Int = lines.count { it.type == DiffLineType.REMOVED }
}
