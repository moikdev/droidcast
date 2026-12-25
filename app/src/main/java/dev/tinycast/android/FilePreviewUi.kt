package dev.tinycast.android

import android.content.ContentResolver
import android.os.Build
import android.text.format.Formatter
import android.view.KeyEvent
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/** One selection's preview. A new selection gets a new one, so a late answer cannot reach it. */
internal class FilePreviewState {
    var details by mutableStateOf<FileDetails?>(null)
    var content by mutableStateOf<FileContent?>(null)
    var failure by mutableStateOf<FilePreviewFailure?>(null)
    /** The file may only be online, so it waits for the user. */
    var waiting by mutableStateOf(false)
    var page by mutableIntStateOf(0)
    val pages get() = (content as? FileContent.Picture)?.pages ?: failure?.pages ?: 0
}

@Composable
private fun FilePreview(store: PaletteStore, command: Command, full: Boolean, focusable: Modifier = Modifier) {
    val context = LocalContext.current
    val previews = remember(context) { FilePreviews(context.applicationContext) }
    // A refresh or a lost grant can drop the file while it is shown.
    val listed = !command.id.startsWith("files:index:") || store.folderSearch.document(command.id) != null
    var attempt by remember(command.id) { mutableIntStateOf(0) }
    var allowed by rememberSaveable(command.id) { mutableStateOf(full) }
    var savedPage by rememberSaveable(command.id) { mutableIntStateOf(0) }
    val state = remember(command.id, command.payload, attempt, listed) { FilePreviewState().apply { page = savedPage } }
    LaunchedEffect(state, state.page, allowed) {
        savedPage = state.page
        state.waiting = false
        try {
            delay(60) // Holding an arrow key should not start a read for every row it passes.
            val details = state.details ?: previews.details(command).also { state.details = it }
            if (allowed || details.onDevice || details.directory) { state.content = previews.content(command, details, state.page); state.failure = null }
            else state.waiting = true
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: FilePreviewFailure) { state.failure = failure; state.content = null }
    }
    // Another app may have changed the file while this one was away.
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(state, owner) {
        var returning = false
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            if (returning && (state.failure != null || try { previews.details(command) } catch (_: FilePreviewFailure) { null } != state.details)) attempt++
            returning = true
        }
    }
    val textScroll = rememberLazyListState()
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    fun key(event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN || event.isCtrlPressed || event.isMetaPressed || event.isAltPressed) return false
        val step = with(density) { 60.dp.toPx() }
        fun move(by: Float) { scope.launch { if (state.content is FileContent.Text && (if (by > 0) textScroll.canScrollForward else textScroll.canScrollBackward)) textScroll.scrollBy(by) else scroll.scrollBy(by) } }
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_DOWN -> move(step)
            KeyEvent.KEYCODE_DPAD_UP -> move(-step)
            KeyEvent.KEYCODE_PAGE_DOWN -> if (!turn(state, 1)) move(step * 4)
            KeyEvent.KEYCODE_PAGE_UP -> if (!turn(state, -1)) move(-step * 4)
            else -> return false
        }
        return true
    }
    // Leaves room for the details below. With the on-screen keyboard up, a whole small picture says more than a slice of a big one.
    BoxWithConstraints(Modifier.fillMaxSize()) { val stage = if (full) (maxHeight - 175.dp).coerceIn(200.dp, 420.dp) else (maxHeight - 24.dp).coerceIn(84.dp, 164.dp)
    Column(Modifier.fillMaxSize().then(if (full) focusable.onPreviewKeyEvent { key(it.nativeKeyEvent) }.focusable() else Modifier)
        .verticalScroll(scroll).padding(if (full) 16.dp else 12.dp).testTag("file-preview")) {
        FileStage(state, command, full, stage, textScroll, retry = { attempt++ }, load = { allowed = true })
        Spacer(Modifier.height(10.dp))
        FileInformation(state.details ?: FileDetails(command.title, fileFolder(command), command.mimeType ?: "", null, null, false))
    } }
}

private fun turn(state: FilePreviewState, by: Int): Boolean {
    val pages = state.pages
    if (pages < 2) return false
    state.page = (state.page + by).coerceIn(0, pages - 1)
    return true
}

