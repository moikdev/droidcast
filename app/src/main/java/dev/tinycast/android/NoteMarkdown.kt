package dev.tinycast.android

import dev.tinycast.android.extensions.ExtensionMarkdown
import dev.tinycast.android.extensions.MarkdownAlignment
import dev.tinycast.android.extensions.MarkdownCell
import dev.tinycast.android.extensions.MarkdownInline
import dev.tinycast.android.extensions.MarkdownLink
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.ext.gfm.tables.TableBlock
import org.commonmark.ext.gfm.tables.TableCell
import org.commonmark.ext.gfm.tables.TableHead
import org.commonmark.ext.gfm.tables.TableRow
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.node.*
import org.commonmark.parser.IncludeSourceSpans
import org.commonmark.parser.Parser

internal sealed interface NoteBlock {
    data class Words(val content: List<MarkdownInline>, val level: Int = 0) : NoteBlock
    data class Code(val text: String, val language: String) : NoteBlock
    data class Cells(val cells: List<MarkdownCell>, val columns: Int, val table: Int, val header: Boolean) : NoteBlock
    data object Rule : NoteBlock
}

/**
 * One row of the preview. [frames] lists the containers around it from the outside in: 'q' for a
 * quote, 'l' for a list level. [task] is the offset of the task's `[` in the source.
 */
internal data class NoteRow(val block: NoteBlock, val frames: String, val marker: String?, val task: Int?, val startsBlock: Boolean)
internal class NoteDocument(val source: String, val rows: List<NoteRow>)

/**
 * Notes use the extension Detail view's inline model and text renderer. The blocks differ: a note is
 * flattened into rows so a long one can be drawn lazily, keeps its line breaks, and knows where each
 * task marker is. HTML stays visible text and images become links, so a preview never loads anything.
 */
internal object NoteMarkdown {
    private const val MAX_FRAMES = 6
    // Text layout happens on the main thread, so no single row may hold a whole long note.
    private const val ROW_LINES = 40
    private const val ROW_CHARS = 4000
    // Each link is its own touch target and each table cell its own text, which cost far more than characters.
    private const val ROW_LINKS = 40
    private const val MAX_COLUMNS = 40
    // A reference repeats its address for every image that uses it, so the address stands in for a missing description only up to here.
    private const val ADDRESS_CHARS = 200
    private val bareUrl = Regex("""https?://[^\s<>"]+""", RegexOption.IGNORE_CASE)
    private val webAddress = Regex("""^https?://[^\s<>"]""", RegexOption.IGNORE_CASE)

    private fun parser(tables: Boolean) = Parser.builder()
        .extensions(listOfNotNull(StrikethroughExtension.create(),
            if (tables) TablesExtension.builder().maxCells(ExtensionMarkdown.MAX_TABLE_CELLS).build() else null))
        .includeSourceSpans(IncludeSourceSpans.BLOCKS).maxOpenBlockParsers(64).maxInlineNesting(64).build()
    private val withTables = parser(true)
    private val withoutTables = parser(false)

    fun parse(source: String): NoteDocument {
        // The table parser refuses huge tables. The note is still readable without them.
        val root = try { withTables.parse(source) } catch (_: IllegalArgumentException) { withoutTables.parse(source) }
        return NoteDocument(source, Rows(source).apply { visit(root, "") }.rows)
    }

    /** Null when the text changed since [document] was read and there is no longer a task there. */
    fun toggleTask(text: String, document: NoteDocument, offset: Int): String? {
        if (text.length != document.source.length || !isTask(text, offset)) return null
        return text.replaceRange(offset + 1, offset + 2, if (text[offset + 1] == ' ') "x" else " ")
    }

    /** Only white space may follow the brackets, so the preview draws a box exactly where one can be ticked. */
    private fun isTask(text: String, offset: Int) = text.getOrNull(offset) == '[' && text.getOrNull(offset + 1).let { it == ' ' || it == 'x' || it == 'X' } &&
        text.getOrNull(offset + 2) == ']' && text.getOrNull(offset + 3).let { it == null || it in " \t\n\r\u000B\u000C" }

    private fun children(node: Node): List<Node> = generateSequence(node.firstChild) { it.next }.toList()

    private class Rows(private val source: String) {
        val rows = ArrayList<NoteRow>()
        private var marker: String? = null
        private var task: Int? = null
        private var tables = 0

