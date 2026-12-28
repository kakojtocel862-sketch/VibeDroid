package dev.vibedroid.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.vibedroid.app.R
import dev.vibedroid.app.ui.theme.CodeColors
import dev.vibedroid.app.ui.theme.codeColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// ---------------------------------------------------------------------------
// Block parser
// ---------------------------------------------------------------------------

sealed interface MarkdownBlock {
    data class Heading(val level: Int, val text: String) : MarkdownBlock
    data class Paragraph(val text: String) : MarkdownBlock
    data class ListItem(val text: String, val ordered: Boolean, val number: Int?) : MarkdownBlock
    data class Quote(val text: String) : MarkdownBlock
    data class Code(val language: String, val code: String) : MarkdownBlock
    data object Rule : MarkdownBlock
}

object MarkdownParser {
    private val headingRegex = Regex("^(#{1,6})\\s+(.*)$")
    private val bulletRegex = Regex("^\\s*[-*+]\\s+(.*)$")
    private val orderedRegex = Regex("^\\s*(\\d+)[.)]\\s+(.*)$")
    private val ruleRegex = Regex("^\\s*(-{3,}|\\*{3,}|_{3,})\\s*$")

    fun parse(source: String): List<MarkdownBlock> {
        val lines = source.replace("\r\n", "\n").split('\n')
        val blocks = ArrayList<MarkdownBlock>()
        val paragraph = StringBuilder()

        fun flushParagraph() {
            if (paragraph.isNotEmpty()) {
                blocks.add(MarkdownBlock.Paragraph(paragraph.toString().trim()))
                paragraph.clear()
            }
        }

        var i = 0
        while (i < lines.size) {
            val raw = lines[i]
            val trimmed = raw.trim()
            if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
                flushParagraph()
                val fence = trimmed.take(3)
                val language = trimmed.removePrefix(fence).trim()
                val code = StringBuilder()
                i++
                while (i < lines.size && !lines[i].trim().startsWith(fence)) {
                    if (code.isNotEmpty()) code.append('\n')
                    code.append(lines[i])
                    i++
                }
                blocks.add(MarkdownBlock.Code(language, code.toString()))
                i++
                continue
            }
            when {
                trimmed.isEmpty() -> flushParagraph()
                ruleRegex.matches(raw) -> {
                    flushParagraph()
                    blocks.add(MarkdownBlock.Rule)
                }
                headingRegex.matches(trimmed) -> {
                    flushParagraph()
                    val match = headingRegex.matchEntire(trimmed)!!
                    blocks.add(MarkdownBlock.Heading(match.groupValues[1].length, match.groupValues[2].trim()))
                }
                trimmed.startsWith("> ") || trimmed == ">" -> {
                    flushParagraph()
                    val quote = ArrayList<String>()
                    while (i < lines.size && (lines[i].trim().startsWith("> ") || lines[i].trim() == ">")) {
                        quote.add(lines[i].trim().removePrefix(">").trim())
                        i++
                    }
                    blocks.add(MarkdownBlock.Quote(quote.joinToString("\n")))
                    continue
                }
                bulletRegex.matches(raw) -> {
                    flushParagraph()
                    val match = bulletRegex.matchEntire(raw)!!
                    blocks.add(MarkdownBlock.ListItem(match.groupValues[1].trim(), ordered = false, number = null))
                }
                orderedRegex.matches(raw) -> {
                    flushParagraph()
                    val match = orderedRegex.matchEntire(raw)!!
                    blocks.add(
                        MarkdownBlock.ListItem(
                            text = match.groupValues[2].trim(),
                            ordered = true,
                            number = match.groupValues[1].toIntOrNull(),
                        )
                    )
                }
                else -> {
                    if (paragraph.isNotEmpty()) paragraph.append('\n')
                    paragraph.append(trimmed)
                }
            }
            i++
        }
        flushParagraph()
        return blocks
    }
}

