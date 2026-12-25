package dev.tinycast.android

import android.app.Activity
import android.app.Instrumentation
import android.content.ContentValues
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Debug
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import android.view.KeyEvent
import android.widget.EditText
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.zip.ZipInputStream
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class NoteDeviceTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val drafts get() = context.getSharedPreferences("note-drafts", 0)
    private val owned = "Note test"
    private val files = ArrayList<Uri>()
    private val downloads get() = if (Build.VERSION.SDK_INT >= 29) MediaStore.Downloads.EXTERNAL_CONTENT_URI else Uri.parse("content://dev.tinycast.android.test.filefixture")
    private lateinit var main: ActivityScenario<MainActivity>
    private lateinit var store: PaletteStore

    @Before fun open() {
        main = ActivityScenario.launch(MainActivity::class.java)
        main.onActivity { store = it.store }
        clean()
    }
    @After fun close() {
        clean(); files.forEach { context.contentResolver.delete(it, null, null) }
        main.close()
    }
    private fun clean() = ui {
        store.reset()
        store.notes.filter { it.title.startsWith(owned) || it.title.startsWith("Imported") || NoteTitles.isUnnamed(it.title) }.forEach { store.delete(it.id) }
        clearNoteDrafts(context); store.noteDrafts.showInWindow(NoteDrafts.NEW); store.noteDrafts.formats = true; store.noteDrafts.formattingBar = true
    }
    private fun ui(block: () -> Unit) { instrumentation.runOnMainSync(block); compose.waitForIdle() }
    private fun add(name: String, body: String): String { var id = ""; ui { id = store.save("notes", "$owned $name", body) }; return id }
    private fun show(id: String?) = main.onActivity { it.execute(id?.let { key -> store.command(key)!! } ?: Command("new-note", "", "")) }.also { compose.waitForIdle() }
    private fun body(id: String) = store.notes.single { it.id == id }.body
    /** The field of the front Activity. The palette and the note window use the same one. */
    private fun field(): EditText { var field: EditText? = null; ui { field = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).single().noteField() }; return field!! }
    private fun shown() = field().text.toString()
    private fun type(text: String) = field().let { ui { it.setText(text) } }
    private fun saved(id: String, body: String) { compose.waitUntil(5000) { store.notes.any { it.id == id && it.body == body } } }
    /** Waits for the target first, because a menu can take a while to open on a busy device. */
    private fun click(tag: String) {
        compose.waitUntil(5000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag(tag).performClick(); compose.waitForIdle()
    }
    /** Waits until the key has been handled, also while a keyboard is shown. */
    private fun press(code: Int, meta: Int = 0) {
        val time = SystemClock.uptimeMillis()
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) instrumentation.sendKeySync(KeyEvent(time, time, action, code, 0, meta))
        compose.waitForIdle()
    }
    private fun preview() {
        click("note-preview")
        compose.waitUntil(5000) { compose.onAllNodesWithTag("note-preview-rows").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun writtenThenPreviewedTickedAndSaved() {
        show(null)
        compose.onNodeWithTag("editor-title").performTextReplacement("$owned list")
        type("# Shopping\n\n- [ ] Milk\n- [x] Bread\n\n<b>raw</b>\n\n| A | B |\n|---|---|\n| 1 | 2 |")
        preview()
        compose.onNodeWithText("Shopping").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        compose.onNodeWithText("<b>raw</b>").assertExists()
        val tasks = compose.onAllNodesWithTag("note-task")
        tasks[0].assertTextContains("Milk").assertIsOff().assertHeightIsAtLeast(androidx.compose.ui.unit.Dp(48f)).performClick().assertIsOn()
        tasks[1].performClick().assertIsOff()
        click("inline-back")
        val saved = store.notes.single { it.title == "$owned list" }
        assertTrue(saved.body.contains("- [x] Milk\n- [ ] Bread"))
        ui { store.search("#Bread") }
        assertEquals(saved.id, store.results().first { it.kind == Kind.NOTE }.id)
        assertTrue(BackupCodec.decode(BackupCodec.encode(store.backupSnapshot(), setOf(BackupCategory.NOTES))).data.notes.contains(saved))
    }

    @Test fun aNoteSavesItselfAndEveryNoteKeepsItsOwnText() {
        val first = add("first", "first saved"); val second = add("second", "second saved")
        show(first)
        type("first changed"); saved(first, "first changed")
        main.recreate(); main.onActivity { store = it.store }; compose.waitForIdle()
        assertEquals("first changed", shown())
        (field() as NoteField).let { ui { it.undo() } }
        saved(first, "first saved")
        click("inline-back")
        show(second); assertEquals("second saved", shown())
        click("inline-back")
        val count = store.notes.size
        show(null); assertEquals("", shown())
        click("inline-back"); assertEquals("An empty note is not saved", count, store.notes.size)
        show(null); type("- [ ] $owned new\nmore")
        // Summoning the palette again resets it, as pressing Home and the launcher icon does.
        ui { store.reset() }
        compose.waitUntil(5000) { store.notes.size == count + 1 }
        val added = store.notes.first()
        assertTrue(added.title, NoteTitles.isUnnamed(added.title)); assertEquals("$owned new", store.command(added.id)!!.title)
        show(null); assertEquals("", shown())
        click("inline-back"); show(second); type("unsaved")
        ui { store.reset(); store.delete(second); store.delete(added.id) }
        assertTrue(drafts.all.keys.none { it.contains(second) })
        SystemClock.sleep(600); compose.waitForIdle()
        assertTrue("A deleted note stays deleted", store.notes.none { it.id == second })
    }

    @Test fun aRestoredNoteReplacesTheTextAnEditorAlreadyRead() {
        org.junit.Assume.assumeTrue(android.os.Build.VERSION.SDK_INT >= 29)
        val opened = add("opened", "before"); val edited = add("edited", "before")
        show(opened); assertEquals("before", shown()); click("inline-back")
        show(edited); type("typed"); click("inline-back"); assertEquals("typed", body(edited))
        val restored = store.backupSnapshot().let { data -> data.copy(notes = data.notes.map { if (it.id == opened || it.id == edited) it.copy(body = "restored") else it }) }
        val file = context.contentResolver.insert(downloads, ContentValues().apply { put(MediaStore.Downloads.DISPLAY_NAME, "Imported ${SystemClock.elapsedRealtime()}.json") })!!.also { files += it }
        context.contentResolver.openOutputStream(file)!!.use { it.write(BackupCodec.encode(restored, setOf(BackupCategory.NOTES)).toByteArray()) }
        ui { store.readBackup(file) }
        compose.waitUntil(10000) { store.dialog == "backup-preview" }
        ui { store.restorePolicy = RestorePolicy.REPLACE; store.applyBackup() }
        compose.waitUntil(10000) { !store.backupBusy }
        ui { store.reset() }
        assertEquals("restored", body(opened))
        show(opened); assertEquals("restored", shown()); click("inline-back")
        show(edited); assertEquals("restored", shown())
        press(KeyEvent.KEYCODE_Z, KeyEvent.META_CTRL_ON); assertEquals("Undo must not mix in text from before the restore", "restored", shown())
    }

    @Test fun aNewNoteStartedInTheSameTurnAcceptsText() {
        show(null)
        compose.onNodeWithTag("editor-title").performTextReplacement("$owned first")
        val leave = compose.onNodeWithTag("inline-back").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        main.onActivity { leave(); it.execute(Command("new-note", "", "")) }; compose.waitForIdle()
        compose.onNodeWithTag("editor-title").performTextReplacement("$owned second"); type("kept typing"); click("inline-back")
        assertEquals("", store.notes.single { it.title == "$owned first" }.body); assertEquals("kept typing", store.notes.single { it.title == "$owned second" }.body)
    }

    @Test fun hostileLongNotesCanStillBePreviewed() {
        val max = NoteRules.MAX_BODY
        mapOf("heading" to "# " + "h ".repeat(max / 2 - 1), "cell" to "|a|b|c|d|e|f|\n|-|-|-|-|-|-|\n|" + "c ".repeat(max / 2 - 40) + "|x|",
            "code" to "```\n" + ("y".repeat(3999) + "\n").repeat(32), "columns" to "|a".repeat(1300) + "|\n" + "|-".repeat(1300) + "|\n|b|",
            "brackets" to "https://x" + ")".repeat(max - 9)).forEach { (name, text) ->
            show(add(name, text))
            val start = SystemClock.elapsedRealtime()
            preview()
            println("NOTE_PERF hostile $name=${SystemClock.elapsedRealtime() - start}")
            compose.onNodeWithTag("note-preview-rows").performScrollToIndex(NoteMarkdown.parse(text).rows.lastIndex); compose.waitForIdle()
            click("note-preview"); click("inline-back")
        }
    }

    @Test fun aLongNoteStaysOutOfTheSavedState() {
        show(add("state", "word ".repeat(20_000)))
        val field = field(); ui { field.append("typed") }
        val state = android.os.Bundle()
        main.onActivity { instrumentation.callActivityOnSaveInstanceState(it, state) }
        val parcel = android.os.Parcel.obtain()
        try { parcel.writeBundle(state); assertTrue("${parcel.dataSize()} bytes", parcel.dataSize() < 50_000) } finally { parcel.recycle() }
        main.recreate()
        assertTrue(field().text.endsWith("typed"))
    }

    @Test fun linksOpenOnlyAfterATapAndOnlyForSafeSchemes() {
        val filter = IntentFilter(Intent.ACTION_VIEW).apply { listOf("https", "javascript", "file", "intent", "content").forEach(::addDataScheme) }
        val monitor = instrumentation.addMonitor(filter, Instrumentation.ActivityResult(Activity.RESULT_OK, null), true)
        try {
            val id = add("links", "[Site](https://example.com/a)\n\n[Script](javascript:alert(1))\n\n[Local](file:///sdcard/x)\n\n[Intent](intent://x#Intent;end)\n\n![Pic](https://example.com/p.png)")
            show(id); preview()
            assertEquals("Showing a note opens nothing", 0, monitor.hits)
            fun tap(label: String) { compose.onNodeWithText(label).performTouchInput { click(Offset(12f, height / 2f)) }; compose.waitForIdle() }
            for (label in listOf("Script", "Local", "Intent")) {
                ui { store.message = null }
                tap(label); assertEquals(label, "Droidcast can’t open this kind of link.", store.message)
            }
            assertEquals(0, monitor.hits)
            tap("Site"); assertEquals(1, monitor.hits)
            tap("Image: Pic"); assertEquals(2, monitor.hits)
        } finally { instrumentation.removeMonitor(monitor) }
    }
    @Test fun filesRoundTripThroughAProviderAndProblemsAreExplained() {
        // Older versions have no Downloads collection to put the test files in.
        org.junit.Assume.assumeTrue(android.os.Build.VERSION.SDK_INT >= 29)
        val existing = add("kept", "kept")
        fun file(name: String, bytes: ByteArray?): Uri = context.contentResolver.insert(downloads,
            ContentValues().apply { put(MediaStore.Downloads.DISPLAY_NAME, name); put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream") })!!
            .also { uri -> files += uri; if (bytes != null) context.contentResolver.openOutputStream(uri)!!.use { it.write(bytes) } }
        val stamp = SystemClock.elapsedRealtime()
        val good = file("Imported $stamp.md", "# Hé 🌱\r\nline".toByteArray())
        val latin = file("Imported latin $stamp.txt", "café".toByteArray(Charsets.ISO_8859_1))
        val image = file("Imported $stamp.png", byteArrayOf(1, 2, 3))
        ui { store.noteTransfer.import(listOf(good, latin, image)) }
        compose.waitUntil(10000) { store.dialog == "note-import" }
        compose.onAllNodesWithTag("note-import-problem").assertCountEquals(2)
        compose.onNodeWithText("This file isn't UTF-8 text.", substring = true).assertIsDisplayed()
        click("note-import-done")
        val imported = store.notes.single { it.title == "Imported $stamp" }
        assertEquals("# Hé 🌱\nline", imported.body)
        ui { store.noteTransfer.import(listOf(good)) }
        compose.waitUntil(10000) { store.category == "Notes" }
        assertEquals(1, store.notes.count { it.title.startsWith("Imported") })

        val target = file("Imported export $stamp.md", null)
        ui { store.noteTransfer.exportNote(imported.id, target) }
        compose.waitUntil(10000) { store.message == "Note exported" }
        assertEquals(imported.body, context.contentResolver.openInputStream(target)!!.use { it.readBytes() }.toString(Charsets.UTF_8))
        val zip = file("Imported export $stamp.zip", null)
        ui { store.message = null; store.noteTransfer.exportAll(zip) }
        compose.waitUntil(10000) { store.message?.endsWith("exported") == true }
        val names = ArrayList<String>()
        ZipInputStream(context.contentResolver.openInputStream(zip)!!).use { while (true) names += (it.nextEntry ?: break).name }
        assertEquals(store.notes.size, names.size)
        assertTrue(names.toString(), names.containsAll(listOf("Imported $stamp.md", "$owned kept.md")))
        ui { store.message = null; store.noteTransfer.exportNote(existing, Uri.parse("content://dev.droidcast.missing/x")) }
        compose.waitUntil(10000) { store.message?.startsWith("The file could not be written") == true }
    }

    @Test fun aStalledFileIsSkippedAndTheOthersArrive() {
        val stamp = SystemClock.elapsedRealtime()
        val good = context.contentResolver.insert(downloads, ContentValues().apply { put(MediaStore.Downloads.DISPLAY_NAME, "Imported good $stamp.md") })!!.also { files += it }
        context.contentResolver.openOutputStream(good)!!.use { it.write("here".toByteArray()) }
        ui {
            store.noteTransfer.readTimeoutMillis = 1_000
            store.noteTransfer.import(listOf(Uri.parse("content://dev.tinycast.android.test.filefixture/stall.md"), good))
        }
        compose.waitUntil(10_000) { store.dialog == "note-import" }
        compose.onNodeWithTag("note-import-problem").assertTextContains("stall.md").assertTextContains("The storage provider took too long. Try again.")
        assertEquals("here", store.notes.single { it.title == "Imported good $stamp" }.body)
        // Android would stop Droidcast together with the other app while the file is still open.
        compose.waitUntil(5_000) { context.contentResolver.update(Uri.parse("content://dev.tinycast.android.test.filefixture/stall.md"), ContentValues(), null, null) == 1 }
    }

    @Test fun keysPreviewAndLeaveAndTextNotSavedYetIsExported() {
        val id = add("keys", "saved")
        show(id); type("typed"); saved(id, "typed")
        field().let { ui { it.requestFocus() } }
        fun previewed() = compose.waitUntil(5000) { compose.onAllNodesWithTag("note-preview-rows").fetchSemanticsNodes().isNotEmpty() }
        press(KeyEvent.KEYCODE_E, KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON); previewed()
        // The preview has no text field, and the keys still reach the note.
        press(KeyEvent.KEYCODE_E, KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON)
        assertEquals("typed", shown())
        press(KeyEvent.KEYCODE_E, KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON); previewed()
        press(KeyEvent.KEYCODE_ESCAPE)
        assertNull(store.dialog); assertEquals("typed", body(id))
        val target = context.contentResolver.insert(downloads, ContentValues().apply { put(MediaStore.Downloads.DISPLAY_NAME, "Imported keys ${SystemClock.elapsedRealtime()}.md") })!!.also { files += it }
        ui { store.message = null; store.noteDrafts.open(id).body = "typed last"; store.noteTransfer.exportNote(id, target) }
        compose.waitUntil(10000) { store.message == "Note exported" }
        assertEquals("typed last", context.contentResolver.openInputStream(target)!!.use { it.readBytes() }.toString(Charsets.UTF_8))
        show(null); click("note-preview")
        compose.waitUntil(5000) { compose.onAllNodesWithTag("note-preview-empty").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("note-preview-empty").assertTextEquals("Nothing to preview yet.")
        click("inline-back"); show(null)
        assertEquals("An empty note opens for writing again", "", shown())
        // Opening the draft again would end the preview, so the test keeps it.
        lateinit var empty: NoteDraft; ui { empty = store.noteDrafts.open(null) }; click("note-preview")
        compose.waitUntil(5000) { compose.onAllNodesWithTag("note-preview-empty").fetchSemanticsNodes().isNotEmpty() }
        ui { empty.body = "x".repeat(NoteRules.MAX_BODY + 1) }
        compose.waitUntil(5000) { compose.onAllNodesWithText("This note is too long to preview. You can still edit it.").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun theNoteWindowSharesTheTextAndKeepsNotesApart() {
        val first = add("window first", "first saved"); val second = add("window second", "second saved")
        show(first)
        type("typed in the palette")
        main.close()
        ui { NoteDrafts.get(context).showInWindow(first) }
        ActivityScenario.launch(NoteActivity::class.java).use { window ->
            window.onActivity { store = it.store }
            compose.onNodeWithTag("note-window").assertExists()
            assertEquals("typed in the palette", shown())
            click("note-menu"); click("note-switch"); click("switch-$second")
            assertEquals("second saved", shown())
            press(KeyEvent.KEYCODE_Z, KeyEvent.META_CTRL_ON)
            assertEquals("Undo must not bring back another note", "second saved", shown())
            press(KeyEvent.KEYCODE_N, KeyEvent.META_CTRL_ON)
            compose.onNodeWithTag("editor-title").performTextReplacement("$owned window new")
            type("written here")
            window.recreate(); window.onActivity { store = it.store }; compose.waitForIdle()
            assertEquals("written here", shown())
            field().let { ui { it.requestFocus(); it.setSelection(12) } }
            press(KeyEvent.KEYCODE_S, KeyEvent.META_CTRL_ON)
            val added = store.notes.single { it.title == "$owned window new" }
            assertEquals("written here", added.body)
            // The window stays open on the note it just created, with the cursor where it was.
            press(KeyEvent.KEYCODE_1)
            // The device's keyboard hands the character over a little later.
            compose.waitUntil(5000) { shown() == "written here1" }
            ui { store.delete(added.id) }
            assertEquals("A deleted note leaves the window", "", shown())
            press(KeyEvent.KEYCODE_P, KeyEvent.META_CTRL_ON)
            compose.onNodeWithTag("inline-menu-search").performTextReplacement("window first"); click("switch-$first")
            assertEquals("typed in the palette", shown())
            assertEquals("typed in the palette", body(first)); assertEquals("second saved", body(second))
        }
        main = ActivityScenario.launch(MainActivity::class.java); main.onActivity { store = it.store }
    }

    @Test fun theLargestNoteStaysUsable() {
        val line = "- [ ] Line with **bold** text and https://example.com/path\n"
        val max = NoteRules.MAX_BODY; val rows = max / line.length - 1
        // Main-thread CPU time, because the clock mostly measures how busy the host is. A key's layout can fall into the next key's
        // time, so this is the average of five keys, in the quickest of three rounds.
        fun cpu(): Long { var time = 0L; instrumentation.runOnMainSync { time = Debug.threadCpuTimeNanos() }; return time / 1_000_000 }
        fun key(place: (EditText) -> Int): Long {
            field().let { ui { it.requestFocus(); it.setSelection(place(it)) } }
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_X); compose.waitForIdle()
            return (1..3).minOf {
                val start = cpu()
                repeat(5) { instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_X); compose.waitForIdle() }
                (cpu() - start) / 5
            }
        }
        val times = LinkedHashMap<String, Long>()
        show(add("small", line.repeat(16))); times["small"] = key { it.length() }; click("inline-back")
        val id = add("large", line.repeat(rows))
        var opened = SystemClock.elapsedRealtime()
        show(id); println("NOTE_PERF open=${SystemClock.elapsedRealtime() - opened}")
        times["middle"] = key { it.length() / 2 }; times["end"] = key { it.length() }
        click("inline-back"); val code = add("code", "```\n" + "val x = 1\n".repeat(max / 10 - 2)); show(code); times["code"] = key { it.length() / 2 }
        click("inline-back"); val long = add("one line", "**word** ".repeat(max / 9 - 4)); show(long); times["one line"] = key { it.length() / 2 }
        println("NOTE_PERF $times")
        for ((name, time) in times) if (name != "one line") assertTrue("$name: $time ms of work for each key", time < 100)
        click("inline-back"); show(id)
        opened = SystemClock.elapsedRealtime()
        preview()
        println("NOTE_PERF preview=${SystemClock.elapsedRealtime() - opened}")
        compose.onNodeWithTag("note-preview-rows").performScrollToIndex(rows - 2)
        // At the start of the row, because its middle is a link.
        compose.onAllNodesWithTag("note-task").onLast().performTouchInput { click(Offset(24f, height / 2f)) }.assertIsOn()
        click("note-preview"); field().let { ui { it.requestFocus() } }
        press(KeyEvent.KEYCODE_S, KeyEvent.META_CTRL_ON)
        assertTrue(body(id).contains("- [x] Line")); assertTrue(body(id).contains("xxxxxxxxxx"))
        val kept = body(id)
        show(id)
        type("a\n".repeat(max / 2) + "b")
        compose.waitUntil(5000) { compose.onAllNodesWithTag("note-problem").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("This note is too long.", substring = true).assertIsDisplayed()
        assertEquals("A refused note is not cut", max + 1, field().length()); assertEquals(kept, body(id))
        click("inline-back"); assertTrue(store.message, store.message!!.startsWith("This note is not saved yet."))
        show(id); assertEquals("The refused text is still there", max + 1, field().length())
        type("short"); compose.waitUntil(5000) { compose.onAllNodesWithTag("note-problem").fetchSemanticsNodes().isEmpty() }
        assertEquals("short", body(id))
    }
}
