@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package dev.tinycast.android

import android.os.Bundle
import android.widget.ScrollView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.tinycast.android.extensions.MarkdownAlignment
import dev.tinycast.android.extensions.MarkdownInlineText
import dev.tinycast.android.extensions.MarkdownLink
import dev.tinycast.android.extensions.openExtensionLink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The note route inside the palette. */
@Composable
internal fun NoteEditor(store: PaletteStore, run: (Command) -> Unit, close: () -> Unit) {
    val drafts = store.noteDrafts
    val draft = remember(store.editing?.id) { drafts.open(store.editing?.id) }
    // A new note has its identity from the start, so rotation and a restarted process come back to it.
    SideEffect { if (store.dialog == "note" && store.editing?.id != draft.key) store.editing = SavedItem(draft.key, "", "") }
    fun leave() {
        store.noteFind.close()
        drafts.flush()
        if (draft.problem != null) store.message = tr(R.string.files_this_note_is_not_saved_yet, draft.problem)
        close()
    }
    // The name is a text field, so a screen reader needs another way to hear which screen this is.
    // It stays the same when the new note saves itself, or it would be read out while typing.
    val fresh = remember(draft) { draft.base == null }
    val pane = if (fresh) tr(R.string.create_a_note) else tr(R.string.files_edit_note)
    PaletteFrame(::leave, Modifier.semantics { paneTitle = pane }.noteKeys(draft, store, done = ::leave, close = ::leave)) {
        NoteContent(store, draft, back = ::leave, options = listOf(
            PaletteChoice("note-open-window", tr(R.string.files_open_in_the_note_window), icon = "app") { drafts.flush(); run(Command("note-window", "", "", payload = draft.key)) }), run = run)
    }
}

/**
 * Android's counterpart of the floating note window. It is a separate task, so it stays in Recents and
 * can be resized, put in split screen or opened as a freeform window without the overlay permission.
 */
class NoteActivity : LocalizedActivity() {
    val store: PaletteStore by viewModels()
    private val documents = NoteDocuments(this) { store }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Appearance.follow(this, R.style.SettingsTheme, R.style.SettingsTheme_Light)
        setContent { InterfaceScale { NoteWindow(store, { documents.run(it) }, ::finish) } }
    }
}

@Composable
private fun NoteWindow(store: PaletteStore, run: (Command) -> Unit, close: () -> Unit) {
    val drafts = store.noteDrafts
    // A note deleted elsewhere is gone from here too.
    val draft = remember(drafts.windowNote, store.notes.any { it.id == drafts.windowNote }) { drafts.open(drafts.windowNote) }
    var switching by remember { mutableStateOf(false) }
    fun show(key: String) { store.noteFind.close(); drafts.flush(); drafts.showInWindow(key) }
    MaterialTheme(colorScheme = PaletteTheme.materialColors()) {
        CompositionLocalProvider(LocalContentColor provides PaletteTheme.ink) {
            PaletteMenuHost(store, feedback = true) {
                BackHandler(onBack = close)
                BoxWithConstraints(Modifier.fillMaxSize().background(PaletteTheme.surface).safeDrawingPadding()) {
                    PaletteColumn(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }.testTag("note-window").paletteMenuSurface()
                        .noteKeys(draft, store, done = {}, close = close) { key ->
                            when (key) {
                                Key.N -> { show(NoteDrafts.NEW); true }
                                Key.P -> { switching = store.notes.isNotEmpty(); true }
                                Key.W -> { close(); true }
                                else -> false
                            }
                        }) {
                        NoteContent(store, draft, back = close, options = listOf(
                            PaletteChoice("note-new", tr(R.string.files_new_note), icon = "note", enabled = draft.base != null, shortcut = listOf("Ctrl", "N")) { show(NoteDrafts.NEW) },
                            PaletteChoice("note-switch", tr(R.string.files_switch_note), icon = "search", enabled = store.notes.isNotEmpty(), shortcut = listOf("Ctrl", "P")) { switching = true }), run = run)
                        PaletteChoiceMenu(switching, { switching = false }, if (!switching) emptyList() else store.notes.map { item ->
                            PaletteChoice("switch-${item.id}", NoteTitles.shown(NoteTitles.display(item)), checked = item.id == draft.key) { show(item.id) }
                        }, title = tr(R.string.files_switch_note_2), searchable = true, list = MenuList.NOTES, search = { NoteSearch.find(store.notes, it).map { id -> "switch-$id" } })
                    }
                }
            }
        }
    }
}

