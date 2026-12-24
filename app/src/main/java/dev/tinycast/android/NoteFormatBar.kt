package dev.tinycast.android

import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext

private class NoteTool(val id: String, @StringRes private val title: Int, val action: NoteAction, val group: Boolean = false, val lit: (NoteFormatting) -> Boolean = { false }) { val label get() = tr(title) }

private val tools = listOf(
    NoteTool("bold", R.string.files_bold, NoteAction.Inline(NoteInlineStyle.BOLD)) { NoteInlineStyle.BOLD in it.inline },
    NoteTool("italic", R.string.files_italic, NoteAction.Inline(NoteInlineStyle.ITALIC)) { NoteInlineStyle.ITALIC in it.inline },
    NoteTool("strike", R.string.files_strikethrough, NoteAction.Inline(NoteInlineStyle.STRIKETHROUGH)) { NoteInlineStyle.STRIKETHROUGH in it.inline },
    NoteTool("code", R.string.files_inline_code, NoteAction.Inline(NoteInlineStyle.CODE)) { NoteInlineStyle.CODE in it.inline },
    NoteTool("link", R.string.link, NoteAction.Link) { it.link },
    NoteTool("code-block", R.string.files_code_block, NoteAction.CodeBlock, group = true) { it.codeBlock },
    NoteTool("quote", R.string.files_quote, NoteAction.Quote) { it.quote },
    NoteTool("ordered", R.string.files_numbered_list, NoteAction.ListOf(NoteListStyle.ORDERED), group = true) { it.list == NoteListStyle.ORDERED },
    NoteTool("bullet", R.string.files_bullet_list, NoteAction.ListOf(NoteListStyle.BULLET)) { it.list == NoteListStyle.BULLET },
    NoteTool("task", R.string.files_task_list, NoteAction.ListOf(NoteListStyle.TASK)) { it.list == NoteListStyle.TASK },
    // A touch keyboard has no Tab key.
    NoteTool("outdent", R.string.files_move_list_item_out, NoteAction.Outdent),
    NoteTool("indent", R.string.files_move_list_item_in, NoteAction.Indent))

/** The same actions as the shortcuts, for touch. The buttons never take the focus, so the cursor and the keyboard stay. */
@Composable
internal fun RowScope.NoteTools(draft: NoteDraft, drafts: NoteDrafts, field: NoteField?) {
    val open = drafts.formats && drafts.formattingBar
    if (drafts.formats) Tool("format", tr(R.string.files_formatting), lit = open, state = if (open) tr(R.string.files_shown) else tr(R.string.files_hidden)) { drafts.formattingBar = !open }
    Row(Modifier.weight(1f).then(if (open) Modifier.horizontalScroll(rememberScrollState()) else Modifier).testTag("note-tools"), verticalAlignment = Alignment.CenterVertically) {
        Tool("undo", tr(R.string.files_undo), enabled = draft.canUndo) { field?.undo() }
        Tool("redo", tr(R.string.files_redo), enabled = draft.canRedo) { field?.redo() }
        if (!open) { NoteCounts(draft, Modifier.weight(1f)); return@Row }
        val formatting = field?.formatting ?: NoteFormatting()
        Spacer(Modifier.width(8.dp))
        HeadingTool(formatting.heading, field)
        tools.forEach { tool ->
            if (tool.group) Spacer(Modifier.width(8.dp))
            val lit = tool.lit(formatting)
            Tool(tool.id, tool.label, lit = lit, state = if (lit) tr(R.string.on) else null) { field?.format(tool.action) }
        }
    }
}

@Composable
private fun HeadingTool(level: Int?, field: NoteField?) {
    var choosing by remember { mutableStateOf(false) }
    val heading = level != null && level > 0
    ReturnToText(choosing, field)
    Box {
        Tool("heading", tr(R.string.files_heading), lit = heading, state = when { heading -> tr(R.string.files_heading_2, level); level == 0 -> tr(R.string.text); else -> null }) { choosing = true }
        PaletteChoiceMenu(choosing, { choosing = false }, listOf(1, 2, 3, 0).map { choice ->
            // Choosing the current heading again would remove it.
            PaletteChoice("note-heading-$choice", if (choice == 0) tr(R.string.text) else tr(R.string.files_heading_2, choice), checked = level == choice, shortcut = listOf("Ctrl", "Alt", "$choice")) {
                if (choice != level) field?.format(NoteAction.Heading(choice))
            }
        }, title = tr(R.string.files_heading))
    }
}

@Composable
private fun Tool(id: String, label: String, lit: Boolean = false, enabled: Boolean = true, state: String? = null, click: () -> Unit) {
    IconButton(click, Modifier.focusProperties { canFocus = false }.size(48.dp).semantics { contentDescription = label; if (state != null) stateDescription = state }.testTag("note-tool-$id"), enabled = enabled) {
        Box(Modifier.size(38.dp).background(if (lit) PaletteTheme.control else Color.Transparent, RoundedCornerShape(8.dp)), contentAlignment = Alignment.Center) {
            ToolGlyph(id, if (!enabled) PaletteTheme.border else if (lit) PaletteTheme.ink else PaletteTheme.secondary)
        }
    }
}

