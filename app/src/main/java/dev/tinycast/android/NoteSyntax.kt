package dev.tinycast.android

// Ported from Tinycast's NoteMarkdown, NoteMarkdownParser and NoteInlineScanner (AGPL-3.0-or-later).
// The scans below are linear, because an imported or pasted note can be hostile and this runs at every key.

internal enum class NoteLineKind {
    BLANK, PARAGRAPH, HEADING, BULLET, ORDERED, TASK, QUOTE, RULE, FENCE_OPEN, FENCE_CLOSE, CODE, TABLE;
    val isList get() = this == BULLET || this == ORDERED || this == TASK
    val isFenced get() = this == FENCE_OPEN || this == FENCE_CLOSE || this == CODE
}

internal data class NoteSpan(val start: Int, val end: Int) {
    val length get() = end - start
}

/**
 * One line of the source. [end] includes the line break and [contentEnd] does not.
 * [number] is the heading level, list number or quote depth, and 1 for a ticked task.
 */
internal class NoteLine(val kind: NoteLineKind, val number: Int, val start: Int, val end: Int, val contentStart: Int, val contentEnd: Int,
                        val marked: Boolean, val checkbox: Int = -1, val indent: Int = 0, val level: Int = 0) {
    val checked get() = kind == NoteLineKind.TASK && number == 1
    fun looksLike(other: NoteLine) = kind == other.kind && number == other.number && level == other.level
}

internal enum class NoteInlineKind { STRONG, EMPHASIS, STRONG_EMPHASIS, STRIKETHROUGH, CODE, LINK, AUTOLINK }

/** The markers are what lies between the outer and the content range. */
internal data class NoteInline(val kind: NoteInlineKind, val start: Int, val end: Int, val contentStart: Int, val contentEnd: Int)

internal class NoteLines(val text: String, val lines: List<NoteLine>, /** From the opening line through the closing or last one. */ val fences: List<IntRange>) {
    /** The line a cursor at [offset] is on. */
    fun indexAt(offset: Int): Int {
        var low = 0; var high = lines.lastIndex
        while (low < high) {
            val middle = (low + high + 1) / 2
            if (lines[middle].start <= offset) low = middle else high = middle - 1
        }
        return low
    }
    /** A selection that ends at the start of a line does not reach it. */
    fun indexesOf(selection: NoteSpan): IntRange {
        val first = indexAt(selection.start)
        return first..if (selection.length > 0) maxOf(first, indexAt(selection.end - 1)) else first
    }
    /** Where the link whose label or bare address is at [offset] leads. The rest of its Markdown is text to edit. */
    fun linkAt(line: NoteLine, offset: Int): String? = inlines(line).firstOrNull {
        (it.kind == NoteInlineKind.LINK || it.kind == NoteInlineKind.AUTOLINK) &&
            // At its outer edge a tap puts the cursor next to the link.
            if (it.contentEnd - it.contentStart < 2) offset in it.contentStart..it.contentEnd else offset > it.contentStart && offset < it.contentEnd
    }?.let { if (it.kind == NoteInlineKind.AUTOLINK) text.substring(it.start, it.end) else text.substring(it.contentEnd + 2, it.end - 1) }
    private var last: Pair<NoteLine, List<NoteInline>>? = null
    /** Outer spans come before the ones inside them. The line with the cursor is asked for several times at each key. */
    fun inlines(line: NoteLine): List<NoteInline> = last?.takeIf { it.first === line }?.second ?: scan(line).also { last = line to it }
    private fun scan(line: NoteLine): List<NoteInline> = when (line.kind) {
        NoteLineKind.PARAGRAPH, NoteLineKind.HEADING, NoteLineKind.QUOTE, NoteLineKind.BULLET, NoteLineKind.ORDERED, NoteLineKind.TASK ->
            NoteInlineScanner(text).scan(line.contentStart, line.contentEnd)
        else -> emptyList()
    }
}

