package dev.tinycast.android

// Ported from Tinycast's NoteMarkdownEditing (AGPL-3.0-or-later). Every gesture is one replacement, so it is one undo step.

internal enum class NoteInlineStyle(val delimiter: String) { BOLD("**"), ITALIC("_"), STRIKETHROUGH("~~"), CODE("`") }
internal enum class NoteListStyle { BULLET, ORDERED, TASK }

internal sealed interface NoteAction {
    data object Newline : NoteAction
    data object DeleteBackward : NoteAction
    data object Indent : NoteAction
    data object Outdent : NoteAction
    data class Inline(val style: NoteInlineStyle) : NoteAction
    data object Link : NoteAction
    /** Level 0 is plain text. */
    data class Heading(val level: Int) : NoteAction
    data class ListOf(val style: NoteListStyle) : NoteAction
    data object CodeBlock : NoteAction
    data object Quote : NoteAction
    data class Tick(val line: Int) : NoteAction
    /** Typing `[] ` starts a task. */
    data object TypedSpace : NoteAction
    data class PasteUrl(val text: String) : NoteAction
}

/** One replacement, and the selection in the text after it. */
internal data class NoteEditPlan(val start: Int, val end: Int, val replacement: String, val selection: NoteSpan)

/** What the selection already carries. A set value means its button would remove it. */
internal data class NoteFormatting(val heading: Int? = null, val inline: Set<NoteInlineStyle> = emptySet(), val link: Boolean = false,
                                   val codeBlock: Boolean = false, val quote: Boolean = false, val list: NoteListStyle? = null)

internal class NoteEditing(private val markdown: NoteLines) {
    private class Edit(val start: Int, val end: Int, val replacement: String)
    private val text = markdown.text
    private val lines = markdown.lines

    /** Null leaves the key to Android. */
    fun plan(action: NoteAction, selection: NoteSpan): NoteEditPlan? = when (action) {
        NoteAction.Newline -> newline(selection)
        NoteAction.DeleteBackward -> deleteBackward(selection)
        NoteAction.Indent -> indent(selection)
        NoteAction.Outdent -> outdent(selection)
        is NoteAction.Inline -> toggleInline(action.style, selection)
        NoteAction.Link -> toggleLink(selection)
        is NoteAction.Heading -> setHeading(action.level, selection)
        is NoteAction.ListOf -> toggleList(action.style, selection)
        NoteAction.CodeBlock -> toggleCodeBlock(selection)
        NoteAction.Quote -> toggleQuote(selection)
        is NoteAction.Tick -> lines.getOrNull(action.line)?.takeIf { it.checkbox >= 0 }?.let {
            NoteEditPlan(it.checkbox + 1, it.checkbox + 2, if (it.checked) " " else "x", selection)
        }
        NoteAction.TypedSpace -> typedSpace(selection)
        is NoteAction.PasteUrl -> pasteUrl(action.text, selection)
    }

