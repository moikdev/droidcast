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
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import java.util.zip.ZipInputStream
import kotlinx.coroutines.launch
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
    private val device get() = UiDevice.getInstance(instrumentation)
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
        store.notes.filter { it.title.startsWith(owned) || it.title.startsWith("Imported") }.forEach { store.delete(it.id) }
        store.noteDrafts.discard(store.noteDrafts.open(null)); store.noteDrafts.showInWindow(NoteDrafts.NEW)
    }
    private fun ui(block: () -> Unit) { instrumentation.runOnMainSync(block); compose.waitForIdle() }
    private fun add(name: String, body: String): String { var id = ""; ui { id = store.save("notes", "$owned $name", body) }; return id }
    private fun show(id: String?) = main.onActivity { it.execute(id?.let { key -> store.command(key)!! } ?: Command("new-note", "", "")) }.also { compose.waitForIdle() }
    private fun body(id: String) = store.notes.single { it.id == id }.body
    private fun editable(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().config[SemanticsProperties.EditableText].text
    private fun click(tag: String) { compose.onNodeWithTag(tag).performClick(); compose.waitForIdle() }
    private fun preview() {
        click("note-preview")
        compose.waitUntil(5000) { compose.onAllNodesWithTag("note-preview-rows").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun writtenThenPreviewedTickedAndSaved() {
        show(null)
        compose.onNodeWithTag("editor-title").performTextReplacement("$owned list")
        compose.onNodeWithTag("editor-body").performTextReplacement("# Shopping\n\n- [ ] Milk\n- [x] Bread\n\n<b>raw</b>\n\n| A | B |\n|---|---|\n| 1 | 2 |")
        preview()
        compose.onNodeWithText("Shopping").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        compose.onNodeWithText("<b>raw</b>").assertExists()
        val tasks = compose.onAllNodesWithTag("note-task")
        tasks[0].assertTextContains("Milk").assertIsOff().assertHeightIsAtLeast(androidx.compose.ui.unit.Dp(48f)).performClick().assertIsOn()
        tasks[1].performClick().assertIsOff()
        assertTrue(store.notes.none { it.title == "$owned list" })
        click("save-editor")
        val saved = store.notes.single { it.title == "$owned list" }
        assertTrue(saved.body.contains("- [x] Milk\n- [ ] Bread"))
        ui { store.search("#Bread") }
        assertEquals(saved.id, store.results().first { it.kind == Kind.NOTE }.id)
        assertTrue(BackupCodec.decode(BackupCodec.encode(store.backupSnapshot(), setOf(BackupCategory.NOTES))).data.notes.contains(saved))
    }

    @Test fun draftsStayWithTheirOwnNoteUntilSavedOrDiscarded() {
        val first = add("first", "first saved"); val second = add("second", "second saved")
        show(first)
        compose.onNodeWithTag("editor-body").performTextReplacement("first draft")
        main.recreate()
        assertEquals("first draft", editable("editor-body"))
        click("inline-back")
        show(second); assertEquals("second saved", editable("editor-body"))
        compose.onNodeWithTag("note-restored").assertDoesNotExist()
        click("inline-back")
        show(null); assertEquals("", editable("editor-body"))
        compose.onNodeWithTag("editor-body").performTextReplacement("new draft")
        // Summoning the palette again resets it, as pressing Home and the launcher icon does.
        ui { store.reset() }
        // A fresh reader of the same file is what a new process sees.
        val reread = NoteDrafts(drafts)
        assertEquals("first draft", reread.open(store.notes.single { it.id == first }).body)
        assertEquals("second saved", reread.open(store.notes.single { it.id == second }).body)
        assertEquals("new draft", reread.open(null).body)
        assertEquals("first saved", body(first))
        show(first)
        compose.onNodeWithTag("note-restored").assertIsDisplayed()
        click("save-editor"); assertEquals("first draft", body(first))
        show(null); assertEquals("new draft", editable("editor-body"))
        click("cancel-editor")
        assertTrue(drafts.all.keys.toString(), drafts.all.keys.none { it.startsWith("body/") || it.startsWith("title/") })
        show(second)
        compose.onNodeWithTag("editor-body").performTextReplacement("unsaved")
        ui { store.reset(); store.delete(second) }
        assertTrue(drafts.all.keys.none { it.contains(second) })
    }

    @Test fun aRestoredNoteReplacesTheTextAnEditorAlreadyRead() {
        val opened = add("opened", "before"); val edited = add("edited", "before")
        show(opened); assertEquals("before", editable("editor-body")); click("inline-back")
        show(edited); compose.onNodeWithTag("editor-body").performTextReplacement("unsaved"); click("inline-back")
        val restored = store.backupSnapshot().let { data -> data.copy(notes = data.notes.map { if (it.id == opened || it.id == edited) it.copy(body = "restored") else it }) }
        val file = context.contentResolver.insert(downloads, ContentValues().apply { put(MediaStore.Downloads.DISPLAY_NAME, "Imported ${SystemClock.elapsedRealtime()}.json") })!!.also { files += it }
        context.contentResolver.openOutputStream(file)!!.use { it.write(BackupCodec.encode(restored, setOf(BackupCategory.NOTES)).toByteArray()) }
        ui { store.readBackup(file) }
        compose.waitUntil(10000) { store.dialog == "backup-preview" }
        ui { store.restorePolicy = RestorePolicy.REPLACE; store.applyBackup() }
        compose.waitUntil(10000) { !store.backupBusy }
        ui { store.reset() }
        assertEquals("restored", body(opened))
        show(opened); assertEquals("restored", editable("editor-body"))
        compose.onNodeWithTag("note-restored").assertDoesNotExist(); click("inline-back")
        show(edited); assertEquals("Unsaved text is kept", "unsaved", editable("editor-body"))
        click("cancel-editor"); show(edited); assertEquals("restored", editable("editor-body"))
    }

    @Test fun aNewNoteStartedInTheSameTurnAcceptsText() {
        show(null)
        val cancel = compose.onNodeWithTag("cancel-editor").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.OnClick].action!!
        main.onActivity { cancel(); it.execute(Command("new-note", "", "")) }; compose.waitForIdle()
        compose.onNodeWithTag("editor-title").performTextReplacement("$owned kept typing")
        assertEquals("$owned kept typing", editable("editor-title"))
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
            click("note-preview"); click("cancel-editor")
        }
    }

    @Test fun aLongNoteStaysOutOfTheSavedState() {
        show(add("state", "word ".repeat(20_000)))
        val field = longField(); ui { field.append("typed") }
        val state = android.os.Bundle()
        main.onActivity { instrumentation.callActivityOnSaveInstanceState(it, state) }
        val parcel = android.os.Parcel.obtain()
        try { parcel.writeBundle(state); assertTrue("${parcel.dataSize()} bytes", parcel.dataSize() < 50_000) } finally { parcel.recycle() }
        main.recreate()
        assertTrue(longField().text.endsWith("typed"))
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
    }

    @Test fun keysPreviewAndLeaveAndAnUnsavedNoteIsExported() {
        val id = add("keys", "saved")
        show(id)
        compose.onNodeWithTag("editor-body").performTextReplacement("typed")
        compose.onNodeWithTag("editor-body").requestFocus(); compose.waitForIdle()
        fun key(code: Int, meta: Int = 0) { device.pressKeyCode(code, meta); compose.waitForIdle() }
        key(KeyEvent.KEYCODE_E, KeyEvent.META_CTRL_ON)
        compose.waitUntil(5000) { compose.onAllNodesWithTag("note-preview-rows").fetchSemanticsNodes().isNotEmpty() }
        // The preview has no text field, and the keys still reach the note.
        key(KeyEvent.KEYCODE_E, KeyEvent.META_CTRL_ON)
        assertEquals("typed", editable("editor-body"))
        key(KeyEvent.KEYCODE_E, KeyEvent.META_CTRL_ON); compose.waitUntil(5000) { compose.onAllNodesWithTag("note-preview-rows").fetchSemanticsNodes().isNotEmpty() }
        key(KeyEvent.KEYCODE_ESCAPE)
        assertNull(store.dialog); assertEquals("saved", body(id))
        val target = context.contentResolver.insert(downloads, ContentValues().apply { put(MediaStore.Downloads.DISPLAY_NAME, "Imported keys ${SystemClock.elapsedRealtime()}.md") })!!.also { files += it }
        ui { store.message = null; store.noteTransfer.exportNote(id, target) }
        compose.waitUntil(10000) { store.message == "Note exported" }
        assertEquals("typed", context.contentResolver.openInputStream(target)!!.use { it.readBytes() }.toString(Charsets.UTF_8))
        show(null); click("note-preview")
        compose.waitUntil(5000) { compose.onAllNodesWithTag("note-preview-empty").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("note-preview-empty").assertTextEquals("Nothing to preview yet.")
        ui { store.editorDraft("note").body = "x".repeat(NoteRules.MAX_BODY + 1) }
        compose.waitUntil(5000) { compose.onAllNodesWithText("This note is too long to preview. You can still edit it.").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun savingWhileABackupIsRestoredKeepsTheSavedTextInTheEditor() {
        val id = add("during restore", "before")
        show(id); compose.onNodeWithTag("editor-body").performTextReplacement("typed")
        val prefs = context.getSharedPreferences("palette", 0); val checkpoints = prefs.all.keys.toSet()
        var seen = ""; val restore = kotlinx.coroutines.MainScope()
        val job = instrumentation.run { lateinit var job: kotlinx.coroutines.Job; ui {
            job = restore.launch(kotlinx.coroutines.Dispatchers.Main.immediate) { PalettePreferences.restore(prefs, emptyMap()) }
            assertTrue(PalettePreferences.restoring)
            store.saveNote(store.editorDraft("note") as NoteDraft); seen = store.editorDraft("note").body
        }; job }
        compose.waitUntil(5000) { job.isCompleted }
        ui { prefs.edit().apply { (prefs.all.keys - checkpoints).forEach(::remove) }.apply() }
        assertEquals("typed", seen); assertEquals("typed", body(id)); assertEquals("typed", editable("editor-body"))
    }

    @Test fun theNoteWindowSharesDraftsAndKeepsNotesApart() {
        val first = add("window first", "first saved"); val second = add("window second", "second saved")
        show(first)
        compose.onNodeWithTag("editor-body").performTextReplacement("typed in the palette")
        main.close()
        ui { NoteDrafts.get(context).showInWindow(first) }
        ActivityScenario.launch(NoteActivity::class.java).use { window ->
            window.onActivity { store = it.store }
            compose.onNodeWithTag("note-window").assertExists()
            assertEquals("typed in the palette", editable("editor-body"))
            click("note-menu"); click("note-switch"); click("switch-$second")
            assertEquals("second saved", editable("editor-body"))
            compose.onNodeWithTag("editor-body").requestFocus()
            compose.waitForIdle()
            device.pressKeyCode(KeyEvent.KEYCODE_Z, KeyEvent.META_CTRL_ON); compose.waitForIdle()
            assertEquals("Undo must not bring back another note", "second saved", editable("editor-body"))
            click("note-menu"); click("note-new")
            compose.onNodeWithTag("editor-title").performTextReplacement("$owned window new")
            compose.onNodeWithTag("editor-body").performTextReplacement("written here")
            window.recreate(); window.onActivity { store = it.store }
            assertEquals("written here", editable("editor-body"))
            compose.onNodeWithTag("editor-body").performTextInputSelection(androidx.compose.ui.text.TextRange(12))
            compose.onNodeWithTag("editor-body").requestFocus(); compose.waitForIdle()
            device.pressKeyCode(KeyEvent.KEYCODE_S, KeyEvent.META_CTRL_ON); compose.waitForIdle()
            val added = store.notes.single { it.title == "$owned window new" }
            assertEquals("written here", added.body)
            // The window stays open on the note it just created, with the cursor where it was.
            device.pressKeyCode(KeyEvent.KEYCODE_1); compose.waitForIdle()
            assertEquals("written here1", editable("editor-body"))
            assertEquals("", store.noteDrafts.open(null).body)
            ui { store.delete(added.id) }
            assertEquals("A deleted note leaves the window", "", editable("editor-body"))
            assertEquals("first saved", body(first)); assertEquals("second saved", body(second))
        }
        main = ActivityScenario.launch(MainActivity::class.java); main.onActivity { store = it.store }
        show(first); assertEquals("typed in the palette", editable("editor-body"))
    }

    /** The platform field that takes over for long notes. */
    private fun longField(): EditText { var field: EditText? = null; ui { main.onActivity { field = it.findViewById(R.id.note_text) } }; return field!! }

    @Test fun theLargestNoteStaysUsable() {
        val line = "- [ ] Line with **bold** text and https://example.com/path\n"
        val max = NoteRules.MAX_BODY
        // Main-thread CPU time for each key, because the clock mostly measures how busy the host is.
        fun cpu(): Long { var time = 0L; instrumentation.runOnMainSync { time = Debug.threadCpuTimeNanos() }; return time / 1_000_000 }
        fun type(field: () -> Unit): Long {
            field(); compose.waitForIdle()
            val start = cpu()
            repeat(9) { instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_X); compose.waitForIdle() }
            return (cpu() - start) / 9
        }
        for (size in listOf(1_000, 8_000, 16_000)) {
            show(add("size $size", line.repeat(size / line.length)))
            println("NOTE_PERF size=$size key=${type { compose.onNodeWithTag("editor-body").requestFocus() }}")
            click("cancel-editor")
        }
        val rows = max / line.length
        val id = add("large", line.repeat(rows))
        var opened = SystemClock.elapsedRealtime()
        show(id)
        println("NOTE_PERF open=${SystemClock.elapsedRealtime() - opened}")
        val key = type { longField().let { field -> ui { field.requestFocus(); field.setSelection(field.length() / 2) } } }
        println("NOTE_PERF size=$max key=$key")
        assertTrue("$key ms of work for each key", key < 100)
        assertEquals(9, store.editorDraft("note").body.length - body(id).length)
        opened = SystemClock.elapsedRealtime()
        preview()
        println("NOTE_PERF preview=${SystemClock.elapsedRealtime() - opened}")
        compose.onNodeWithTag("note-preview-rows").performScrollToIndex(rows - 1)
        // At the start of the row, because its middle is a link.
        compose.onAllNodesWithTag("note-task").onLast().performTouchInput { click(Offset(24f, height / 2f)) }.assertIsOn()
        // The keys of the form reach it through the platform field too.
        click("note-preview"); longField().let { ui { it.requestFocus() } }
        device.pressKeyCode(KeyEvent.KEYCODE_S, KeyEvent.META_CTRL_ON); compose.waitForIdle()
        assertTrue(body(id).contains("- [x] Line")); assertTrue(body(id).contains("xxxxxxxxx"))
        show(id)
        longField().let { ui { it.setText("a\n".repeat(max / 2) + "b") } }
        click("save-editor")
        compose.onNodeWithText("This note is too long.", substring = true).assertIsDisplayed()
        assertEquals("A refused note is not cut", max + 1, longField().length())
        click("cancel-editor")
        // Pasting a long text into the ordinary field keeps the cursor at the end of it.
        show(null)
        compose.onNodeWithTag("editor-body").performTextReplacement("word ".repeat(4_000)); compose.waitForIdle()
        longField()
        device.pressKeyCode(KeyEvent.KEYCODE_Z); compose.waitForIdle()
        assertTrue(store.editorDraft("note").body.endsWith("word z"))
    }
}
