@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dev.tinycast.android

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.Formatter
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.IntentCompat
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.text.DateFormat
import java.util.Date

private val IMAGE_GONE get() = tr(R.string.files_this_image_is_no_longer_available_delete_it)

/** One visit to the image screen. Held by the store so it survives rotation. */
internal class ClipImageSession(val mode: Mode, image: ClipImage? = null) {
    enum class Mode { NEW, PREVIEW, RENAME }
    /** Null while a new image is still being read. */
    var image by mutableStateOf(image)
    var title by mutableStateOf(image?.title.orEmpty())
    var rejected by mutableStateOf<ClipImageRejected?>(null)
    val problem get() = rejected?.message
    var job: Job? = null
}

internal fun PaletteStore.openClipImage(session: ClipImageSession) {
    closeClipImage()
    discardEditorDraft(); editing = null; actionCommand = null
    clipImage = session
    dialog = "clip-image"; focusEpoch++
}

internal fun PaletteStore.closeClipImage() {
    val session = clipImage ?: return
    clipImage = null
    session.job?.cancel()
    if (session.mode == ClipImageSession.Mode.NEW) session.image?.let(clipImages::discard)
}

/** Reads an image the user shared or copied, then waits for them to save it. */
internal fun PaletteStore.openNewClipImage(uri: Uri?) {
    val session = ClipImageSession(ClipImageSession.Mode.NEW)
    openClipImage(session)
    session.job = viewModelScope.launch {
        try {
            if (uri == null) throw ClipImageRejected { ClipImageRules.UNREADABLE }
            val name = try { DocumentProviderQueries(getApplication<android.app.Application>().contentResolver).displayName(uri) }
                catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
            val image = clipImages.stage(uri)
            session.title = name ?: "Image ${DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date())}"
            session.image = image
        } catch (rejected: ClipImageRejected) { session.rejected = rejected }
    }
}

internal fun isImageShare(intent: Intent) = intent.action == Intent.ACTION_SEND && intent.type?.startsWith("image/", true) == true

internal fun MainActivity.receiveImageShare(intent: Intent) {
    TextReviewOwnership.revoke()
    if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) { store.message = tr(R.string.files_share_the_image_again_to_save_it); return }
    // A malformed parcel from another app throws here.
    store.openNewClipImage(runCatching { IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java) }.getOrNull())
}

/** Runs the commands that belong to saved clips. Returns false for everything else. */
internal fun MainActivity.executeClip(command: Command): Boolean {
    when {
        command.id == "search-clips" -> { store.used(command.id); store.filter("Clips") }
        command.id == "save-clip" -> { store.used(command.id); saveClipboard() }
        command.id == "clip-share" -> store.command(command.payload)?.let(::shareClip)
        command.id == "clip-open-link" -> leaveFor(Intent(Intent.ACTION_VIEW, Uri.parse(command.payload)), tr(R.string.files_no_app_can_open_this_link))
        command.id == "clip-preview" || command.id == "clip-rename" -> store.clipImages.find(command.payload)?.let {
            store.openClipImage(ClipImageSession(if (command.id == "clip-rename") ClipImageSession.Mode.RENAME else ClipImageSession.Mode.PREVIEW, it))
        }
        command.kind == Kind.CLIP && command.mimeType != null -> { store.used(command.id); copyClipImage(command.id) }
        else -> return false
    }
    return true
}

/** ClipDescription.EXTRA_IS_SENSITIVE. The constant needs API 33, but password managers set the same key on older versions. */
internal const val CLIP_IS_SENSITIVE = "android.content.extra.IS_SENSITIVE"
internal val ClipData.isSensitive get() = description.extras?.getBoolean(CLIP_IS_SENSITIVE) == true