    private fun newline(selection: NoteSpan): NoteEditPlan? {
        val caret = selection.start
        val line = lines[markdown.indexAt(caret)]
        if (selection.length > 0 || !line.marked || caret < line.contentStart) return null
        val empty = (line.contentStart until line.contentEnd).all { text[it].isWhitespace() }
        return when {
            line.kind.isList && empty -> if (line.level > 0) outdent(selection) else renumbered(NoteEditPlan(line.start, line.contentStart, "", NoteSpan(line.start, line.start)))
            line.kind.isList -> renumbered(insert("\n" + text.substring(line.start, indentEnd(line)) + nextMarker(line), caret))
            line.kind != NoteLineKind.QUOTE -> null
            empty -> NoteEditPlan(line.start, line.contentStart, "", NoteSpan(line.start, line.start))
            else -> insert("\n" + text.substring(line.start, line.contentStart), caret)
        }
    }
    private fun deleteBackward(selection: NoteSpan): NoteEditPlan? {
        val line = lines[markdown.indexAt(selection.start)]
        if (selection.length > 0 || !line.marked || selection.start != line.contentStart || selection.start == line.start) return null
        val remove = NoteEditPlan(line.start, line.contentStart, "", NoteSpan(line.start, line.start))
        return when {
            line.kind.isList -> if (line.level > 0) outdent(selection) else renumbered(remove)
            line.kind == NoteLineKind.QUOTE -> remove
            else -> null
        }
    }
    private fun indent(selection: NoteSpan): NoteEditPlan? {
        val indexes = markdown.indexesOf(selection)
        if (indexes.any { !lines[it].kind.isList || lines[it].level >= MAX_LEVEL }) return null
        val parent = (indexes.first - 1 downTo 0).firstOrNull { lines[it].kind != NoteLineKind.BLANK }?.let(lines::get)
        if (parent == null || !parent.kind.isList || lines[indexes.first].level > parent.level) return null
        return renumbered(plan(indexes.map { Edit(lines[it].start, lines[it].start, INDENT) }, selection))
    }
    private fun outdent(selection: NoteSpan): NoteEditPlan? {
        val indexes = markdown.indexesOf(selection)
        if (indexes.any { !lines[it].kind.isList }) return null
        return renumbered(plan(indexes.mapNotNull { index ->
            val line = lines[index]
            val length = if (text[line.start] == '\t') 1 else (line.start until minOf(indentEnd(line), line.start + INDENT.length)).takeWhile { text[it] == ' ' }.size
            if (length == 0) null else Edit(line.start, line.start + length, "")
        }, selection))
    }
    private fun toggleList(style: NoteListStyle, selection: NoteSpan): NoteEditPlan? {
        val indexes = markdown.indexesOf(selection)
        return renumbered(plan(indexes.mapNotNull { index ->
            val line = lines[index]; val start = indentEnd(line)
            when {
                line.kind == NoteLineKind.BLANK && indexes.first != indexes.last -> null
                line.kind == NoteLineKind.BLANK || line.kind == NoteLineKind.PARAGRAPH -> Edit(start, start, marker(style, "-"))
                line.kind.isList -> Edit(start, line.contentStart, if (styleOf(line.kind) == style) "" else marker(style, if (line.kind == NoteLineKind.ORDERED) "-" else text[start].toString()))
                else -> null
            }
        }, selection))
    }
    private fun typedSpace(selection: NoteSpan): NoteEditPlan? {
        val line = lines[markdown.indexAt(selection.start)]
        val start = indentEnd(line)
        if (selection.length > 0 || line.kind != NoteLineKind.PARAGRAPH || selection.start - start !in 2..3) return null
        if (text.substring(start, selection.start) !in setOf("[]", "[ ]")) return null
        return NoteEditPlan(start, selection.start, "- [ ] ", NoteSpan(start + 6, start + 6))
    }

    private fun setHeading(level: Int, selection: NoteSpan): NoteEditPlan? = plan(markdown.indexesOf(selection).mapNotNull { index ->
        val line = lines[index]
        val target = if (line.kind == NoteLineKind.HEADING && line.number == level) 0 else level
        when {
            line.kind == NoteLineKind.HEADING -> Edit(line.start, line.contentStart, headingMarker(target))
            line.kind == NoteLineKind.PARAGRAPH && level > 0 -> Edit(line.start, indentEnd(line), headingMarker(level))
            else -> null
        }
    }, selection)

    private fun toggleInline(style: NoteInlineStyle, selection: NoteSpan): NoteEditPlan? {
        val (line, range) = styledLine(selection) ?: return null
        if (range.length == 0) {
            removable(style, range, line)?.let { return unwrap(it, style, range) }
            return wrap(wordAt(range.start, line), style, range.start)
        }
        val trimmed = trimmed(range)
        if (trimmed.length == 0) return null
        removable(style, range, line)?.let { return unwrap(it, style, trimmed) }
        return wrap(trimmed, style, null)
    }
    private fun toggleLink(selection: NoteSpan): NoteEditPlan? {
        val (line, range) = styledLine(selection) ?: return null
        removableLink(range, line)?.let { return plan(listOf(Edit(it.start, it.contentStart, ""), Edit(it.contentEnd, it.end, "")), range) }
        val selected = text.substring(range.start, range.end)
        if (range.length > 0 && !isWebUrl(selected)) {
            val url = range.start + 1 + range.length + 2
            return NoteEditPlan(range.start, range.end, "[$selected](url)", NoteSpan(url, url + 3))
        }
        return NoteEditPlan(range.start, range.end, "[](${selected.ifEmpty { "url" }})", NoteSpan(range.start + 1, range.start + 1))
    }
    private fun pasteUrl(pasted: String, selection: NoteSpan): NoteEditPlan? {
        val url = pasted.trim()
        if (selection.length == 0 || !isWebUrl(url)) return null
        val (line, range) = styledLine(selection) ?: return null
        if (range != selection || markdown.inlines(line).any { (it.kind == NoteInlineKind.LINK || it.kind == NoteInlineKind.CODE) && it.start < selection.end && selection.start < it.end }) return null
        val link = "[${text.substring(selection.start, selection.end)}]($url)"
        return NoteEditPlan(selection.start, selection.end, link, (selection.start + link.length).let { NoteSpan(it, it) })
    }

