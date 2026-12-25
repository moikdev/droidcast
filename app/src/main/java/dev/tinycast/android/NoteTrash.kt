@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package dev.tinycast.android

import android.content.Context
import android.text.format.DateUtils
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.view.KeyEvent
import androidx.lifecycle.viewModelScope
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** A deleted note with what it takes to put it back as it was. */
internal data class DeletedNote(val note: SavedItem, val pinned: Boolean = false, val alias: String = "", val shortcut: KeyChord? = null)

/**
 * The counterpart of the Mac's Trash, where Tinycast moves deleted notes. Each note is a file of its own, apart from the notes
 * that search and backups read, so erasing one removes the only copy. The name of a file starts with when it was deleted.
 */
internal class NoteTrash(private val folder: File, private val clock: () -> Long = System::currentTimeMillis) {
    /** One row of the list. */
    data class Row(val file: String, private val name: String?, val excerpt: String, val deletedAt: Long) {
        val title get() = name?.let(NoteTitles::shown) ?: tr(R.string.files_this_note_cant_be_read)
    }

    /** Returns after the note is on the disk. */
    @Synchronized fun add(entry: DeletedNote): String {
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("No folder")
        val note = entry.note
        val json = JSONObject().put("id", note.id).put("title", note.title).put("body", note.body).put("itemAlias", note.alias).put("pinned", entry.pinned).put("alias", entry.alias)
        entry.shortcut?.let { json.put("shortcut", ShortcutCodec.encode(ShortcutConfiguration(mapOf(note.id to it)))) }
        val name = "${clock()}-${UUID.randomUUID()}"
        val part = File(folder, name + PART)
        try {
            FileOutputStream(part).use { it.write(json.toString().toByteArray()); it.fd.sync() }
            if (!part.renameTo(File(folder, name))) throw IOException("Not renamed")
        } catch (failed: IOException) { part.delete(); throw failed }
        return name
    }
    @Synchronized fun read(file: String): DeletedNote? = runCatching {
        JSONObject(File(folder, file).readText()).run {
            DeletedNote(SavedItem(getString("id"), getString("title"), getString("body"), optString("itemAlias")), optBoolean("pinned"), optString("alias"),
                optJSONObject("shortcut")?.let { saved -> runCatching { ShortcutCodec.decode(saved).bindings[getString("id")] }.getOrNull() })
        }
    }.getOrNull()
    /** Newest first. A file that cannot be read is still listed, so it can be erased. */
    fun list(): List<Row> {
        purge()
        return names().sortedByDescending(::time).map { name ->
            val note = read(name)?.note
            val title = note?.let(NoteTitles::display)
            // An unnamed note is already listed by its first line.
            val lines = note?.body?.take(EXCERPT * 4).orEmpty().lineSequence().map(String::trim).filter(String::isNotEmpty).drop(if (note != null && NoteTitles.isUnnamed(note.title)) 1 else 0)
            Row(name, title, lines.joinToString(" ").let { if (it.length > EXCERPT) it.take(EXCERPT).dropLastWhile(Char::isHighSurrogate) + "…" else it }, time(name))
        }
    }
    @Synchronized fun erase(file: String): Boolean = File(folder, file).let { it.delete() || !it.exists() }
    /** Erases what is older than [DAYS], and what an interrupted write left. */
    @Synchronized fun purge() {
        val now = clock()
        for (file in folder.list().orEmpty()) {
            if (file.endsWith(PART) || time(file) <= now - DAYS * DateUtils.DAY_IN_MILLIS) File(folder, file).delete()
            // The clock was ahead when this was deleted. Its days count from now, or it would stay longer.
            else if (time(file) > now) File(folder, file).renameTo(File(folder, "$now-${file.substringAfter('-')}"))
        }
    }
    @Synchronized private fun names() = folder.list().orEmpty().filterNot { it.endsWith(PART) }
    private fun time(file: String) = file.substringBefore('-').toLongOrNull() ?: 0

