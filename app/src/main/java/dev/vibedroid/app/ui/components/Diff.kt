package dev.vibedroid.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.vibedroid.app.R
import dev.vibedroid.app.data.model.DiffLine
import dev.vibedroid.app.data.model.DiffLineType
import dev.vibedroid.app.ui.theme.codeColors

@Composable
fun DiffView(
    lines: List<DiffLine>,
    modifier: Modifier = Modifier,
    maxDisplayLines: Int = 400,
) {
    if (lines.isEmpty()) {
        EmptyHint(text = stringResource(R.string.agent_diff_empty), modifier = modifier)
        return
    }
    val colors = codeColors()
    val visible = remember(lines, maxDisplayLines) { lines.take(maxDisplayLines) }
    val added = remember(lines) { lines.count { it.type == DiffLineType.ADDED } }
    val removed = remember(lines) { lines.count { it.type == DiffLineType.REMOVED } }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
    ) {
        if (added > 0 || removed > 0) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = stringResource(R.string.agent_diff_added, added),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.addedText,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = stringResource(R.string.agent_diff_removed, removed),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.removedText,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(bottom = 4.dp),
        ) {
            for (line in visible) {
                val background: Color = when (line.type) {
                    DiffLineType.ADDED -> colors.addedBackground
                    DiffLineType.REMOVED -> colors.removedBackground
                    DiffLineType.HEADER -> colors.headerBackground
                    DiffLineType.CONTEXT -> Color.Transparent
                }
                val textColor: Color = when (line.type) {
                    DiffLineType.ADDED -> colors.addedText
                    DiffLineType.REMOVED -> colors.removedText
                    DiffLineType.HEADER -> MaterialTheme.colorScheme.onSurfaceVariant
                    DiffLineType.CONTEXT -> MaterialTheme.colorScheme.onSurface
                }
                val marker = when (line.type) {
                    DiffLineType.ADDED -> stringResource(R.string.diff_marker_added)
                    DiffLineType.REMOVED -> stringResource(R.string.diff_marker_removed)
                    DiffLineType.CONTEXT -> ""
                    DiffLineType.HEADER -> ""
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(background)
                        .padding(horizontal = 8.dp, vertical = 1.dp),
                ) {
                    if (line.type != DiffLineType.HEADER) {
                        Text(
                            text = line.oldLine?.toString() ?: "",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.width(30.dp),
                        )
                        Text(
                            text = line.newLine?.toString() ?: "",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.width(30.dp),
                        )
                        Text(
                            text = marker,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            color = textColor,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.width(14.dp),
                        )
                    }
                    Text(
                        text = line.text,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = textColor,
                        fontWeight = if (line.type == DiffLineType.HEADER) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                    )
                }
            }
            if (lines.size > visible.size) {
                Text(
                    text = stringResource(R.string.common_ellipsis),
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
