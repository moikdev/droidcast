@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package dev.tinycast.android

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.Normalizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext

/** Where a text stands in a note. The matches are in order and do not overlap. */
internal class NoteMatches(private val starts: IntArray, private val length: Int) {
    val size get() = starts.size
    operator fun get(index: Int) = NoteSpan(starts[index], starts[index] + length)
    /** The first match that starts at or after [offset], then the first of all. */
    fun from(offset: Int): Int = if (size == 0) -1 else firstFrom(offset) % size
    /** The last match that ends at or before [offset], then the last of all. */
    fun before(offset: Int): Int = if (size == 0) -1 else Math.floorMod(firstFrom(offset - length + 1) - 1, size)
    fun indexOf(span: NoteSpan): Int = if (span.length != length) -1 else starts.binarySearch(span.start).coerceAtLeast(-1)
    /** The matches that touch a stretch of the text. */
    fun within(start: Int, end: Int): IntRange = firstFrom(start - length + 1) until firstFrom(end)
    /** The matches an edit left alone, at their new places. They stand in until the text has been searched again. */
    fun after(edit: NoteEdit): NoteMatches {
        val end = edit.start + edit.old.length; val shift = edit.new.length - edit.old.length
        return NoteMatches(starts.filter { it + length <= edit.start || it >= end }.map { if (it >= end) it + shift else it }.toIntArray(), length)
    }
    private fun firstFrom(offset: Int) = starts.binarySearch(offset).let { if (it < 0) -it - 1 else it }

    companion object {
        val NONE = NoteMatches(IntArray(0), 0)
        fun of(text: String, query: String): NoteMatches {
            if (query.isEmpty()) return NONE
            var found = IntArray(16); var count = 0
            var at = text.indexOf(query, 0, ignoreCase = true)
            while (at >= 0) {
                if (count == found.size) found = found.copyOf(count * 2)
                found[count++] = at
                at = text.indexOf(query, at + query.length, ignoreCase = true)
            }
            return NoteMatches(found.copyOf(count), query.length)
        }
        /** Null when the note would become longer than it may be. */
        fun replaceAll(text: String, matches: NoteMatches, replacement: String): String? {
            if (matches.size == 0) return text
            val length = text.length + matches.size.toLong() * (replacement.length - matches.length)
            if (length > maxOf(NoteRules.MAX_BODY, text.length)) return null
            return StringBuilder(length.toInt()).apply {
                var from = 0
                for (start in matches.starts) { append(text, from, start).append(replacement); from = start + matches.length }
                append(text, from, text.length)
            }.toString()
        }
    }
}

/** Finding a note by its text, for the Switch note list. Ported from Tinycast's NoteSearch. */
internal object NoteSearch {
    const val MAX = 200
    private val marks = Regex("\\p{Mn}+")
    private fun plain(text: String) = if (text.all { it.code < 128 }) text else Normalizer.normalize(text, Normalizer.Form.NFD).replace(marks, "")

    /** The notes that have every word in their title or text. Case and accents do not matter. A word in the title counts for more. */
    suspend fun find(notes: List<SavedItem>, query: String): List<String> {
        val words = query.split(Regex("\\s+")).filter(String::isNotEmpty).map(::plain)
        if (words.isEmpty()) return emptyList()
        return notes.mapNotNull { note ->
            currentCoroutineContext().ensureActive()
            val title = plain(NoteTitles.shown(NoteTitles.display(note)))
            val missing = words.filterNot { title.contains(it, ignoreCase = true) }
            val body = if (missing.isEmpty()) "" else plain(note.body)
            if (missing.any { !body.contains(it, ignoreCase = true) }) null
            else note.id to when (missing.size) { 0 -> 0; words.size -> 2; else -> 1 }
        }.sortedBy { it.second }.take(MAX).map { it.first }
    }
}

/** Find and replace in one window. The window keeps it, so it is still there after rotation. */
internal class NoteFind {
    /** The note that shows the find bar. */
    var note by mutableStateOf<String?>(null); private set
    /** Changes each time someone asks for the bar, also when it is already open. */
    var asked by mutableIntStateOf(0); private set
    var query by mutableStateOf(TextFieldValue())
    var replacement by mutableStateOf("")
    var replacing by mutableStateOf(false)
    var matches by mutableStateOf(NoteMatches.NONE); private set
    /** The match the selection is on, or -1. */
    var current by mutableIntStateOf(-1); private set
    var replaced by mutableStateOf<Int?>(null); private set
    /** The query that [matches] belongs to. */
    private var searched by mutableStateOf<String?>(null)
    val ready get() = searched == query.text
    /** The query that last moved the selection. */
    private var shown = ""
    var field: NoteField? = null
    /** The selection of this window. The draft has the one of whichever window moved its cursor last. */
    private fun selection(draft: NoteDraft) = field?.run { NoteSpan(minOf(selectionStart, selectionEnd).coerceAtLeast(0), maxOf(selectionStart, selectionEnd).coerceAtLeast(0)) } ?: draft.selection