internal fun Char.isNoteBlank() = this == ' ' || this == '\t'
private fun Char.isNoteDigit() = this in '0'..'9'

internal object NoteSyntax {
    private const val MAX_LEVEL = 6
    private class Fence(val marker: Char, val length: Int, val line: Int)

    fun parse(text: String): NoteLines {
        val lines = ArrayList<NoteLine>()
        val fences = ArrayList<IntRange>()
        var fence: Fence? = null
        var start = 0
        while (start < text.length) {
            var contentEnd = start
            while (contentEnd < text.length && !isBreak(text[contentEnd])) contentEnd++
            val end = when {
                contentEnd == text.length -> contentEnd
                text[contentEnd] == '\r' && contentEnd + 1 < text.length && text[contentEnd + 1] == '\n' -> contentEnd + 2
                else -> contentEnd + 1
            }
            val scan = LineScan(text, start, contentEnd, end)
            val open = fence
            if (open != null) {
                if (scan.closes(open)) {
                    lines += scan.whole(NoteLineKind.FENCE_CLOSE); fences += open.line..lines.lastIndex; fence = null
                } else lines += scan.plain(NoteLineKind.CODE)
            } else {
                fence = scan.opens(lines.size)
                lines += if (fence != null) scan.whole(NoteLineKind.FENCE_OPEN) else scan.block()
            }
            start = end
        }
        fence?.let { fences += it.line..lines.lastIndex }
        // A cursor after the last line break needs a line of its own.
        if (lines.isEmpty() || lines.last().let { it.contentEnd < it.end })
            lines += NoteLine(NoteLineKind.BLANK, 0, text.length, text.length, text.length, text.length, false)
        tables(text, lines)
        levels(lines)
        return NoteLines(text, lines, fences)
    }

    private fun isBreak(char: Char) = char == '\n' || char == '\r' || char == '\u0085' || char == '\u2028' || char == '\u2029'

    /** A header row, a delimiter row with as many cells, then every row with a pipe after it. */
    private fun tables(text: String, lines: MutableList<NoteLine>) {
        var index = 0
        while (index + 1 < lines.size) {
            val columns = delimiterCells(text, lines[index + 1])
            if (columns == 0 || lines[index].kind != NoteLineKind.PARAGRAPH || cells(text, lines[index])?.size != columns) { index++; continue }
            var end = index + 2
            while (end < lines.size && lines[end].kind == NoteLineKind.PARAGRAPH && cells(text, lines[end]) != null) end++
            for (row in index until end) lines[row] = lines[row].let {
                NoteLine(NoteLineKind.TABLE, 0, it.start, it.end, it.contentStart, it.contentEnd, false)
            }
            index = end
        }
    }
    private fun delimiterCells(text: String, line: NoteLine): Int {
        if (line.kind != NoteLineKind.PARAGRAPH) return 0
        for (at in line.contentStart until line.contentEnd) if (text[at] !in "|:- \t") return 0
        val cells = cells(text, line) ?: return 0
        return if (cells.all { cell -> text.substring(cell.start, cell.end).trim(' ', '\t').removePrefix(":").removeSuffix(":").let { it.isNotEmpty() && it.all { dash -> dash == '-' } } }) cells.size else 0
    }
    private fun cells(text: String, line: NoteLine): List<NoteSpan>? {
        var start = line.contentStart; var end = line.contentEnd
        while (start < end && text[start].isNoteBlank()) start++
        while (end > start && text[end - 1].isNoteBlank()) end--
        val cells = ArrayList<NoteSpan>()
        var cell = start; var index = start
        while (index < end) {
            if (text[index] == '\\') { index += 2; continue }
            if (text[index] == '|') { cells += NoteSpan(cell, index); cell = index + 1 }
            index++
        }
        if (cells.isEmpty()) return null
        cells += NoteSpan(minOf(cell, end), end)
        if (text[start] == '|') cells.removeAt(0)
        if (text[end - 1] == '|' && end - start > 1) cells.removeAt(cells.lastIndex)
        return cells
    }

