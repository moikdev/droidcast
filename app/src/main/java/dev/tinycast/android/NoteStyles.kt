package dev.tinycast.android

import android.graphics.Rect
import android.graphics.Typeface
import android.text.Editable
import android.text.NoCopySpan
import android.text.Spanned
import android.text.TextPaint
import android.text.style.CharacterStyle
import android.text.style.MetricAffectingSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.text.style.UpdateAppearance
import android.widget.EditText
import android.widget.ScrollView
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb

/** How a stretch of Markdown looks. Later entries win where two overlap. */
internal enum class NoteLook(val size: Float = 1f, val typeface: MetricAffectingSpan? = null, val color: (() -> Color)? = null, val background: (() -> Color)? = null,
                             val strike: Boolean = false, val underline: Boolean = false) {
    HEADING_1(1.6f, StyleSpan(Typeface.BOLD)), HEADING_2(1.35f, StyleSpan(Typeface.BOLD)), HEADING_3(1.15f, StyleSpan(Typeface.BOLD)),
    CODE_LINE(.93f, TypefaceSpan("monospace")),
    BOLD(typeface = StyleSpan(Typeface.BOLD)), ITALIC(typeface = StyleSpan(Typeface.ITALIC)), BOLD_ITALIC(typeface = StyleSpan(Typeface.BOLD_ITALIC)),
    CODE(.93f, TypefaceSpan("monospace"), background = { PaletteTheme.control }),
    QUOTE(color = { PaletteTheme.secondary }), DONE(color = { PaletteTheme.secondary }, strike = true), STRIKE(strike = true),
    LINK(color = { PaletteTheme.accent }, underline = true),
    LIST_MARKER(color = { PaletteTheme.secondary }), CHECKBOX(color = { PaletteTheme.accent }), MARKER(color = { PaletteTheme.tertiary });

    val changesSize get() = typeface != null || size != 1f
    fun measure(paint: TextPaint) { paint.textSize *= size; typeface?.updateMeasureState(paint) }
    fun draw(paint: TextPaint) {
        if (changesSize) measure(paint)
        // Read while drawing, because the appearance can change.
        color?.let { paint.color = it().toArgb() }
        background?.let { paint.bgColor = it().toArgb() }
        if (strike) paint.isStrikeThruText = true
        if (underline) paint.isUnderlineText = true
    }
}
internal data class NoteLookRange(val start: Int, val end: Int, val look: NoteLook)

/** Never copied with the text. Only a look that changes the size of letters makes Android lay the paragraph out again. */
internal interface NoteLookSpan : NoCopySpan { val look: NoteLook }
private class SizeSpan(override val look: NoteLook) : MetricAffectingSpan(), NoteLookSpan {
    override fun updateMeasureState(paint: TextPaint) = look.measure(paint)
    override fun updateDrawState(paint: TextPaint) = look.draw(paint)
}
private class ColorSpan(override val look: NoteLook) : CharacterStyle(), UpdateAppearance, NoteLookSpan {
    override fun updateDrawState(paint: TextPaint) = look.draw(paint)
}

/** Keeps the lines on screen styled. Styling is spans over the text, and the text itself is never touched. */
internal class NoteStyler(private val field: EditText) {
    var markdown = NoteSyntax.parse(""); private set
    private var styled = BooleanArray(1)
    private val visible = Rect()

    fun reset(text: String) { markdown = NoteSyntax.parse(text); styled = BooleanArray(markdown.lines.size) }

    /** Reads the text again. Lines whose Markdown stayed the same keep their styling. */
    fun changed(text: String, edit: NoteEdit) {
        val old = markdown.lines; val valid = styled
        reset(text)
        val new = markdown.lines
        val shorter = minOf(old.size, new.size)
        var top = 0
        while (top < shorter && new[top].end <= edit.start && old[top].end == new[top].end && old[top].looksLike(new[top])) top++
        var bottom = 0
        val after = edit.start + edit.new.length
        while (bottom < shorter - top && new[new.size - 1 - bottom].start > after && old[old.size - 1 - bottom].looksLike(new[new.size - 1 - bottom])) bottom++
        valid.copyInto(styled, 0, 0, top)
        valid.copyInto(styled, new.size - bottom, old.size - bottom, old.size)
    }