        private fun add(block: NoteBlock, frames: String, startsBlock: Boolean = true) {
            rows += NoteRow(block, frames, marker, task, startsBlock)
            marker = null; task = null
        }

        fun visit(parent: Node, frames: String) {
            for (node in children(parent)) when (node) {
                is Paragraph -> words(lines(node), frames)
                is Heading -> words(lines(node), frames, node.level)
                is FencedCodeBlock -> code(node.literal, node.info.orEmpty().trim().substringBefore(' '), frames)
                is IndentedCodeBlock -> code(node.literal, "", frames)
                is HtmlBlock -> code(node.literal, "html", frames)
                is ThematicBreak -> add(NoteBlock.Rule, frames)
                is BlockQuote -> visit(node, enter(frames, 'q'))
                is BulletList -> children(node).forEach { item(it, "•", enter(frames, 'l')) }
                is OrderedList -> children(node).forEachIndexed { index, item -> item(item, "${(node.markerStartNumber ?: 1).toLong() + index}.", enter(frames, 'l')) }
                is TableBlock -> table(node, frames)
                is LinkReferenceDefinition -> Unit
                else -> visit(node, frames)
            }
        }
        private fun enter(frames: String, kind: Char) = if (frames.length < MAX_FRAMES) frames + kind else frames

        private fun item(item: Node, bullet: String, frames: String) {
            // An item that starts with another list has no text of its own to carry its bullet.
            if (marker != null) add(NoteBlock.Words(emptyList()), frames.dropLast(1))
            marker = bullet
            (item.firstChild as? Paragraph)?.let { paragraph ->
                val first = paragraph.firstChild as? Text ?: return@let
                val offset = paragraph.sourceSpans.first().inputIndex.let { at -> source.indexOfFirstFrom(at) { it != ' ' && it != '\t' } }
                if (!isTask(source, offset) || !first.literal.startsWith(source.substring(offset, offset + 3))) return@let
                first.literal = first.literal.substring(3).trimStart()
                task = offset
            }
            visit(item, frames)
            if (marker != null) add(NoteBlock.Words(emptyList()), frames)
        }

        /** Inline content split at every line break of the source. */
        private fun lines(node: Node): List<List<MarkdownInline>> {
            breakLines(node)
            val lines = arrayListOf<MutableList<MarkdownInline>>(ArrayList())
            for (part in ExtensionMarkdown.inlines(node, {})) {
                if (part is MarkdownInline.Words && part.value == "\n") lines += ArrayList<MarkdownInline>()
                else lines.last() += notePart(part)
            }
            return lines
        }
        private fun breakLines(node: Node) {
            for (child in children(node)) {
                if (child is SoftLineBreak) { child.insertAfter(HardLineBreak()); child.unlink() } else breakLines(child)
            }
        }

        private fun words(lines: List<List<MarkdownInline>>, frames: String, level: Int = 0) {
            var first = true
            var lineCount = 0; var chars = 0; var links = 0
            var row = ArrayList<MarkdownInline>()
            fun flush() {
                if (row.isEmpty() && !first) return
                add(NoteBlock.Words(row, level), frames, first)
                first = false; row = ArrayList(); lineCount = 0; chars = 0; links = 0
            }
            for (line in lines) {
                if (lineCount == ROW_LINES) flush()
                if (lineCount > 0) row += plain("\n")
                for (part in line.flatMap(::pieces)) {
                    if (chars > 0 && chars + part.value.length > ROW_CHARS || part.link != null && links == ROW_LINKS) flush()
                    row += part; chars += part.value.length
                    if (part.link != null) links++
                }
                lineCount++
            }
            flush()
        }

        private fun code(text: String, language: String, frames: String) {
            val lines = text.removeSuffix("\n").lineSequence().flatMap { if (it.length <= ROW_CHARS) listOf(it) else cut(it) }
            var first = true
            var row = ArrayList<String>(); var chars = 0
            fun flush() {
                add(NoteBlock.Code(row.joinToString("\n"), if (first) language else ""), frames, first)
                first = false; row = ArrayList(); chars = 0
            }
            for (line in lines) {
                if (row.isNotEmpty() && (row.size == ROW_LINES || chars + line.length > ROW_CHARS)) flush()
                row += line; chars += line.length
            }
            flush()
        }
        /** A cell cannot continue in another row, so a very long one is cut and only its first links can be tapped. */
        private fun cell(content: List<MarkdownInline>): List<MarkdownInline> {
            val shown = ArrayList<MarkdownInline>(); var chars = 0; var links = 0
            for (part in content.flatMap(::pieces)) {
                val fits = if (chars + part.value.length <= ROW_CHARS) part else part.copy(value = start(part.value, ROW_CHARS - chars))
                shown += if (part.link != null && ++links > ROW_LINKS) fits.copy(link = null) else fits
                if (fits !== part) return shown + plain("…")
                chars += part.value.length
            }
            return shown
        }