    /** An exact match for a selection, and the enclosing span for a cursor. */
    private fun removable(style: NoteInlineStyle, range: NoteSpan, line: NoteLine): NoteInline? {
        val spans = markdown.inlines(line).filter { it.kind.has(style) }
        if (range.length == 0) return spans.lastOrNull { range.start in it.contentStart..it.contentEnd }
        val trimmed = trimmed(range)
        return if (trimmed.length == 0) null else spans.lastOrNull { NoteSpan(it.contentStart, it.contentEnd) == trimmed || NoteSpan(it.start, it.end) == trimmed }
    }
    private fun removableLink(range: NoteSpan, line: NoteLine) =
        markdown.inlines(line).lastOrNull { it.kind == NoteInlineKind.LINK && it.start <= range.start && range.end <= it.end }
    private fun unwrap(span: NoteInline, style: NoteInlineStyle, selection: NoteSpan): NoteEditPlan? {
        fun length(marker: Int) = if (span.kind != NoteInlineKind.STRONG_EMPHASIS) marker else if (style == NoteInlineStyle.BOLD) 2 else 1
        return plan(listOf(Edit(span.start, span.start + length(span.contentStart - span.start), ""), Edit(span.contentEnd, span.contentEnd + length(span.end - span.contentEnd), "")), selection)
    }
    private fun wrap(range: NoteSpan, style: NoteInlineStyle, caret: Int?): NoteEditPlan {
        val inner = text.substring(range.start, range.end)
        val quoted = style == NoteInlineStyle.CODE && '`' in inner
        val open = if (quoted) "`` " else style.delimiter
        val close = if (quoted) " ``" else style.delimiter
        val at = (caret ?: range.start) + open.length
        return NoteEditPlan(range.start, range.end, open + inner + close, NoteSpan(at, if (caret == null) at + range.length else at))
    }
    private fun wordAt(caret: Int, line: NoteLine): NoteSpan {
        var start = caret; var end = caret
        while (start > line.contentStart && isWord(text.codePointBefore(start))) start -= Character.charCount(text.codePointBefore(start))
        while (end < line.contentEnd && isWord(text.codePointAt(end))) end += Character.charCount(text.codePointAt(end))
        // Marks after anything but a letter, as in an emoji, stay with what they change.
        while (start < caret && !Character.isLetterOrDigit(text.codePointAt(start))) start += Character.charCount(text.codePointAt(start))
        return NoteSpan(start, end)
    }
    /** The vowel signs and accents of a word are characters of their own in many scripts. */
    private fun isWord(code: Int) = Character.isLetterOrDigit(code) || Character.getType(code).toByte().let { it == Character.NON_SPACING_MARK || it == Character.COMBINING_SPACING_MARK }
    /** The one line an inline style acts on, and the selection inside its text. */
    private fun styledLine(selection: NoteSpan): Pair<NoteLine, NoteSpan>? {
        val indexes = markdown.indexesOf(selection)
        val line = lines[indexes.first]
        if (indexes.first != indexes.last || line.kind.isFenced || line.kind == NoteLineKind.RULE || line.kind == NoteLineKind.TABLE) return null
        val end = minOf(selection.end, line.contentEnd)
        return if (selection.start > end) null else line to NoteSpan(selection.start, end)
    }
    private fun trimmed(range: NoteSpan): NoteSpan {
        var start = range.start; var end = range.end
        while (start < end && text[start].isWhitespace()) start++
        while (end > start && text[end - 1].isWhitespace()) end--
        return NoteSpan(start, end)
    }

