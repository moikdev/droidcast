package dev.tinycast.android

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private const val INDEXED = "files:index:"
private const val EXTERNAL_STORAGE = "com.android.externalstorage.documents"
private val Command.directory get() = mimeType == DocumentsContract.Document.MIME_TYPE_DIR

/** The path below the folder the user chose. A document picked on its own has none. */
internal fun fileFolder(command: Command): String? =
    if (!command.id.startsWith(INDEXED)) null else command.keywords.removeSuffix(command.title).removeSuffix("/").ifEmpty { null }

/** The real path where Android's own storage reveals it, otherwise the path below the chosen folder. */
internal fun filePath(command: Command): String? {
    val uri = Uri.parse(command.payload)
    val id = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull()
    if (uri.authority == EXTERNAL_STORAGE && id != null && ':' in id) {
        val volume = id.substringBefore(':'); val path = id.substringAfter(':')
        @Suppress("DEPRECATION") val primary = Environment.getExternalStorageDirectory().path
        return when (volume) { "primary" -> "$primary/$path"; "home" -> "$primary/Documents/$path"; else -> "/storage/$volume/$path" }
    }
    return if (command.id.startsWith(INDEXED)) command.keywords else null
}

/** The folder a file sits in: another indexed item, or the chosen folder itself. */
private fun PaletteStore.containingFolder(command: Command): Command? {
    val file = folderSearch.document(command.id) ?: return null
    val path = fileFolder(command) ?: return null
    folderSearch.folderAt(file.folder, path)?.let { return it.command() }
    val root = folderSearch.folders.firstOrNull { it.uri == file.folder && it.title == path } ?: return null
    val tree = Uri.parse(root.uri)
    return Command("file-root", root.title, "", Kind.FILE, "folder", payload = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree)).toString(),
        mimeType = DocumentsContract.Document.MIME_TYPE_DIR)
}

/** Extra rows for the Actions menu: label to the command it runs. */
internal fun fileActions(store: PaletteStore, command: Command): List<Pair<String, Command>> {
    if (command.kind != Kind.FILE) return emptyList()
    fun action(label: String, id: String) = label to Command(id, label, "", payload = command.id)
    return listOfNotNull(
        action("Preview", "file-preview"),
        action("Open containing folder", "file-folder").takeIf { store.containingFolder(command) != null },
        action("Share", "file-share").takeIf { !command.directory },
        action("Copy file", "file-copy").takeIf { !command.directory },
        action("Copy name", "file-copy-name"),
        action("Copy path", "file-copy-path").takeIf { filePath(command) != null })
}

/** Runs the commands that belong to files. Returns false for everything else. */
internal fun MainActivity.executeFile(command: Command): Boolean {
    if (command.id !in setOf("file-preview", "file-folder", "file-share", "file-copy", "file-copy-name", "file-copy-path")) return false
    val file = store.command(command.payload) ?: run { store.message = "This file is no longer in the list"; return true }
    when (command.id) {
        "file-preview" -> { store.actionCommand = file; store.dialog = "file-preview" }
        "file-folder" -> store.containingFolder(file)?.let { openRecentDocument(it) } ?: run { store.message = "This folder is no longer in the list" }
        "file-copy-name" -> copyText(file.title)
        "file-copy-path" -> filePath(file)?.let(::copyText)
        "file-copy" -> withFileType(file) { type ->
            // The clipboard holds a link. Android lets only the app that pastes it read the file.
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData(ClipDescription(file.title, arrayOf(type)), ClipData.Item(Uri.parse(file.payload))))
            store.message = "File copied to clipboard"
        }
        "file-share" -> withFileType(file) { type ->
            val uri = Uri.parse(file.payload)
            val send = Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            send.clipData = ClipData(ClipDescription(file.title, arrayOf(type)), ClipData.Item(uri))
            startActivity(Intent.createChooser(send, null).putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(componentName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            finish()
        }
    }
    return true
}

/** Asks the provider first, so a missing file is reported here and not by the app that receives it. */
private fun MainActivity.withFileType(file: Command, act: (String) -> Unit) {
    val query = store.query; val category = store.category; val route = store.dialog; val epoch = store.focusEpoch
    // The next command, or leaving the palette, cancels this like a file that is still opening.
    documentOpenJob = lifecycleScope.launch {
        fun current() = !isFinishing && store.query == query && store.category == category && store.dialog == route && store.focusEpoch == epoch && window.decorView.hasWindowFocus()
        try {
            val type = FilePreviews(applicationContext).details(file).mime
            if (current()) act(type)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: FilePreviewFailure) { if (current()) store.message = failure.message }
        catch (_: RuntimeException) { if (current()) store.message = "This file could not be passed on" }
    }
}