    companion object {
        /** Android's own trash keeps things as long, and so does the Mac's when it empties itself. */
        const val DAYS = 30
        val EXPLAINED get() = tr(R.string.files_the_note_moves_to_recently_deleted_notes_its, DAYS)
        private const val PART = ".part"
        private const val EXCERPT = 160
        private var shared: NoteTrash? = null
        fun get(context: Context) = shared ?: NoteTrash(File(context.filesDir, "deleted-notes")).also { shared = it }
        /** One at a time, in every window. */
        val steps = Mutex()
    }
}

/** Moves notes between the saved ones and the deleted ones. A note always leaves the one place after it has reached the other. */
internal class DeletedNotes(private val store: PaletteStore) {
    private val trash = NoteTrash.get(store.getApplication())
    /** Null until they have been read. */
    var rows by mutableStateOf<List<NoteTrash.Row>?>(null); private set

    private fun act(step: suspend CoroutineScope.() -> Unit) { store.viewModelScope.launch { withContext(NonCancellable) { NoteTrash.steps.withLock { step() } } } }
    private suspend fun <T> disk(block: () -> T) = withContext(Dispatchers.IO) { block() }
    private suspend fun read() { rows = disk(trash::list) }

    fun purge() { store.viewModelScope.launch(Dispatchers.IO) { trash.purge() } }
    fun load() = act { read() }

    /** The saved note with the text as last typed, also when that could not be saved. */
    private fun saved(id: String) = store.notes.firstOrNull { it.id == id }?.let { it.copy(body = store.noteDrafts.latest(id)?.body ?: it.body) }
    fun delete(id: String) = act {
        store.noteDrafts.flush()
        while (true) {
            val note = saved(id) ?: return@act
            val entry = DeletedNote(note, id in store.pins, store.aliases[id].orEmpty(), store.shortcutConfiguration.bindings[id])
            val file = try { disk { trash.add(entry) } } catch (_: IOException) {
                store.message = tr(R.string.files_the_note_was_not_deleted_because_its_copy)
                return@act
            }
            if (saved(id) == note) { store.delete(id); return@act }
            // Another window changed it meanwhile.
            disk { trash.erase(file) }
        }
    }

    fun restore(file: String) = act {
        val entry = disk { trash.read(file) }
        if (entry == null) { read(); if (rows?.any { it.file == file } == true) store.message = tr(R.string.files_this_note_cant_be_read_so_it_cant_be); return@act }
        val there = saved(entry.note.id)
        var noAlias = false; var noShortcut = false
        // It can be back already, from a backup or a window that still had it open.
        if (there == null || there.title != entry.note.title || there.body != entry.note.body) {
            if (store.notes.size >= NoteRules.MAX_COUNT) { store.message = tr(R.string.files_delete_a_note_first_droidcast_keeps_up_to, Languages.number(NoteRules.MAX_COUNT)); return@act }
            val note = if (there == null) entry.note else entry.note.copy(id = "notes:${UUID.randomUUID()}")
            // A text that was too long to save comes back as it was: unsaved, and kept as a draft. Saved, it would make every backup unreadable.
            val fits = if (note.body.length > NoteRules.MAX_BODY) note.body.take(NoteRules.MAX_BODY).dropLastWhile(Char::isHighSurrogate) else note.body
            store.addNotes(listOf(note.copy(body = fits)))
            if (fits != note.body) store.noteDrafts.open(note.id).body = note.body
            if (there == null) {
                if (entry.pinned && note.id !in store.pins) store.togglePin(note.id)
                if (entry.alias.isNotEmpty()) runCatching { store.setAlias(note.id, entry.alias) }.onFailure { noAlias = true }
                entry.shortcut?.let { chord -> runCatching { store.setShortcut(note.id, chord) }.onFailure { noShortcut = true } }
            }
        }
        val stored = disk { listOf("palette", "note-drafts").all { name -> try { store.getApplication<android.app.Application>().getSharedPreferences(name, Context.MODE_PRIVATE).edit().commit() } catch (_: RuntimeException) { false } } }
        if (stored) disk { trash.erase(file) }
        read()
        store.message = when {
            !stored -> tr(R.string.files_the_note_is_back_but_could_not_be_stored)
            noAlias && noShortcut -> tr(R.string.files_note_restored_without_its_alias_and_keyboard)
            noAlias -> tr(R.string.files_note_restored_without_its_alias_which)
            noShortcut -> tr(R.string.files_note_restored_without_its_keyboard_shortcut)
            else -> tr(R.string.files_note_restored)
        }
    }
    fun erase(files: List<String>) = act {
        val kept = disk { files.count { !trash.erase(it) } }
        read()
        store.message = when {
            files.size == 1 -> if (kept > 0) tr(R.string.files_android_did_not_erase_the_note_try_again) else tr(R.string.files_note_erased)
            kept > 0 -> trCount(R.plurals.files_android_did_not_erase_notes_try_again, kept)
            else -> trCount(R.plurals.files_notes_erased, files.size)
        }
    }
}