private fun MainActivity.saveClipboard() {
    val clip = getSystemService(ClipboardManager::class.java).primaryClip?.takeIf { it.itemCount > 0 }
    if (clip?.isSensitive == true) {
        store.message = tr(R.string.files_not_saved_the_app_you_copied_from_marked)
        return
    }
    val image = clip?.takeIf { it.description.hasMimeType("image/*") }
        ?.let { (0 until it.itemCount).firstNotNullOfOrNull { index -> it.getItemAt(index).uri } }
    if (image != null) { store.openNewClipImage(image); return }
    val item = clip?.getItemAt(0)
    fun place() = listOf(store.query, store.category, store.dialog, store.focusEpoch)
    val asked = place()
    // Runs at once unless another app has to hand over the text first.
    lifecycleScope.launch(Dispatchers.Main.immediate) {
        val text = item?.readText(applicationContext)
        if (place() != asked || isFinishing) return@launch
        if (text.isNullOrBlank()) store.message = tr(R.string.files_nothing_to_save_copy_some_text_or_an_image)
        else {
            store.discardEditorDraft()
            store.editing = SavedItem("", text.lineSequence().first(String::isNotBlank).trim().take(60), text)
            store.dialog = "clip"
        }
    }
}

/**
 * The text of a copied item. Some apps copy only a link to their text. ClipData.Item.coerceToText would read that on
 * the calling thread and without a limit, so a slow app could freeze Droidcast. Null when the link has no text.
 */
internal suspend fun ClipData.Item.readText(context: Context): String? {
    val link = uri?.takeIf { text == null && htmlText == null && it.scheme == ContentResolver.SCHEME_CONTENT } ?: return coerceToText(context).toString()
    return try {
        DocumentProviderQueries(context.contentResolver).query { signal ->
            context.contentResolver.openTypedAssetFileDescriptor(link, "text/*", null, signal)?.createInputStream()?.use { input ->
                val bytes = ByteArrayOutputStream()
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    bytes.write(buffer, 0, count)
                    if (bytes.size() > MAX_LINKED_TEXT) throw IOException("The copied text is too long")
                }
                bytes.toString(Charsets.UTF_8.name())
            }
        }
    } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
}
private const val MAX_LINKED_TEXT = 1024 * 1024

/** The clipboard gets a link. Android lets only the app that pastes it read the image. */
internal fun MainActivity.copyClipImage(id: String) {
    val image = store.clipImages.find(id)?.takeIf { store.clipImages.file(it).exists() } ?: run { store.message = IMAGE_GONE; return }
    getSystemService(ClipboardManager::class.java).setPrimaryClip(
        ClipData(ClipDescription("Droidcast", arrayOf(image.mime)), ClipData.Item(store.clipImages.uri(image))))
    store.message = tr(R.string.files_image_copied_to_clipboard)
}

private fun MainActivity.shareClip(command: Command) {
    val send = Intent(Intent.ACTION_SEND)
    if (command.mimeType == null) send.setType("text/plain").putExtra(Intent.EXTRA_TEXT, command.payload)
    else {
        val image = store.clipImages.find(command.id)?.takeIf { store.clipImages.file(it).exists() } ?: run { store.message = IMAGE_GONE; return }
        val uri = store.clipImages.uri(image)
        send.setType(image.mime).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData(ClipDescription(image.title, arrayOf(image.mime)), ClipData.Item(uri))
    }
    leaveFor(Intent.createChooser(send, null).putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(componentName)), tr(R.string.files_this_clip_could_not_be_shared))
}

private fun MainActivity.leaveFor(intent: Intent, failure: String) {
    // Besides a missing app, Android throws a plain RuntimeException when a long text does not fit the request.
    try { startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); finish() }
    catch (_: RuntimeException) { store.message = failure }
}

/** Extra rows for the Actions menu: label to the command it runs. */
internal fun clipActions(command: Command): List<Pair<String, Command>> {
    if (command.kind != Kind.CLIP) return emptyList()
    fun action(label: String, id: String, payload: String = command.id) = label to Command(id, label, "", payload = payload)
    return if (command.mimeType != null) listOf(action(tr(R.string.launcher_preview_image), "clip-preview"), action(tr(R.string.launcher_rename_image), "clip-rename"), action(tr(R.string.launcher_share_image), "clip-share"))
    else listOfNotNull(ClipText.webLink(command.payload)?.let { action(tr(R.string.launcher_open_link_2), "clip-open-link", it) }, action(tr(R.string.launcher_share_text), "clip-share"))
}

