@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dev.tinycast.android

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Something only the person can fix: an app that is gone, or a file this device can no longer reach. */
internal class QuicklinkProblem(val item: SavedItem, val app: String? = null, val link: String? = null, val neverChosen: Boolean = false)

private class FilePicker(val file: () -> Unit, val folder: () -> Unit)

@Composable
private fun rememberFilePicker(cannotOpen: () -> Unit, picked: (Uri, Boolean) -> Unit): FilePicker {
    val file = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { if (it != null) picked(it, false) }
    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { if (it != null) picked(it, true) }
    fun launch(open: () -> Unit) { try { open() } catch (_: android.content.ActivityNotFoundException) { cannotOpen() } }
    return FilePicker({ launch { file.launch(arrayOf("*/*")) } }, { launch { folder.launch(null) } })
}

private suspend fun documentName(context: Context, uri: Uri, folder: Boolean): String {
    val name = try {
        DocumentProviderQueries(context.applicationContext.contentResolver).displayName(if (folder) QuicklinkFiles.treeDocument(uri) else uri)
    } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
    return name ?: if (folder) "Folder" else "Document"
}

/** The link editor's destination: a link, or a file or folder, and the app that opens it. */
@Composable
internal fun QuicklinkTargetFields(store: PaletteStore, draft: PaletteEditorDraft, text: SnippetText, clearError: () -> Unit) {
    val target = draft.quicklink ?: return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pick = rememberFilePicker({ store.message = "This device has no file picker." }) { uri, folder ->
        scope.launch {
            val name = documentName(context, uri, folder)
            target.file = QuicklinkFile(name, folder); target.chosen = uri.toString(); target.app = null
            if (draft.title.isBlank()) draft.title = name
            clearError()
        }
    }
    val file = target.file
    if (file == null) {
        LinkField(text) { draft.body = it; clearError() }
        Text("Add {query} for a search command, or insert other placeholders. With the alias g, type g android tablets to fill the first one. App links such as mailto:, tel: and geo: work too.",
            color = PaletteTheme.secondary, fontSize = 11.sp, lineHeight = 17.sp, modifier = Modifier.padding(top = 10.dp))
    } else {
        Surface(color = PaletteTheme.control, border = BorderStroke(1.dp, PaletteTheme.separator), shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
            Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                Glyph(if (file.folder) "folder" else "note", PaletteTheme.secondary, 20); Spacer(Modifier.width(12.dp))
                Text(file.name, fontSize = 14.sp, lineHeight = 20.sp, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("quicklink-file"))
            }
        }
        Text((if (file.folder) "Opens Android's file picker in this folder. " else "") +
            "Only this device can open it. After you restore a backup, choose the ${if (file.folder) "folder" else "file"} again.",
            color = PaletteTheme.secondary, fontSize = 11.sp, lineHeight = 17.sp, modifier = Modifier.padding(top = 10.dp))
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        if (file != null) Small("Use a link instead", "quicklink-use-link") { target.file = null; target.chosen = null; target.app = null; clearError() }
        Small(if (file?.folder == false) "Choose another file" else "Choose a file", "quicklink-choose-file", pick.file)
        Small(if (file?.folder == true) "Choose another folder" else "Choose a folder", "quicklink-choose-folder", pick.folder)
    }
    if (file?.folder != true) OpenWith(store, draft, target, clearError)
}

@Composable
private fun Small(label: String, tag: String, click: () -> Unit) =
    TextButton(onClick = click, contentPadding = PaddingValues(horizontal = 8.dp), modifier = Modifier.heightIn(min = 48.dp).testTag(tag)) { Text(label, fontSize = 13.sp) }