@Composable
internal fun DeletedNotesScreen(store: PaletteStore, close: () -> Unit) {
    val notes = store.deletedNotes
    var erasing by remember { mutableStateOf<List<NoteTrash.Row>?>(null) }
    var selected by remember { mutableIntStateOf(0) }
    LaunchedEffect(notes) { notes.load() }
    val target = erasing
    if (target == null) { DeletedNotesList(store, selected, { selected = it }, close) { erasing = it }; return }
    fun back() { erasing = null }
    val one = target.singleOrNull()
    Shell(if (one != null) tr(R.string.files_erase_this_note) else trCount(R.plurals.files_erase_notes, target.size), one?.title ?: tr(R.string.files_every_recently_deleted_note), ::back, backLabel = tr(R.string.back)) {
        Text(tr(R.string.files_you_cant_undo_this_droidcast_keeps_no_other), color = PaletteTheme.secondary, fontSize = 13.sp, lineHeight = 20.sp)
        Choices(::back, if (one != null) tr(R.string.files_erase_note) else tr(R.string.files_erase_all), "deleted-note-confirm-erase", destructive = true) { notes.erase(target.map { it.file }); back() }
    }
}

@Composable
private fun DeletedNotesList(store: PaletteStore, wanted: Int, select: (Int) -> Unit, close: () -> Unit, erase: (List<NoteTrash.Row>) -> Unit) {
    val rows = store.deletedNotes.rows
    val index = wanted.coerceIn(0, rows.orEmpty().lastIndex.coerceAtLeast(0))
    val row = rows?.getOrNull(index)
    val list = rememberLazyListState()
    val focus = remember { FocusRequester() }
    val menus = LocalPaletteMenus.current
    var menu by remember { mutableStateOf(false) }
    var ready by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(ready) { if (ready) focus.requestFocus() }
    // The explanation is the first item.
    LaunchedEffect(index) {
        val layout = list.layoutInfo
        val shown = layout.visibleItemsInfo.firstOrNull { it.index == index + 1 }
        if (rows != null && (shown == null || shown.offset < 0 || shown.offset + shown.size > layout.viewportEndOffset)) list.scrollToItem(if (index == 0) 0 else index + 1)
    }
    fun restore() { row?.let { store.deletedNotes.restore(it.file) } }
    PaletteFrame(close, Modifier.onGloballyPositioned { ready = true }.onPreviewKeyEvent { key ->
        val event = key.nativeKeyEvent
        val plain = !event.isCtrlPressed && !event.isMetaPressed && !event.isAltPressed && !event.isShiftPressed
        fun once(action: () -> Unit): Boolean { menus.claimPress(event); if (event.repeatCount == 0) action(); return true }
        when {
            event.action != KeyEvent.ACTION_DOWN || menus.current != null -> false
            event.keyCode == KeyEvent.KEYCODE_ESCAPE -> once(close)
            (event.isCtrlPressed xor event.isMetaPressed) && event.keyCode == KeyEvent.KEYCODE_K -> once { menu = rows?.isNotEmpty() == true }
            // On a button Enter presses that button.
            plain && focused && event.keyCode in setOf(KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_DPAD_CENTER) -> once(::restore)
            plain && event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN -> { select((index + 1).coerceAtMost(rows.orEmpty().lastIndex.coerceAtLeast(0))); true }
            plain && event.keyCode == KeyEvent.KEYCODE_DPAD_UP -> { select((index - 1).coerceAtLeast(0)); true }
            else -> false
        }
    }.onFocusChanged { focused = it.isFocused }.paletteFocusBookmark(focus).focusable(), tag = "deleted-notes") {
        Row(Modifier.fillMaxWidth().heightIn(min = PaletteTheme.header).paletteHeaderSurface().padding(end = 8.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(close, Modifier.size(48.dp).semantics { contentDescription = tr(R.string.back_to_commands) }.testTag("inline-back")) { Glyph("back", PaletteTheme.ink, 24) }
            Text(tr(R.string.files_recently_deleted_notes), fontSize = 20.sp, lineHeight = 26.sp, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(start = 2.dp).semantics { heading() })
        }
        HorizontalDivider(color = PaletteTheme.separator)
        LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("deleted-notes-list"), list, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
            item(key = "about") {
                Text(tr(R.string.files_the_text_of_a_deleted_note_stays_on_this, NoteTrash.DAYS),
                    color = PaletteTheme.secondary, fontSize = 12.sp, lineHeight = 18.sp, modifier = Modifier.padding(8.dp).testTag("deleted-notes-about"))
            }
            if (rows.isNullOrEmpty()) item(key = "empty") {
                Text(if (rows == null) tr(R.string.loading) else tr(R.string.files_no_deleted_notes), fontSize = 14.sp, modifier = Modifier.padding(8.dp).semantics { liveRegion = LiveRegionMode.Polite }.testTag("deleted-notes-empty"))
            }
            itemsIndexed(rows.orEmpty(), key = { _, item -> item.file }) { at, item -> DeletedNoteRow(item, at, at == index) { select(at); menu = true } }
        }
        HorizontalDivider(color = PaletteTheme.separator)
        val wide = LocalPaletteWide.current
        PaletteFooter {
            Box {
                PaletteActionCapsule(tr(R.string.files_restore_note), ::restore, { menu = true }, "deleted-note-restore-button", "deleted-note-actions", compact = !wide, enabled = row != null)
                PaletteChoiceMenu(menu, { menu = false }, listOf(
                    PaletteChoice("deleted-note-restore", tr(R.string.files_restore_note), icon = "note", enabled = row != null, shortcut = listOf("↵")) { restore() },
                    PaletteChoice("deleted-note-erase", tr(R.string.files_erase_now), icon = "trash", enabled = row != null) { row?.let { erase(listOf(it)) } },
                    PaletteChoice("deleted-note-erase-all", tr(R.string.files_erase_all_2), icon = "trash", enabled = row != null, separator = true) { rows?.let(erase) }), title = row?.title, returnFocus = focus)
            }
        }
    }
}

