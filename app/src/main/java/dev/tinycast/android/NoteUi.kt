@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package dev.tinycast.android

import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ScrollView
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.widget.doAfterTextChanged
import dev.tinycast.android.extensions.MarkdownAlignment
import dev.tinycast.android.extensions.MarkdownInlineText
import dev.tinycast.android.extensions.MarkdownLink
import dev.tinycast.android.extensions.openExtensionLink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** One opening of a note. Input that arrives after it was saved or discarded away is dropped, never written to another note. */
internal class NoteScreen(val store: PaletteStore, val draft: NoteDraft, private val leaves: Boolean, private val saved: (String) -> Unit) {
    var error by mutableStateOf<String?>(null); private set
    private var done = false
    fun edit(change: NoteDraft.() -> Unit) { if (!done) { draft.change(); error = null } }
    fun save() {
        if (done) return
        val id = try { store.saveNote(draft) } catch (e: IllegalArgumentException) { error = e.message; return }
        done = leaves || draft.noteId == null
        error = null
        store.message = "Note saved"
        saved(id)
    }
    fun discard() {
        if (draft.dirty) store.message = "Changes discarded"
        done = leaves
        error = null
        store.noteDrafts.discard(draft)
    }
}

/** The note route inside the palette. */
@Composable
internal fun NoteEditor(store: PaletteStore, run: (Command) -> Unit, close: () -> Unit) {
    val screen = remember(store.editing?.id, store.focusEpoch) { NoteScreen(store, store.noteDrafts.open(store.editing), leaves = true) { close() } }
    val draft = screen.draft
    fun leave() {
        if (draft.dirty) store.message = if (draft.noteId == null) "Draft kept. Create a note to continue it." else "Draft kept. Open the note to continue it."
        close()
    }
    PaletteFrame(::leave, Modifier.noteKeys(screen, Unit, focusTitle = true, ::leave)) {
        NoteContent(screen, if (draft.noteId == null) "Create a note" else "Edit note", focusTitle = true, back = ::leave,
            cancel = { screen.discard(); close() }, options = listOf(
                PaletteChoice("note-open-window", "Open in the note window", icon = "app") { run(Command("note-window", "", "", payload = draft.key)) }), run = run)
    }
}

/**
 * Android's counterpart of the floating note window. It is a separate task, so it stays in Recents and
 * can be resized, put in split screen or opened as a freeform window without the overlay permission.
 */
class NoteActivity : ComponentActivity() {
    val store: PaletteStore by viewModels()
    private val documents = NoteDocuments(this) { store }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Appearance.follow(this, R.style.SettingsTheme, R.style.SettingsTheme_Light)
        setContent { InterfaceScale { NoteWindow(store, { documents.run(it) }, ::finish) } }
    }
}

/** Counts openings, so text fields and their undo history never carry over from one note to the next. */
private class NoteOpening {
    var saved: String? = null
    private var draft: NoteDraft? = null
    private var count = 0
    fun show(next: NoteDraft): Int {
        // Saving a new note gives it an identity. It is still the same opening, so typing continues.
        if (next !== draft) { if (next.key != saved) count++; draft = next; saved = null }
        return count
    }
}

