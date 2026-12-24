package dev.tinycast.android

import androidx.annotation.StringRes
import java.security.MessageDigest
import java.util.Locale

data class SearchFolder(val uri: String, val title: String, val ownsGrant: Boolean)
data class IndexedDocument(
    val id: String, val folder: String, val uri: String, val title: String,
    val path: String, val mime: String, val modified: Long
) {
    val directory get() = mime.equals("vnd.android.document/directory", ignoreCase = true)
    fun command() = Command(id, title, path, Kind.FILE, if (directory) "folder" else "note", path, uri, mimeType = mime)
}

enum class FileSearchType(@StringRes private val id: Int) {
    ALL(R.string.launcher_all_types), DOCUMENTS(R.string.launcher_documents), IMAGES(R.string.images), AUDIO(R.string.launcher_audio), VIDEO(R.string.launcher_video), ARCHIVES(R.string.launcher_archives), FOLDERS(R.string.folders);
    val label get() = tr(id)
    fun accepts(document: IndexedDocument) = acceptsMime(document.mime)
    fun acceptsMime(value: String): Boolean {
        val mime = value.lowercase(Locale.ROOT)
        return when (this) {
            ALL -> true
            FOLDERS -> mime == "vnd.android.document/directory"
            IMAGES -> mime.startsWith("image/")
            AUDIO -> mime.startsWith("audio/")
            VIDEO -> mime.startsWith("video/")
            ARCHIVES -> mime in setOf("application/zip", "application/x-7z-compressed", "application/x-rar-compressed", "application/vnd.rar", "application/gzip", "application/x-tar")
            DOCUMENTS -> mime.startsWith("text/") || mime in setOf("application/pdf", "application/json", "application/rtf", "application/epub+zip", "application/msword") || mime.contains("officedocument") || mime.contains("opendocument")
        }
    }
}

object FolderIndexRules {
    const val MAX_FOLDERS = 8
    const val MAX_ENTRIES = 5000
    const val MAX_DEPTH = 16
    const val MAX_DIRECTORIES = 512
    const val MAX_CACHE_BYTES = 8 * 1024 * 1024
    const val MAX_RESULTS = 60
    fun id(authority: String, documentId: String) = "files:index:" + MessageDigest.getInstance("SHA-256")
        .digest("$authority\u0000$documentId".toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    fun search(entries: List<IndexedDocument>, query: String, type: FileSearchType, checkCancelled: () -> Unit = {}): List<IndexedDocument> {
        val seen = HashSet<String>()
        val admitted = entries.filterIndexed { index, entry ->
            if (index % 32 == 0) checkCancelled()
            type.accepts(entry) && seen.add(entry.id)
        }
        if (FileMatching.terms(query).isNotEmpty()) return FileMatching.search(admitted, query, MAX_RESULTS, checkCancelled)
        return admitted.sortedWith(compareBy<IndexedDocument> { it.title.startsWith('.') }.thenByDescending { it.modified }
            .thenBy { it.title.lowercase(Locale.ROOT) }.thenBy { it.id }).take(MAX_RESULTS)
    }
}
