package dev.tinycast.android

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal object NoteRules {
    const val MAX_COUNT = 2000
    const val MAX_TITLE = 512
    const val MAX_BODY = 131_072

    /** The backup reader has the same limits, so a saved note can always be exported. */
    fun validate(item: SavedItem, notes: List<SavedItem>) {
        val old = notes.firstOrNull { it.id == item.id }
        require(item.title.length <= MAX_TITLE) { "Use a name of up to $MAX_TITLE characters" }
        // A longer note saved by an older version can still be edited and shortened.
        require(item.body.length <= maxOf(MAX_BODY, old?.body?.length ?: 0)) {
            "This note is too long. Use up to ${"%,d".format(MAX_BODY)} characters."
        }
        require(old != null || notes.size < MAX_COUNT) { "Delete a note first. Droidcast keeps up to ${"%,d".format(MAX_COUNT)}." }
    }
}

/** The editable text of one note. Every change is written to disk until it is saved or discarded. */
internal class NoteDraft(private val owner: NoteDrafts, val key: String, saved: SavedItem?) :
    PaletteEditorDraft(EditorIdentity("note", saved?.id, 0), saved, "") {
    private var base by mutableStateOf(saved)
    val noteId: String? get() = key.takeIf { it != NoteDrafts.NEW }
    /** Kept with the draft, so a rotated or reopened note stays in the same view. */
    var preview by mutableStateOf(false)
    val dirty: Boolean get() = title != base?.title.orEmpty() || body != base?.body.orEmpty()

    override var title: String
        get() = super.title
        set(value) { super.title = value; owner.persist(this) }
    override var body: String
        get() = super.body
        set(value) { super.body = value; owner.persist(this) }

    /** Unsaved text stays; otherwise the editor follows the saved note. */
    fun rebase(saved: SavedItem) {
        val keep = dirty
        base = saved
        if (keep) owner.persist(this) else revert()
    }
    /** While a backup is being restored the store does not tell drafts about changes, so a save says it here. */
    fun saved(note: SavedItem) { if (noteId != null) base = note; revert() }
    fun revert() {
        super.title = base?.title.orEmpty()
        super.body = base?.body.orEmpty()
        if (base == null) preview = false
        owner.persist(this)
    }
}

/**
 * One live draft per note, shared by the palette and the note window, so two editors never
 * hold different text for the same note. Edits reach this file, never an Activity's saved state.
 */
internal class NoteDrafts(private val disk: SharedPreferences) {
    private val live = mutableMapOf<String, NoteDraft>()

    /** The note shown in the note window, or [NEW]. */
    var windowNote by mutableStateOf(disk.getString(WINDOW, NEW)!!); private set
    fun showInWindow(key: String) { windowNote = key; disk.edit().putString(WINDOW, key).apply() }

    fun open(note: SavedItem?): NoteDraft {
        val key = note?.id ?: NEW
        return live.getOrPut(key) {
            val title = disk.getString(TITLE + key, null)
            val body = disk.getString(BODY + key, null)
            NoteDraft(this, key, note).also { if (title != null && body != null) { it.title = title; it.body = body } }
        }
    }
    fun discard(draft: NoteDraft) = draft.revert()

    /** The note as last typed, including unsaved changes. */
    fun latest(note: SavedItem): SavedItem = if (!disk.contains(BODY + note.id)) note
        else open(note).let { note.copy(title = it.title.ifBlank { note.title }, body = it.body) }

    /** SharedPreferences writes off the main thread and skips superseded edits, so no extra delay is needed. */
    fun persist(draft: NoteDraft) = disk.edit().apply {
        if (draft.dirty) { putString(TITLE + draft.key, draft.title); putString(BODY + draft.key, draft.body) }
        else { remove(TITLE + draft.key); remove(BODY + draft.key) }
    }.apply()

    fun notesChanged(notes: List<SavedItem>) {
        // A restore that fails puts the old notes back. Their drafts must still be here.
        if (PalettePreferences.restoring) return
        val byId = notes.associateBy { it.id }
        live.keys.removeAll { it != NEW && it !in byId }
        live.values.forEach { draft -> byId[draft.key]?.let(draft::rebase) }
        val orphans = disk.all.keys.filter { key ->
            (key.startsWith(TITLE) || key.startsWith(BODY)) && key.substringAfter('/').let { it != NEW && it !in byId }
        }
        if (orphans.isNotEmpty()) disk.edit().apply { orphans.forEach(::remove) }.apply()
    }

    companion object {
        const val NEW = "new"
        private const val TITLE = "title/"
        private const val BODY = "body/"
        private const val WINDOW = "window"
        private var shared: NoteDrafts? = null
        fun get(context: Context): NoteDrafts = shared ?: NoteDrafts(context.getSharedPreferences("note-drafts", Context.MODE_PRIVATE)).also { shared = it }
    }
}