    /** An indent stack, so two spaces, four spaces and tabs all nest. */
    private fun levels(lines: MutableList<NoteLine>) {
        val stack = ArrayList<Int>()
        for (index in lines.indices) {
            val line = lines[index]
            if (line.kind == NoteLineKind.BLANK) continue
            if (!line.kind.isList) { stack.clear(); continue }
            while (stack.isNotEmpty() && stack.last() > line.indent) stack.removeAt(stack.lastIndex)
            if (stack.isEmpty() || stack.last() < line.indent) stack += line.indent
            val level = minOf(stack.size - 1, MAX_LEVEL)
            if (level > 0) lines[index] = NoteLine(line.kind, line.number, line.start, line.end, line.contentStart, line.contentEnd, line.marked, line.checkbox, line.indent, level)
        }
    }

    private class LineScan(private val text: String, private val start: Int, private val contentEnd: Int, private val end: Int) {
        private var first = start
        private var columns = 0
        init { while (first < contentEnd && text[first].isNoteBlank()) { columns += if (text[first] == '\t') 4 else 1; first++ } }

        fun whole(kind: NoteLineKind) = NoteLine(kind, 0, start, end, contentEnd, contentEnd, true)
        fun plain(kind: NoteLineKind) = NoteLine(kind, 0, start, end, start, contentEnd, false)
        private fun marked(kind: NoteLineKind, number: Int, markerEnd: Int, checkbox: Int = -1) = NoteLine(kind, number, start, end, markerEnd, contentEnd, true, checkbox, columns)

        private fun run(char: Char, from: Int): Int { var at = from; while (at < contentEnd && text[at] == char) at++; return at }
        /** The end of a marker that is followed by one space or tab, or by the end of the line. */
        private fun separated(at: Int): Int = if (at == contentEnd) at else if (text[at].isNoteBlank()) at + 1 else -1

        fun closes(fence: Fence): Boolean {
            if (columns > 3) return false
            val runEnd = run(fence.marker, first)
            return runEnd - first >= fence.length && (runEnd until contentEnd).all { text[it].isNoteBlank() }
        }
        fun opens(line: Int): Fence? {
            if (columns > 3 || first == contentEnd) return null
            val marker = text[first]
            if (marker != '`' && marker != '~') return null
            val runEnd = run(marker, first)
            if (runEnd - first < 3 || marker == '`' && (runEnd until contentEnd).any { text[it] == '`' }) return null
            return Fence(marker, runEnd - first, line)
        }
        fun block(): NoteLine {
            if (first == contentEnd) return plain(NoteLineKind.BLANK)
            if (columns <= 3) {
                if (isRule()) return whole(NoteLineKind.RULE)
                val hashes = run('#', first)
                if (hashes - first in 1..6) separated(hashes).let { if (it >= 0) return marked(NoteLineKind.HEADING, hashes - first, it) }
                var quote = first; var depth = 0
                while (quote < contentEnd && text[quote] == '>') { depth++; quote++; if (quote < contentEnd && text[quote] == ' ') quote++ }
                if (depth > 0) return marked(NoteLineKind.QUOTE, depth, quote)
            }
            return listItem() ?: plain(NoteLineKind.PARAGRAPH)
        }
        private fun isRule(): Boolean {
            val mark = text[first]
            if (mark != '-' && mark != '*' && mark != '_') return false
            var count = 0
            for (at in first until contentEnd) if (text[at] == mark) count++ else if (!text[at].isNoteBlank()) return false
            return count >= 3
        }
        private fun listItem(): NoteLine? {
            if (text[first] in "-*+") {
                // A marker becomes a list only after its space.
                val markerEnd = if (first + 1 < contentEnd) separated(first + 1) else -1
                if (markerEnd < 0) return null
                if (markerEnd + 2 < contentEnd && text[markerEnd] == '[' && text[markerEnd + 1] in " xX" && text[markerEnd + 2] == ']') {
                    val taskEnd = separated(markerEnd + 3)
                    if (taskEnd >= 0) return marked(NoteLineKind.TASK, if (text[markerEnd + 1] == ' ') 0 else 1, taskEnd, markerEnd)
                }
                return marked(NoteLineKind.BULLET, 0, markerEnd)
            }
            var digits = first
            while (digits < contentEnd && text[digits].isNoteDigit()) digits++
            if (digits - first !in 1..9 || digits + 1 >= contentEnd || text[digits] != '.' && text[digits] != ')') return null
            val markerEnd = separated(digits + 1)
            return if (markerEnd < 0) null else marked(NoteLineKind.ORDERED, text.substring(first, digits).toInt(), markerEnd)
        }
    }
}

