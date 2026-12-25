package dev.tinycast.android

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.*
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Decides whether a file is text from its first bytes, for previews and text search. */
internal object FileText {
    fun prefix(input: InputStream, limit: Int, checkCancelled: () -> Unit = {}): ByteArray {
        val buffer = ByteArray(limit); var size = 0
        while (size < limit) {
            checkCancelled()
            val count = input.read(buffer, size, minOf(limit - size, 65_536))
            if (count < 0) break
            size += count
        }
        return buffer.copyOf(size)
    }
    /** Null when the bytes hold a NUL or are not UTF-8. A character cut off by the limit is left out. */
    fun decode(bytes: ByteArray, complete: Boolean): String? {
        if (bytes.any { it == 0.toByte() }) return null
        val decoder = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
        val text = CharBuffer.allocate(bytes.size)
        if (decoder.decode(ByteBuffer.wrap(bytes), text, complete).isError) return null
        text.flip()
        return text.toString().removePrefix("\uFEFF")
    }
}

/**
 * A private copy of the start of each text file, for searching by contents. It exists only while the user has the option on.
 * Plain substring search covers every language without a tokenizer, and the size limit keeps it quick.
 */
internal class FileTextIndex(private val app: Application) {
    companion object {
        const val MAX_FILE_BYTES = 64 * 1024
        const val MAX_TOTAL_CHARS = 8 * 1024 * 1024
        const val MAX_FILES = 2000
        const val MIN_QUERY = 3
        private const val BATCH = 25
        private const val TIME_LIMIT = 120_000L
        /** Reading from other storage apps could download the files, so only Android's own device storage is read. */
        val DEVICE_STORAGE = setOf("com.android.externalstorage.documents", "com.android.providers.downloads.documents", "com.android.providers.media.documents")
        private val textTypes = setOf("application/json", "application/xml", "application/javascript", "application/x-javascript", "application/ecmascript",
            "application/x-sh", "application/x-yaml", "application/yaml", "application/toml", "application/sql", "application/x-tex", "application/x-subrip")
        private val textExtensions = setOf("txt", "md", "markdown", "log", "csv", "tsv", "json", "xml", "yml", "yaml", "toml", "ini", "cfg", "conf", "properties",
            "kt", "kts", "java", "js", "mjs", "jsx", "ts", "tsx", "py", "rb", "go", "rs", "swift", "c", "h", "cpp", "hpp", "cs", "php", "sh", "sql", "gradle",
            "html", "htm", "css", "scss", "vue", "org", "tex", "srt")
        fun isText(entry: IndexedDocument) = !entry.directory &&
            (entry.mime.startsWith("text/") || entry.mime in textTypes || entry.title.substringAfterLast('.', "").lowercase() in textExtensions)
        private fun worker(name: String) = ThreadPoolExecutor(1, 1, 10, TimeUnit.SECONDS, ArrayBlockingQueue(1), { task -> Thread(task, name).apply { isDaemon = true } })
        private val reader = worker("Droidcast-file-text")
        private val searcher = worker("Droidcast-file-text-search")
    }

    private val file = File(app.filesDir, "folder-search/text.db")
    fun delete() {
        SQLiteDatabase.deleteDatabase(file)
        check(!file.exists()) { "Cannot remove the text index" }
    }
    private fun <T> write(block: (SQLiteDatabase) -> T): T {
        file.parentFile!!.mkdirs()
        return SQLiteDatabase.openOrCreateDatabase(file, null).use { database ->
            // Removed text is overwritten, not just unlinked.
            database.rawQuery("PRAGMA secure_delete=ON", null).use { it.moveToFirst() }
            database.execSQL("CREATE TABLE IF NOT EXISTS texts(id TEXT PRIMARY KEY, folder TEXT NOT NULL, modified INTEGER NOT NULL, body TEXT NOT NULL)")
            database.beginTransaction()
            try { block(database).also { database.setTransactionSuccessful() } } finally { database.endTransaction() }
        }
    }
    fun removeFolders(folders: Set<String>) {
        if (!file.exists()) return
        try { write { database -> folders.forEach { database.delete("texts", "folder = ?", arrayOf(it)) } } }
        catch (_: RuntimeException) { delete() }
    }