    /** Styles the lines in and just around the window. True when the layout may have moved. */
    fun cover(): Boolean {
        val text = field.text; val layout = field.layout ?: return false
        if (text.length != markdown.text.length || !field.getLocalVisibleRect(visible)) return false
        val margin = visible.height() / 2; val padding = field.totalPaddingTop
        fun offsetAt(y: Int) = layout.getLineForVertical(y - padding)
        val lines = markdown.indexAt(layout.getLineStart(offsetAt(visible.top - margin)))..markdown.indexAt(layout.getLineEnd(offsetAt(visible.bottom + margin)))
        if (lines.all { styled[it] }) return false
        // Lines above the window can change height. Keep what the reader sees where it is.
        val anchor = layout.getLineStart(offsetAt(visible.top)); val top = layout.getLineTop(offsetAt(visible.top))
        var moved = false
        for (index in lines) if (!styled[index]) { moved = style(text, markdown.lines[index]) or moved; styled[index] = true }
        if (moved) (field.parent as? ScrollView)?.let { scroll ->
            val shift = layout.getLineTop(layout.getLineForOffset(anchor)) - top
            if (shift != 0 && scroll.scrollY > 0) scroll.scrollBy(0, shift)
        }
        return moved
    }

    /** Changes only the spans that differ, so a key inside a line usually changes none. */
    private fun style(text: Editable, line: NoteLine): Boolean {
        val wanted = looks(markdown, line).toHashSet()
        var moved = false
        for (span in text.getSpans(line.start, line.end, NoteLookSpan::class.java)) {
            val range = NoteLookRange(text.getSpanStart(span), text.getSpanEnd(span), span.look)
            // A span of the line above can touch the start of this one.
            if (range.end <= line.start && range.start < line.start) continue
            if (!wanted.remove(range)) { text.removeSpan(span); moved = moved || span.look.changesSize }
        }
        for (range in wanted) {
            text.setSpan(if (range.look.changesSize) SizeSpan(range.look) else ColorSpan(range.look), range.start, range.end,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE or (NoteLook.entries.size - range.look.ordinal shl Spanned.SPAN_PRIORITY_SHIFT))
            moved = moved || range.look.changesSize
        }
        return moved
    }

    companion object {
        /** Each span makes Android measure its whole paragraph, so an endless line stays plain. */
        const val MAX_LINE = 4096

        fun looks(markdown: NoteLines, line: NoteLine): List<NoteLookRange> {
            if (line.contentEnd - line.start > MAX_LINE) return emptyList()
            val found = ArrayList<NoteLookRange>()
            fun add(start: Int, end: Int, look: NoteLook) { if (end > start) found += NoteLookRange(start, end, look) }
            when (line.kind) {
                NoteLineKind.BLANK, NoteLineKind.PARAGRAPH -> Unit
                NoteLineKind.HEADING -> {
                    add(line.start, line.contentEnd, when (line.number) { 1 -> NoteLook.HEADING_1; 2 -> NoteLook.HEADING_2; else -> NoteLook.HEADING_3 })
                    add(line.start, line.contentStart, NoteLook.MARKER)
                }
                NoteLineKind.BULLET, NoteLineKind.ORDERED -> add(line.start, line.contentStart, NoteLook.LIST_MARKER)
                NoteLineKind.TASK -> {
                    add(line.start, line.checkbox, NoteLook.LIST_MARKER); add(line.checkbox, line.checkbox + 3, NoteLook.CHECKBOX)
                    if (line.checked) add(line.contentStart, line.contentEnd, NoteLook.DONE)
                }
                NoteLineKind.QUOTE -> { add(line.start, line.contentStart, NoteLook.MARKER); add(line.contentStart, line.contentEnd, NoteLook.QUOTE) }
                NoteLineKind.RULE -> add(line.start, line.contentEnd, NoteLook.MARKER)
                NoteLineKind.FENCE_OPEN, NoteLineKind.FENCE_CLOSE -> { add(line.start, line.contentEnd, NoteLook.CODE_LINE); add(line.start, line.contentEnd, NoteLook.MARKER) }
                NoteLineKind.CODE, NoteLineKind.TABLE -> add(line.start, line.contentEnd, NoteLook.CODE_LINE)
            }
            for (inline in markdown.inlines(line)) {
                add(inline.contentStart, inline.contentEnd, when (inline.kind) {
                    NoteInlineKind.STRONG -> NoteLook.BOLD; NoteInlineKind.EMPHASIS -> NoteLook.ITALIC; NoteInlineKind.STRONG_EMPHASIS -> NoteLook.BOLD_ITALIC
                    NoteInlineKind.STRIKETHROUGH -> NoteLook.STRIKE; NoteInlineKind.CODE -> NoteLook.CODE
                    NoteInlineKind.LINK, NoteInlineKind.AUTOLINK -> NoteLook.LINK
                })
                add(inline.start, inline.contentStart, NoteLook.MARKER); add(inline.contentEnd, inline.end, NoteLook.MARKER)
            }
            return found
        }
    }
}