// ---------------------------------------------------------------------------
// Inline formatting
// ---------------------------------------------------------------------------

fun inlineMarkdown(
    text: String,
    linkColor: Color,
    codeColor: Color,
    codeBackground: Color,
): AnnotatedString = buildAnnotatedString {
    var i = 0
    val length = text.length
    while (i < length) {
        when {
            text.startsWith("**", i) -> {
                val end = text.indexOf("**", i + 2)
                if (end > i + 2) {
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                        append(inlineMarkdown(text.substring(i + 2, end), linkColor, codeColor, codeBackground))
                    }
                    i = end + 2
                } else {
                    append(text[i])
                    i++
                }
            }
            text.startsWith("~~", i) -> {
                val end = text.indexOf("~~", i + 2)
                if (end > i + 2) {
                    withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) {
                        append(text.substring(i + 2, end))
                    }
                    i = end + 2
                } else {
                    append(text[i])
                    i++
                }
            }
            text[i] == '`' -> {
                val end = text.indexOf('`', i + 1)
                if (end > i + 1) {
                    withStyle(
                        SpanStyle(
                            fontFamily = FontFamily.Monospace,
                            color = codeColor,
                            background = codeBackground,
                            fontSize = 13.sp,
                        )
                    ) {
                        append(text.substring(i + 1, end))
                    }
                    i = end + 1
                } else {
                    append(text[i])
                    i++
                }
            }
            text[i] == '[' -> {
                val mid = text.indexOf("](", i + 1)
                val end = if (mid > i) text.indexOf(')', mid + 2) else -1
                if (mid > i && end > mid) {
                    val label = text.substring(i + 1, mid)
                    withStyle(
                        SpanStyle(
                            color = linkColor,
                            textDecoration = TextDecoration.Underline,
                            fontWeight = FontWeight.Medium,
                        )
                    ) {
                        append(label)
                    }
                    i = end + 1
                } else {
                    append(text[i])
                    i++
                }
            }
            text[i] == '*' && i + 1 < length && text[i + 1] != ' ' && text[i + 1] != '*' -> {
                val end = text.indexOf('*', i + 1)
                if (end > i + 1) {
                    withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                        append(text.substring(i + 1, end))
                    }
                    i = end + 1
                } else {
                    append(text[i])
                    i++
                }
            }
            text[i] == '_' && (i == 0 || !text[i - 1].isLetterOrDigit()) &&
                i + 1 < length && text[i + 1].isLetterOrDigit() -> {
                val end = text.indexOf('_', i + 1)
                if (end > i + 1 && (end + 1 >= length || !text[end + 1].isLetterOrDigit())) {
                    withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                        append(text.substring(i + 1, end))
                    }
                    i = end + 1
                } else {
                    append(text[i])
                    i++
                }
            }
            else -> {
                append(text[i])
                i++
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Syntax highlighting
// ---------------------------------------------------------------------------

private val codeTokenRegex = Regex(
    "(\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])*'|`(?:\\\\.|[^`\\\\])*`)" +
        "|(//[^\\n]*|#[^\\n]*)" +
        "|(\\b\\d+(?:\\.\\d+)?\\b)" +
        "|(\\b(?:fun|val|var|if|else|when|for|while|return|class|object|interface|import|package|" +
        "suspend|private|public|internal|override|true|false|null|def|elif|async|await|function|" +
        "const|let|export|default|from|in|new|this|type|struct|fn|pub|use|mod|match|impl|mut|" +
        "echo|fi|then|do|done|esac|try|catch|throw|extends|implements|void|int|string|boolean)\\b)"
)

fun highlightCode(code: String, colors: CodeColors): AnnotatedString = buildAnnotatedString {
    var last = 0
    for (match in codeTokenRegex.findAll(code)) {
        if (match.range.first > last) {
            append(code.substring(last, match.range.first))
        }
        val style = when {
            match.groups[1] != null -> SpanStyle(color = colors.string)
            match.groups[2] != null -> SpanStyle(color = colors.comment, fontStyle = FontStyle.Italic)
            match.groups[3] != null -> SpanStyle(color = colors.number)
            else -> SpanStyle(color = colors.keyword, fontWeight = FontWeight.SemiBold)
        }
        withStyle(style) {
            append(match.value)
        }
        last = match.range.last + 1
    }
    if (last < code.length) append(code.substring(last))
}

// ---------------------------------------------------------------------------
// Composables
// ---------------------------------------------------------------------------

@Composable
fun MarkdownText(
    text: String,
    modifier: Modifier = Modifier,
    baseStyle: TextStyle = MaterialTheme.typography.bodyLarge,
    color: Color = MaterialTheme.colorScheme.onSurface,
) {
    val blocks = remember(text) { MarkdownParser.parse(text) }
    val colors = codeColors()
    val linkColor = MaterialTheme.colorScheme.primary
    val inlineCodeColor = MaterialTheme.colorScheme.onSurface
    val inlineCodeBg = MaterialTheme.colorScheme.surfaceContainerHighest
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (block in blocks) {
            when (block) {
                is MarkdownBlock.Heading -> {
                    val style = when (block.level) {
                        1 -> MaterialTheme.typography.titleLarge
                        2 -> MaterialTheme.typography.titleMedium
                        else -> MaterialTheme.typography.titleSmall
                    }
                    Text(
                        text = inlineMarkdown(block.text, linkColor, inlineCodeColor, inlineCodeBg),
                        style = style,
                        color = color,
                    )
                }
                is MarkdownBlock.Paragraph -> {
                    Text(
                        text = inlineMarkdown(block.text, linkColor, inlineCodeColor, inlineCodeBg),
                        style = baseStyle,
                        color = color,
                    )
                }
                is MarkdownBlock.ListItem -> {
                    val bullet = if (block.ordered) {
                        stringResource(R.string.markdown_ordered_marker, block.number ?: 1)
                    } else {
                        stringResource(R.string.markdown_bullet)
                    }
                    Row(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = bullet,
                            style = baseStyle,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.width(24.dp),
                        )
                        Text(
                            text = inlineMarkdown(block.text, linkColor, inlineCodeColor, inlineCodeBg),
                            style = baseStyle,
                            color = color,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                is MarkdownBlock.Quote -> {
                    Row(modifier = Modifier.fillMaxWidth()) {
                        Box(
                            modifier = Modifier
                                .width(4.dp)
                                .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(2.dp))
                                .padding(vertical = 12.dp)
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = inlineMarkdown(block.text, linkColor, inlineCodeColor, inlineCodeBg),
                            style = baseStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                is MarkdownBlock.Rule -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                            .background(MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(1.dp))
                            .padding(top = 1.dp)
                    )
                }
                is MarkdownBlock.Code -> CodeBlock(code = block.code, language = block.language, colors = colors)
            }
        }
    }
}

@Composable
fun CodeBlock(
    code: String,
    language: String,
    colors: CodeColors,
    modifier: Modifier = Modifier,
    maxLines: Int = Int.MAX_VALUE,
) {
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var copied by remember { mutableStateOf(false) }
    val highlighted = remember(code, colors) { highlightCode(code, colors) }
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp, top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = language,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                IconButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(code))
                        copied = true
                        scope.launch {
                            delay(1500)
                            copied = false
                        }
                    },
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(
                        imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                        contentDescription = stringResource(if (copied) R.string.common_copied else R.string.agent_code_copy),
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            SelectionContainer {
                Text(
                    text = highlighted,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = maxLines,
                    modifier = Modifier
                        .horizontalScroll(rememberScrollState())
                        .padding(start = 14.dp, end = 14.dp, top = 2.dp, bottom = 14.dp),
                )
            }
        }
    }
}