/** A thumbnail, a swatch, or the plain clipboard glyph. */
@Composable
internal fun ClipIcon(command: Command) {
    val shape = RoundedCornerShape(6.dp)
    val image = if (command.mimeType != null) ClipImages.get(LocalContext.current).find(command.id) else null
    val color = remember(command.payload) { if (command.mimeType == null) ClipText.color(command.payload) else null }
    Box(Modifier.size(PaletteTheme.icon).clip(shape).background(color?.let(::Color) ?: PaletteTheme.control)
        .then(if (color != null) Modifier.border(1.dp, PaletteTheme.border, shape) else Modifier), contentAlignment = Alignment.Center) {
        if (image != null) ClipPicture(image, 160, ContentScale.Crop, Modifier.fillMaxSize()) { Glyph("image", PaletteTheme.secondary, 17) }
        else if (color == null) Glyph(command.icon, PaletteTheme.secondary, 17)
    }
}

@Composable
private fun ClipPicture(image: ClipImage, maxSide: Int, scale: ContentScale, modifier: Modifier, placeholder: @Composable (failed: Boolean) -> Unit) {
    val images = ClipImages.get(LocalContext.current)
    val picture by produceState(images.cachedPicture(image, maxSide) to false, image.id, maxSide) {
        val loaded = images.picture(image, maxSide)
        value = loaded to (loaded == null)
    }
    val (bitmap, failed) = picture
    if (bitmap != null) Image(bitmap.asImageBitmap(), contentDescription = null, contentScale = scale, modifier = modifier) else placeholder(failed)
}

@Composable
internal fun ClipToolbar(store: PaletteStore, run: (Command) -> Unit) {
    var filter by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box {
            TextButton(onClick = { filter = true }, modifier = Modifier.heightIn(min = 48.dp).paletteFocusBookmark().testTag("clip-type")
                .semantics { contentDescription = tr(R.string.launcher_show, store.clipType.label) }) { Text("${store.clipType.label} ▾", fontSize = 13.sp) }
            PaletteChoiceMenu(filter, { filter = false }, ClipType.entries.map { type ->
                PaletteChoice("clip-type-${type.name}", type.label, checked = store.clipType == type) { store.clipType = type; store.selected = 0; filter = false }
            }, title = tr(R.string.launcher_show_2))
        }
        Spacer(Modifier.weight(1f))
        TextButton(onClick = { run(Command("save-clip", "Save clipboard", "")) }, modifier = Modifier.heightIn(min = 48.dp).testTag("clip-save-clipboard")) { Text(tr(R.string.files_save_clipboard), fontSize = 13.sp) }
    }
}