@Composable
private fun FileStage(state: FilePreviewState, command: Command, full: Boolean, height: Dp, textScroll: LazyListState, retry: () -> Unit, load: () -> Unit) {
    val content = state.content
    val shape = RoundedCornerShape(10.dp)
    val frame = Modifier.fillMaxWidth().clip(shape).background(PaletteTheme.control).testTag("file-stage")
    @Composable fun Notice(text: String, tag: String, action: String? = null, act: () -> Unit = {}) {
        Column(frame.heightIn(min = height).padding(16.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Text(text, fontSize = 13.sp, lineHeight = 19.sp, textAlign = TextAlign.Center, modifier = Modifier.testTag(tag).semantics { liveRegion = LiveRegionMode.Polite })
            if (action != null) TextButton(onClick = act, modifier = Modifier.padding(top = 6.dp).heightIn(min = 48.dp).testTag("$tag-action")) { Text(action) }
        }
    }
    val failure = state.failure
    when {
        failure != null -> {
            Notice(failure.message.orEmpty(), "file-preview-problem", if (failure.retry) "Try again" else null, retry)
            FilePages(state)
        }
        state.waiting -> Notice("This file is in another storage app. Showing it may download it.", "file-preview-waiting", "Load preview", load)
        content == null -> Notice("Loading preview…", "file-preview-loading")
        content is FileContent.Picture -> {
            val image = remember(content) { content.bitmap.asImageBitmap() }
            val label = if (content.pages > 0) "Page ${content.page + 1} of ${state.details?.name}" else "Preview of ${state.details?.name}"
            // A page is read at full width; a photo is looked at whole. A page much taller than wide would be too tall to lay out, so it is shown smaller.
            val size = if (full && content.pages > 0) Modifier.fillMaxWidth().aspectRatio((image.width.toFloat() / image.height).coerceAtLeast(.05f)) else Modifier.fillMaxWidth().height(height)
            if (full) FilePages(state)
            Box(frame, contentAlignment = Alignment.Center) { Image(image, label, contentScale = ContentScale.Fit, modifier = size.testTag("file-preview-picture")) }
            if (!full) FilePages(state)
        }
        content is FileContent.Text -> if (content.lines.all { it.isEmpty() }) Notice("This file is empty.", "file-preview-empty") else {
            LazyColumn(frame.height(height).testTag("file-preview-text"), state = textScroll, contentPadding = PaddingValues(10.dp)) {
                items(content.lines) { Text(it, fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 17.sp) }
            }
            if (content.truncated) Text("Showing the first ${FilePreviews.TEXT_BYTES / 1024} KB.", fontSize = 11.sp, lineHeight = 16.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 6.dp).testTag("file-preview-truncated"))
        }
        content is FileContent.Media -> FileMedia(command, content, frame, (height - 48.dp).coerceAtLeast(60.dp))
        else -> Column(frame.height(height), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Glyph(if (state.details?.directory == true) "folder" else "note", PaletteTheme.secondary, 56)
            if (state.details?.directory != true) Text("No preview for this type of file.", fontSize = 12.sp, lineHeight = 18.sp, color = PaletteTheme.secondary, textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 12.dp, start = 16.dp, end = 16.dp).testTag("file-preview-none"))
        }
    }
}

@Composable
private fun FilePages(state: FilePreviewState) {
    val pages = state.pages
    if (pages > 1) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        IconButton(onClick = { turn(state, -1) }, enabled = state.page > 0, modifier = Modifier.size(48.dp).semantics { contentDescription = "Previous page" }.testTag("file-page-back")) {
            Glyph("back", if (state.page > 0) PaletteTheme.ink else PaletteTheme.tertiary, 20) }
        Text("Page ${state.page + 1} of $pages", fontSize = 12.sp, color = PaletteTheme.secondary, modifier = Modifier.testTag("file-page").semantics { liveRegion = LiveRegionMode.Polite })
        val more = state.page < pages - 1
        IconButton(onClick = { turn(state, 1) }, enabled = more, modifier = Modifier.size(48.dp).semantics { contentDescription = "Next page" }.testTag("file-page-next")) {
            Box(Modifier.graphicsLayer(scaleX = -1f)) { Glyph("back", if (more) PaletteTheme.ink else PaletteTheme.tertiary, 20) } }
    }
}

@Composable
private fun FileInformation(details: FileDetails) {
    val context = LocalContext.current
    val rows = remember(details) { listOfNotNull(
        "Name" to details.name,
        details.where?.let { "Where" to it },
        fileTypeLabel(context.contentResolver, details)?.let { "Type" to it },
        details.size?.takeIf { !details.directory }?.let { "Size" to Formatter.formatFileSize(context, it) },
        details.modified?.let { "Modified" to DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(it)) }) }
    val stacked = LocalDensity.current.fontScale > 1.3f
    Column(Modifier.fillMaxWidth().testTag("file-information")) {
        rows.forEach { (label, value) ->
            val line = Modifier.fillMaxWidth().padding(vertical = 4.dp).semantics(mergeDescendants = true) { }
            val title = @Composable { modifier: Modifier -> Text(label, color = PaletteTheme.secondary, fontSize = 12.sp, lineHeight = 17.sp, modifier = modifier) }
            val text = @Composable { modifier: Modifier -> Text(value, fontSize = 12.sp, lineHeight = 17.sp, modifier = modifier.testTag("file-info-$label")) }
            if (stacked) Column(line) { title(Modifier); text(Modifier) } else Row(line) { title(Modifier.width(72.dp)); text(Modifier.weight(1f)) }
        }
    }
}

