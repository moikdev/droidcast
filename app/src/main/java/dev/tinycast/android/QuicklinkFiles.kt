package dev.tinycast.android

import android.content.SharedPreferences
import android.net.Uri
import android.provider.DocumentsContract
import org.json.JSONArray
import org.json.JSONObject

/**
 * Where each file quicklink points on this device. A `content:` address only works with the access Android gave
 * this installation, so it stays here and never enters the link, a backup or a copy.
 */
internal class QuicklinkFiles(private val prefs: SharedPreferences) {
    sealed interface Found {
        class Ready(val uri: Uri, val type: String) : Found
        /** The quicklink came from a backup, so nothing was chosen on this device. */
        data object NeverChosen : Found
        data object Lost : Found
        data object Busy : Found
    }

    private fun saved() = JSONObject(prefs.getString(KEY, "{}")!!)

    fun address(item: SavedItem): String? = runCatching {
        saved().optJSONObject(item.id)?.takeIf { it.getString("name") == name(item.body) }?.getString("uri")
    }.getOrNull()

    fun put(item: SavedItem, uri: String) {
        val live = JSONArray(prefs.getString("links", "[]")).let { rows -> (0 until rows.length()).mapTo(HashSet()) { rows.getJSONObject(it).getString("id") } }
        val next = runCatching(::saved).getOrDefault(JSONObject())
        next.keys().asSequence().toList().filter { it !in live }.forEach(next::remove)
        PalettePreferences.write(prefs, KEY, next.put(item.id, JSONObject().put("name", name(item.body)).put("uri", uri)).toString())
        RecentDocumentGrants.referencesChanged()
    }

    /** Asks the provider for the document itself, so a deleted file and lost access are noticed before another app opens. */
    suspend fun find(item: SavedItem, folder: Boolean, reader: DocumentProviderQueries): Found {
        val uri = address(item)?.let(Uri::parse) ?: return Found.NeverChosen
        return try {
            val document = if (folder) treeDocument(uri) else uri
            val type = reader.indexedMimeType(document)
            if (folder == (type == DocumentsContract.Document.MIME_TYPE_DIR)) Found.Ready(document, type) else Found.Lost
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: DocumentProviderTimeout) { Found.Busy }
        catch (_: Exception) { Found.Lost }
    }

    companion object {
        private const val KEY = "quicklinkFiles"

        /** The app can change without choosing the file again. */
        private fun name(body: String) = body.substringBefore('#')

        fun treeDocument(tree: Uri): Uri = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))

        /** Addresses that saved quicklinks still use. Throws when either list cannot be read, so no access is released by mistake. */
        fun references(prefs: SharedPreferences): Set<String> {
            val files = JSONObject(prefs.getString(KEY, "{}")!!)
            if (files.length() == 0) return emptySet()
            val links = JSONArray(prefs.getString("links", "[]"))
            return (0 until links.length()).mapNotNullTo(HashSet()) { index ->
                val link = links.getJSONObject(index)
                files.optJSONObject(link.getString("id"))?.takeIf { it.getString("name") == name(link.getString("body")) }?.getString("uri")
            }
        }
    }
}
