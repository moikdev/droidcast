package dev.tinycast.android

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Debug
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.widget.ScrollView
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.UiDevice
import java.io.File
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Finding and replacing in a note, searching note text in the switcher, links in the text, and deleted notes. */
@RunWith(AndroidJUnit4::class)
class NoteFindDeviceTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val folder get() = File(context.filesDir, "deleted-notes")
    private val owned = "Find test"
    private val ctrl = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
    private val shift = KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
    private lateinit var main: ActivityScenario<MainActivity>
    private lateinit var store: PaletteStore

    @Before fun open() { main = ActivityScenario.launch(MainActivity::class.java); main.onActivity { store = it.store }; clean() }
    @After fun close() { clean(); main.close() }
    private fun clean() = ui {
        store.reset(); store.notes.filter { it.title.startsWith(owned) }.forEach { store.delete(it.id) }
        clearNoteDrafts(context); store.noteDrafts.showInWindow(NoteDrafts.NEW); store.noteDrafts.formats = true; folder.deleteRecursively()
        store.noteFind.query = androidx.compose.ui.text.input.TextFieldValue(); store.noteFind.replacement = ""; store.noteFind.replacing = false
    }
    private fun <T> ui(block: () -> T): T { var value: T? = null; instrumentation.runOnMainSync { value = block() }; compose.waitForIdle(); @Suppress("UNCHECKED_CAST") return value as T }
    private fun add(name: String, body: String) = ui { store.save("notes", "$owned $name", body) }
    private fun show(id: String) { main.onActivity { it.execute(store.command(id)!!) }; compose.waitForIdle() }
    private fun front(): Activity = ui { ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).single() }
    private fun field() = front().let { ui { it.noteField() as NoteField } }
    private fun text() = field().let { ui { it.text.toString() } }
    private fun selected() = field().let { ui { it.selectionStart to it.selectionEnd } }
    private fun exists(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    private fun click(tag: String) { compose.waitUntil(5000) { exists(tag) }; compose.onNodeWithTag(tag).performClick(); compose.waitForIdle() }
    /** Goes past the device's keyboard, as in NoteEditingDeviceTest. */
    private fun key(code: Int, meta: Int = 0) {
        val time = SystemClock.uptimeMillis(); val activity = front()
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) KeyEvent(time, time, action, code, 0, meta).let { ui { activity.currentFocus?.dispatchKeyEventPreIme(it) == true || activity.window.decorView.dispatchKeyEvent(it) } }
    }
    private fun count() = compose.onNodeWithTag("note-find-count").fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }
    private fun counts(expected: String) = try { compose.waitUntil(10000) { count() == expected } } catch (_: ComposeTimeoutException) { fail("Expected “$expected” but it says “${count()}”") }
    private fun find(query: String) { compose.waitUntil(5000) { exists("note-find-query") }; compose.onNodeWithTag("note-find-query").performTextReplacement(query) }
    private fun focused(tag: String) = compose.waitUntil(5000) { compose.onNodeWithTag(tag).fetchSemanticsNode().config.getOrNull(SemanticsProperties.Focused) == true }
    private fun onScreen() = field().let { ui { val scroll = it.parent as ScrollView
        val top = it.totalPaddingTop + it.layout.getLineTop(it.layout.getLineForOffset(it.selectionStart)); val bottom = it.totalPaddingTop + it.layout.getLineBottom(it.layout.getLineForOffset(it.selectionEnd))
        top >= scroll.scrollY && bottom <= scroll.scrollY + scroll.height } }

    @Test fun findMovesThroughALongNoteAndClosesBeforeIt() {
        val body = (1..400).joinToString("\n") { if (it % 100 == 0) "Needle in line $it" else if (it % 3 == 0) "# Heading $it" else "Line $it with **bold**" }
        val at = Regex("Needle").findAll(body).map { it.range.first to it.range.last + 1 }.toList()
        show(add("long", body))
        field().let { ui { it.setSelection(0) } }
        key(KeyEvent.KEYCODE_F, ctrl); focused("note-find-query"); assertEquals("", count())
        find("nEEdle"); counts("1 of 4"); assertEquals(at[0], selected()); compose.waitUntil(5000) { onScreen() }
        focused("note-find-query")
        key(KeyEvent.KEYCODE_ENTER); counts("2 of 4"); assertEquals(at[1], selected()); compose.waitUntil(5000) { onScreen() }
        key(KeyEvent.KEYCODE_G, ctrl); counts("3 of 4"); click("note-find-next"); counts("4 of 4"); compose.waitUntil(5000) { onScreen() }
        click("note-find-next"); counts("1 of 4"); click("note-find-previous"); counts("4 of 4"); assertEquals(at[3], selected())
        key(KeyEvent.KEYCODE_ENTER, shift); counts("3 of 4"); key(KeyEvent.KEYCODE_G, ctrl or shift); counts("2 of 4"); compose.waitUntil(5000) { onScreen() }
        marked(at[1].first, true)
        for (tag in listOf("note-find-query", "note-find-next", "note-find-previous", "note-find-replace-toggle", "note-find-close")) compose.onNodeWithTag(tag).assertHeightIsAtLeast(48.dp)
        // Rotation keeps the bar and the place.
        main.recreate(); main.onActivity { store = it.store }; compose.waitForIdle()
        counts("2 of 4"); assertEquals(at[1], selected()); compose.waitUntil(5000) { onScreen() }
        find("absent"); counts("No matches"); compose.onNodeWithTag("note-find-next").assertIsNotEnabled(); assertEquals(at[1], selected())
        key(KeyEvent.KEYCODE_ESCAPE)
        assertFalse(exists("note-find")); assertEquals("note", store.dialog); assertEquals(at[1], selected())
        assertTrue("The text has the focus again", field().let { ui { it.isFocused } })
        marked(at[1].first, false)
        // The bar remembers what was looked for, and does not move before someone asks.
        field().let { ui { it.setSelection(0) } }; click("note-menu"); click("note-find-open"); focused("note-find-query"); counts("No matches")
        find("needle"); counts("1 of 4")
        // The first press can belong to the keyboard. Android 8 reports a hidden keyboard as shown and spends a second one.
        repeat(if (android.os.Build.VERSION.SDK_INT < 30) 3 else 2) { if (exists("note-find")) { device.pressBack(); SystemClock.sleep(600); compose.waitForIdle() } }
        assertFalse(exists("note-find")); assertEquals("note", store.dialog)
        key(KeyEvent.KEYCODE_ESCAPE); assertNull(store.dialog); assertEquals(body, store.notes.first().body)
    }
    /** Looks at the pixels, because the marks are drawn and not part of the text. */
    private fun marked(at: Int, expected: Boolean) = field().let { field -> ui {
        val top = field.totalPaddingTop + field.layout.getLineTop(field.layout.getLineForOffset(at))
        val shot = Bitmap.createBitmap(field.width, 40, Bitmap.Config.ARGB_8888)
        field.draw(Canvas(shot).apply { translate(0f, -top.toFloat()) })
        val left = (field.totalPaddingLeft + field.layout.getPrimaryHorizontal(at)).toInt()
        // Some of these belong to the letters.
        val orange = (0 until 40).sumOf { y -> (left until left + 40).count { x -> shot.getPixel(x, y).let { android.graphics.Color.alpha(it) > 0 && android.graphics.Color.red(it) > android.graphics.Color.blue(it) + 40 } } }
        assertEquals("$orange of 1600", expected, orange > 400)
    } }

    @Test fun matchesFollowTypingAndUndo() {
        show(add("typing", "one two one")); key(KeyEvent.KEYCODE_F, ctrl); find("one"); counts("1 of 2")
        val field = field()
        ui { field.requestFocus(); field.setSelection(0); field.text.insert(0, "one ") }
        counts("3 found"); assertEquals("one one two one", text())
        key(KeyEvent.KEYCODE_G, ctrl); counts("2 of 3"); assertEquals(4 to 7, selected())
        ui { field.undo() }; counts("2 found"); assertEquals("one two one", text())
        ui { field.text.replace(0, field.length(), "") }; counts("No matches")
        click("note-preview"); assertFalse("The preview has no find bar", exists("note-find"))
        key(KeyEvent.KEYCODE_F, ctrl); compose.waitUntil(5000) { exists("note-find") && exists("editor-body") }; focused("note-find-query")
    }

    @Test fun replaceGoesOnToTheNextAndReplaceAllIsOneUndoStep() {
        val id = add("replace", "cat dog cat\ncat"); show(id)
        field().let { ui { it.setSelection(0) } }; key(KeyEvent.KEYCODE_F, ctrl); find("cat"); counts("1 of 3")
        click("note-find-replace-toggle"); compose.onNodeWithTag("note-find-replacement").performTextReplacement("catfish")
        compose.onNodeWithTag("note-find-replacement").performClick(); focused("note-find-replacement")
        key(KeyEvent.KEYCODE_ENTER); compose.waitUntil(5000) { text() == "catfish dog cat\ncat" }; counts("2 of 3"); assertEquals(12 to 15, selected())
        click("note-find-replace"); compose.waitUntil(5000) { text() == "catfish dog catfish\ncat" }; counts("3 of 3")
        click("note-find-replace-all"); counts("3 replaced"); assertEquals("catfishfish dog catfishfish\ncatfish", text())
        field().let { ui { it.undo() } }; assertEquals("catfish dog catfish\ncat", text()); compose.waitUntil(5000) { count()?.contains("replaced") == false }
        field().let { ui { it.undo() } }; assertEquals("catfish dog cat\ncat", text())
        compose.waitUntil(5000) { store.notes.single { it.id == id }.body == "catfish dog cat\ncat" }
        field().let { ui { it.setText("a".repeat(NoteRules.MAX_BODY)) } }; find("a"); counts("1 of 131,072"); click("note-find-replace-all")
        compose.waitUntil(10000) { store.message?.startsWith("Nothing was replaced.") == true }; assertEquals("a".repeat(NoteRules.MAX_BODY), text())
    }

    @Test fun findGoesOnFromTheCursorOfItsOwnWindow() {
        show(add("windows", "one two one two one")); key(KeyEvent.KEYCODE_F, ctrl); find("one"); counts("1 of 3")
        val activity = front()
        val other = ui { NoteField(activity, store.noteDrafts.open(store.editing!!.id), true).also { activity.addContentView(it, android.view.ViewGroup.LayoutParams(200, 200)) } }
        try {
            ui { other.setSelection(other.length()) }; click("note-find-next"); counts("2 of 3"); assertEquals(8 to 11, selected())
            ui { other.setSelection(0) }; click("note-find-replace-toggle"); compose.onNodeWithTag("note-find-replacement").performTextReplacement("1"); click("note-find-replace")
            assertEquals("one two 1 two one", text()); counts("2 of 2")
        } finally { ui { (other.parent as android.view.ViewGroup).removeView(other) } }
    }

    @Test fun theLargestNoteStaysQuickWhileFinding() {
        fun cpu(): Long { var time = 0L; instrumentation.runOnMainSync { time = Debug.threadCpuTimeNanos() }; return time / 1_000_000 }
        val line = "- [ ] Line with **bold** text and https://example.com/path\n"
        show(add("large", line.repeat(NoteRules.MAX_BODY / line.length - 1)))
        key(KeyEvent.KEYCODE_F, ctrl); find("zzz"); counts("No matches")
        val times = LinkedHashMap<String, Long>()
        fun time(name: String, step: () -> Unit) { times[name] = (1..3).minOf { val start = cpu(); step(); compose.waitForIdle(); SystemClock.sleep(150); compose.waitForIdle(); cpu() - start } }
        // The shortest search has the most matches.
        time("query") { ui { store.noteFind.query = androidx.compose.ui.text.input.TextFieldValue(if (store.noteFind.query.text == "e") "t" else "e") } }
        time("next") { ui { store.noteFind.step(store.noteDrafts.open(store.editing!!.id)) } }
        time("previous") { ui { store.noteFind.step(store.noteDrafts.open(store.editing!!.id), back = true) } }
        val field = field()
        ui { field.requestFocus(); field.setSelection(field.length() / 2) }
        time("typing") { repeat(5) { ui { field.text.insert(field.selectionStart, "e") } } }
        find("with"); click("note-find-replace-toggle"); compose.waitUntil(10000) { count()?.endsWith("of 2,220") == true || count() == "2,220 found" }
        time("replace all") { val before = field.text.toString(); ui { store.noteFind.replacement = if ("WITH" in before) "with" else "WITH" }; click("note-find-replace-all"); counts("2,220 replaced"); assertNotEquals(before, text()) }
        println("NOTE_PERF find $times")
        assertTrue("$times", times["query"]!! < 250 && times["next"]!! < 250 && times["typing"]!! / 5 < 100)
    }

    @Test fun theWindowFindsTextInTheNoteAndInOtherNotes() {
        val first = add("plain", "nothing here"); val second = add("packing", "bring the crème brûlée torch"); val named = add("torch", "x")
        ui { NoteDrafts.get(context).showInWindow(first) }
        main.close()
        ActivityScenario.launch(NoteActivity::class.java).use { window ->
            window.onActivity { store = it.store }; compose.waitForIdle()
            key(KeyEvent.KEYCODE_F, ctrl); focused("note-find-query"); find("here"); counts("1 of 1"); assertEquals(8 to 12, selected())
            key(KeyEvent.KEYCODE_ESCAPE); assertFalse(exists("note-find")); assertTrue(exists("note-window"))
            key(KeyEvent.KEYCODE_F, ctrl); compose.waitUntil(5000) { exists("note-find") }
            key(KeyEvent.KEYCODE_P, ctrl); compose.waitUntil(5000) { exists("inline-menu-search") }
            compose.onNodeWithTag("inline-menu-search").performTextReplacement("torch")
            compose.waitUntil(5000) { exists("switch-$second") }
            val places = listOf(named, second).map { compose.onNodeWithTag("switch-$it").fetchSemanticsNode().boundsInRoot.top }
            assertTrue("A title comes before a text", places[0] < places[1]); assertFalse(exists("switch-$first"))
            compose.onNodeWithTag("inline-menu-search").performTextReplacement("BRULEE bring"); compose.waitUntil(5000) { exists("switch-$second") && !exists("switch-$named") }
            compose.onNodeWithTag("inline-menu-search").performTextReplacement("no such words"); compose.waitUntil(5000) { compose.onAllNodesWithText("No matching notes").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("inline-menu-search").performTextReplacement("brulee"); click("switch-$second")
            assertEquals("bring the crème brûlée torch", text()); assertFalse("Another note starts without the bar", exists("note-find"))
        }
        main = ActivityScenario.launch(MainActivity::class.java); main.onActivity { store = it.store }
    }

    @Test fun aTapOnALinkOpensItUnlessTheCursorIsInItsLine() {
        val monitor = instrumentation.addMonitor(IntentFilter(Intent.ACTION_VIEW).apply { addDataScheme("https") }, Instrumentation.ActivityResult(Activity.RESULT_OK, null), true)
        try {
            show(add("links", "first line\nsee [the site](https://example.com/a)\nand https://example.com/b now\n[bad](javascript:alert)"))
            val field = field()
            fun tap(word: String, hold: Long = 20, drag: Float = 0f) { ui {
                val at = field.text.indexOf(word) + word.length / 2
                val x = field.totalPaddingLeft + field.layout.getPrimaryHorizontal(at); val y = field.totalPaddingTop + field.layout.run { getLineForOffset(at).let { (getLineTop(it) + getLineBottom(it)) / 2f } }
                val time = SystemClock.uptimeMillis()
                for ((action, dx) in listOf(MotionEvent.ACTION_DOWN to 0f, MotionEvent.ACTION_UP to drag)) MotionEvent.obtain(time, time + if (action == MotionEvent.ACTION_DOWN) 0 else hold, action, x + dx, y, 0).let { field.dispatchTouchEvent(it); it.recycle() }
            }; SystemClock.sleep(350) }
            ui { field.requestFocus(); field.setSelection(3) }
            tap("the site", hold = 2000); tap("the site", drag = 300f); assertEquals("Holding and dragging open nothing", 0, monitor.hits)
            ui { field.setSelection(3) }
            tap("the site"); assertEquals(1, monitor.hits); assertEquals("The cursor stays", 3 to 3, selected())
            tap("example.com/b"); assertEquals(2, monitor.hits)
            tap("example.com/a"); assertEquals("The address of a named link is text", 2, monitor.hits)
            tap("the site"); assertEquals("The cursor is in this line now", 2, monitor.hits)
            tap("bad"); assertEquals(2, monitor.hits)
        } finally { instrumentation.removeMonitor(monitor) }
    }

    private fun rows() = store.deletedNotes.rows
    private fun trash() { main.onActivity { it.execute(Command("deleted-notes", "", "")) }; compose.waitForIdle(); compose.waitUntil(5000) { rows() != null } }
    private fun deleteInTheApp(id: String) {
        ui { store.actionCommand = store.command(id); store.dialog = "delete" }
        compose.onNodeWithText("Its text stays on this device for 30 days", substring = true).assertExists()
        click("confirm-delete"); compose.waitUntil(5000) { store.notes.none { it.id == id } }
    }

    @Test fun aDeletedNoteIsKeptApartAndComesBackWithItsPinAliasAndShortcut() {
        val id = add("deleted", "secret pangolin"); val chord = KeyChord(KeyEvent.KEYCODE_F7, ShortcutRules.CTRL or ShortcutRules.ALT)
        ui { store.togglePin(id); store.setAlias(id, "findtest"); store.setShortcut(id, chord) }
        show(id); field().let { ui { it.append(" typed last") } }; key(KeyEvent.KEYCODE_ESCAPE)
        deleteInTheApp(id)
        assertFalse(id in store.pins || id in store.aliases || id in store.shortcutConfiguration.bindings)
        ui { store.search("pangolin") }; assertTrue(store.results().none { it.id == id || "pangolin" in it.keywords })
        assertFalse(BackupCodec.encode(store.backupSnapshot(), BackupCategory.entries.toSet()).contains("pangolin"))
        assertTrue("Unsaved copies are gone too", context.getSharedPreferences("note-drafts", 0).all.values.none { "pangolin" in "$it" })
        trash()
        compose.onNodeWithTag("deleted-notes-about").assertTextContains("30 days", substring = true)
        compose.onNodeWithTag("deleted-note-0").assertTextContains("$owned deleted").assertTextContains("secret pangolin typed last").assertHeightIsAtLeast(48.dp)
        key(KeyEvent.KEYCODE_ENTER)
        compose.waitUntil(5000) { store.message == "Note restored" }
        assertEquals("secret pangolin typed last", store.notes.single { it.id == id }.body)
        assertTrue(id in store.pins); assertEquals("findtest", store.aliases[id]); assertEquals(chord, store.shortcutConfiguration.bindings[id])
        assertEquals(0, folder.list()!!.size)
        // Someone else took the alias meanwhile.
        ui { store.message = null; store.setShortcut(id, null) }; deleteInTheApp(id); val other = add("other", "x"); ui { store.setAlias(other, "findtest"); store.message = null }
        trash(); click("deleted-note-0"); click("deleted-note-restore")
        compose.waitUntil(5000) { store.message == "Note restored without its alias, which something else uses now." }
        assertEquals("findtest", store.aliases[other]); assertTrue(store.aliases[id].isNullOrEmpty())
    }

    @Test fun erasingLeavesNoCopy() {
        val ids = listOf("one", "two", "three").map { add(it, "quokka $it") }
        ids.forEach(::deleteInTheApp); trash()
        assertEquals(3, rows()!!.size)
        key(KeyEvent.KEYCODE_DPAD_DOWN); compose.onNodeWithTag("deleted-note-1").assertIsSelected()
        click("deleted-note-1"); click("deleted-note-erase"); click("deleted-note-confirm-erase")
        compose.waitUntil(5000) { rows()!!.size == 2 }; assertEquals(listOf("$owned three", "$owned one"), rows()!!.map { it.title })
        // Leaving the question erases nothing.
        click("deleted-note-actions"); click("deleted-note-erase-all"); key(KeyEvent.KEYCODE_ESCAPE); compose.waitUntil(5000) { exists("deleted-notes") }; assertEquals(2, folder.list()!!.size)
        click("deleted-note-actions"); click("deleted-note-erase-all"); click("deleted-note-confirm-erase")
        compose.waitUntil(5000) { exists("deleted-notes-empty") }
        // What is still being written to the disk replaces the old file.
        ui { context.getSharedPreferences("palette", 0).edit().commit(); context.getSharedPreferences("note-drafts", 0).edit().commit() }
        val left = context.dataDir.walk().filter { it.isFile && it.length() < 20_000_000 }.filter { "quokka" in it.readText(Charsets.ISO_8859_1) }.toList()
        assertTrue("$left", left.isEmpty())
        key(KeyEvent.KEYCODE_ESCAPE); assertNull(store.dialog)
    }

    @Test fun aTextThatWasTooLongToSaveComesBackUnsaved() {
        val id = add("too long", "short"); val full = "x" + "🌱".repeat(NoteRules.MAX_BODY / 2) + " the end"
        ui { store.noteDrafts.open(id).body = full }
        deleteInTheApp(id); trash(); key(KeyEvent.KEYCODE_ENTER); compose.waitUntil(5000) { store.message == "Note restored" }
        assertEquals(full, ui { store.noteDrafts.flush(); store.noteDrafts.latest(id)!!.body }); assertNotNull(ui { store.noteDrafts.open(id).problem })
        assertEquals("x" + "🌱".repeat(NoteRules.MAX_BODY / 2 - 1), store.notes.single { it.id == id }.body)
        // The backup can be read again.
        val backup = BackupCodec.decode(BackupCodec.encode(store.backupSnapshot(), BackupCategory.entries.toSet()))
        assertTrue(backup.data.notes.any { it.id == id })
    }

    @Test fun aNoteThatIsBackAlreadyIsNotReplaced() {
        val id = add("back", "deleted text"); deleteInTheApp(id)
        ui { store.addNotes(listOf(SavedItem(id, "$owned back", "newer text"))) }
        trash(); key(KeyEvent.KEYCODE_ENTER); compose.waitUntil(5000) { store.message == "Note restored" }
        assertEquals("newer text", store.notes.single { it.id == id }.body); assertEquals(1, store.notes.count { it.body == "deleted text" && it.id != id })
        // A copy that cannot be stored must not cost the note.
        folder.deleteRecursively(); folder.writeText("in the way")
        try {
            ui { store.message = null; store.deletedNotes.delete(id) }
            compose.waitUntil(5000) { store.message?.startsWith("The note was not deleted") == true }; assertTrue(store.notes.any { it.id == id })
        } finally { folder.delete() }
    }
}