@Composable
private fun OpenWith(store: PaletteStore, draft: PaletteEditorDraft, target: QuicklinkDraft, clearError: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var apps by remember { mutableStateOf<List<QuicklinkApps.App>?>(null) }
    var problem by remember(draft.body, target.file) { mutableStateOf<String?>(null) }
    val label = remember(target.app) { target.app?.let { QuicklinkApps.label(context, it) ?: "$it (not installed)" } ?: "Default app" }
    fun load() { scope.launch {
        try {
            val intent = target.file?.let { file ->
                val address = target.chosen ?: draft.item?.let(store.quicklinkFiles::address)
                val uri = Uri.parse(requireNotNull(address) { "Choose the file again first" })
                val type = try { DocumentProviderQueries(context.applicationContext.contentResolver).indexedMimeType(uri) }
                    catch (e: CancellationException) { throw e } catch (_: Exception) { throw IllegalArgumentException("Droidcast can't reach ${file.name}. Choose it again first.") }
                Intent(Intent.ACTION_VIEW).setDataAndType(uri, type)
            } ?: LinkTarget.parse(QuicklinkDraft("").body(draft.body)).intent().addCategory(Intent.CATEGORY_BROWSABLE) // As a chosen app is opened, also for a website.
            val found = withContext(Dispatchers.IO) { QuicklinkApps.accepting(context, intent) }
            if (found.isEmpty()) problem = "No installed app opens this." else { problem = null; apps = found }
        } catch (e: IllegalArgumentException) { problem = e.message }
    } }
    Spacer(Modifier.height(8.dp))
    Text("Open with", fontSize = 12.sp, color = PaletteTheme.secondary)
    Box {
        OutlinedButton(onClick = ::load, shape = RoundedCornerShape(10.dp), border = BorderStroke(1.dp, PaletteTheme.border), contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            modifier = Modifier.paletteFocusBookmark().padding(top = 4.dp).fillMaxWidth().heightIn(min = 48.dp).testTag("quicklink-app")) {
            Text(label, color = PaletteTheme.ink, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Text("▾", color = PaletteTheme.secondary, fontSize = 12.sp)
        }
        PaletteChoiceMenu(apps != null, { apps = null }, listOf(PaletteChoice("quicklink-app-default", "Default app", checked = target.app == null) { target.app = null; clearError() }) +
            apps.orEmpty().map { app -> PaletteChoice("quicklink-app-${app.id}", app.label, checked = target.app == app.id) { target.app = app.id; clearError() } },
            title = "Open with", list = MenuList.APPS)
    }
    problem?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 13.sp, lineHeight = 18.sp,
        modifier = Modifier.padding(top = 4.dp).testTag("quicklink-app-problem").semantics { liveRegion = LiveRegionMode.Polite }) }
}

@Composable
internal fun QuicklinkProblemScreen(store: PaletteStore, run: (Command) -> Unit, close: () -> Unit) {
    val problem = store.quicklinkProblem ?: return
    val item = problem.item
    val file = QuicklinkFile.parse(item.body)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pick = rememberFilePicker({ store.message = "This device has no file picker." }) { uri, folder ->
        scope.launch {
            val name = documentName(context, uri, folder)
            // The person may have closed this screen or removed the quicklink while the provider answered.
            if (store.quicklinkProblem !== problem || store.links.none { it.id == item.id }) return@launch
            store.saveQuicklinkFile(item, QuicklinkFile(name, folder, file?.app), uri.toString())
            close(); run(Command(item.id, item.title, "", Kind.LINK))
        }
    }
    val app = problem.app
    // A finished form is still there underneath, with what was typed.
    val back = { if (store.snippetSession != null) store.dialog = "snippet-fill" else close() }
    Shell(item.title, if (app != null) "This quicklink needs another app." else "This quicklink needs its ${if (file?.folder == true) "folder" else "file"} again.", back, footer = {
        TextButton(onClick = { store.snippetSession = null; store.editing = item; store.focusEpoch++; store.dialog = "link" }, modifier = Modifier.heightIn(min = 48.dp).testTag("quicklink-problem-edit")) { Text("Edit quicklink", color = PaletteTheme.secondary) }
        Spacer(Modifier.weight(1f))
        Button(onClick = { if (app != null) run(Command("link-default-app", item.title, "")) else if (file?.folder == true) pick.folder() else pick.file() },
            modifier = Modifier.heightIn(min = 48.dp).testTag("quicklink-problem-fix")) {
            Text(if (app != null) "Open with default app" else if (file?.folder == true) "Choose folder" else "Choose file")
        }
    }) {
        val label = remember(app) { app?.let { QuicklinkApps.label(context, it) } }
        Text(when {
            app != null && label == null -> "The app it opens with is not installed: $app"
            app != null -> "$label no longer opens ${if (file == null) "this link" else "this file"}."
            problem.neverChosen -> "Choose “${file?.name}” on this device. Backups keep its name but not the access to it, so a restored quicklink has to be connected once."
            else -> "Droidcast can't reach “${file?.name}”. It was moved, deleted or renamed, or its access was removed."
        }, fontSize = 14.sp, lineHeight = 21.sp, modifier = Modifier.testTag("quicklink-problem"))
    }
}

/** Android's answer to Tinycast reading the selection: text the person sent here can fill a quicklink they pick. */
@Composable
internal fun QuicklinkTextButton(store: PaletteStore, flow: TextReviewFlow, preview: TextInputPreview, run: (Command) -> Unit) {
    val links = store.textQuicklinks
    if (links.isEmpty()) return
    var choosing by remember(flow) { mutableStateOf(false) }
    Box {
        TextButton(onClick = { choosing = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("text-input-quicklink")) {
            Text("Use in a quicklink…", fontSize = 14.sp, lineHeight = 21.sp)
        }
        PaletteChoiceMenu(choosing, { choosing = false }, links.sortedBy { it.title.lowercase() }.map { link ->
            PaletteChoice("text-quicklink-${link.id}", link.title, icon = "link") {
                val text = preview.text
                if (store.textReview === flow && store.extensions.reviewedText.preview === preview && text != null) {
                    store.clearTextReview(); store.focusEpoch++
                    run(quicklinkCommand(link).copy(argument = text))
                }
            }
        }, title = "Choose a quicklink", searchable = true, list = MenuList.QUICKLINKS)
    }
}
