package dev.tinycast.android

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.UUID
import java.util.WeakHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Why a note was refused. A draft keeps it, so its text is read each time and follows the language. */
internal class NoteProblem(private val text: () -> String) : IllegalArgumentException() { override val message get() = text() }

internal object NoteRules {
    const val MAX_COUNT = 2000
    const val MAX_TITLE = 512
    const val MAX_BODY = 131_072

    /** The backup reader has the same limits, so a saved note can always be exported. */
    fun validate(item: SavedItem, notes: List<SavedItem>) {
        val old = notes.firstOrNull { it.id == item.id }
        if (item.title.length > MAX_TITLE) throw NoteProblem { tr(R.string.files_use_a_name_of_up_to_characters, MAX_TITLE) }
        // A longer note saved by an older version can still be edited and shortened.
        if (item.body.length > maxOf(MAX_BODY, old?.body?.length ?: 0)) throw NoteProblem { tr(R.string.files_this_note_is_too_long_use_up_to_characters, Languages.number(MAX_BODY)) }
        if (old == null && notes.size >= MAX_COUNT) throw NoteProblem { tr(R.string.files_delete_a_note_first_droidcast_keeps_up_to, Languages.number(MAX_COUNT)) }
    }
}

/** The saved notes, as every PaletteStore stores them. */
internal object NoteStorage {
    const val KEY = "notes"
    // Saving while typing must not parse every note again in each open window.
    private var cached: Pair<String, List<SavedItem>>? = null
    // Nor write out again the notes that stayed the same.
    private val encoded = WeakHashMap<SavedItem, String>()

    /** Null when the stored text cannot be read. It must then be left alone. */
    @Synchronized fun readOrNull(prefs: SharedPreferences): List<SavedItem>? {
        val raw = runCatching { prefs.getString(KEY, null) }.getOrElse { return null } ?: return emptyList()
        cached?.let { (text, notes) -> if (text === raw) return notes }
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).map { array.getJSONObject(it).run { SavedItem(getString("id"), getString("title"), getString("body"), optString("alias")) } }
        }.getOrNull()?.also { cached = raw to it }
    }
    @Synchronized fun write(prefs: SharedPreferences, notes: List<SavedItem>) {
        val raw = encode(notes)
        cached = raw to notes
        PalettePreferences.write(prefs, KEY, raw)
    }
    @Synchronized fun encode(notes: List<SavedItem>): String = notes.joinToString(",", "[", "]") { note ->
        encoded.getOrPut(note) { JSONObject().put("id", note.id).put("title", note.title).put("body", note.body).put("alias", note.alias).toString() }
    }
}

/** A text field that shows a draft. */
internal interface NoteBodyView { fun receive(edit: NoteEdit) }

/** The text of one note as last typed. Every window that shows the note edits this one object. */
internal class NoteDraft(private val owner: NoteDrafts, val key: String, saved: SavedItem?) :
    PaletteEditorDraft(EditorIdentity("note", key, 0), saved?.copy(title = NoteTitles.editable(saved.title)), "") {
    var base by mutableStateOf(saved); private set
    /** The saved note that is known to be on the disk. A full disk leaves it behind [base]. */
    var stored = saved
    /** Why the text is not saved yet. */
    var refusal by mutableStateOf<NoteProblem?>(null)
    val problem get() = refusal?.message
    /** Kept with the draft, so a rotated or reopened note stays in the same view and place. */
    var preview by mutableStateOf(false)
    var selection = NoteSpan(0, 0)
    val views = ArrayList<NoteBodyView>()
    val history = NoteHistory()
    var canUndo by mutableStateOf(false); private set
    var canRedo by mutableStateOf(false); private set

    val dirty: Boolean get() {
        val name = title.trim(); val saved = base ?: return name.isNotEmpty() || body.isNotBlank()
        return name != saved.title && name != NoteTitles.editable(saved.title) || body != saved.body
    }
    val displayTitle: String get() = title.trim().ifEmpty { NoteTitles.firstLine(body) ?: NoteTitles.UNTITLED }

    override var title: String
        get() = super.title
        set(value) { if (value != super.title) { super.title = value; owner.changed(this) } }
    override var body: String
        get() = super.body
        set(value) { NoteEdit.between(super.body, value)?.let { replace(it); history.record(it, selection, whole = true); edited() } }

    /** [from] already shows this change. */
    fun typed(edit: NoteEdit, text: String, before: NoteSpan, from: NoteBodyView, whole: Boolean) {
        super.body = text
        views.forEach { if (it !== from) it.receive(edit) }
        history.record(edit, before, whole)
        edited()
    }
    /** Returns the selection that goes with the restored text. */
    fun undo(): NoteSpan? = history.undo()?.let { replace(it.edit.reversed()); edited(); it.before }
    fun redo(): NoteSpan? = history.redo()?.let { replace(it.edit); edited(); it.after }

    fun saved(item: SavedItem) { base = item; if (refusal !== NoteDrafts.NOT_STORED) refusal = null }
    /** The saved note was changed by something other than this draft. Unsaved text wins, as the newer edit. */
    fun rebase(saved: SavedItem) {
        if (saved == base) return
        val keep = dirty
        base = saved
        if (keep) return
        super.title = NoteTitles.editable(saved.title)
        NoteEdit.between(super.body, saved.body)?.let { replace(it); history.clear(); undoable() }
        refusal = null
    }
    fun restore(title: String, body: String) { super.title = title; super.body = body }

    private fun replace(edit: NoteEdit) {
        super.body = super.body.replaceRange(edit.start, edit.start + edit.old.length, edit.new)
        views.forEach { it.receive(edit) }
    }
    private fun edited() { undoable(); owner.changed(this) }
    private fun undoable() { canUndo = history.canUndo; canRedo = history.canRedo }
}