/** The inline spans of one line. */
internal class NoteInlineScanner(private val text: String) {
    fun scan(start: Int, end: Int): List<NoteInline> {
        if ((start until end).none { text[it] in "*_~`[\\:" }) return emptyList()
        return scan(start, end, inLabel = false).sortedWith(compareBy({ it.start }, { -it.end }))
    }

    private fun scan(start: Int, end: Int, inLabel: Boolean): List<NoteInline> {
        val found = ArrayList<NoteInline>()
        val blocked = BooleanArray(end - start)
        fun block(from: Int, to: Int) = blocked.fill(true, from - start, to - start)
        val pairs by lazy(LazyThreadSafetyMode.NONE) { Pairs(start, end) }
        var index = start
        while (index < end) {
            val char = text[index]
            if (char == '\\' && index + 1 < end && isPunctuation(text[index + 1])) { block(index, index + 2); index += 2 }
            else if (char == '`') {
                val opened = runEnd(index, end)
                val close = closingRun(opened, end, opened - index)
                val after = if (close < 0) opened else close + (opened - index)
                if (close >= 0) found += NoteInline(NoteInlineKind.CODE, index, after, opened, close)
                block(index, after); index = after
            } else {
                val label = if (char == '[' && !inLabel) pairs.linkLabelEnd(index) else -1
                if (label >= 0) {
                    val linkEnd = pairs.match[label + 1 - start] + 1
                    if (index > start && text[index - 1] == '!') block(index - 1, linkEnd)
                    else {
                        found += NoteInline(NoteInlineKind.LINK, index, linkEnd, index + 1, label)
                        found += scan(index + 1, label, inLabel = true)
                        block(index, linkEnd)
                    }
                    index = linkEnd
                    continue
                }
                val url = if (inLabel) -1 else autolinkEnd(start, index, end)
                if (url >= 0) { found += NoteInline(NoteInlineKind.AUTOLINK, index, url, index, url); block(index, url); index = url }
                else index++
            }
        }
        emphasis(start, end, blocked, found)
        return found
    }

    /** Every bracket's partner, found in one pass so unmatched ones cost nothing later. */
    private inner class Pairs(private val start: Int, private val end: Int) {
        val match = IntArray(end - start) { -1 }
        private val blanks = IntArray(end - start + 1)
        init {
            val brackets = IntArray(end - start); val parentheses = IntArray(end - start)
            var bracket = 0; var parenthesis = 0; var index = start; var escaped = false
            while (index < end) {
                blanks[index - start + 1] = blanks[index - start] + if (text[index].isWhitespace()) 1 else 0
                if (escaped) escaped = false
                else when (text[index]) {
                    '\\' -> escaped = true
                    '[' -> brackets[bracket++] = index
                    ']' -> if (bracket > 0) match[brackets[--bracket] - start] = index
                    '(' -> parentheses[parenthesis++] = index
                    ')' -> if (parenthesis > 0) match[parentheses[--parenthesis] - start] = index
                }
                index++
            }
        }
        fun linkLabelEnd(open: Int): Int {
            val label = match[open - start]
            if (label < 0 || label + 1 >= end || text[label + 1] != '(') return -1
            val close = match[label + 1 - start]
            return if (close < 0 || blanks[close - start] != blanks[label + 1 - start]) -1 else label
        }
    }