    /** Ids of files holding every term, newest first. Null when there is no copy or it could not be searched; the next refresh makes a new one. */
    suspend fun search(query: String, limit: Int): List<String>? {
        val terms = FileMatching.terms(query)
        if (terms.isEmpty() || terms.size > 8 || query.trim().length < MIN_QUERY) return emptyList()
        if (!file.exists()) return null
        return try {
            DocumentProviderQueries(app.contentResolver, 3_000, searcher).query { signal ->
                SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { database ->
                    // Some of these files were already found by name, so leave room for the others.
                    database.rawQuery("SELECT id FROM texts WHERE ${terms.joinToString(" AND ") { "instr(body, ?) > 0" }} ORDER BY modified DESC, id LIMIT ${limit * 2}",
                        terms.toTypedArray(), signal).use { rows -> buildList { while (rows.moveToNext()) add(rows.getString(0)) } }
                }
            }
        } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
    }

    private class Row(val entry: IndexedDocument, val body: String)
    /**
     * Reads new and changed files and drops the rest. Returns how many files can be searched.
     * [save] runs its block, given the folders that can still be read, only while this work is wanted.
     */
    suspend fun update(entries: List<IndexedDocument>, save: suspend (write: (Set<String>) -> Unit) -> Boolean): Int = withContext(Dispatchers.IO) {
        val wanted = entries.filter { isText(it) && Uri.parse(it.uri).authority in DEVICE_STORAGE }.sortedByDescending { it.modified }.take(MAX_FILES)
        val kept = HashMap<String, Int>()
        val started = save { folders ->
            try { prune(wanted, folders, kept) }
            // A damaged or older file is only a copy, so start again.
            catch (_: RuntimeException) { kept.clear(); delete(); prune(wanted, folders, kept) }
        }
        if (!started) return@withContext 0
        var room = MAX_TOTAL_CHARS - kept.values.sum(); var count = kept.size
        val batch = ArrayList<Row>()
        suspend fun flush(): Boolean {
            if (batch.isEmpty()) return true
            return save { folders -> write { database ->
                val insert = database.compileStatement("INSERT OR REPLACE INTO texts(id, folder, modified, body) VALUES(?, ?, ?, ?)")
                batch.filter { it.entry.folder in folders }.forEach { row ->
                    insert.bindString(1, row.entry.id); insert.bindString(2, row.entry.folder); insert.bindLong(3, row.entry.modified); insert.bindString(4, row.body)
                    insert.executeInsert(); count++
                }
            } }.also { batch.clear() }
        }
        val queries = DocumentProviderQueries(app.contentResolver, 5_000, reader)
        withTimeoutOrNull(TIME_LIMIT) {
            for (entry in wanted) {
                ensureActive()
                if (entry.id in kept) continue
                if (room <= 0) break
                val body = try { queries.query { signal -> read(Uri.parse(entry.uri), signal) } }
                    catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null } ?: continue
                room -= body.length
                batch.add(Row(entry, body))
                if (batch.size == BATCH && !flush()) return@withTimeoutOrNull
            }
        }
        flush()
        count
    }
    private fun prune(wanted: List<IndexedDocument>, folders: Set<String>, kept: MutableMap<String, Int>) = write { database ->
        val current = wanted.filter { it.folder in folders }.associateBy { it.id }
        val stale = ArrayList<String>()
        database.rawQuery("SELECT id, folder, modified, length(body) FROM texts", null).use { rows ->
            while (rows.moveToNext()) {
                val entry = current[rows.getString(0)]
                // Without a date there is no telling whether the file changed.
                if (entry != null && entry.folder == rows.getString(1) && entry.modified > 0 && entry.modified == rows.getLong(2)) kept[entry.id] = rows.getInt(3)
                else stale.add(rows.getString(0))
            }
        }
        stale.forEach { database.delete("texts", "id = ?", arrayOf(it)) }
    }
    private fun read(uri: Uri, signal: CancellationSignal): String? {
        val source = app.contentResolver.openFileDescriptor(uri, "r", signal) ?: return null
        val bytes = ParcelFileDescriptor.AutoCloseInputStream(source).use { FileText.prefix(it, MAX_FILE_BYTES + 1, signal::throwIfCanceled) }
        return FileText.decode(bytes.copyOf(minOf(bytes.size, MAX_FILE_BYTES)), bytes.size <= MAX_FILE_BYTES)?.let { FileMatching.lower(FileMatching.fold(it)) }
    }
}
