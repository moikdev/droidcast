package dev.tinycast.android

import android.app.Activity
import android.app.Instrumentation
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.KeyEvent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Files of quicklinks and snippets, and a quicklink's icon and place in search. The files are made up, and a stand-in answers Android's file picker. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class ItemFilesDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val prefs get() = context.getSharedPreferences("palette", Context.MODE_PRIVATE)
    private val store get() = compose.activity.store
    private val keys = listOf("notes", "links", "clips", "snippets", "aliases", "usage", "pins")
    private var original = emptyMap<String, Any?>()
    /** What the next picker returns. Nothing means that the person closed it. */
    private var picked = emptyList<Uri>()
    private val asked = mutableListOf<Intent>()
    private val picker = object : Instrumentation.ActivityMonitor() {
        override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
            if (intent.action != Intent.ACTION_OPEN_DOCUMENT && intent.action != Intent.ACTION_CREATE_DOCUMENT) return null
            asked += Intent(intent)
            if (picked.isEmpty()) return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
            val clip = ClipData.newRawUri("", picked[0]); picked.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
            return Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(picked[0]).apply { clipData = clip })
        }
    }

    @Before fun startEmpty() {
        original = prefs.all.toMap()
        compose.waitUntil(15_000) { !store.loading }
        clear(); instrumentation.addMonitor(picker)
    }
    @After fun restore() { instrumentation.removeMonitor(picker); restorePalettePreferences(context, original) }

    private fun clear() {
        compose.runOnUiThread { prefs.edit().apply { keys.forEach(::remove); putStringSet("pins", emptySet()) }.commit(); store.reset() }
        compose.waitForIdle()
    }
    private fun file(name: String, bytes: ByteArray): Uri = Uri.fromFile(File(context.cacheDir, name).apply { writeBytes(bytes) })
    private fun click(tag: String) { compose.onNodeWithTag(tag).performScrollTo().performClick(); compose.waitForIdle() }
    private fun settle() { compose.waitUntil(20_000) { !store.backupBusy }; compose.waitForIdle() }
    private fun import(vararg files: Uri) {
        picked = files.toList()
        compose.runOnUiThread { store.beginBackup() }; compose.waitForIdle()
        click(ItemFileDocuments.CHOOSE); settle()
    }
    private fun apply() { click("backup-review"); click("backup-confirm"); settle(); assertNull(store.backupDocument) }
    private fun saved() = prefs.all.filterKeys { it in keys }
    private fun home() { compose.runOnUiThread { store.reset() }; compose.waitForIdle() }
    private fun search(text: String) { compose.onNodeWithTag("search").performTextReplacement(text); compose.waitForIdle() }
    /** Runs a launcher command that writes a file, and returns the file. */
    private fun export(id: String, name: String): ByteArray {
        val target = File(context.cacheDir, name).apply { delete() }
        picked = listOf(Uri.fromFile(target)); home()
        compose.runOnUiThread { store.message = null; compose.activity.execute(store.command(id)!!) }
        compose.waitUntil(10_000) { store.message?.contains("exported") == true }
        return target.readBytes()
    }
    private fun List<SavedItem>.bare() = map { it.copy(id = "", alias = "") }.sortedBy { it.title }

    @Test fun quicklinksAreReviewedAppliedOnceAndExportedUnchanged() {
        val file = file("links.json", """{"version":1,"quicklinks":[
            {"id":"1","name":"Issues","link":"example.com/issues?q={argument}","iconSymbol":"ladybug","isEnabled":true,"showsInRootSearch":true,"pinnedAt":"2026-12-01T08:00:00Z"},
            {"id":"2","name":"Quiet page","link":"https://example.com/quiet","iconSymbol":"book","isEnabled":true,"showsInRootSearch":false},
            {"id":"3","name":"Folder on a Mac","link":"~/Projects","isEnabled":true,"showsInRootSearch":true}]}""".toByteArray())
        val before = saved()
        import(file)
        compose.onNodeWithTag("import-source").performScrollTo().assertTextEquals("Nothing is saved until you apply it.")
        click("import-skipped")
        compose.onNodeWithText("Folder on a Mac").performScrollTo().assertIsDisplayed()
        click("backup-inspect")
        compose.onNodeWithTag("backup-contents").performScrollToNode(hasText("Hidden from main search", substring = true))
        assertEquals(before, saved())
        apply()
        assertEquals(listOf(SavedItem("", "Issues", "https://example.com/issues?q={query}", icon = "bug-16"), SavedItem("", "Quiet page", "https://example.com/quiet", icon = "book-16", hidden = true)), store.links.bare())
        assertEquals(setOf(store.links.first { it.title == "Issues" }.id), store.pins)

        val once = saved()
        import(file)
        compose.onNodeWithTag("backup-plan-summary").performScrollTo().assertTextContains("0 to apply · 2 duplicates kept", substring = true)
        apply(); assertEquals(once, saved())

        val chosen = compose.runOnUiThread {
            store.setAlias(store.links.first { it.title == "Quiet page" }.id, "quiet")
            store.save("links", "In one app", "intent://example.com/a?q={query}#Intent;scheme=https;package=com.example.browser;end")
            store.save("links", "A file", QuicklinkFile("report.pdf", false).body)
            store.links.filter { it.title != "A file" }.bare()
        }
        val text = export("export-quicklinks", "out.json")
        assertEquals("3 quicklinks exported · 1 for a file or folder left out", store.message)
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, asked.last().action)
        assertEquals("https://example.com/a?q={argument}", JSONArray(text.decodeToString()).let { rows -> (0 until rows.length()).map(rows::getJSONObject) }.single { it.getString("name") == "In one app" }.getString("link"))
        clear(); import(file("out.json", text)); apply()
        assertEquals(chosen, store.links.bare())
        assertEquals(mapOf(store.links.first { it.title == "Quiet page" }.id to "quiet"), store.aliases)
        assertEquals(1, store.pins.size)
    }

    @Test fun snippetsMoveInBothFormatsAndInSeveralFiles() {
        import(file("raycast.json", """[{"name":"Reply","text":"Thanks {argument}\n","keyword":"!re"}]""".toByteArray()),
            file("sign-off.md", "---\nname: \"Sign off\"\nkeyword: \"!so\"\nenabled: true\nshow_confirmation: false\npinned: true\n---\nRegards,\nMe\n".toByteArray()),
            file("damaged.md", "---\nname: Sign off\n---\n".toByteArray()))
        click("import-skipped"); compose.onNodeWithText("damaged.md").performScrollTo().assertIsDisplayed()
        apply()
        val snippets = store.snippets.map { it.copy(id = "") }.sortedBy { it.title }
        assertEquals(listOf(SavedItem("", "Reply", "Thanks {argument}\n", "!re"), SavedItem("", "Sign off", "Regards,\nMe\n", "!so")), snippets)
        val json = export("export-snippets", "out.json"); val markdown = export("export-snippets-markdown", "out.zip")
        assertEquals("2 snippets exported", store.message)
        assertEquals(setOf("Reply.md", "Sign off.md"), ZipInputStream(markdown.inputStream()).use { zip -> generateSequence { zip.nextEntry }.map { it.name }.toSet() })
        for (file in listOf(file("again.json", json), file("again.zip", markdown))) {
            clear(); import(file); apply()
            assertEquals(snippets, store.snippets.map { it.copy(id = "") }.sortedBy { it.title }); assertEquals(1, store.pins.size)
        }
    }

    @Test fun cancellingAndDamagedFilesChangeNothing() {
        compose.runOnUiThread { store.save("links", "Kept", "https://example.com/kept") }
        val before = saved()
        import()
        assertEquals("Import cancelled", store.message); assertNull(store.backupDocument)
        val good = file("good.json", """[{"name":"New","link":"https://example.com/new"}]""".toByteArray())
        import(good); click("backup-cancel-import"); assertNull(store.backupDocument)
        // One damaged file among several stops the import, and its name is said.
        import(good, file("cut-off.json", """[{"name":"New","link":""".toByteArray()))
        compose.onNodeWithTag("backup-error").performScrollTo().assertTextContains("cut-off.json", substring = true)
        import(good, file("backup.json", BackupCodec.encode(BackupData(), setOf(BackupCategory.LINKS)).toByteArray()))
        compose.onNodeWithTag("backup-error").performScrollTo().assertTextContains("backup.json", substring = true)
        import(file("deep.json", "[".repeat(200_000).toByteArray())); assertNotNull(store.backupError)
        import(file("words.txt", "words".toByteArray())); assertTrue(store.backupError!!.startsWith("Choose"))
        // The same button opens a Droidcast backup, so nobody has to know which kind of file they have.
        import(file("backup.json", BackupCodec.encode(BackupData(links = listOf(SavedItem("links:a", "Backed up", "https://example.com/b"))), setOf(BackupCategory.LINKS)).toByteArray()))
        assertNull(store.backupDocument!!.source)
        compose.whileReading({ store }) { compose.onNodeWithTag("import-cancel").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick) }
        assertEquals(before, saved())
        clear(); picked = emptyList()
        for (id in listOf("export-quicklinks", "export-snippets", "export-snippets-markdown")) {
            compose.runOnUiThread { store.message = null; compose.activity.execute(store.command(id)!!) }
            assertTrue(store.message!!.startsWith("There are no"))
        }
    }

    @Test fun importCommandAsksForTheFileInSettings() {
        picked = listOf(file("links.json", """[{"name":"From a command","link":"https://example.com/c"}]""".toByteArray()))
        home(); search("import quicklinks")
        compose.onNodeWithText("Import quicklinks").assertIsDisplayed()
        compose.onNodeWithTag("search").performKeyInput { pressKey(androidx.compose.ui.input.key.Key.Enter) }
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("import-source").fetchSemanticsNodes().isNotEmpty() }
        assertTrue(asked.last().getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false))
        click("backup-review"); click("backup-confirm")
        compose.waitUntil(10_000) { "From a command" in prefs.getString("links", "")!! }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
    }

    @Test fun editorChoosesAnIconAndHidesAQuicklinkFromMainSearch() {
        val id = compose.runOnUiThread { store.save("links", "Zebra tracker", "https://example.com/zebra", alias = "zeb") }
        compose.runOnUiThread { store.togglePin(id); store.editing = store.links.single(); store.focusEpoch++; store.dialog = "link" }; compose.waitForIdle()
        compose.onNodeWithTag("quicklink-icon").performScrollTo().assertHeightIsAtLeast(androidx.compose.ui.unit.Dp(48f)).assertContentDescriptionEquals("Icon, Automatic")
        click("quicklink-icon")
        compose.onNodeWithTag("inline-menu-search").performTextInput("trophy")
        compose.waitForIdle()
        compose.onNodeWithTag("quicklink-icon-trophy-16").assertIsDisplayed().performClick(); compose.waitForIdle()
        compose.onNodeWithTag("quicklink-icon").assertContentDescriptionEquals("Icon, Trophy").assertIsDisplayed()
        compose.onNodeWithTag("quicklink-main-search").performScrollTo().assertIsOn().assertHeightIsAtLeast(androidx.compose.ui.unit.Dp(48f)).performClick().assertIsOff()
        compose.onNodeWithTag("save-editor").performClick(); compose.waitForIdle()
        assertEquals(SavedItem(id, "Zebra tracker", "https://example.com/zebra", "zeb", "trophy-16", true), store.links.single())

        fun found() = compose.onAllNodes(hasText("Zebra tracker") and !hasSetTextAction()).fetchSemanticsNodes().isNotEmpty()
        home(); assertFalse(found())
        for (words in listOf("zebra tracker", "zeb", "zeb words")) { search(words); assertFalse(words, found()) }
        search(":zebra"); assertTrue(found())
        compose.runOnUiThread { store.filter("Quicklinks") }; compose.waitForIdle(); assertTrue(found())
        compose.onNodeWithTag("icon-trophy-16", useUnmergedTree = true).assertExists()
        // Another change keeps both.
        compose.runOnUiThread { store.save("links", "Zebra tracker", "https://example.com/zebra2", "zeb", id); store.duplicateQuicklink(id) }
        assertEquals(listOf("trophy-16" to true, "trophy-16" to true), store.links.map { it.icon to it.hidden })
        compose.runOnUiThread {
            val row = store.command(id)!!
            quicklinkActions(store, row) {}.single { it.label == "Show in main search" }.perform()
            assertEquals("Zebra tracker is in main search again", store.message)
            assertTrue(quicklinkActions(store, row) {}.any { it.label == "Hide from main search" })
        }
        home(); search("zeb words"); assertTrue(found())
    }

    @Test fun backupKeepsTheIconAndSwitchAndStillReadsOlderFiles() {
        val links = listOf(SavedItem("links:a", "A", "https://example.com/a", "a", "bug-16", true), SavedItem("links:b", "B", "https://example.com/b"))
        val selected = setOf(BackupCategory.LINKS)
        val text = BackupCodec.encode(BackupData(links = links), selected)
        assertEquals(links, BackupCodec.decode(text).data.links)
        val rows = JSONObject(text).getJSONObject("categories").getJSONArray("LINKS")
        // Without them the file is what an older Droidcast wrote and reads.
        assertEquals(1, JSONObject(text).getInt("version")); assertEquals(setOf("id", "title", "body", "alias"), rows.getJSONObject(1).keys().asSequence().toSet())
        fun with(category: String, key: String, value: Any) = JSONObject().put("format", "dev.droidcast.backup").put("version", 3).put("categories", JSONObject().put(category, JSONArray().put(
            JSONObject().put("id", "${category.lowercase()}:a").put("title", "A").put("body", "https://example.com").put("alias", "").put(key, value)))).toString()
        assertEquals("bug-16", BackupCodec.decode(with("LINKS", "icon", "bug-16")).data.links.single().icon)
        for (bad in listOf(with("LINKS", "icon", ""), with("LINKS", "icon", "../bug-16"), with("LINKS", "icon", 7), with("LINKS", "hidden", 0), with("LINKS", "hidden", 2), with("LINKS", "hidden", "1"), with("LINKS", "color", 1), with("SNIPPETS", "icon", "bug-16")))
            assertThrows(bad, IllegalArgumentException::class.java) { BackupCodec.decode(bad) }
        compose.runOnUiThread { store.beginBackup() }
        import(file("backup.json", text.toByteArray())); apply()
        assertEquals(links, store.links)
    }

    @Test fun everyBundledIconAnImportCanSetIsAccepted() {
        for (name in dev.tinycast.android.extensions.ExtensionIcons.names(context)) assertTrue(name, QuicklinkIcons.valid(name))
        val out = ByteArrayOutputStream(); NoteFiles.zip(ItemExport.markdown(listOf(SavedItem("snippets:a", "a/b", "c")), emptySet()), out)
        assertEquals("a-b.md", ZipInputStream(out.toByteArray().inputStream()).use { it.nextEntry.name })
    }
}
