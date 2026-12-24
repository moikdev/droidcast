package dev.tinycast.android

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Text with its controls at the end, like a Row with weighted text. When the widest word would
 * no longer fit beside them, as with a large font on a phone, the controls move under the text.
 */
@Composable
internal fun SettingsRow(modifier: Modifier = Modifier, gap: Dp = 0.dp, text: @Composable ColumnScope.() -> Unit, controls: @Composable () -> Unit) {
    Layout(contents = listOf({ Column(content = text) }, controls), modifier = modifier) { (texts, ends), constraints ->
        val space = gap.roundToPx()
        val width = constraints.maxWidth
        val needed = ends.sumOf { it.maxIntrinsicWidth(Constraints.Infinity) + space }
        val beside = texts.single().minIntrinsicWidth(Constraints.Infinity) + needed <= width
        val placed = ends.map { it.measure(Constraints(maxWidth = width)) }
        if (beside) {
            val textWidth = width - placed.sumOf { it.width + space }
            val body = texts.single().measure(Constraints.fixedWidth(textWidth))
            val height = maxOf(body.height, placed.maxOfOrNull { it.height } ?: 0, constraints.minHeight)
            layout(width, height) {
                fun middle(size: Int) = Alignment.CenterVertically.align(size, height)
                body.placeRelative(0, middle(body.height))
                var x = textWidth
                placed.forEach { x += space; it.placeRelative(x, middle(it.height)); x += it.width }
            }
        } else {
            val body = texts.single().measure(Constraints.fixedWidth(width))
            val between = maxOf(space, 8.dp.roundToPx())
            val at = ArrayList<Pair<Int, Int>>()
            var x = 0; var y = body.height + 4.dp.roundToPx(); var line = 0
            placed.forEach {
                if (x > 0 && x + it.width > width) { x = 0; y += line + 4.dp.roundToPx(); line = 0 }
                at += x to y
                x += it.width + between; line = maxOf(line, it.height)
            }
            layout(width, maxOf(y + line, constraints.minHeight)) {
                body.placeRelative(0, 0)
                placed.forEachIndexed { index, control -> control.placeRelative(at[index].first, at[index].second) }
            }
        }
    }
}