    private fun toggleQuote(selection: NoteSpan): NoteEditPlan? {
        val candidates = quotable(markdown.indexesOf(selection))
        val removing = candidates.all { lines[it].kind == NoteLineKind.QUOTE }
        return plan(candidates.mapNotNull { index ->
            val line = lines[index]; val start = indentEnd(line)
            when {
                removing -> Edit(start, if (start + 1 < text.length && text[start + 1] == ' ') start + 2 else start + 1, "")
                line.kind == NoteLineKind.QUOTE -> null
                else -> Edit(start, start, "> ")
            }
        }, selection)
    }
    private fun toggleCodeBlock(selection: NoteSpan): NoteEditPlan? {
        val indexes = markdown.indexesOf(selection)
        enclosingFence(indexes)?.let { return unfence(it, selection) }
        if (indexes.any { lines[it].kind.isFenced }) return null
        val first = lines[indexes.first]
        if (indexes.first == indexes.last && first.kind == NoteLineKind.BLANK)
            return NoteEditPlan(first.start, first.start, "$FENCE\n\n$FENCE", (first.start + FENCE.length + 1).let { NoteSpan(it, it) })
        val end = lines[indexes.last].contentEnd; val shift = FENCE.length + 1
        return NoteEditPlan(first.start, end, "$FENCE\n${text.substring(first.start, end)}\n$FENCE",
            if (selection.length == 0) NoteSpan(selection.start + shift, selection.start + shift) else NoteSpan(first.start + shift, end + shift))
    }
    private fun unfence(block: IntRange, selection: NoteSpan): NoteEditPlan? {
        val open = lines[block.first]; val close = lines[block.last]
        if (block.first == block.last || close.kind != NoteLineKind.FENCE_CLOSE) return plan(listOf(Edit(open.start, open.end, "")), selection)
        // A closing fence on the last line has no line break of its own, so it takes the one before it.
        val start = if (close.contentEnd < close.end) close.start else close.start - 1
        if (start < open.end) return plan(listOf(Edit(open.start, close.end, "")), selection)
        return plan(listOf(Edit(open.start, open.end, ""), Edit(start, close.end, "")), selection)
    }
    private fun quotable(indexes: IntRange) = indexes.filter { index ->
        val kind = lines[index].kind
        if (kind == NoteLineKind.BLANK) indexes.first == indexes.last else !kind.isFenced && kind != NoteLineKind.RULE && kind != NoteLineKind.TABLE
    }
    private fun enclosingFence(indexes: IntRange) = markdown.fences.firstOrNull { indexes.first in it && indexes.last in it }

    /** Uses the same rules as the edits, so a lit button always undoes. */
    fun formatting(selection: NoteSpan): NoteFormatting {
        val indexes = markdown.indexesOf(selection)
        val touched = indexes.map(lines::get)
        val levels = touched.mapNotNull { when (it.kind) { NoteLineKind.HEADING -> it.number; NoteLineKind.PARAGRAPH -> 0; else -> null } }.distinct()
        val lists = (if (touched.size > 1) touched.filter { it.kind != NoteLineKind.BLANK } else touched).map { styleOf(it.kind) }.distinct()
        val quotes = quotable(indexes)
        val styled = styledLine(selection)
        return NoteFormatting(levels.singleOrNull(),
            if (styled == null) emptySet() else NoteInlineStyle.entries.filterTo(HashSet()) { removable(it, styled.second, styled.first) != null },
            styled != null && removableLink(styled.second, styled.first) != null, enclosingFence(indexes) != null,
            quotes.isNotEmpty() && quotes.all { lines[it].kind == NoteLineKind.QUOTE }, lists.singleOrNull())
    }

    /** Past the indentation of a line, before its marker. */
    private fun indentEnd(line: NoteLine): Int { var at = line.start; while (at < line.contentEnd && text[at].isNoteBlank()) at++; return at }
    private fun digitsEnd(from: Int): Int { var at = from; while (at < text.length && text[at] in '0'..'9') at++; return at }
    private fun nextMarker(line: NoteLine): String {
        val start = indentEnd(line)
        return when (line.kind) {
            NoteLineKind.ORDERED -> "${line.number + 1}${text[digitsEnd(start)]} "
            NoteLineKind.TASK -> "${text[start]} [ ] "
            else -> "${text[start]} "
        }
    }

    private fun insert(string: String, caret: Int) = NoteEditPlan(caret, caret, string, (caret + string.length).let { NoteSpan(it, it) })