    fun showing(draft: NoteDraft) = note == draft.key && !draft.preview
    fun open(draft: NoteDraft) {
        draft.preview = false
        if (note != draft.key) close()
        note = draft.key; asked++
        // As in Tinycast the last text is still there. Typing replaces it, and nothing moves before that.
        shown = query.text
        query = query.copy(selection = TextRange(0, query.text.length))
    }
    fun close() { note = null; searched = null; matches = NoteMatches.NONE; current = -1; replaced = null }
    /** Closes the bar and goes on in the text, at the last match. */
    fun leave() { close(); field?.focusForTyping(keyboard = false) }

    /** Searches again after every change of the text or the query, off the main thread. */
    suspend fun follow(draft: NoteDraft) = snapshotFlow { draft.body to query.text }.collectLatest { (text, wanted) ->
        val found = withContext(Dispatchers.Default) { NoteMatches.of(text, wanted) }
        matches = found; searched = wanted
        if (wanted == shown) current = found.indexOf(selection(draft))
        else { shown = wanted; replaced = null; go(found.from(selection(draft).start)) }
        field?.invalidate()
    }
    private fun go(index: Int) { current = index; if (index >= 0) field?.reveal(matches[index]) }

    fun step(draft: NoteDraft, back: Boolean = false) {
        if (!ready) return
        replaced = null
        go(selection(draft).let { if (back) matches.before(it.start) else matches.from(it.end) })
    }
    /** The text changed under the matches. */
    fun edited(edit: NoteEdit) { matches = matches.after(edit); current = -1; replaced = null }

    /** Replaces the match the selection is on and goes to the next one. */
    fun replace(draft: NoteDraft) {
        if (!ready) return
        val match = matches.indexOf(selection(draft)).takeIf { it >= 0 }?.let { matches[it] } ?: return step(draft)
        field?.replace(match, replacement)
        step(draft)
    }
    /** One undo step. Returns why nothing was replaced. */
    suspend fun replaceAll(draft: NoteDraft): String? {
        val text = draft.body; val wanted = query.text; val with = replacement
        val (count, result) = withContext(Dispatchers.Default) { NoteMatches.of(text, wanted).let { it.size to NoteMatches.replaceAll(text, it, with) } }
        if (result == null) return tr(R.string.files_nothing_was_replaced_the_note_would_be, Languages.number(NoteRules.MAX_BODY))
        val edit = withContext(Dispatchers.Default) { NoteEdit.between(text, result) }
        if (draft.body != text) return tr(R.string.files_nothing_was_replaced_because_the_note)
        if (edit != null) field?.replace(NoteSpan(edit.start, edit.start + edit.old.length), edit.new)
        replaced = count
        return null
    }
}