@Composable
private fun ToolGlyph(id: String, tint: Color) {
    // The buttons are a fixed size, so their letters are too.
    val size = with(LocalDensity.current) { 17.dp.toSp() }
    fun style(weight: FontWeight = FontWeight.Medium, slant: FontStyle = FontStyle.Normal, line: TextDecoration? = null, family: FontFamily = FontFamily.Default) =
        TextStyle(color = tint, fontSize = size, fontWeight = weight, fontStyle = slant, textDecoration = line, fontFamily = family)
    when (id) {
        "format" -> Text("Aa", style = style())
        "heading" -> Text("H", style = style(FontWeight.Bold))
        "bold" -> Text("B", style = style(FontWeight.Black))
        "italic" -> Text("I", style = style(slant = FontStyle.Italic, family = FontFamily.Serif))
        "strike" -> Text("S", style = style(line = TextDecoration.LineThrough))
        "link" -> Glyph("link", tint, 20)
        else -> Canvas(Modifier.size(20.dp)) {
            val unit = this.size.width / 24f
            fun line(vararg points: Float) { for (i in 0..points.size - 4 step 2) drawLine(tint, Offset(points[i] * unit, points[i + 1] * unit), Offset(points[i + 2] * unit, points[i + 3] * unit), 1.8f * unit, StrokeCap.Round) }
            fun rows() { for (y in listOf(6f, 12f, 18f)) line(10f, y, 21f, y) }
            fun box(x: Float, y: Float, side: Float) = drawRect(tint, Offset(x * unit, y * unit), Size(side * unit, side * unit), style = Stroke(1.6f * unit))
            when (id) {
                "undo", "redo" -> {
                    fun x(value: Float) = if (id == "undo") value else 24f - value
                    line(x(8f), 5f, x(4f), 9f, x(8f), 13f); line(x(4f), 9f, x(15f), 9f, x(19f), 11f, x(20f), 14f, x(19f), 17f, x(15f), 19f, x(9f), 19f)
                }
                "code" -> { line(8f, 7f, 3f, 12f, 8f, 17f); line(16f, 7f, 21f, 12f, 16f, 17f) }
                "code-block" -> { drawRoundRect(tint, Offset(2f * unit, 4f * unit), Size(20f * unit, 16f * unit), androidx.compose.ui.geometry.CornerRadius(3f * unit), style = Stroke(1.6f * unit)); line(9.5f, 9f, 6.5f, 12f, 9.5f, 15f); line(14.5f, 9f, 17.5f, 12f, 14.5f, 15f) }
                "quote" -> { line(4f, 5f, 4f, 19f); for (y in listOf(7f, 12f)) line(9f, y, 20f, y); line(9f, 17f, 16f, 17f) }
                "bullet" -> { rows(); for (y in listOf(6f, 12f, 18f)) drawCircle(tint, 1.7f * unit, Offset(4.5f * unit, y * unit)) }
                "ordered" -> { rows(); line(3.5f, 4.5f, 5f, 3.5f, 5f, 8.5f); line(3f, 15.5f, 5.8f, 15.5f, 3f, 20f, 6f, 20f) }
                "task" -> { line(12f, 6f, 21f, 6f); line(12f, 18f, 21f, 18f); box(2.5f, 14.5f, 6.5f); line(2.5f, 6.5f, 5f, 9f, 9f, 3.5f) }
                "indent", "outdent" -> {
                    line(3f, 5f, 21f, 5f); line(3f, 19f, 21f, 19f); line(12f, 12f, 21f, 12f)
                    if (id == "indent") line(3.5f, 9f, 6.5f, 12f, 3.5f, 15f) else line(6.5f, 9f, 3.5f, 12f, 6.5f, 15f)
                }
            }
        }
    }
}

/** Counting reads the whole note, so it waits for a pause and stays off the main thread. */
@Composable
private fun NoteCounts(draft: NoteDraft, modifier: Modifier) {
    val counts by produceState<Pair<Int, Int>?>(null, draft) {
        snapshotFlow { draft.body }.collectLatest { text ->
            if (value != null) delay(200)
            val words = withContext(Dispatchers.Default) { NoteTitles.words(text) }
            value = words to text.length
        }
    }
    val label = counts?.let { (words, characters) ->
        trCount(R.plurals.files_words, words, Languages.number(words)) + " · " +
            trCount(R.plurals.files_characters, characters, Languages.number(characters))
    }.orEmpty()
    Text(label, color = PaletteTheme.secondary, fontSize = 12.sp, lineHeight = 17.sp, maxLines = 3,
        textAlign = androidx.compose.ui.text.style.TextAlign.End, modifier = modifier.padding(horizontal = 8.dp).testTag("note-counts"))
}