@Composable
internal fun ClipImageScreen(store: PaletteStore, session: ClipImageSession, run: (Command) -> Unit, close: () -> Unit) {
    val image = session.image
    val editing = session.mode != ClipImageSession.Mode.PREVIEW
    var error by remember(session, Languages.shown) { mutableStateOf<String?>(null) }
    fun save() {
        if (image == null || !editing || store.clipImage !== session) return
        runCatching { if (session.mode == ClipImageSession.Mode.NEW) store.clipImages.add(image, session.title) else store.clipImages.rename(image.id, session.title) }
            .onSuccess { store.message = if (session.mode == ClipImageSession.Mode.NEW) tr(R.string.files_image_saved) else tr(R.string.files_name_saved); close() }
            .onFailure { error = it.message ?: tr(R.string.could_not_save) }
    }
    val title = when (session.mode) { ClipImageSession.Mode.NEW -> tr(R.string.files_save_image); ClipImageSession.Mode.RENAME -> tr(R.string.files_rename_image); else -> image?.title.orEmpty() }
    val details = image?.let { "${it.size} · ${it.format.uppercase()} · ${Formatter.formatShortFileSize(LocalContext.current, it.bytes)}" }
    val summary = when {
        session.problem != null -> tr(R.string.files_this_image_was_not_saved)
        session.mode == ClipImageSession.Mode.NEW -> tr(R.string.files_droidcast_keeps_the_original_file_on_this)
        else -> details.orEmpty()
    }
    Shell(title, summary, close,
        Modifier.onPreviewKeyEvent {
            if (editing && it.type == KeyEventType.KeyDown && (it.isCtrlPressed xor it.isMetaPressed) && !it.isAltPressed && !it.isShiftPressed && (it.key == Key.S || it.key == Key.Enter)) { save(); true } else false
        }, footer = {
          // Above the buttons, as in the text editor: beside them, large text would leave it a few letters wide.
          Column(Modifier.fillMaxWidth()) {
           error?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.padding(top = 4.dp).testTag("clip-image-error").semantics { liveRegion = LiveRegionMode.Polite }) }
           FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
            if (session.problem != null) Button(onClick = close, modifier = Modifier.heightIn(min = 48.dp).testTag("clip-image-close")) { Text(tr(R.string.close)) }
            else if (editing) {
                TextButton(onClick = close, modifier = Modifier.heightIn(min = 48.dp).testTag("clip-image-cancel")) { Text(tr(R.string.cancel), color = PaletteTheme.secondary) }
                Button(onClick = ::save, enabled = image != null, modifier = Modifier.heightIn(min = 48.dp).testTag("clip-image-save")) { Text(if (session.mode == ClipImageSession.Mode.NEW) tr(R.string.files_save_image) else tr(R.string.files_save_name)) }
            } else if (image != null) {
                TextButton(onClick = { close(); run(Command("clip-share", "Share image", "", payload = image.id)) }, modifier = Modifier.heightIn(min = 48.dp).testTag("clip-image-share")) { Text(tr(R.string.share), color = PaletteTheme.secondary) }
                Button(onClick = { close(); run(image.command()) }, modifier = Modifier.heightIn(min = 48.dp).testTag("clip-image-copy")) { Text(tr(R.string.files_copy_image)) }
            }
           }
          }
        }) {
        session.problem?.let {
            Text(it, color = MaterialTheme.colorScheme.error, fontSize = 14.sp, lineHeight = 21.sp, modifier = Modifier.testTag("clip-image-problem").semantics { liveRegion = LiveRegionMode.Polite })
            return@Shell
        }
        if (image == null) {
            Text(tr(R.string.files_reading_the_image), fontSize = 14.sp, modifier = Modifier.testTag("clip-image-loading").semantics { liveRegion = LiveRegionMode.Polite })
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 12.dp))
            return@Shell
        }
        if (editing) { Field(tr(R.string.name), session.title, { session.title = it; error = null }, tr(R.string.launcher_give_it_a_name), "clip-image-name"); Spacer(Modifier.height(12.dp)) }
        Surface(color = PaletteTheme.control, border = BorderStroke(1.dp, PaletteTheme.separator), shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
            Box(Modifier.fillMaxWidth().height(if (editing) 220.dp else 260.dp).padding(8.dp).testTag("clip-image-picture"), contentAlignment = Alignment.Center) {
                ClipPicture(image, 1600, ContentScale.Fit, Modifier.fillMaxSize()) { failed ->
                    if (failed) Text(IMAGE_GONE, fontSize = 13.sp, lineHeight = 19.sp, color = PaletteTheme.secondary) else CircularProgressIndicator()
                }
            }
        }
        if (session.mode == ClipImageSession.Mode.NEW) Text(details.orEmpty(), fontSize = 12.sp, color = PaletteTheme.secondary, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp).testTag("clip-image-details"))
    }
}
