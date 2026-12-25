package dev.tinycast.android

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewModelScope
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.time.LocalDate
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Plain-text files in and out. No Android types, so hostile input is covered by host tests. */
internal object NoteFiles {
    /** Enough for the longest note in any accepted encoding. */
    const val MAX_FILE_BYTES = NoteRules.MAX_BODY * 4
    const val MAX_IMPORT_CHARS = 4 * 1024 * 1024
    private const val MAX_NAME = 100
    // File systems count bytes and stop at 255. This leaves room for a number and ".md".
    private const val MAX_NAME_BYTES = 240
    // Windows keeps these for devices, whatever follows the first dot.
    private val device = Regex("""^(con|prn|aux|nul|conin\$|conout\$|(com|lpt)[0-9¹²³])(?=\s*(\.|$))""", RegexOption.IGNORE_CASE)
    private val extensions = setOf("md", "markdown", "txt")

    class Rejected(message: String) : Exception(message)
    data class Entry(val title: String, val body: String)
    data class Problem(val file: String, val reason: String)
    data class Plan(val added: List<SavedItem>, val duplicates: Int, val problems: List<Problem>)

    fun checkName(name: String) {
        if (name.substringAfterLast('.', "").lowercase() !in extensions) throw Rejected("Only .md, .markdown and .txt files can be imported.")
    }
    fun read(name: String, input: InputStream): Entry {
        checkName(name)
        val bytes = ByteArray(MAX_FILE_BYTES + 1)
        var size = 0
        while (size < bytes.size) { val count = input.read(bytes, size, bytes.size - size); if (count < 0) break; size += count }
        val tooLong = "This file is too long. Notes hold up to ${"%,d".format(NoteRules.MAX_BODY)} characters."
        if (size > MAX_FILE_BYTES) throw Rejected(tooLong)
        val body = decode(bytes, size).replace("\r\n", "\n").replace('\r', '\n')
        if (body.length > NoteRules.MAX_BODY) throw Rejected(tooLong)
        return Entry(name.substringBeforeLast('.').trim().take(NoteRules.MAX_TITLE).ifEmpty { "Untitled" }, body)
    }
    /** UTF-8, or UTF-16 with a byte order mark. Guessing any other encoding could silently corrupt the text. */
    private fun decode(bytes: ByteArray, size: Int): String {
        fun starts(vararg mark: Int) = size >= mark.size && mark.indices.all { bytes[it] == mark[it].toByte() }
        val (charset: Charset, skip) = when {
            starts(0xEF, 0xBB, 0xBF) -> Charsets.UTF_8 to 3
            starts(0xFE, 0xFF) -> Charsets.UTF_16BE to 2
            starts(0xFF, 0xFE) -> Charsets.UTF_16LE to 2
            else -> Charsets.UTF_8 to 0
        }
        val text = try {
            charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes, skip, size - skip)).toString()
        } catch (_: CharacterCodingException) { throw Rejected("This file isn't UTF-8 text. Save it as UTF-8 and try again.") }
        if ('\u0000' in text) throw Rejected("This file isn't text.")
        return text
    }

    /** Files that are already here are left out. A different note with the same name keeps its name and the new one gets a number. */
    fun plan(notes: List<SavedItem>, entries: List<Pair<String, Entry>>, problems: List<Problem>): Plan {
        val rejected = problems.toMutableList()
        val known = notes.mapTo(HashSet()) { Entry(it.title, it.body) }
        val names = notes.mapTo(HashSet()) { it.title.lowercase() }
        val added = ArrayList<SavedItem>()
        var duplicates = 0
        for ((file, entry) in entries) when {
            !known.add(entry) -> duplicates++
            notes.size + added.size >= NoteRules.MAX_COUNT -> rejected += Problem(file, "Droidcast keeps up to ${"%,d".format(NoteRules.MAX_COUNT)} notes. Delete some first.")
            else -> added += SavedItem("notes:${UUID.randomUUID()}", claim(entry.title, names), entry.body)
        }
        return Plan(added, duplicates, rejected)
    }
    private fun claim(name: String, taken: MutableSet<String>): String {
        var candidate = name; var number = 2
        while (!taken.add(candidate.lowercase())) candidate = "${name.take(NoteRules.MAX_TITLE - 6)} ${number++}"
        return candidate
    }

    /** A name every common file system accepts. */
    fun fileName(title: String): String {
        val safe = title.replace(Regex("""[\\/:*?"<>|\p{Cntrl}\p{Cs}]"""), "-").trim(' ', '.').replace(device, "$1_")
        var end = 0; var bytes = 0
        while (end < safe.length) {
            val point = safe.codePointAt(end)
            bytes += when { point < 0x80 -> 1; point < 0x800 -> 2; point < 0x10000 -> 3; else -> 4 }
            if (bytes > MAX_NAME_BYTES || end + Character.charCount(point) > MAX_NAME) break
            end += Character.charCount(point)
        }
        return safe.take(end).trim(' ', '.').ifEmpty { "Untitled" }
    }
    fun zip(notes: List<SavedItem>, output: OutputStream) {
        val names = HashSet<String>()
        ZipOutputStream(output).use { zip ->
            for (note in notes) {
                zip.putNextEntry(ZipEntry(claim(fileName(note.title), names) + ".md"))
                zip.write(note.body.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
    }
}

/** Runs imports and exports for one store, so they outlive a rotated Activity. */
internal class NoteTransfer(private val store: PaletteStore) {
    private val resolver get() = store.getApplication<Application>().contentResolver
    var report by mutableStateOf<NoteFiles.Plan?>(null); private set
    /** Long enough for a cloud provider to fetch a small file, and short enough that one file cannot hold up the others for good. */
    internal var readTimeoutMillis = 60_000L

    fun import(uris: List<Uri>) {
        if (uris.isEmpty()) { store.message = "Import cancelled"; return }
        if (uris.size > 1) store.message = "Reading ${uris.size} files…"
        store.viewModelScope.launch {
            val entries = ArrayList<Pair<String, NoteFiles.Entry>>(); val problems = ArrayList<NoteFiles.Problem>()
            val names = DocumentProviderQueries(resolver)
            var total = 0
            for (uri in uris) {
                var file = "File"
                try {
                    file = names.displayName(uri) ?: throw NoteFiles.Rejected("This file has no name.")
                    if (total > NoteFiles.MAX_IMPORT_CHARS) throw NoteFiles.Rejected("Too much text for one import. Import the remaining files separately.")
                    val entry = read(file, uri)
                    total += entry.body.length
                    entries += file to entry
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (rejected: NoteFiles.Rejected) { problems += NoteFiles.Problem(file, rejected.message!!) }
                catch (_: DocumentProviderTimeout) { problems += NoteFiles.Problem(file, "The storage provider took too long. Try again.") }
                catch (_: Exception) { problems += NoteFiles.Problem(file, "This file could not be read.") }
            }
            val plan = NoteFiles.plan(store.notes, entries, problems)
            if (plan.added.isNotEmpty()) store.addNotes(plan.added)
            // Do not pull the user out of something they opened while a slow provider was busy.
            val free = store.dialog == null
            if (free && plan.problems.isNotEmpty()) { store.message = null; report = plan; store.dialog = "note-import" }
            else { store.message = summary(plan); if (free) store.filter("Notes") }
        }
    }
    /** A provider that stops answering cannot be interrupted. Its thread is left behind and the import goes on. */
    private suspend fun read(file: String, uri: Uri): NoteFiles.Entry {
        NoteFiles.checkName(file)
        val reading = store.viewModelScope.async(Dispatchers.IO) {
            resolver.openInputStream(uri)?.use { NoteFiles.read(file, it) } ?: throw NoteFiles.Rejected("This file could not be opened.")
        }
        return withTimeoutOrNull(readTimeoutMillis) { reading.await() } ?: run { reading.cancel(); throw DocumentProviderTimeout() }
    }
    fun summary(plan: NoteFiles.Plan) = buildList {
        add(when (plan.added.size) { 0 -> "No notes imported"; 1 -> "1 note imported"; else -> "${plan.added.size} notes imported" })
        if (plan.duplicates > 0) add("${plan.duplicates} already here")
        if (plan.problems.isNotEmpty()) add("${plan.problems.size} skipped")
    }.joinToString(" · ")

    fun exportNote(id: String?, uri: Uri?) {
        val note = if (id == NoteDrafts.NEW) store.noteDrafts.open(null).let { SavedItem("", it.title, it.body) }
            else store.notes.firstOrNull { it.id == id }?.let(store.noteDrafts::latest)
        if (note == null) store.message = "This note was removed"
        else write(uri, "Note exported") { it.write(note.body.toByteArray(Charsets.UTF_8)) }
    }
    fun exportAll(uri: Uri?) {
        val notes = store.notes.map(store.noteDrafts::latest)
        write(uri, if (notes.size == 1) "1 note exported" else "${notes.size} notes exported") { NoteFiles.zip(notes, it) }
    }
    private fun write(uri: Uri?, done: String, content: (OutputStream) -> Unit) {
        if (uri == null) { store.message = "Export cancelled"; return }
        store.viewModelScope.launch {
            store.message = try {
                withContext(Dispatchers.IO) { requireNotNull(resolver.openOutputStream(uri, "wt")).use(content) }
                done
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { "The file could not be written. It may be incomplete. Check the storage and export again." }
        }
    }
}

/** The system pickers and the note window, for the activity that shows notes. */
internal class NoteDocuments(private val activity: ComponentActivity, private val store: () -> PaletteStore) {
    // The chosen note must survive the picker replacing this process.
    private var exporting: String? = null
    private val importFiles = activity.registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { store().noteTransfer.import(it) }
    private val exportNote = activity.registerForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
        store().noteTransfer.exportNote(exporting, uri)
        exporting = null
    }
    private val exportAll = activity.registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { store().noteTransfer.exportAll(it) }
    init {
        activity.addOnContextAvailableListener { exporting = activity.savedStateRegistry.consumeRestoredStateForKey(STATE)?.getString("id") }
        activity.savedStateRegistry.registerSavedStateProvider(STATE) { Bundle().apply { putString("id", exporting) } }
    }

    /** True when [command] belongs to notes and has been handled. */
    fun run(command: Command): Boolean {
        val store = store()
        when (command.id) {
            // Many providers report Markdown as a generic file, so the name decides what is accepted.
            "import-notes" -> pick { importFiles.launch(arrayOf("text/*", "application/octet-stream")) }
            "export-notes" -> if (store.notes.isEmpty()) store.message = "There are no notes to export."
                else pick { exportAll.launch("Droidcast notes ${LocalDate.now()}.zip") }
            "note-export" -> {
                exporting = command.payload
                val title = if (command.payload == NoteDrafts.NEW) store.noteDrafts.open(null).title
                    else store.notes.firstOrNull { it.id == command.payload }?.let(store.noteDrafts::latest)?.title.orEmpty()
                pick { exportNote.launch(NoteFiles.fileName(title) + ".md") }
                return true
            }
            "note-window" -> {
                if (command.payload.isNotEmpty()) store.noteDrafts.showInWindow(command.payload)
                activity.startActivity(Intent(activity, NoteActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                activity.finish()
            }
            else -> return false
        }
        store.used(command.id)
        return true
    }
    private fun pick(launch: () -> Unit) {
        try { launch() } catch (_: ActivityNotFoundException) { store().message = "This device has no file picker." }
    }
    private companion object { const val STATE = "note-export" }
}

@Composable
internal fun NoteImportReport(transfer: NoteTransfer, close: () -> Unit) {
    val plan = transfer.report ?: return
    Shell("Import finished", transfer.summary(plan), close, footer = {
        Spacer(Modifier.weight(1f))
        Button(onClick = close, modifier = Modifier.heightIn(min = 48.dp).testTag("note-import-done")) { Text("Done") }
    }) {
        plan.problems.forEach { problem ->
            Column(Modifier.fillMaxWidth().padding(bottom = 14.dp).semantics(mergeDescendants = true) {}.testTag("note-import-problem")) {
                Text(problem.file, fontSize = 14.sp, lineHeight = 20.sp)
                Text(problem.reason, color = PaletteTheme.secondary, fontSize = 13.sp, lineHeight = 19.sp)
            }
        }
    }
}
