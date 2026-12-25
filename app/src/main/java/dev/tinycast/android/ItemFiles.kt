package dev.tinycast.android

import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.OutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

/** Writes quicklinks and snippets as Tinycast and Raycast do. [ForeignImport] reads the files back. */
internal object ItemExport {
    /** The link as the other apps write it: without a chosen Android app, and with their word for the text that is typed. */
    fun portable(body: String) = QuicklinkApps.split(body).first.replace("{query}", "{argument}")

    /** Only this device can open a file quicklink, so it isn't written. */
    fun portable(links: List<SavedItem>) = links.filter { QuicklinkFile.parse(it.body) == null }

    /** One list with the fields of both apps. `droidcast` holds what neither has. Tinycast ignores fields it doesn't know. */
    fun quicklinks(links: List<SavedItem>, pins: Set<String>, aliases: Map<String, String>, now: Instant, output: OutputStream) =
        write(portable(links), output) { item ->
            val link = portable(item.body)
            val entry = JSONObject().put("name", item.title).put("link", link)
            if (item.icon.isNotEmpty()) entry.put("iconName", item.icon).putOpt("iconSymbol", QuicklinkIcons.symbol(item.icon))
            if (item.hidden) entry.put("showsInRootSearch", false)
            // Tinycast refuses the whole file when a date has parts of a second.
            if (item.id in pins) entry.put("pinnedAt", now.truncatedTo(ChronoUnit.SECONDS).toString())
            val own = JSONObject()
            if (ForeignImport.nativeLink(link) != item.body) own.put("link", item.body)
            val alias = aliases[item.id] ?: item.alias
            if (alias.isNotEmpty()) own.put("alias", alias)
            if (own.length() > 0) entry.put("droidcast", own)
            entry
        }

    fun snippets(snippets: List<SavedItem>, pins: Set<String>, output: OutputStream) = write(snippets, output) { item ->
        val entry = JSONObject().put("name", item.title).put("text", item.body)
        if (item.alias.isNotEmpty()) entry.put("keyword", item.alias)
        if (item.id in pins) entry.put("pinned", true)
        entry
    }

    /** One entry at a time, because a library can be far larger than the memory left for one more copy of it. */
    private fun write(items: List<SavedItem>, output: OutputStream, entry: (SavedItem) -> JSONObject) = output.bufferedWriter().run {
        write("[")
        items.forEachIndexed { index, item -> write(if (index == 0) "\n" else ",\n"); write(entry(item).toString(2)) }
        write("\n]\n")
        flush()
    }

    /** Tinycast keeps each snippet in a Markdown file of its own. */
    fun markdown(snippets: List<SavedItem>, pins: Set<String>) = snippets.map { it.copy(body = SnippetFile.write(it, it.id in pins)) }
}

/** Several files must all be files of quicklinks or snippets. A single one can be a backup too. */
internal suspend fun ForeignImport.read(resolver: ContentResolver, uris: List<Uri>, password: String?): BackupDocument {
    val queries = DocumentProviderQueries(resolver)
    suspend fun name(uri: Uri) = try { queries.displayName(uri) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null } ?: uri.lastPathSegment.orEmpty()
    uris.singleOrNull()?.let { uri ->
        val name = name(uri)
        return readDocument(resolver, uri) { read(it, password, name, BackupCodec::read) }
    }
    val files = ItemFiles()
    for (uri in uris) {
        val name = name(uri)
        try { readDocument(resolver, uri) { files.add(name, it) } }
        catch (failure: ImportFailure) { throw ImportFailure(KeptText(R.string.backup_names_a_problem, name, failure.said)) }
    }
    return files.document()
}