    /** Folds the new numbers of the touched list into the same replacement. */
    private fun renumbered(plan: NoteEditPlan?): NoteEditPlan? {
        if (plan == null) return null
        val edited = text.replaceRange(plan.start, plan.end, plan.replacement)
        val after = NoteEditing(NoteSyntax.parse(edited))
        val writtenEnd = plan.start + plan.replacement.length
        val fixes = after.plan(after.renumbering(NoteSpan(plan.start, writtenEnd)), plan.selection) ?: return plan
        val delta = writtenEnd - plan.end
        val start = minOf(plan.start, fixes.start)
        val end = if (fixes.end > writtenEnd) fixes.end - delta else plan.end
        val final = edited.replaceRange(fixes.start, fixes.end, fixes.replacement)
        return NoteEditPlan(start, end, final.substring(start, end + delta + fixes.replacement.length - (fixes.end - fixes.start)), fixes.selection)
    }
    /** Each level counts up from its first number, and a shallower line restarts the deeper ones. */
    private fun renumbering(range: NoteSpan): List<Edit> {
        fun continues(line: NoteLine) = line.kind.isList || line.kind == NoteLineKind.BLANK
        var (first, last) = markdown.indexesOf(range).let { it.first to it.last }
        while (first > 0 && continues(lines[first - 1])) first--
        while (last < lines.lastIndex && continues(lines[last + 1])) last++
        val next = HashMap<Int, Int>()
        val edits = ArrayList<Edit>()
        for (line in lines.subList(first, last + 1)) when {
            line.kind == NoteLineKind.BLANK -> Unit
            line.kind == NoteLineKind.ORDERED -> {
                next.keys.removeAll { it > line.level }
                val expected = next[line.level] ?: line.number
                next[line.level] = expected + 1
                if (expected != line.number) indentEnd(line).let { edits += Edit(it, digitsEnd(it), expected.toString()) }
            }
            line.kind.isList -> next.keys.removeAll { it >= line.level }
            else -> next.clear()
        }
        return edits
    }

    /** Sorted edits as one replacement. The selection follows the text it covered. */
    private fun plan(all: List<Edit>, selection: NoteSpan): NoteEditPlan? {
        val edits = all.filter { it.end > it.start || it.replacement.isNotEmpty() }
        if (edits.isEmpty()) return null
        val replacement = StringBuilder()
        var cursor = edits.first().start
        for (edit in edits) { replacement.append(text, cursor, edit.start).append(edit.replacement); cursor = edit.end }
        val start = map(selection.start, edits)
        return NoteEditPlan(edits.first().start, edits.last().end, replacement.toString(), NoteSpan(start, maxOf(start, map(selection.end, edits))))
    }
    private fun map(position: Int, edits: List<Edit>): Int {
        var offset = 0
        for (edit in edits) {
            if (position >= edit.end) offset += edit.replacement.length - (edit.end - edit.start)
            else return if (position <= edit.start) position + offset else edit.start + offset + minOf(position - edit.start, edit.replacement.length)
        }
        return position + offset
    }

    companion object {
        val WEB_PREFIXES = listOf("https://", "http://")
        private const val MAX_LEVEL = 6
        private const val INDENT = "    "
        private const val FENCE = "```"
        private fun marker(style: NoteListStyle, bullet: String) = when (style) { NoteListStyle.BULLET -> "$bullet "; NoteListStyle.ORDERED -> "1. "; NoteListStyle.TASK -> "$bullet [ ] " }
        private fun headingMarker(level: Int) = if (level > 0) "#".repeat(level) + " " else ""
        private fun styleOf(kind: NoteLineKind) = when (kind) { NoteLineKind.BULLET -> NoteListStyle.BULLET; NoteLineKind.ORDERED -> NoteListStyle.ORDERED; NoteLineKind.TASK -> NoteListStyle.TASK; else -> null }
        private fun NoteInlineKind.has(style: NoteInlineStyle) = when (style) {
            NoteInlineStyle.BOLD -> this == NoteInlineKind.STRONG || this == NoteInlineKind.STRONG_EMPHASIS
            NoteInlineStyle.ITALIC -> this == NoteInlineKind.EMPHASIS || this == NoteInlineKind.STRONG_EMPHASIS
            NoteInlineStyle.STRIKETHROUGH -> this == NoteInlineKind.STRIKETHROUGH
            NoteInlineStyle.CODE -> this == NoteInlineKind.CODE
        }
        private fun isWebUrl(text: String) = WEB_PREFIXES.any { text.startsWith(it, ignoreCase = true) && text.length > it.length } && text.none(Char::isWhitespace)
    }
}
