package dev.tinycast.android

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** What happens to the text when a process dies, a save is refused or the disk is full. Uses storage of its own. */
@RunWith(AndroidJUnit4::class)
class NoteAutosaveDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    @Volatile private var full = false
    @Volatile private var gate: CountDownLatch? = null
    private val context = object : ContextWrapper(instrumentation.targetContext) {
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
            val real = baseContext.getSharedPreferences("test-$name", mode)
            return if (name != "palette") real else object : SharedPreferences by real {
                override fun edit() = object : SharedPreferences.Editor by real.edit() {
                    override fun putBoolean(key: String, value: Boolean) = apply { real.edit().putBoolean(key, value).apply() }
                    override fun commit(): Boolean { gate?.await(); return !full }
                }
            }
        }
    }
    private val palette = context.getSharedPreferences("palette", 0)
    private val copies = context.getSharedPreferences("note-drafts", 0)
    private lateinit var drafts: NoteDrafts

    @Before fun empty() { copies.edit().clear().commit(); instrumentation.targetContext.getSharedPreferences("test-palette", 0).edit().clear().commit(); start() }
    @After fun remove() { ui { drafts.open(null).let { it.title = ""; it.body = "" } }; settle(); for (name in listOf("test-palette", "test-note-drafts")) instrumentation.targetContext.deleteSharedPreferences(name) }

    private fun <T> ui(block: () -> T): T { var value: T? = null; instrumentation.runOnMainSync { value = block() }; @Suppress("UNCHECKED_CAST") return value as T }
    /** What a new process does. The old one stops where it is, with nothing saved on its way out. */
    private fun start() { ui {
        if (::drafts.isInitialized) (NoteDrafts::class.java.getDeclaredField("scope").apply { isAccessible = true }.get(drafts) as CoroutineScope).cancel()
        drafts = NoteDrafts(context)
    } }
    private fun settle() { SystemClock.sleep(700); instrumentation.waitForIdleSync() }
    private fun notes() = NoteStorage.readOrNull(palette)!!
    private fun copied() = copies.all.keys.filter { it.startsWith("body/") }
    private fun store(vararg notes: SavedItem) = ui { NoteStorage.write(palette, notes.toList()); drafts.notesChanged() }

    @Test fun textIsSavedAfterAPauseAndItsCopyIsDropped() {
        val key = ui { drafts.open(null).run { title = "Name"; body = "one"; body = "one two"; key } }
        assertTrue("Nothing is saved on every key", notes().isEmpty()); assertEquals(listOf("body/$key"), copied())
        settle()
        assertEquals(listOf(SavedItem(key, "Name", "one two")), notes()); assertEquals(emptyList<String>(), copied())
        assertNotSame("The next new note is another one", key, ui { drafts.open(null).key }); assertEquals("one two", ui { drafts.open(key).body })
    }
    @Test fun aKilledProcessLosesNothing() {
        store(SavedItem("notes:a", "A", "saved", "alias"))
        val new = ui { drafts.open("notes:a").body = "typed"; drafts.open(null).run { body = "brand new"; key } }
        start()
        assertEquals("typed", ui { drafts.open("notes:a").body }); assertEquals("brand new", ui { drafts.open(new).body })
        settle()
        assertEquals(setOf(SavedItem("notes:a", "A", "typed", "alias"), SavedItem(new, "Untitled", "brand new")), notes().toSet()); assertEquals(emptyList<String>(), copied())
    }
    @Test fun anOlderCopyNeverReplacesANewerNote() {
        store(SavedItem("notes:a", "A", "saved"))
        ui { drafts.open("notes:a").body = "older" }
        // Saved by something else before the next start, such as a restored backup.
        ui { NoteStorage.write(palette, listOf(SavedItem("notes:a", "A", "newer"))) }
        start(); settle()
        assertEquals("newer", notes().single { it.id == "notes:a" }.body)
        assertEquals("A (recovered)" to "older", notes().single { it.id != "notes:a" }.run { title to body })
        start(); settle(); assertEquals("Recovered once", 2, notes().size)
    }
    @Test fun aFullDiskKeepsTheCopyAndSaysSo() {
        full = true
        val draft = ui { drafts.open(null).also { it.body = "kept" } }
        settle()
        assertEquals(NoteDrafts.NOT_STORED, ui { draft.problem }); assertEquals(1, copied().size)
        full = false; SystemClock.sleep(5200); settle()
        assertNull(ui { draft.problem }); assertEquals(emptyList<String>(), copied()); assertEquals("kept", notes().single().body)
    }
    /** The copy is small enough for the last free space, and all notes together are not. */
    @Test fun aKillOnAFullDiskDoesNotDoubleTheNote() {
        val old = SavedItem("notes:a", "A", "saved"); store(old); settle(); full = true
        val draft = ui { drafts.open("notes:a").also { it.body = "typed" } }; settle()
        assertEquals("typed", notes().single().body); assertEquals(NoteDrafts.NOT_STORED, ui { draft.problem })
        ui { draft.body = "typed more" }
        // What a new process finds on the disk.
        ui { NoteStorage.write(palette, listOf(old)) }; full = false; start(); settle()
        assertEquals(listOf(SavedItem("notes:a", "A", "typed more")), notes())
    }
    @Test fun theWindowComesBackToTheNoteStartedAfterADelete() {
        store(SavedItem("notes:a", "A", "saved")); ui { drafts.showInWindow("notes:a"); drafts.open("notes:a") }
        store()
        val key = ui { drafts.open(drafts.windowNote).run { body = "started here"; key } }; settle()
        assertEquals("After a rotation", key, ui { drafts.open(drafts.windowNote).key })
        // The deleted note is back. The window stays with the one being written.
        store(SavedItem("notes:a", "A", "saved"), *notes().toTypedArray())
        assertEquals("started here", ui { drafts.open(drafts.windowNote).body })
    }
    @Test fun unreadableNotesAreLeftAloneAndCopiesStay() {
        store(SavedItem("notes:a", "A", "saved")); ui { drafts.open("notes:a").body = "typed" }
        ui { PalettePreferences.write(palette, NoteStorage.KEY, "[{\"id\":") }
        start(); settle()
        assertEquals("[{\"id\":", palette.getString(NoteStorage.KEY, null)); assertEquals(listOf("body/notes:a"), copied())
        val draft = ui { drafts.open(null).also { it.body = "more" } }; settle()
        assertTrue(ui { draft.problem }!!.contains("can’t be read")); assertEquals("[{\"id\":", palette.getString(NoteStorage.KEY, null)); assertEquals(2, copied().size)
        ui { NoteStorage.write(palette, listOf(SavedItem("notes:a", "A", "saved"))); drafts.flush() }; settle()
        assertEquals(setOf("typed", "more"), notes().map { it.body }.toSet())
    }
    @Test fun nothingIsSavedDuringARestoreAndTheTextFollowsAfterwards() {
        store(SavedItem("notes:a", "A", "saved"), SavedItem("notes:b", "B", "kept"))
        val open = ui { drafts.open("notes:a") }
        val disk = CountDownLatch(1); gate = disk; full = true
        ui { CoroutineScope(Dispatchers.Main.immediate).launch { PalettePreferences.restore(palette, mapOf(NoteStorage.KEY to "[]")) }; drafts.notesChanged(); open.body = "typed" }
        try { settle(); assertEquals("The backup's notes are not mixed with the open one", emptyList<SavedItem>(), notes()) } finally { disk.countDown() }
        // The restore fails and puts the old notes back.
        SystemClock.sleep(300); full = false; settle()
        assertEquals(setOf("typed", "kept"), notes().map { it.body }.toSet())
    }
    @Test fun aDeletedNoteStaysDeletedUntilSomeoneTypesInIt() {
        store(SavedItem("notes:a", "A", "saved"))
        val open = ui { drafts.open("notes:a").also { it.body = "typed" } }
        store(); settle(); assertTrue(notes().isEmpty()); assertEquals(emptyList<String>(), copied())
        ui { open.body = "typed again" }; settle(); assertEquals("typed again", notes().single().body)
    }
    @Test fun aChangeElsewhereReachesACleanDraftOnly() {
        store(SavedItem("notes:a", "A", "one"), SavedItem("notes:b", "B", "one"))
        ui { drafts.open("notes:a"); drafts.open("notes:b").body = "typed" }
        store(SavedItem("notes:a", "A", "two"), SavedItem("notes:b", "B", "two"))
        assertEquals("two", ui { drafts.open("notes:a").body }); assertEquals("typed", ui { drafts.open("notes:b").body })
        settle(); assertEquals("typed", notes().single { it.id == "notes:b" }.body)
    }
    @Test fun aDraftOfTheEarlierFormatBecomesANote() {
        copies.edit().putString("title/new", "Old").putString("body/new", "draft").commit()
        start(); val end = SystemClock.uptimeMillis() + 5000
        do settle() while (notes().isEmpty() && SystemClock.uptimeMillis() < end)
        assertTrue(notes().single().id.startsWith("notes:")); assertEquals("draft", notes().single().body); assertEquals(emptyList<String>(), copied())
    }
    @Test fun undoIsSavedToo() {
        store(SavedItem("notes:a", "A", "one"))
        val draft = ui { drafts.open("notes:a").also { it.body = "" } }; settle(); assertEquals("", notes().single().body)
        ui { draft.undo() }; settle(); assertEquals("one", notes().single().body); assertTrue(ui { draft.canRedo })
    }
}