@Composable
private fun NoteWindow(store: PaletteStore, run: (Command) -> Unit, close: () -> Unit) {
    val drafts = store.noteDrafts
    // A note deleted elsewhere is gone from here too.
    val note = store.notes.firstOrNull { it.id == drafts.windowNote }
    val draft = remember(note?.id) { drafts.open(note) }
    val openings = remember { NoteOpening() }
    val opening = openings.show(draft)
    val screen = remember(draft) { NoteScreen(store, draft, leaves = false) { openings.saved = it; drafts.showInWindow(it) } }
    var switching by remember { mutableStateOf(false) }
    MaterialTheme(colorScheme = PaletteTheme.materialColors()) {
        CompositionLocalProvider(LocalContentColor provides PaletteTheme.ink) {
            PaletteMenuHost(store, feedback = true) {
                BackHandler(onBack = close)
                BoxWithConstraints(Modifier.fillMaxSize().background(PaletteTheme.surface).safeDrawingPadding()) {
                    PaletteColumn(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }.testTag("note-window").paletteMenuSurface()
                        .noteKeys(screen, opening, focusTitle = false, close)) {
                        key(opening) {
                            NoteContent(screen, note?.title ?: "New note", focusTitle = false, back = close, cancel = if (draft.dirty) screen::discard else null, options = listOf(
                                PaletteChoice("note-new", "New note", icon = "note", enabled = note != null) { drafts.showInWindow(NoteDrafts.NEW) },
                                PaletteChoice("note-switch", "Switch note…", icon = "search", enabled = store.notes.isNotEmpty()) { switching = true }), run = run)
                        }
                        PaletteChoiceMenu(switching, { switching = false }, store.notes.map { item ->
                            PaletteChoice("switch-${item.id}", item.title, checked = item.id == note?.id) { drafts.showInWindow(item.id) }
                        }, title = "Switch note", searchable = true, noun = "notes")
                    }
                }
            }
        }
    }
}

/** Keeps the note's keys working while the preview, which has no text field, is showing. */
@Composable
private fun Modifier.noteKeys(screen: NoteScreen, opening: Any, focusTitle: Boolean, close: () -> Unit): Modifier {
    val focus = remember { FocusRequester() }
    var ready by remember { mutableStateOf(false) }
    // The title takes the first focus of a form that opens for typing.
    var titleFirst by remember { mutableStateOf(focusTitle) }
    val draft = screen.draft
    LaunchedEffect(ready, draft.preview, opening) {
        if (!ready) return@LaunchedEffect
        if (titleFirst && !draft.preview) titleFirst = false else focus.requestFocus()
    }
    return focusRequester(focus).onGloballyPositioned { ready = true }.onPreviewKeyEvent {
        val control = (it.isCtrlPressed xor it.isMetaPressed) && !it.isAltPressed && !it.isShiftPressed
        when {
            it.type != KeyEventType.KeyDown -> false
            it.key == Key.Escape -> { close(); true }
            control && (it.key == Key.S || it.key == Key.Enter) -> { screen.save(); true }
            control && it.key == Key.E -> { draft.preview = !draft.preview; true }
            else -> false
        }
    }.focusable()
}

@Composable
private fun ColumnScope.NoteContent(screen: NoteScreen, heading: String, focusTitle: Boolean, back: () -> Unit, cancel: (() -> Unit)?,
                                    options: List<PaletteChoice>, run: (Command) -> Unit) {
    val draft = screen.draft
    var menu by remember { mutableStateOf(false) }
    val restored = rememberSaveable(draft.key) { draft.dirty }
    Row(Modifier.fillMaxWidth().heightIn(min = PaletteTheme.header).paletteHeaderSurface().padding(end = 8.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = back, modifier = Modifier.size(48.dp).semantics { contentDescription = "Back" }.testTag("inline-back")) { Glyph("back", PaletteTheme.ink, 24) }
        Text(if (draft.preview) draft.title.ifBlank { "Untitled" } else heading, fontSize = 20.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(start = 2.dp).semantics { heading() })
        TextButton(onClick = { draft.preview = !draft.preview }, modifier = Modifier.heightIn(min = 48.dp).testTag("note-preview")) { Text(if (draft.preview) "Edit" else "Preview") }
    }
    HorizontalDivider(color = PaletteTheme.separator)
    // As in Tinycast, the interface size does not change the text of a note.
    val area = Modifier.weight(1f)
    InterfaceScale(1f) { if (draft.preview) key(draft) { NotePreview(screen, area) } else NoteFields(screen, focusTitle, area) }
    HorizontalDivider(color = PaletteTheme.separator)
    Column(Modifier.fillMaxWidth().paletteFooterSurface().testTag("palette-footer").padding(horizontal = 12.dp, vertical = 4.dp)) {
        val error = screen.error
        if (error != null) Text(error, color = MaterialTheme.colorScheme.error, fontSize = 13.sp, lineHeight = 18.sp,
            modifier = Modifier.padding(top = 4.dp).semantics { liveRegion = LiveRegionMode.Polite })
        else if (restored && draft.dirty) Text("These changes are not saved yet.", color = PaletteTheme.secondary, fontSize = 12.sp, lineHeight = 17.sp,
            modifier = Modifier.padding(top = 4.dp).testTag("note-restored"))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box {
                IconButton(onClick = { menu = true }, modifier = Modifier.paletteFocusBookmark().size(48.dp).semantics { contentDescription = "Note options" }.testTag("note-menu")) { Glyph("menu", PaletteTheme.ink, 22) }
                PaletteChoiceMenu(menu, { menu = false }, options + PaletteChoice("note-export", "Export note", icon = "folder", enabled = draft.body.isNotEmpty()) {
                    run(Command("note-export", "", "", payload = draft.key))
                }, title = "Note options")
            }
            Spacer(Modifier.weight(1f))
            if (cancel != null) TextButton(onClick = cancel, modifier = Modifier.heightIn(min = 48.dp).testTag("cancel-editor")) { Text(if (draft.dirty) "Discard" else "Cancel", color = PaletteTheme.secondary) }
            Spacer(Modifier.width(8.dp))
            Button(onClick = screen::save, modifier = Modifier.heightIn(min = 48.dp).testTag("save-editor")) { Text("Save note") }
        }
    }
}