/** The commands and system pickers for files of quicklinks and snippets. */
internal class ItemFileDocuments(private val activity: ComponentActivity, private val store: () -> PaletteStore) {
    private val import = activity.registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { store().readImport(it) }
    private val quicklinks = activity.registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        store().run {
            val items = links; val pinned = pins; val names = aliases
            val written = ItemExport.portable(items).size; val left = items.size - written
            noteTransfer.write(uri, {
                listOfNotNull(trCount(R.plurals.itemfiles_quicklinks_exported, written), if (left == 0) null else trCount(R.plurals.itemfiles_files_and_folders_left_out, left)).joinToString(" · ")
            }) { ItemExport.quicklinks(items, pinned, names, Instant.now(), it) }
        }
    }
    private val snippets = activity.registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        store().run { val items = snippets; val pinned = pins; noteTransfer.write(uri, { exported(items) }) { ItemExport.snippets(items, pinned, it) } }
    }
    private val markdown = activity.registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        store().run { val items = snippets; val pinned = pins; noteTransfer.write(uri, { exported(items) }) { NoteFiles.zip(ItemExport.markdown(items, pinned), it) } }
    }
    private fun exported(items: List<SavedItem>) = trCount(R.plurals.itemfiles_snippets_exported, items.size)

    /** True when [command] exports a file or chooses files to import. */
    fun run(command: Command): Boolean {
        val store = store()
        when (command.id) {
            // Many providers report Markdown and JSON as generic files. The content decides what is accepted.
            CHOOSE -> { import.start(arrayOf("application/json", "application/zip", "application/octet-stream", "text/*")); return true }
            "export-quicklinks" -> if (ItemExport.portable(store.links).isEmpty()) store.message = tr(R.string.itemfiles_there_are_no_quicklinks_to_export)
                else quicklinks.start("Droidcast quicklinks ${LocalDate.now()}.json")
            "export-snippets", "export-snippets-markdown" -> when {
                store.snippets.isEmpty() -> store.message = tr(R.string.itemfiles_there_are_no_snippets_to_export)
                command.id == "export-snippets" -> snippets.start("Droidcast snippets ${LocalDate.now()}.json")
                else -> markdown.start("Droidcast snippets ${LocalDate.now()}.zip")
            }
            else -> return false
        }
        store.used(command.id)
        return true
    }
    private fun <T> ActivityResultLauncher<T>.start(input: T) {
        try { launch(input) } catch (_: ActivityNotFoundException) { store().message = tr(R.string.files_this_device_has_no_file_picker) }
    }

    companion object {
        const val CHOOSE = "items-choose"

        fun commands() = listOf(
            builtIn("import-quicklinks", R.string.itemfiles_import_quicklinks, R.string.itemfiles_preview_a_json_file_from_tinycast_or_raycast, icon = "link", keywords = "json file open add restore tinycast raycast"),
            builtIn("export-quicklinks", R.string.itemfiles_export_quicklinks, R.string.itemfiles_save_them_in_a_json_file_for_tinycast_or_raycast, icon = "link", keywords = "json file share save tinycast raycast"),
            builtIn("import-snippets", R.string.itemfiles_import_snippets, R.string.itemfiles_preview_json_or_markdown_files_from_raycast_or, icon = "snippet", keywords = "json md markdown zip file open add restore tinycast raycast"),
            builtIn("export-snippets", R.string.itemfiles_export_snippets_for_raycast, R.string.itemfiles_save_them_in_a_json_file, icon = "snippet", keywords = "json file share save"),
            builtIn("export-snippets-markdown", R.string.itemfiles_export_snippets_for_tinycast, R.string.itemfiles_save_each_as_a_markdown_file_in_one_zip_file, icon = "snippet", keywords = "md markdown zip file share save"))
    }
}

/** The same actions on the backup page. */
@Composable
internal fun SeparateFiles(command: (String) -> Unit, busy: Boolean) {
    HorizontalDivider(Modifier.padding(vertical = 14.dp), color = PaletteTheme.separator)
    Text(tr(R.string.itemfiles_quicklinks_and_snippets_as_files), fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium, modifier = Modifier.semantics { heading() })
    Text(tr(R.string.itemfiles_move_only_these_between_droidcast_tinycast_and), color = PaletteTheme.secondary, fontSize = 12.sp, lineHeight = 18.sp, modifier = Modifier.padding(top = 4.dp))
    listOf(ItemFileDocuments.CHOOSE to R.string.itemfiles_choose_files_to_preview, "export-quicklinks" to R.string.itemfiles_export_quicklinks,
        "export-snippets" to R.string.itemfiles_export_snippets_for_raycast, "export-snippets-markdown" to R.string.itemfiles_export_snippets_for_tinycast).forEach { (id, label) ->
        OutlinedButton(onClick = { command(id) }, enabled = !busy, modifier = Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 48.dp).testTag(id)) { Text(tr(label)) }
    }
}