        private fun table(node: TableBlock, frames: String) {
            val lines = children(node).flatMap { section -> children(section).filterIsInstance<TableRow>().map { row ->
                (section is TableHead) to children(row).filterIsInstance<TableCell>().map { cell ->
                    MarkdownCell(cell(lines(cell).flatten()), when (cell.alignment) {
                        TableCell.Alignment.CENTER -> MarkdownAlignment.CENTER
                        TableCell.Alignment.RIGHT -> MarkdownAlignment.END
                        else -> MarkdownAlignment.START
                    })
                }
            } }
            val columns = lines.maxOf { it.second.size }.coerceAtLeast(1)
            if (columns > MAX_COLUMNS) return code(node.sourceSpans.joinToString("\n") { source.substring(it.inputIndex, it.inputIndex + it.length) }, "", frames)
            tables++
            lines.forEachIndexed { index, (header, cells) -> add(NoteBlock.Cells(cells, columns, tables, header), frames, index == 0) }
        }
    }

    private inline fun String.indexOfFirstFrom(start: Int, match: (Char) -> Boolean): Int {
        var index = start
        while (index < length && !match(this[index])) index++
        return index
    }
    private fun plain(value: String) = MarkdownInline.Words(value, dev.tinycast.android.extensions.MarkdownMarks(), null)

    /** The first [chars] characters, without half of a character that takes two. */
    private fun start(text: String, chars: Int) = text.take(if (chars in 1..<text.length && text[chars - 1].isHighSurrogate()) chars - 1 else chars)
    private fun cut(text: String) = buildList {
        var rest = text
        while (rest.isNotEmpty()) { val head = start(rest, ROW_CHARS); add(head); rest = rest.substring(head.length) }
    }

    /** A long run without line breaks still has to fit in bounded rows. */
    private fun pieces(part: MarkdownInline): List<MarkdownInline.Words> {
        part as MarkdownInline.Words
        if (part.value.length <= ROW_CHARS) return listOf(part)
        return buildList {
            var start = 0
            while (start < part.value.length) {
                var end = minOf(start + ROW_CHARS, part.value.length)
                if (end < part.value.length) {
                    val space = part.value.lastIndexOf(' ', end - 1)
                    if (space > start) end = space + 1 else if (part.value[end - 1].isHighSurrogate()) end--
                }
                add(part.copy(value = part.value.substring(start, end)))
                start = end
            }
        }
    }

    /** Images become a link to their source, and bare web addresses become links. */
    private fun notePart(part: MarkdownInline): List<MarkdownInline.Words> = when (part) {
        is MarkdownInline.Math -> listOf(plain(part.text ?: part.source).copy(link = part.link))
        is MarkdownInline.Picture -> listOf(plain(tr(R.string.files_image_2, part.alternative.ifBlank { if (part.source.length <= ADDRESS_CHARS) part.source else start(part.source, ADDRESS_CHARS) + "…" })).copy(
            link = part.link ?: MarkdownLink(part.source, null).takeIf { webAddress.containsMatchIn(part.source) }))
        is MarkdownInline.Words -> if (part.link != null || part.marks.code) listOf(part) else buildList {
            var end = 0
            for (found in bareUrl.findAll(part.value)) {
                var url = found.value.trimEnd('.', ',', ';', ':', '!', '?', '\'', '*', '_')
                // Only the closing brackets without an opening one are punctuation.
                val extra = (url.count { it == ')' } - url.count { it == '(' }).coerceAtLeast(0)
                url = url.dropLast(minOf(extra, url.length - url.trimEnd(')').length))
                if (url.endsWith("//")) continue
                if (found.range.first > end) add(part.copy(value = part.value.substring(end, found.range.first)))
                add(part.copy(value = url, link = MarkdownLink(url, null)))
                end = found.range.first + url.length
            }
            if (end < part.value.length || end == 0) add(part.copy(value = part.value.substring(end)))
        }
    }
}