@Composable
private fun NoteFields(screen: NoteScreen, focusTitle: Boolean, modifier: Modifier) {
    val draft = screen.draft
    val density = LocalDensity.current
    var titleHeight by remember { mutableIntStateOf(0) }
    val focus = remember { FocusRequester() }
    var opened by remember { mutableStateOf(false) }
    LaunchedEffect(opened) { if (opened && focusTitle) focus.requestFocus() }
    var value by remember { mutableStateOf(TextFieldValue(draft.body)) }
    var long by remember { mutableStateOf(draft.body.length > LONG_NOTE) }
    // Crossing the limit while typing or pasting hands the cursor to the other field.
    var swapped by remember { mutableStateOf(false) }
    BoxWithConstraints(modifier.fillMaxWidth()) {
        // The text takes what is left. In a short window the form scrolls instead of squeezing it away.
        val room = with(density) { maxOf(120.sp.toDp(), maxHeight - titleHeight.toDp() - 40.dp) }
        Column(Modifier.fillMaxSize().testTag("shell-content-scroll").verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 14.dp)) {
            Field("Title", draft.title, { screen.edit { title = it } }, "Give it a name", "editor-title",
                Modifier.focusRequester(focus).onGloballyPositioned { opened = true }.onSizeChanged { titleHeight = it.height })
            Spacer(Modifier.height(12.dp))
            val area = Modifier.paletteFocusBookmark().fillMaxWidth().height(room)
            if (long) LongNoteField(screen, value.selection.end.takeIf { swapped }, area)
            else OutlinedTextField(if (value.text == draft.body) value else value.copy(draft.body), {
                value = it
                if (it.text != draft.body) screen.edit { body = it.text }
                if (it.text.length > LONG_NOTE) { swapped = true; long = true }
            }, label = { Text("Note") }, placeholder = { Text("Start writing…") }, modifier = area.testTag("editor-body"), textStyle = TextStyle(fontSize = 14.sp, lineHeight = 22.sp),
                shape = RoundedCornerShape(10.dp), keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences))
        }
    }
}

private const val LONG_NOTE = 16_384