/** The find bar of a note. Tinycast shows the one macOS has, with the same Replace. */
@Composable
internal fun NoteFindBar(find: NoteFind, draft: NoteDraft, say: (String) -> Unit, close: () -> Unit) {
    val focus = remember { FocusRequester() }
    val large = LocalDensity.current.fontScale
    // Above the note's own, so the bar closes first.
    val keyboard = rememberKeyboardBack()
    BackHandler { if (!keyboard.take()) close() }
    var replaceAll by remember { mutableIntStateOf(0) }
    // Both change the platform field, which only the main thread may do, whatever runs the effects.
    LaunchedEffect(find, draft) { withContext(Dispatchers.Main.immediate) { find.follow(draft) } }
    LaunchedEffect(replaceAll) { if (replaceAll > 0) withContext(Dispatchers.Main.immediate) { find.replaceAll(draft)?.let(say) } }
    val found = find.matches.size > 0

    @Composable fun Query(modifier: Modifier) = FindField(tr(R.string.files_find_in_this_note), tr(R.string.files_find_in_this_note_2), find.query, { find.query = it }, "note-find-query", modifier.paletteFocusBookmark(focus), ImeAction.Search) { back -> find.step(draft, back) }
    @Composable fun Count(modifier: Modifier) {
        val replaced = find.replaced
        val label = when {
            find.query.text.isEmpty() -> ""
            replaced != null -> trCount(R.plurals.files_replaced, replaced, Languages.number(replaced))
            !found -> if (find.ready) tr(R.string.files_no_matches) else ""
            find.current >= 0 -> tr(R.string.files_of, Languages.number(find.current + 1), Languages.number(find.matches.size))
            else -> trCount(R.plurals.files_found, find.matches.size, Languages.number(find.matches.size))
        }
        // It exists before there is a count, or TalkBack stays silent about the first one.
        Text(label, modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag("note-find-count"), color = PaletteTheme.secondary, fontSize = 12.sp, lineHeight = 17.sp)
    }
    @Composable fun Steps() {
        FindButton(tr(R.string.files_previous_match), "note-find-previous", listOf(5f, 15f, 12f, 8f, 19f, 15f), enabled = found) { find.step(draft, back = true) }
        FindButton(tr(R.string.files_next_match), "note-find-next", listOf(5f, 9f, 12f, 16f, 19f, 9f), enabled = found) { find.step(draft) }
        FindButton(tr(R.string.files_replace), "note-find-replace-toggle", listOf(4f, 8f, 20f, 8f, 16f, 4f), listOf(20f, 16f, 4f, 16f, 8f, 20f), lit = find.replacing) { find.replacing = !find.replacing }
    }
    @Composable fun Close() = FindButton(tr(R.string.files_close_find), "note-find-close", listOf(6f, 6f, 18f, 18f), listOf(6f, 18f, 18f, 6f), click = close)
    @Composable fun With(modifier: Modifier) {
        var value by remember { mutableStateOf(TextFieldValue(find.replacement, TextRange(find.replacement.length))) }
        FindField(tr(R.string.files_replace_with), tr(R.string.files_replace_with_2), value, { value = it; find.replacement = it.text }, "note-find-replacement", modifier.paletteFocusBookmark(), ImeAction.Done) { find.replace(draft) }
    }
    @Composable fun Replaces() {
        TextButton({ find.replace(draft) }, Modifier.focusProperties { canFocus = false }.heightIn(min = 48.dp).testTag("note-find-replace"), enabled = found) { Text(tr(R.string.files_replace)) }
        TextButton({ replaceAll++ }, Modifier.focusProperties { canFocus = false }.heightIn(min = 48.dp).testTag("note-find-replace-all"), enabled = found) { Text(tr(R.string.files_replace_all)) }
    }
    BoxWithConstraints(Modifier.fillMaxWidth().testTag("note-find").padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 2.dp)) {
        val center = Alignment.CenterVertically
        val narrow = maxWidth < 350.dp * large
        // The fields exist only once this is composed, which is later than the bar itself.
        LaunchedEffect(find.asked) { focus.requestFocus() }
        Column(Modifier.fillMaxWidth()) {
            if (narrow) {
                Row(verticalAlignment = center) { Query(Modifier.weight(1f)); Close() }
                Row(verticalAlignment = center) { Count(Modifier.weight(1f)); Steps() }
                if (find.replacing) {
                    With(Modifier.fillMaxWidth().padding(end = 8.dp))
                    Row(Modifier.align(Alignment.End), verticalAlignment = center) { Replaces() }
                }
            } else {
                Row(verticalAlignment = center) { Query(Modifier.weight(1f)); Count(Modifier.padding(horizontal = 8.dp)); Steps(); Close() }
                if (find.replacing) Row(verticalAlignment = center) { With(Modifier.weight(1f)); Replaces() }
            }
        }
    }
}

@Composable
private fun FindField(label: String, hint: String, value: TextFieldValue, change: (TextFieldValue) -> Unit, tag: String, modifier: Modifier, action: ImeAction, enter: (back: Boolean) -> Unit) {
    val style = TextStyle(color = PaletteTheme.ink, fontSize = 15.sp, lineHeight = 20.sp)
    BasicTextField(value, change, modifier.heightIn(min = 48.dp).semantics { contentDescription = label }.testTag(tag).onPreviewKeyEvent {
        val plain = !it.isCtrlPressed && !it.isMetaPressed && !it.isAltPressed
        (plain && (it.key == Key.Enter || it.key == Key.NumPadEnter)).also { mine -> if (mine && it.type == KeyEventType.KeyDown) enter(it.isShiftPressed) }
    }, textStyle = style, singleLine = true, cursorBrush = SolidColor(PaletteTheme.accent),
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = action), keyboardActions = KeyboardActions { enter(false) }) { field ->
        Box(contentAlignment = Alignment.CenterStart) {
            if (value.text.isEmpty()) Text(hint, style = style, color = PaletteTheme.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.clearAndSetSemantics {})
            field()
        }
    }
}

/** These never take the focus, so the field and the keyboard stay as they are. [strokes] are points on a 24 by 24 grid. */
@Composable
private fun FindButton(label: String, tag: String, vararg strokes: List<Float>, enabled: Boolean = true, lit: Boolean? = null, click: () -> Unit) {
    IconButton(click, Modifier.focusProperties { canFocus = false }.size(48.dp).semantics { contentDescription = label; if (lit != null) stateDescription = if (lit) tr(R.string.files_shown) else tr(R.string.files_hidden) }.testTag(tag), enabled = enabled) {
        Box(Modifier.size(38.dp).background(if (lit == true) PaletteTheme.control else Color.Transparent, RoundedCornerShape(8.dp)), contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(20.dp)) {
                val unit = size.width / 24f
                val color = if (enabled) PaletteTheme.secondary else PaletteTheme.border
                for (stroke in strokes) stroke.chunked(2) { Offset(it[0] * unit, it[1] * unit) }.zipWithNext { from, to -> drawLine(color, from, to, 1.8f * unit, StrokeCap.Round) }
            }
        }
    }
}