    private fun runEnd(from: Int, end: Int): Int { var at = from; while (at < end && text[at] == text[from]) at++; return at }
    private fun closingRun(from: Int, end: Int, length: Int): Int {
        var index = from
        while (index < end) {
            if (text[index] != '`') { index++; continue }
            val close = runEnd(index, end)
            if (close - index == length) return index
            index = close
        }
        return -1
    }

    /** Only a URL that states its scheme. A bare domain stays text. */
    private fun autolinkEnd(start: Int, index: Int, end: Int): Int {
        if (text[index] != 'h' && text[index] != 'H' || index > start && text[index - 1].isLetterOrDigit()) return -1
        val scheme = NoteEditing.WEB_PREFIXES.firstOrNull { text.regionMatches(index, it, 0, it.length, ignoreCase = true) } ?: return -1
        val first = index + scheme.length
        var last = first; var open = 0
        while (last < end && !text[last].isWhitespace()) { if (text[last] == '(') open++ else if (text[last] == ')') open--; last++ }
        // Punctuation after a URL belongs to the sentence, and so does a closing bracket the URL did not open.
        while (last > first) {
            if (text[last - 1] == ')' && open < 0) open++ else if (text[last - 1] !in ".,;:!?*_~") break
            last--
        }
        return if (last > first) last else -1
    }

    private class Run(val marker: Char, var start: Int, var end: Int) { val length get() = end - start }

    /** Each closing run pairs with the nearest open run of the same character, as in CommonMark. */
    private fun emphasis(start: Int, end: Int, blocked: BooleanArray, found: MutableList<NoteInline>) {
        val openers = ArrayList<Run>()
        val byMarker = mapOf('*' to ArrayList<Int>(), '_' to ArrayList(), '~' to ArrayList())
        fun dropFrom(index: Int) {
            while (openers.size > index) openers.removeAt(openers.lastIndex)
            byMarker.values.forEach { while (it.isNotEmpty() && it.last() >= index) it.removeAt(it.lastIndex) }
        }
        var index = start
        while (index < end) {
            val marker = text[index]
            val same = byMarker[marker]
            if (same == null || blocked[index - start]) { index++; continue }
            var stop = index + 1
            while (stop < end && text[stop] == marker && !blocked[stop - start]) stop++
            val from = index
            index = stop
            if (marker == '~' && stop - from != 2) continue
            val before = if (from > start) text[from - 1] else ' '
            val after = if (stop < end) text[stop] else ' '
            var opens = !after.isWhitespace(); var closes = !before.isWhitespace()
            if (marker == '_') { opens = opens && !before.isLetterOrDigit(); closes = closes && !after.isLetterOrDigit() }
            val run = Run(marker, from, stop)
            if (run.length > 3 && opens != closes) { if (opens) run.start = run.end - 3 else run.end = run.start + 3 }
            while (closes && run.length > 0 && same.isNotEmpty()) {
                val at = same.last(); val opener = openers[at]
                val use = if (marker == '~') 2 else minOf(opener.length, run.length, 3)
                found += NoteInline(when { marker == '~' -> NoteInlineKind.STRIKETHROUGH; use == 1 -> NoteInlineKind.EMPHASIS; use == 2 -> NoteInlineKind.STRONG; else -> NoteInlineKind.STRONG_EMPHASIS },
                    opener.end - use, run.start + use, opener.end, run.start)
                opener.end -= use; run.start += use
                dropFrom(if (opener.length > 0) at + 1 else at)
            }
            if (opens && run.length > 0) { same += openers.size; openers += run }
        }
    }
    private fun isPunctuation(char: Char) = char in '!'..'/' || char in ':'..'@' || char in '['..'`' || char in '{'..'~'
}