/** The keys that work in the title, the text and the preview. The preview has no text field, so the frame takes the focus there. */
@Composable
private fun Modifier.noteKeys(draft: NoteDraft, store: PaletteStore, done: () -> Unit, close: () -> Unit, extra: (Key) -> Boolean = { false }): Modifier {
    val focus = remember { FocusRequester() }
    var ready by remember { mutableStateOf(false) }
    LaunchedEffect(ready, draft, draft.preview) { if (ready && draft.preview) focus.requestFocus() }
    return focusRequester(focus).onGloballyPositioned { ready = true }.onPreviewKeyEvent {
        val control = it.isCtrlPressed xor it.isMetaPressed
        val plain = control && !it.isAltPressed && !it.isShiftPressed
        when {
            it.type != KeyEventType.KeyDown -> false
            it.key == Key.Escape -> { if (store.noteFind.showing(draft)) store.noteFind.leave() else close(); true }
            plain && it.key == Key.F || control && !it.isAltPressed && it.key == Key.G && !store.noteFind.showing(draft) -> { store.noteFind.open(draft); true }
            control && !it.isAltPressed && it.key == Key.G -> { store.noteFind.step(draft, back = it.isShiftPressed); true }
            plain && (it.key == Key.S || it.key == Key.Enter) -> { store.noteDrafts.flush(); done(); true }
            control && it.isShiftPressed && !it.isAltPressed && it.key == Key.E -> { draft.preview = !draft.preview; true }
            control && it.isAltPressed && !it.isShiftPressed && it.key == Key.T -> { store.noteDrafts.run { if (formats) formattingBar = !formattingBar }; true }
            else -> plain && extra(it.key)
        }
    }.focusable()
}

@Composable
private fun ColumnScope.NoteContent(store: PaletteStore, draft: NoteDraft, back: () -> Unit, options: List<PaletteChoice>, run: (Command) -> Unit) {
    val drafts = store.noteDrafts
    var menu by remember { mutableStateOf(false) }
    // Kept out of the preview, so its buttons do nothing there.
    var field by remember(draft) { mutableStateOf<NoteField?>(null) }
    val find = store.noteFind
    val finding = find.showing(draft)
    LaunchedEffect(field) { if (!find.showing(draft)) field?.focusForTyping(keyboard = draft.base == null && !draft.dirty) }
    ReturnToText(menu, field.takeUnless { finding })
    DisposableEffect(find, field, finding) {
        find.field = field
        field?.find = find.takeIf { finding }
        onDispose { field?.find = null; if (find.field === field) find.field = null }
    }
    val context = LocalContext.current
    LaunchedEffect(field) { field?.openLink = { openNoteLink(context, store, it) } }
    val lifecycle = LocalLifecycleOwner.current
    DisposableEffect(lifecycle, draft) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) drafts.flush() }
        lifecycle.lifecycle.addObserver(observer)
        onDispose { lifecycle.lifecycle.removeObserver(observer) }
    }
    Column(Modifier.fillMaxWidth().paletteHeaderSurface()) {
        Row(Modifier.fillMaxWidth().heightIn(min = PaletteTheme.header).padding(end = 8.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = back, modifier = Modifier.size(48.dp).semantics { contentDescription = tr(R.string.back) }.testTag("inline-back")) { Glyph("back", PaletteTheme.ink, 24) }
            // As in Tinycast, the interface size changes neither the title nor the text of a note.
            val name = Modifier.weight(1f)
            InterfaceScale(1f) {
                if (draft.preview) Text(NoteTitles.shown(draft.displayTitle), fontSize = 20.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = name.padding(start = 2.dp).semantics { heading() })
                else key(draft) { NoteTitle(draft, name) { field?.focusForTyping(keyboard = false) } }
            }
            TextButton(onClick = { draft.preview = !draft.preview }, modifier = Modifier.heightIn(min = 48.dp).testTag("note-preview")) { Text(if (draft.preview) tr(R.string.edit) else tr(R.string.preview)) }
        }
        if (finding) {
            HorizontalDivider(color = PaletteTheme.separator)
            NoteFindBar(find, draft, { store.message = it }, find::leave)
        }
    }
    HorizontalDivider(color = PaletteTheme.separator)
    val area = Modifier.weight(1f)
    if (draft.preview) InterfaceScale(1f) { key(draft) { NotePreview(store, draft, area) } }
    // The platform field reads colors and sizes once.
    else key(draft, drafts.formats, Appearance.dark, LocalDensity.current) { NoteBody(draft, drafts.formats, area.paletteFocusBookmark()) { field = it } }
    HorizontalDivider(color = PaletteTheme.separator)
    Column(Modifier.fillMaxWidth().paletteFooterSurface().testTag("palette-footer").padding(horizontal = 8.dp, vertical = 4.dp)) {
        draft.problem?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 13.sp, lineHeight = 18.sp,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp).semantics { liveRegion = LiveRegionMode.Polite }.testTag("note-problem")) }
        // Next to the keyboard there is no room for both the second row of the find bar and this one.
        if (!finding || !find.replacing) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box {
                IconButton(onClick = { menu = true }, modifier = Modifier.paletteFocusBookmark().size(48.dp).semantics { contentDescription = tr(R.string.files_note_options) }.testTag("note-menu")) { Glyph("menu", PaletteTheme.ink, 22) }
                PaletteChoiceMenu(menu, { menu = false }, options +
                    PaletteChoice("note-find-open", tr(R.string.files_find_in_this_note), icon = "search", shortcut = listOf("Ctrl", "F")) { find.open(draft) } +
                    PaletteChoice("note-export", tr(R.string.files_export_note), icon = "folder", enabled = draft.base != null || draft.dirty) { run(Command("note-export", "", "", payload = draft.key)) } +
                    PaletteChoice("note-formats", tr(R.string.files_format_while_typing), checked = drafts.formats) { drafts.formats = !drafts.formats }, title = tr(R.string.files_note_options))
            }
            if (!draft.preview) NoteTools(draft, drafts, field)
        }
    }
}