/** Compose lays out the whole text again at every key. The platform field only does the changed lines, so a long note stays quick. */
@Composable
private fun LongNoteField(screen: NoteScreen, cursor: Int?, modifier: Modifier) {
    val draft = screen.draft
    // Saving a new note continues in the same field with another draft.
    val current by rememberUpdatedState(screen)
    AndroidView({ context ->
        val field = EditText(context).apply {
            id = R.id.note_text
            // The draft keeps the text. Android's own copy, with its undo history, can outgrow the saved-state limit and bring back old text.
            isSaveEnabled = false
            hint = "Note"
            background = null
            gravity = Gravity.TOP
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setLineSpacing(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 5f, resources.displayMetrics), 1f)
            val edge = (16 * resources.displayMetrics.density).toInt()
            setPadding(edge, edge, edge, edge)
            setText(draft.body)
            doAfterTextChanged { text -> if (!current.draft.body.contentEquals(text)) current.edit { body = text.toString() } }
            if (cursor != null) post { requestFocus(); setSelection(cursor.coerceAtMost(length())) }
        }
        ScrollView(context).apply { isFillViewport = true; addView(field) }
    }, modifier.border(1.dp, PaletteTheme.border, RoundedCornerShape(10.dp)).clip(RoundedCornerShape(10.dp))) { scroll ->
        val field = scroll.getChildAt(0) as EditText
        // Android's field keeps the colors it was made with, so a new color mode has to be handed to it.
        val ink = PaletteTheme.ink.toArgb()
        if (field.currentTextColor != ink) {
            field.setTextColor(ink)
            field.setHintTextColor(PaletteTheme.secondary.toArgb())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) field.textCursorDrawable?.let { field.textCursorDrawable = it.mutate().apply { setTint(ink) } }
        }
        if (!draft.body.contentEquals(field.text)) field.setText(draft.body)
    }
}

@Composable
private fun NotePreview(screen: NoteScreen, modifier: Modifier) {
    val draft = screen.draft
    fun say(message: String?) { screen.store.message = message }
    val context = LocalContext.current
    // The platform field leaves the keyboard open when it goes away.
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) { keyboard?.hide() }
    // Reading a long note takes a moment. The previous result stays up while a ticked box is read again.
    val document by produceState<NoteDocument?>(null, draft.body) {
        val source = draft.body
        value = if (source.length > NoteRules.MAX_BODY) NoteDocument(source, emptyList()) else withContext(Dispatchers.Default) { NoteMarkdown.parse(source) }
    }
    val open: (MarkdownLink) -> Unit = { link ->
        try { openExtensionLink(context, link.destination) }
        catch (_: IllegalArgumentException) { say("Droidcast can’t open this kind of link.") }
        catch (e: IllegalStateException) { say(e.message) }
    }
    val current = document
    val tables = remember { mutableStateMapOf<Int, ScrollState>() }
    if (current == null || current.rows.isEmpty()) {
        Box(modifier.fillMaxWidth().padding(18.dp)) {
            if (current == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            else Text(if (current.source.length > NoteRules.MAX_BODY) "This note is too long to preview. You can still edit it." else "Nothing to preview yet.",
                color = PaletteTheme.secondary, fontSize = 14.sp, lineHeight = 21.sp, modifier = Modifier.testTag("note-preview-empty"))
        }
        return
    }
    LazyColumn(modifier.fillMaxWidth().testTag("note-preview-rows"), contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp)) {
        itemsIndexed(current.rows, contentType = { _, row -> row.block::class }) { index, row ->
            NotePreviewRow(row, current.rows.getOrNull(index - 1), draft.body, open, { table -> tables.getOrPut(table) { ScrollState(0) } }) { task ->
                NoteMarkdown.toggleTask(draft.body, current, task)?.let { screen.edit { body = it } }
            }
        }
    }
}