/**
 * Saves notes by themselves, 300 ms after the last change, as Tinycast does.
 *
 * Every change also goes to a file of its own at once. That copy is dropped only after the saved note has reached the disk,
 * so a killed process or a full disk loses nothing that was typed. [recover] picks up what is left at the next start.
 */
internal class NoteDrafts(context: Context) {
    private val disk = context.getSharedPreferences("note-drafts", Context.MODE_PRIVATE)
    private val palette = context.getSharedPreferences("palette", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val live = LinkedHashMap<String, NoteDraft>()
    /** The new note that has not been saved yet. */
    private var fresh: NoteDraft? = null
    private var saving: Job? = null
    private var saves = 0
    private var recovered = false

    /** The note shown in the note window, or [NEW]. */
    var windowNote by mutableStateOf(disk.getString(WINDOW, NEW)!!); private set
    fun showInWindow(key: String) { windowNote = key; disk.edit().putString(WINDOW, key).apply() }

    private var formatsValue by mutableStateOf(disk.getBoolean(FORMATS, true))
    /** Off gives plain text, with Android's own Enter, Tab and Backspace. */
    var formats: Boolean get() = formatsValue; set(value) { formatsValue = value; disk.edit().putBoolean(FORMATS, value).apply() }
    private var barValue by mutableStateOf(disk.getBoolean(BAR, true))
    var formattingBar: Boolean get() = barValue; set(value) { barValue = value; disk.edit().putBoolean(BAR, value).apply() }

    init { recover(); scope.launch { flush() } }

    /** The draft of a note, or of the new note when there is none with this [id]. */
    fun open(id: String?): NoteDraft {
        live[id]?.let { return it }
        val note = NoteStorage.readOrNull(palette)?.firstOrNull { it.id == id }
        if (note != null) return NoteDraft(this, note.id, note).also { live[note.id] = it }
        // An empty note that was left in its preview starts again with a place to write.
        fresh?.let { if (!it.dirty) it.preview = false; return it }
        return NoteDraft(this, newId(), null).also { fresh = it; live[it.key] = it }
    }

    /** A new note that begins with this text and saves itself like a typed one. Undo takes the text out again. */
    fun start(body: String): NoteDraft {
        flush()
        // A new note that could not be saved stays among the drafts, which are tried again.
        if (fresh?.dirty == true) fresh = null
        return open(null).also { it.title = ""; it.body = body }
    }

    /** A note as last typed, including text that could not be saved. */
    fun latest(id: String): SavedItem? {
        val draft = live[id] ?: return NoteStorage.readOrNull(palette)?.firstOrNull { it.id == id }?.let { it.copy(title = NoteTitles.display(it)) }
        return SavedItem(id, draft.displayTitle, draft.body)
    }

    fun changed(draft: NoteDraft) {
        // Typing into a note that was deleted elsewhere brings it back.
        live[draft.key] = draft
        keep(draft)
        saveIn(DELAY)
    }
    private fun keep(draft: NoteDraft) = disk.edit().putString(TITLE + draft.key, draft.title).putString(BODY + draft.key, draft.body)
        .putString(BASE + draft.key, "${stamp(draft.stored)} ${stamp(draft.base)}").apply()
    private fun saveIn(time: Long) { saving?.cancel(); saving = scope.launch { delay(time); saving = null; flush() } }

    /** Saves everything that is unsaved now. Leaving a note, hiding its window and making a backup call this. */
    fun flush() {
        saving?.cancel(); saving = null
        // A restore that fails puts the old notes back. Saving meanwhile would keep some of the new ones.
        if (PalettePreferences.restoring) { saveIn(DELAY); return }
        if (!recovered) recover()
        val dirty = live.values.filter { draft -> draft.dirty.also { if (!it && draft.refusal !== NOT_STORED) draft.refusal = null } }
        if (dirty.isNotEmpty()) {
            val before = NoteStorage.readOrNull(palette)
            if (before == null) { dirty.forEach { it.refusal = NoteProblem { tr(R.string.files_your_saved_notes_cant_be_read_this_text_is) } }; return }
            var notes: List<SavedItem> = before
            for (draft in dirty) try {
                val old = notes.firstOrNull { it.id == draft.key }
                val title = draft.title.trim().ifEmpty { old?.title?.takeIf(NoteTitles::isUnnamed) ?: NoteTitles.claim(notes) }
                val item = SavedItem(draft.key, title, draft.body, old?.alias.orEmpty())
                NoteRules.validate(item, notes)
                notes = listOf(item) + notes.filter { it.id != item.id }
                draft.saved(item)
                // The note of the window can have been deleted. The window then shows the new one, and must come back to it.
                if (draft === fresh) { fresh = null; if (notes.none { it.id == windowNote }) showInWindow(draft.key) }
            } catch (refused: NoteProblem) { draft.refusal = refused }
            if (notes !== before) { saves++; NoteStorage.write(palette, notes) }
        }
        settle()
    }

    /** Drops the copies of saved notes, once the notes are really on the disk. */
    private fun settle() {
        val ids = drafted()
        // Copies that have not been read yet are the only trace of their text.
        if (ids.isEmpty() || !recovered) return
        val save = saves
        scope.launch {
            // An empty commit waits for, or repeats, any write that has not reached the disk.
            val stored = withContext(Dispatchers.IO) { try { palette.edit().commit() } catch (_: RuntimeException) { false } }
            if (save != saves) return@launch
            val done = ids.filter { live[it]?.dirty != true }
            if (stored) {
                disk.edit().apply { done.forEach { forget(it) } }.apply()
                live.values.forEach { it.stored = it.base; if (it.refusal === NOT_STORED) it.refusal = null }
            } else {
                done.forEach { live[it]?.refusal = NOT_STORED }
                if (saving == null) saveIn(RETRY)
            }
        }
    }

    /** The saved notes changed, in this or another window, or through a backup. */
    fun notesChanged() {
        // A restore that fails puts the old notes back. Their drafts must still be here.
        if (PalettePreferences.restoring) return
        val notes = NoteStorage.readOrNull(palette)?.associateBy { it.id } ?: return
        val removed = live.values.filter { it.base != null && it.key !in notes }
        removed.forEach { live.remove(it.key) }
        if (removed.isNotEmpty()) disk.edit().apply { removed.forEach { forget(it.key) } }.apply()
        live.values.forEach { draft -> notes[draft.key]?.let(draft::rebase) }
    }

    private fun recover() {
        val notes = NoteStorage.readOrNull(palette)?.associateBy { it.id } ?: return
        recovered = true
        for (id in drafted()) {
            if (id in live) continue
            val title = disk.getString(TITLE + id, null).orEmpty(); val body = disk.getString(BODY + id, null).orEmpty()
            val note = notes[id]
            // A note saved after this copy was written is newer. The copy then becomes a note of its own rather than replacing it.
            val newer = note != null && stamp(note) !in disk.getString(BASE + id, null).orEmpty().split(" ")
            val draft = NoteDraft(this, if (newer || id == NEW) newId() else id, note.takeUnless { newer })
            draft.restore(title, body)
            if (newer) {
                if (!NoteDraft(this, id, note).apply { restore(title, body) }.dirty) continue
                draft.restore("${draft.displayTitle.take(NoteRules.MAX_TITLE - 12)} (recovered)", body)
            } else if (!draft.dirty) continue
            live[draft.key] = draft
            if (draft.key != id) { keep(draft); disk.edit().apply { forget(id) }.apply() }
            if (draft.base == null) fresh = draft
        }
    }

    private fun drafted() = disk.all.keys.filter { it.startsWith(BODY) }.map { it.removePrefix(BODY) }
    private fun SharedPreferences.Editor.forget(id: String) { remove(TITLE + id); remove(BODY + id); remove(BASE + id) }
    private fun stamp(note: SavedItem?) = note?.run { "${title.hashCode()}/${body.hashCode()}/${body.length}" }.orEmpty()
    private fun newId() = "notes:${UUID.randomUUID()}"

    companion object {
        const val NEW = "new"
        val NOT_STORED = NoteProblem { tr(R.string.files_this_note_could_not_be_stored_free_up_some) }
        private const val DELAY = 300L
        private const val RETRY = 5000L
        private const val TITLE = "title/"
        private const val BODY = "body/"
        private const val BASE = "base/"
        private const val WINDOW = "window"
        private const val FORMATS = "formats"
        private const val BAR = "formatting-bar"
        private var shared: NoteDrafts? = null
        fun get(context: Context): NoteDrafts = shared ?: NoteDrafts(context.applicationContext ?: context).also { shared = it }
    }
}