/** A menu gives the focus back to Compose, which cannot pass it on to the platform field. */
@Composable
internal fun ReturnToText(menuOpen: Boolean, field: NoteField?) {
    val current by rememberUpdatedState(field)
    var opened by remember { mutableStateOf(false) }
    LaunchedEffect(menuOpen) {
        if (menuOpen) { opened = true; return@LaunchedEffect }
        if (!opened) return@LaunchedEffect
        opened = false
        // The menu moves the focus one frame after it closes.
        repeat(2) { withFrameNanos { } }
        current?.focusForTyping(keyboard = false)
    }
}

/** The name, which stays empty until someone gives one. Until then the first line stands in for it. */
@Composable
private fun NoteTitle(draft: NoteDraft, modifier: Modifier, next: () -> Unit) {
    val derived by remember(draft) { derivedStateOf { NoteTitles.firstLine(draft.body) ?: NoteTitles.shown(NoteTitles.UNTITLED) } }
    BasicTextField(draft.title, { draft.title = it }, modifier.heightIn(min = 48.dp).paletteFocusBookmark().semantics { contentDescription = tr(R.string.title) }.testTag("editor-title"),
        textStyle = TextStyle(color = PaletteTheme.ink, fontSize = 20.sp), singleLine = true, cursorBrush = SolidColor(PaletteTheme.ink),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Next), keyboardActions = KeyboardActions(onNext = { next() })) { field ->
        Box(Modifier.padding(horizontal = 2.dp), contentAlignment = Alignment.CenterStart) {
            if (draft.title.isEmpty()) Text(derived, color = PaletteTheme.secondary, fontSize = 20.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.clearAndSetSemantics {})
            field()
        }
    }
}

@Composable
private fun NoteBody(draft: NoteDraft, formats: Boolean, modifier: Modifier, shown: (NoteField?) -> Unit) {
    AndroidView({ context ->
        val field = NoteField(context, draft, formats)
        shown(field)
        ScrollView(context).apply { isFillViewport = true; isFocusable = false; addView(field) }
    // A platform view would draw its hidden lines over the bar below.
    }, modifier.fillMaxWidth().clipToBounds().testTag("editor-body"), onRelease = { shown(null) }, update = { ((it as ScrollView).getChildAt(0) as NoteField).hint = tr(R.string.files_start_writing) })
}

private fun openNoteLink(context: android.content.Context, store: PaletteStore, target: String) {
    try { openExtensionLink(context, target) }
    catch (_: IllegalArgumentException) { store.message = tr(R.string.files_droidcast_cant_open_this_kind_of_link) }
    catch (e: IllegalStateException) { store.message = e.said()?.text }
}

@Composable
private fun NotePreview(store: PaletteStore, draft: NoteDraft, modifier: Modifier) {
    val context = LocalContext.current
    // The platform field leaves the keyboard open when it goes away.
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) { keyboard?.hide() }
    // Reading a long note takes a moment. The previous result stays up while a ticked box is read again.
    val document by produceState<NoteDocument?>(null, draft.body, Languages.shown) {
        val source = draft.body
        value = if (source.length > NoteRules.MAX_BODY) NoteDocument(source, emptyList()) else withContext(Dispatchers.Default) { NoteMarkdown.parse(source) }
    }
    val open: (MarkdownLink) -> Unit = { openNoteLink(context, store, it.destination) }
    val current = document
    val tables = remember { mutableStateMapOf<Int, ScrollState>() }
    if (current == null || current.rows.isEmpty()) {
        Box(modifier.fillMaxWidth().padding(18.dp)) {
            if (current == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            else Text(if (current.source.length > NoteRules.MAX_BODY) tr(R.string.files_this_note_is_too_long_to_preview_you_can) else tr(R.string.files_nothing_to_preview_yet),
                color = PaletteTheme.secondary, fontSize = 14.sp, lineHeight = 21.sp, modifier = Modifier.testTag("note-preview-empty"))
        }
        return
    }
    LazyColumn(modifier.fillMaxWidth().testTag("note-preview-rows"), contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp)) {
        itemsIndexed(current.rows, contentType = { _, row -> row.block::class }) { index, row ->
            NotePreviewRow(row, current.rows.getOrNull(index - 1), draft.body, open, { table -> tables.getOrPut(table) { ScrollState(0) } }) { task ->
                NoteMarkdown.toggleTask(draft.body, current, task)?.let { draft.body = it }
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