@Composable
private fun NotePreviewRow(row: NoteRow, previous: NoteRow?, text: String, open: (MarkdownLink) -> Unit, scroll: (Int) -> ScrollState, toggle: (Int) -> Unit) {
    val level = 24.dp * LocalDensity.current.fontScale.coerceAtMost(1.5f)
    val quote = 14.dp
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    // The box follows the text at once, before the note has been read again.
    val checked = row.task?.let { text.getOrNull(it + 1) != ' ' }
    val gutter = if (row.marker != null) level else 0.dp
    var indent = 0.dp
    val bars = buildList { row.frames.forEach { if (it == 'q') { add(indent); indent += quote } else indent += level } }
    val gap = when { previous == null || !row.startsBlock -> 0.dp; row.marker != null -> 6.dp; else -> 12.dp }
    // Inside one quote the bar runs through the gap. Above a new quote it does not.
    val outside = previous?.frames?.contains('q') != true
    Row(Modifier.padding(top = if (outside) gap else 0.dp).fillMaxWidth().drawBehind {
        bars.forEach { at ->
            val x = (at + 1.5.dp).toPx().let { if (rtl) size.width - it else it }
            drawLine(PaletteTheme.ink.copy(alpha = .25f), Offset(x, 0f), Offset(x, size.height), 3.dp.toPx())
        }
    }.then(if (checked == null) Modifier else Modifier.toggleable(checked, role = Role.Checkbox) { toggle(row.task) }.heightIn(min = 48.dp).testTag("note-task"))
        .padding(start = (indent - gutter).coerceAtLeast(0.dp), top = if (outside) 0.dp else gap),
        verticalAlignment = if (checked == null) Alignment.Top else Alignment.CenterVertically) {
        if (row.marker != null) Box(Modifier.widthIn(min = gutter)) {
            if (checked != null) Checkbox(checked, null, Modifier.padding(end = 8.dp))
            else Text(row.marker, color = PaletteTheme.secondary, fontSize = 14.sp, lineHeight = 21.7.sp, modifier = Modifier.padding(end = 6.dp))
        }
        Box(Modifier.weight(1f)) { NotePreviewBlock(row.block, open, scroll) }
    }
}

@Composable
private fun NotePreviewBlock(block: NoteBlock, open: (MarkdownLink) -> Unit, scroll: (Int) -> ScrollState) {
    when (block) {
        is NoteBlock.Words -> if (block.level == 0) MarkdownInlineText(block.content, open, { _, _, _ -> })
            else MarkdownInlineText(block.content, open, { _, _, _ -> }, Modifier.semantics { heading() },
                size = when (block.level) { 1 -> 26; 2 -> 22; 3 -> 19; else -> 16 }, weight = FontWeight.SemiBold)
        is NoteBlock.Code -> Column(Modifier.fillMaxWidth().background(PaletteTheme.hover, RoundedCornerShape(8.dp)).padding(horizontal = 12.dp, vertical = 8.dp)) {
            if (block.language.isNotBlank()) Text(block.language, color = PaletteTheme.secondary, fontSize = 11.sp, lineHeight = 16.sp)
            Text(block.text, fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 20.sp, softWrap = false, modifier = Modifier.horizontalScroll(rememberScrollState()))
        }
        is NoteBlock.Cells -> BoxWithConstraints(Modifier.fillMaxWidth()) {
            val width = maxOf(90.dp * LocalDensity.current.fontScale.coerceAtMost(1.5f), maxWidth / block.columns)
            Row(Modifier.horizontalScroll(scroll(block.table)).height(IntrinsicSize.Min)) {
                repeat(block.columns) { column ->
                    val cell = block.cells.getOrNull(column)
                    Box(Modifier.width(width).fillMaxHeight().border(.5.dp, PaletteTheme.border).padding(8.dp)) {
                        MarkdownInlineText(cell?.content.orEmpty(), open, { _, _, _ -> }, weight = if (block.header) FontWeight.SemiBold else FontWeight.Normal,
                            alignment = when (cell?.alignment) { MarkdownAlignment.CENTER -> TextAlign.Center; MarkdownAlignment.END -> TextAlign.End; else -> TextAlign.Start })
                    }
                }
            }
        }
        NoteBlock.Rule -> HorizontalDivider(Modifier.padding(vertical = 8.dp), color = PaletteTheme.border)
    }
}
