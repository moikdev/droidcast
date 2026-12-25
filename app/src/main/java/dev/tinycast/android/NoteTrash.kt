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
    data class Row(val file: String, val title: String, val excerpt: String, val deletedAt: Long)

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
            Row(name, title ?: "This note can’t be read", lines.joinToString(" ").let { if (it.length > EXCERPT) it.take(EXCERPT).dropLastWhile(Char::isHighSurrogate) + "…" else it }, time(name))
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
        const val EXPLAINED = "The note moves to Recently deleted notes. Its text stays on this device for $DAYS days, where you can restore it or erase it sooner. Then it is erased."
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
                store.message = "The note was not deleted, because its copy could not be stored. Free up some space and try again."
                return@act
            }
            if (saved(id) == note) { store.delete(id); return@act }
            // Another window changed it meanwhile.
            disk { trash.erase(file) }
        }
    }

    fun restore(file: String) = act {
        val entry = disk { trash.read(file) }
        if (entry == null) { read(); if (rows?.any { it.file == file } == true) store.message = "This note can’t be read, so it can’t be restored."; return@act }
        val there = saved(entry.note.id)
        val lost = ArrayList<String>()
        // It can be back already, from a backup or a window that still had it open.
        if (there == null || there.title != entry.note.title || there.body != entry.note.body) {
            if (store.notes.size >= NoteRules.MAX_COUNT) { store.message = "Delete a note first. Droidcast keeps up to ${"%,d".format(NoteRules.MAX_COUNT)}."; return@act }
            val note = if (there == null) entry.note else entry.note.copy(id = "notes:${UUID.randomUUID()}")
            // A text that was too long to save comes back as it was: unsaved, and kept as a draft. Saved, it would make every backup unreadable.
            val fits = if (note.body.length > NoteRules.MAX_BODY) note.body.take(NoteRules.MAX_BODY).dropLastWhile(Char::isHighSurrogate) else note.body
            store.addNotes(listOf(note.copy(body = fits)))
            if (fits != note.body) store.noteDrafts.open(note.id).body = note.body
            if (there == null) {
                if (entry.pinned && note.id !in store.pins) store.togglePin(note.id)
                if (entry.alias.isNotEmpty()) runCatching { store.setAlias(note.id, entry.alias) }.onFailure { lost += "alias" }
                entry.shortcut?.let { chord -> runCatching { store.setShortcut(note.id, chord) }.onFailure { lost += "keyboard shortcut" } }
            }
        }
        val stored = disk { listOf("palette", "note-drafts").all { name -> try { store.getApplication<android.app.Application>().getSharedPreferences(name, Context.MODE_PRIVATE).edit().commit() } catch (_: RuntimeException) { false } } }
        if (stored) disk { trash.erase(file) }
        read()
        store.message = when {
            !stored -> "The note is back, but could not be stored. Free up some space. It also stays here."
            lost.isNotEmpty() -> "Note restored without its ${lost.joinToString(" and ")}, which something else uses now."
            else -> "Note restored"
        }
    }
    fun erase(files: List<String>) = act {
        val kept = disk { files.count { !trash.erase(it) } }
        read()
        store.message = if (kept > 0) "Android did not erase ${if (files.size == 1) "the note" else "$kept notes"}. Try again." else if (files.size == 1) "Note erased" else "${files.size} notes erased"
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
    Shell(if (one != null) "Erase this note?" else "Erase ${target.size} notes?", one?.title ?: "Every recently deleted note", ::back, backLabel = "Back") {
        Text("You can’t undo this. Droidcast keeps no other copy.", color = PaletteTheme.secondary, fontSize = 13.sp, lineHeight = 20.sp)
        Choices(::back, if (one != null) "Erase note" else "Erase all", "deleted-note-confirm-erase", destructive = true) { notes.erase(target.map { it.file }); back() }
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
            IconButton(close, Modifier.size(48.dp).semantics { contentDescription = "Back to commands" }.testTag("inline-back")) { Glyph("back", PaletteTheme.ink, 24) }
            Text("Recently deleted notes", fontSize = 20.sp, lineHeight = 26.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(start = 2.dp).semantics { heading() })
        }
        HorizontalDivider(color = PaletteTheme.separator)
        LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("deleted-notes-list"), list, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
            item(key = "about") {
                Text("The text of a deleted note stays on this device for ${NoteTrash.DAYS} days, and anyone who can open Droidcast can restore and read it. Then it is erased. Search and backups leave it out.",
                    color = PaletteTheme.secondary, fontSize = 12.sp, lineHeight = 18.sp, modifier = Modifier.padding(8.dp).testTag("deleted-notes-about"))
            }
            if (rows.isNullOrEmpty()) item(key = "empty") {
                Text(if (rows == null) "Loading…" else "No deleted notes", fontSize = 14.sp, modifier = Modifier.padding(8.dp).semantics { liveRegion = LiveRegionMode.Polite }.testTag("deleted-notes-empty"))
            }
            itemsIndexed(rows.orEmpty(), key = { _, item -> item.file }) { at, item -> DeletedNoteRow(item, at, at == index) { select(at); menu = true } }
        }
        HorizontalDivider(color = PaletteTheme.separator)
        val wide = LocalPaletteWide.current
        PaletteFooter {
            Box {
                PaletteActionCapsule("Restore note", ::restore, { menu = true }, "deleted-note-restore-button", "deleted-note-actions", compact = !wide, enabled = row != null)
                PaletteChoiceMenu(menu, { menu = false }, listOf(
                    PaletteChoice("deleted-note-restore", "Restore note", icon = "note", enabled = row != null, shortcut = listOf("↵")) { restore() },
                    PaletteChoice("deleted-note-erase", "Erase now…", icon = "trash", enabled = row != null) { row?.let { erase(listOf(it)) } },
                    PaletteChoice("deleted-note-erase-all", "Erase all…", icon = "trash", enabled = row != null, separator = true) { rows?.let(erase) }), title = row?.title, returnFocus = focus)
            }
        }
    }
}

@Composable
private fun DeletedNoteRow(item: NoteTrash.Row, position: Int, active: Boolean, open: () -> Unit) {
    val now = System.currentTimeMillis()
    val left = ((item.deletedAt + NoteTrash.DAYS * DateUtils.DAY_IN_MILLIS - now + DateUtils.DAY_IN_MILLIS - 1) / DateUtils.DAY_IN_MILLIS).coerceIn(1, NoteTrash.DAYS.toLong())
    val since = if (now - item.deletedAt < DateUtils.MINUTE_IN_MILLIS) "just now" else DateUtils.getRelativeTimeSpanString(item.deletedAt, now, DateUtils.MINUTE_IN_MILLIS).toString()
    Column(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(PaletteTheme.rowRadius)).background(if (active) PaletteTheme.selection else Color.Transparent)
        .clickable(onClickLabel = "Open actions", role = Role.Button, onClick = open).padding(8.dp).semantics(mergeDescendants = true) { selected = active }.testTag("deleted-note-$position")) {
        Text(item.title, fontSize = 14.sp, lineHeight = 20.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (item.excerpt.isNotEmpty()) Text(item.excerpt, color = PaletteTheme.secondary, fontSize = 12.sp, lineHeight = 17.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text("Deleted $since · Erased in $left ${if (left == 1L) "day" else "days"}", color = PaletteTheme.secondary, fontSize = 12.sp, lineHeight = 17.sp)
    }
}
