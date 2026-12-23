package dev.tinycast.android.extensions

import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import android.webkit.MimeTypeMap
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.ConcurrentHashMap

/**
 * Names the files one extension may read as `data/<id>/<path>` or `package/<id>/<path>`.
 * Every lookup resolves links again and needs the extension to still be installed.
 */
internal object ExtensionFiles {
    const val MAX_CHILDREN = 1000
    /** Folders opened since Droidcast started, by root ID. Only these are visible to the Files app. */
    val opened = ConcurrentHashMap<String, String>()

    private fun root(filesDir: File, kind: String, id: String): File {
        if (!Regex("[a-zA-Z0-9_-]+").matches(id) || !File(filesDir, "extensions/$id").isDirectory) throw FileNotFoundException("This extension is not installed")
        return File(filesDir, when (kind) { "data" -> "extension-data/$id"; "package" -> "extensions/$id"; else -> throw FileNotFoundException("Unknown folder") }).canonicalFile
    }
    private fun contains(root: File, file: File) = file == root || file.path.startsWith(root.path + File.separator)

    fun find(filesDir: File, documentId: String): File {
        val parts = documentId.split('/', limit = 3)
        if (parts.size < 2) throw FileNotFoundException("Unknown file")
        val root = root(filesDir, parts[0], parts[1])
        val file = File(root, parts.getOrElse(2) { "" }).canonicalFile
        if (!contains(root, file) || !file.exists()) throw FileNotFoundException("This file is no longer available")
        return file
    }
    fun documentId(filesDir: File, extensionId: String, path: String): String {
        val file = File(path).canonicalFile
        for (kind in listOf("data", "package")) {
            val root = root(filesDir, kind, extensionId)
            if (contains(root, file)) {
                if (!file.exists()) throw FileNotFoundException("This file does not exist")
                return "$kind/$extensionId" + file.path.removePrefix(root.path)
            }
        }
        throw IllegalArgumentException("Extensions can only open files in their own package and data folder")
    }

    fun isPath(target: String) = target.startsWith("/") || target.startsWith("file:")
    fun type(file: File): String = if (file.isDirectory) Document.MIME_TYPE_DIR
        else MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase()) ?: "application/octet-stream"

    /** An intent that lets the app that receives it read this one file or folder, and nothing else. */
    fun view(context: Context, extension: InstalledExtension, target: String): Intent {
        require(target.length <= 4096) { "This file path is too long" }
        val path = if (target.startsWith("file:")) requireNotNull(Uri.parse(target).path) { "This file path is not valid" } else target
        val id = documentId(context.filesDir, extension.listing.id, path)
        val file = find(context.filesDir, id); val type = type(file)
        // Droidcast may install its own updates. An extension must not borrow that.
        require(type != "application/vnd.android.package-archive" && !file.name.endsWith(".apk", true)) { "Extensions cannot open Android app packages" }
        if (file.isDirectory) opened[id.split('/').take(2).joinToString("/")] = extension.listing.title
        return Intent(Intent.ACTION_VIEW).setDataAndType(DocumentsContract.buildDocumentUri(context.packageName + ".extension-files", id), type)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}

/** Read-only. Android lets only the system Files app in, plus an app that was handed one file. */
class ExtensionFilesProvider : DocumentsProvider() {
    private val files get() = context!!.filesDir
    override fun onCreate() = true
    override fun queryRoots(projection: Array<out String>?): Cursor {
        val cursor = MatrixCursor(projection ?: arrayOf(Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_TITLE, Root.COLUMN_SUMMARY, Root.COLUMN_FLAGS, Root.COLUMN_ICON))
        for ((id, title) in ExtensionFiles.opened) {
            if (runCatching { ExtensionFiles.find(files, id) }.isFailure) continue
            cursor.newRow().add(Root.COLUMN_ROOT_ID, id).add(Root.COLUMN_DOCUMENT_ID, id).add(Root.COLUMN_TITLE, title)
                .add(Root.COLUMN_SUMMARY, "Droidcast extension").add(Root.COLUMN_FLAGS, Root.FLAG_LOCAL_ONLY).add(Root.COLUMN_ICON, dev.tinycast.android.R.drawable.ic_launcher)
        }
        return cursor
    }
    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor =
        cursor(projection).also { row(it, documentId, ExtensionFiles.find(files, documentId)) }
    override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?): Cursor = cursor(projection).also { cursor ->
        ExtensionFiles.find(files, parentDocumentId).listFiles().orEmpty().take(ExtensionFiles.MAX_CHILDREN).forEach { row(cursor, "$parentDocumentId/${it.name}", it) }
    }
    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("Extension files are read-only")
        return ParcelFileDescriptor.open(ExtensionFiles.find(files, documentId), ParcelFileDescriptor.MODE_READ_ONLY)
    }
    // The Files app needs the way from a root to the folder it was asked to show.
    override fun findDocumentPath(parentDocumentId: String?, childDocumentId: String): DocumentsContract.Path {
        ExtensionFiles.find(files, childDocumentId)
        val parts = childDocumentId.split('/'); val root = parts.take(2).joinToString("/")
        return DocumentsContract.Path(if (parentDocumentId == null) root else null,
            (2..parts.size).map { parts.take(it).joinToString("/") }.dropWhile { parentDocumentId != null && it != parentDocumentId })
    }
    private fun cursor(projection: Array<out String>?) = MatrixCursor(projection ?: arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
        Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS))
    private fun row(cursor: MatrixCursor, id: String, file: File) {
        val name = if (id.count { it == '/' } == 1) ExtensionFiles.opened[id] ?: "Extension files" else file.name
        cursor.newRow().add(Document.COLUMN_DOCUMENT_ID, id).add(Document.COLUMN_DISPLAY_NAME, name).add(Document.COLUMN_MIME_TYPE, ExtensionFiles.type(file))
            .add(Document.COLUMN_SIZE, if (file.isFile) file.length() else null).add(Document.COLUMN_LAST_MODIFIED, file.lastModified()).add(Document.COLUMN_FLAGS, 0)
    }
}