private fun fileTypeLabel(resolver: ContentResolver, details: FileDetails): String? {
    val extension = details.name.substringAfterLast('.', "").takeIf { it.length in 1..8 }?.uppercase()
    val family = details.mime.substringBefore('/')
    return when {
        details.directory -> "Folder"
        details.mime.isEmpty() -> null
        // Android files .m4a under MP3, so the name says more than its label here.
        extension != null && family in setOf("image", "audio", "video") -> "$extension $family"
        Build.VERSION.SDK_INT >= 29 && details.mime != "application/octet-stream" -> resolver.getTypeInfo(details.mime).label.toString()
        else -> extension?.let { "$it file" } ?: details.mime
    }
}

/** Results with the selected file beside them when there is room, otherwise the plain list. */
@Composable
internal fun ColumnScope.FileResults(store: PaletteStore, selected: Command?, wide: Boolean, list: @Composable (Modifier) -> Unit) {
    if (!showsFilePane(store, wide)) { list(Modifier.fillMaxWidth().weight(1f)); return }
    Row(Modifier.fillMaxWidth().weight(1f)) {
        list(Modifier.width(290.dp).fillMaxHeight())
        VerticalDivider(color = PaletteTheme.separator)
        Box(Modifier.weight(1f).fillMaxHeight()) { if (selected?.kind == Kind.FILE) FilePreview(store, selected, full = false) }
    }
}
internal fun showsFilePane(store: PaletteStore, wide: Boolean) = wide && store.category == "Files"

/** The same preview as a page of its own, for phones and for a closer look. */
@Composable
internal fun FilePreviewScreen(store: PaletteStore, command: Command, run: (Command) -> Unit, close: () -> Unit) {
    val focus = remember { FocusRequester() }
    var ready by remember { mutableStateOf(false) }
    var hasFocus by remember { mutableStateOf(false) }
    LaunchedEffect(ready) { if (ready) focus.requestFocus() }
    // A touch takes focus away from buttons. Without this, Escape and the arrow keys would stop working.
    LaunchedEffect(hasFocus) { if (ready && !hasFocus) focus.requestFocus() }
    fun act(id: String) = run(Command(id, "", "", payload = command.id))
    fun open() { close(); run(command) }
    PaletteFrame(close, Modifier.onFocusChanged { hasFocus = it.hasFocus }.onKeyEvent {
        val event = it.nativeKeyEvent
        if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount > 0) false
        else when (event.keyCode) {
            KeyEvent.KEYCODE_ESCAPE -> { close(); true }
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> { open(); true }
            else -> false
        }
    }) {
        Row(Modifier.fillMaxWidth().heightIn(min = PaletteTheme.header).paletteHeaderSurface().padding(end = 16.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = close, modifier = Modifier.size(48.dp).semantics { contentDescription = "Back to files" }.testTag("inline-back")) { Glyph("back", PaletteTheme.ink, 24) }
            Spacer(Modifier.width(2.dp))
            Text(command.title, fontSize = 20.sp, lineHeight = 26.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).semantics { heading() })
        }
        HorizontalDivider(color = PaletteTheme.separator)
        Box(Modifier.weight(1f).fillMaxWidth()) { FilePreview(store, command, full = true, focusable = Modifier.focusRequester(focus).onGloballyPositioned { ready = true }) }
        HorizontalDivider(color = PaletteTheme.separator)
        Row(Modifier.fillMaxWidth().heightIn(min = PaletteTheme.footer).paletteFooterSurface().padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.End) {
            if (fileActions(store, command).any { it.second.id == "file-share" })
                TextButton(onClick = { act("file-share") }, modifier = Modifier.heightIn(min = 48.dp).testTag("file-preview-share")) { Text("Share", color = PaletteTheme.secondary) }
            Spacer(Modifier.width(8.dp))
            Button(onClick = ::open, modifier = Modifier.heightIn(min = 48.dp).testTag("file-preview-open")) { Text(primaryActionTitle(command)) }
        }
    }
}