@Composable
private fun DeletedNoteRow(item: NoteTrash.Row, position: Int, active: Boolean, open: () -> Unit) {
    val now = System.currentTimeMillis()
    val left = ((item.deletedAt + NoteTrash.DAYS * DateUtils.DAY_IN_MILLIS - now + DateUtils.DAY_IN_MILLIS - 1) / DateUtils.DAY_IN_MILLIS).toInt().coerceIn(1, NoteTrash.DAYS)
    val since = if (now - item.deletedAt < DateUtils.MINUTE_IN_MILLIS) tr(R.string.files_deleted_just_now) else tr(R.string.files_deleted, Languages.ago(now - item.deletedAt))
    Column(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(PaletteTheme.rowRadius)).background(if (active) PaletteTheme.selection else Color.Transparent)
        .clickable(onClickLabel = tr(R.string.open_actions), role = Role.Button, onClick = open).padding(8.dp).semantics(mergeDescendants = true) { selected = active }.testTag("deleted-note-$position")) {
        Text(item.title, fontSize = 14.sp, lineHeight = 20.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (item.excerpt.isNotEmpty()) Text(item.excerpt, color = PaletteTheme.secondary, fontSize = 12.sp, lineHeight = 17.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text("$since · ${trCount(R.plurals.files_erased_in_days, left)}", color = PaletteTheme.secondary, fontSize = 12.sp, lineHeight = 17.sp)
    }
}
