package dev.tinycast.android

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.ActivityInfo
import android.os.PersistableBundle
import android.view.KeyEvent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import java.io.File
import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class SnippetDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val device get() = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val owned = "Snippet test"
    private val store get() = compose.activity.store

    @Before fun reset() = clean()
    @After fun removeFixtures() = clean()
    private fun clean() {
        compose.activityRule.scenario.onActivity { activity ->
            activity.store.reset()
            activity.store.snippets.filter { it.title.startsWith(owned) }.forEach { activity.store.delete(it.id) }
            activity.store.clips.filter { it.title.startsWith(owned) }.forEach { activity.store.delete(it.id) }
        }
        compose.waitForIdle()
    }
    private fun add(name: String, body: String, keyword: String = ""): String {
        var id = ""
        compose.runOnUiThread { id = store.save("snippets", "$owned $name", body, keyword) }
        compose.waitForIdle()
        return id
    }
    private fun search(text: String) { compose.onNodeWithTag("search").performTextReplacement(text); compose.waitForIdle() }
    private fun open(id: String) { compose.onNodeWithTag("result-$id").performClick(); compose.waitForIdle() }
    /** The keyboard slides in while this form opens. A tap before the form stops moving misses its target. */
    private fun waitUntilStill(tag: String) {
        var last: androidx.compose.ui.geometry.Rect? = null
        var since = android.os.SystemClock.uptimeMillis()
        compose.waitUntil(10000) {
            val bounds = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
            if (bounds != last) { last = bounds; since = android.os.SystemClock.uptimeMillis() }
            android.os.SystemClock.uptimeMillis() - since > 700
        }
    }
    private fun action(label: String) {
        compose.onNodeWithTag("inline-menu-choices").performScrollToNode(hasTestTag("action-$label"))
        compose.onNodeWithTag("action-$label").performClick(); compose.waitForIdle()
    }
    private fun clipboard(text: String) = compose.runOnUiThread {
        compose.activity.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("test", text))
    }
    private fun copied(): String {
        var text = ""
        compose.runOnUiThread { text = compose.activity.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString() }
        return text
    }

    @Test fun createdThroughTheEditorThenFoundByKeywordFilledAndCopied() {
        search("Create a snippet")
        open("new-snippet")
        compose.onNodeWithTag("save-editor").performClick()
        compose.onNodeWithText("Give it a name first").assertIsDisplayed()
        compose.onNodeWithTag("editor-title").performTextReplacement("$owned reply")
        compose.onNodeWithTag("save-editor").performClick()
        compose.onNodeWithText("Add the text you want to reuse").assertIsDisplayed()
        compose.onNodeWithTag("editor-body").performTextReplacement("Hi  — sent {date format=yyyy-MM-dd}")
        compose.onNodeWithTag("editor-body").performTextInputSelection(androidx.compose.ui.text.TextRange(3))
        compose.onNodeWithTag("snippet-insert").performClick()
        compose.onNodeWithTag("inline-menu-choices").performScrollToNode(hasTestTag("placeholder-Argument"))
        compose.onNodeWithTag("placeholder-Argument").performClick()
        compose.onNodeWithTag("editor-body").assertTextContains("Hi {argument name=\"Name\"} — sent {date format=yyyy-MM-dd}")
        compose.onNodeWithTag("editor-alias").performScrollTo().performTextReplacement("two words")
        compose.onNodeWithTag("save-editor").performClick()
        compose.onNodeWithText("Keywords are one word", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("editor-alias").performScrollTo().performTextReplacement("!Sniptest")
        compose.onNodeWithTag("save-editor").performClick()
        compose.waitForIdle()

        search("!sniptest")
        val id = store.snippets.first { it.title == "$owned reply" }.id
        assertEquals(id, store.results().first().id)
        open(id)
        compose.onNodeWithTag("snippet-copy").assertIsNotEnabled()
        compose.onNodeWithTag("snippet-argument-Name").performTextReplacement("Sari {date}")
        val expected = "Hi Sari {date} — sent ${LocalDate.now()}"
        compose.onNodeWithTag("snippet-preview-text").assertTextEquals(expected)
        compose.onNodeWithTag("snippet-copy").assertIsEnabled().performClick()
        compose.waitForIdle()
        assertEquals(expected, copied())
        assertNull(store.dialog); assertNull(store.snippetSession)
    }

    @Test fun aSnippetNeedingNothingCopiesAtOnceAndCanStillBePreviewed() {
        val id = add("plain", "Regards,\nSari")
        search("$owned plain")
        open(id)
        assertEquals("Regards,\nSari", copied()); assertNull(store.dialog)
        compose.runOnUiThread { store.actionCommand = store.command(id); store.dialog = "actions" }
        action("Preview snippet")
        compose.onNodeWithTag("snippet-preview-text").assertTextEquals("Regards,\nSari")
        compose.onNodeWithTag("snippet-cancel").performClick()
        compose.waitForIdle()
        assertNull(store.dialog); assertNull(store.snippetSession)
    }

    @Test fun theSavedNoticeDoesNotCoverTheChoicesOpenedRightAfterwards() {
        search("Create a snippet"); open("new-snippet")
        compose.onNodeWithTag("editor-title").performTextReplacement("$owned notice")
        compose.onNodeWithTag("editor-body").performTextReplacement("{argument name=\"Name\"} {argument name=\"Tone\" options=\"warm, brief\"}")
        compose.onNodeWithTag("save-editor").performClick(); compose.waitForIdle()
        compose.onNodeWithText("Snippet saved").assertIsDisplayed()
        search("$owned notice"); open(store.snippets.first { it.title == "$owned notice" }.id)
        compose.onNodeWithText("Snippet saved").assertDoesNotExist()
        compose.onNodeWithTag("snippet-option-Tone-brief").performScrollTo().performClick().assertIsSelected()
    }

    @Test fun choicesDefaultsReferencesAndUuidSurviveRotationAndMatchTheCopy() {
        add("footer", "[{uuid}|{argument name=\"Team\" default=\"Android\"}]")
        val id = add("root", "{argument name=\"Tone\" options=\"warm, brief\"} {snippet:$owned footer} {argument name=\"Who\"}{cursor}")
        search("$owned root")
        open(id)
        compose.onNodeWithTag("snippet-option-Tone-warm").assertIsSelected()
        waitUntilStill("snippet-option-Tone-brief")
        compose.onNodeWithTag("snippet-option-Tone-brief").performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithTag("snippet-argument-Who").performScrollTo().performTextReplacement("Sari")
        compose.onNodeWithText("Leave empty to use “Android”", useUnmergedTree = true).assertExists()
        fun preview() = compose.onNodeWithTag("snippet-preview-text").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString("")
        val before = preview()
        assertTrue(before, Regex("brief \\[[0-9a-f-]{36}\\|Android] Sari").matches(before))
        try {
            // Android 8.0 refuses an orientation for any window that isn't opaque.
            if (android.os.Build.VERSION.SDK_INT != 26) compose.activityRule.scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
            compose.waitForIdle()
            compose.activityRule.scenario.recreate()
            compose.waitForIdle()
            assertEquals(before, preview())
            compose.onNodeWithText("Cursor position is left out.", substring = true).performScrollTo().assertIsDisplayed()
            device.pressKeyCode(KeyEvent.KEYCODE_ENTER, KeyEvent.META_CTRL_ON)
            compose.waitUntil(5000) { store.dialog == null }
            assertEquals(before, copied())
        } finally {
            compose.activityRule.scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
            compose.waitForIdle()
        }
    }

    @Test fun clipboardAndSelectionAreCapturedOnceWhenOpened() {
        compose.runOnUiThread { store.save("clips", "$owned clip", "earlier clip") }
        val id = add("context", "{clipboard | uppercase}/{clipboard offset=1}/{selection}")
        clipboard("now {date}")
        search("$owned context")
        open(id)
        compose.onNodeWithTag("snippet-selection").performTextReplacement("{uuid} chosen")
        clipboard("changed later")
        compose.onNodeWithTag("snippet-preview-text").assertTextEquals("NOW {DATE}/earlier clip/{uuid} chosen")
        compose.onNodeWithTag("snippet-copy").performClick(); compose.waitForIdle()
        assertEquals("NOW {DATE}/earlier clip/{uuid} chosen", copied())
    }

    @Test fun aSecretFromTheClipboardStaysMarkedInTheCopy() {
        fun marked(): Boolean { var mark = false; compose.runOnUiThread { mark = compose.activity.getSystemService(ClipboardManager::class.java).primaryClip!!.isSensitive }; return mark }
        fun secret() = compose.runOnUiThread {
            compose.activity.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("test", "hunter2").apply {
                description.extras = PersistableBundle().apply { putBoolean(CLIP_IS_SENSITIVE, true) } })
        }
        compose.runOnUiThread { store.save("clips", "$owned clip", "earlier clip") }
        val direct = add("direct", "Key: {clipboard | uppercase}")
        val fields = add("fields", "{argument name=\"Who\"}: {clipboard}")
        val other = add("other", "Hello, {clipboard offset=1}")
        secret(); search("$owned direct"); open(direct)
        assertEquals("Key: HUNTER2", copied()); assertTrue(marked())
        secret(); search("$owned fields"); open(fields)
        compose.onNodeWithTag("snippet-argument-Who").performTextReplacement("Ann")
        compose.onNodeWithTag("snippet-copy").performClick(); compose.waitForIdle()
        assertEquals("Ann: hunter2", copied()); assertTrue(marked())
        // Text without the secret is an ordinary copy again.
        secret(); search("$owned other"); open(other)
        assertEquals("Hello, earlier clip", copied()); assertFalse(marked())
    }

    @Test fun oversizedExpansionExplainsItselfAndCannotBeCopied() {
        clipboard("keep me")
        val ids = (0..4).map { add("w$it", if (it == 4) "leaf" else "{snippet:$owned w${it + 1}}".repeat(40)) }
        search("$owned w0")
        open(ids[0])
        compose.onNodeWithTag("snippet-error").assertIsDisplayed()
        compose.onNodeWithText("This snippet can't be copied yet.").assertIsDisplayed()
        compose.onNodeWithTag("snippet-copy").assertIsNotEnabled()
        assertEquals("keep me", copied())
    }

    @Test fun categoryEditDeleteAndStoredCopyStayConsistent() {
        val id = add("stored", "First", "!stored")
        compose.runOnUiThread { store.filter("Snippets") }
        compose.waitForIdle()
        compose.onNodeWithTag("result-$id").assertIsDisplayed()
        assertTrue(store.results().all { it.kind == Kind.SNIPPET })
        compose.runOnUiThread { store.actionCommand = store.command(id); store.dialog = "actions" }
        action("Edit snippet")
        compose.onNodeWithTag("editor-body").assertTextContains("First").performTextReplacement("Second")
        compose.onNodeWithTag("save-editor").performClick(); compose.waitForIdle()
        val stored = compose.activity.getSharedPreferences("palette", 0).getString("snippets", "[]")!!
        assertTrue(stored.contains("Second")); assertTrue(stored.contains("!stored"))
        assertEquals(id, store.snippets.single { it.title == "$owned stored" }.id)
        compose.runOnUiThread { store.actionCommand = store.command(id); store.dialog = "actions" }
        action("Delete from Droidcast")
        compose.onNodeWithText("Delete snippet?").assertIsDisplayed()
        compose.onNodeWithTag("confirm-delete").performClick(); compose.waitForIdle()
        assertNull(store.command(id))
    }

    @Test fun backupCarriesSnippetsInVersionThreeAndRejectsUnsafeOnes() {
        val item = SavedItem("snippets:one", "$owned backup", "Line one\n{argument name=\"日本\"}", "!日本")
        val encoded = BackupCodec.encode(BackupData(snippets = listOf(item)), setOf(BackupCategory.SNIPPETS))
        assertEquals(3, JSONObject(encoded).getInt("version"))
        assertEquals(listOf(item), BackupCodec.decode(encoded).data.snippets)
        fun rejected(edit: (JSONObject, JSONObject) -> Unit) {
            val root = JSONObject(encoded)
            edit(root, root.getJSONObject("categories").getJSONArray("SNIPPETS").getJSONObject(0))
            assertThrows(IllegalArgumentException::class.java) { BackupCodec.decode(root.toString()) }
        }
        rejected { root, _ -> root.put("version", 2) }
        rejected { _, entry -> entry.put("alias", "two words") }
        rejected { _, entry -> entry.put("alias", "x".repeat(65)) }
        rejected { _, entry -> entry.put("body", " ") }
        rejected { _, entry -> entry.put("id", "clips:one") }
    }

    @Test fun partOfAKeywordFindsTheSnippetAndTheWholeKeywordRanksFirst() {
        val id = add("reply", "Hello there", ";zqstandup")
        add("other", "Mentions ;zqstandup in its text")
        search(";zqst"); assertTrue(id in store.results().map { it.id })
        search(";zqstandup"); assertEquals(id, store.results().first().id)
    }

    @Test fun requiredFieldsSayTheyAreRequiredAndChoicesAreOneOfAGroup() {
        val id = add("form", "{argument name=\"To\"} {argument name=\"From\"} {argument name=\"Tone\" default=\"\" options=\"warm, brief\"}")
        search("$owned form"); open(id); waitUntilStill("snippet-argument-From")
        // Both, not only the focused one.
        for (name in listOf("To", "From")) compose.onNodeWithTag("snippet-argument-$name").assertTextContains("Required")
        val role = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)
        compose.onNodeWithTag("snippet-option-Tone-").performScrollTo().assertTextEquals("None").assertIsSelected().assert(role)
        compose.onNodeWithTag("snippet-option-Tone-warm").performScrollTo().performClick()
        compose.onNodeWithTag("snippet-option-Tone-warm").assertIsSelected().assert(role)
        compose.onNodeWithTag("snippet-option-Tone-").assertIsNotSelected()
    }

    @Test fun choosingNoneAgainIsStillAChoice() {
        // The second occurrence has no default, so an unanswered field would leave its placeholder behind.
        val id = add("none", "[{argument name=\"Tone\" default=\"\" options=\"warm, brief\"}|{argument name=\"Tone\"}]")
        search("$owned none"); open(id); waitUntilStill("snippet-option-Tone-warm")
        compose.onNodeWithTag("snippet-preview-text").assertTextEquals("[|]")
        compose.onNodeWithTag("snippet-option-Tone-warm").performClick()
        compose.onNodeWithTag("snippet-preview-text").assertTextEquals("[warm|warm]")
        compose.onNodeWithTag("snippet-option-Tone-").performClick().assertIsSelected()
        compose.onNodeWithTag("snippet-preview-text").assertTextEquals("[|]")
        compose.onNodeWithTag("snippet-copy").assertIsEnabled()
    }

    @Test fun aTemplateAskingForTooManyValuesExplainsItself() {
        val id = add("fields", (0..5999).joinToString("") { "{argument name=a$it}" })
        search("$owned fields"); open(id)
        compose.onNodeWithTag("snippet-error").assertIsDisplayed().assertTextContains("too many values", substring = true)
        compose.onAllNodesWithTag("snippet-argument-a0").assertCountEquals(0)
        compose.onNodeWithTag("snippet-copy").assertIsNotEnabled()
    }

    @Test fun onlyTheEmptyClipboardTextIsExplained() {
        val note = "There is no clipboard text to fill in right now, so that part is empty."
        compose.runOnUiThread { store.save("clips", "$owned clip", "earlier clip") }
        val saved = add("saved", "{clipboard offset=1} {argument name=\"Who\"}")
        val missing = add("missing", "{clipboard} {argument name=\"Who\"}")
        val earlier = add("earlier", "{clipboard offset=1900} {argument name=\"Who\"}")
        clipboard("")
        search("$owned saved"); open(saved)
        compose.onNodeWithTag("snippet-preview-text").assertTextContains("earlier clip", substring = true)
        compose.onNodeWithText(note).assertDoesNotExist()
        for ((name, id) in listOf("missing" to missing, "earlier" to earlier)) {
            compose.onNodeWithTag("snippet-cancel").performClick(); compose.waitForIdle()
            search("$owned $name"); open(id); waitUntilStill("snippet-argument-Who")
            compose.onNodeWithText(note).performScrollTo().assertIsDisplayed()
        }
    }

    @Test fun keywordsThatStartWithASearchPrefixAreStillFound() {
        for (prefix in listOf("@", "#", ":", ">")) {
            val keyword = "${prefix}zq$owned".filterNot(Char::isWhitespace)
            val id = add("prefix $prefix", "Found by $prefix", keyword)
            for (category in listOf("All", "Snippets")) {
                compose.runOnUiThread { store.category = category }
                search(keyword)
                assertEquals("$keyword in $category", id, store.results().first().id)
                search(keyword.dropLast(1))
                assertTrue("The start of $keyword in $category", store.results().any { it.id == id })
            }
            compose.runOnUiThread { store.category = "Pinned" }
            search(keyword); assertTrue("$keyword is no favorite yet", store.results().none { it.id == id })
            compose.runOnUiThread { store.togglePin(id) }
            assertEquals("$keyword in Favorites", id, store.results().first().id)
            compose.runOnUiThread { store.togglePin(id) }
        }
        // The prefix alone still means what it did.
        compose.runOnUiThread { store.category = "All" }
        search(":"); assertTrue(store.results().all { it.kind == Kind.LINK })
    }

    @Test fun aLatePressCopiesNothingOnceAnotherScreenIsOpen() {
        val id = add("late", "Late {argument name=\"Who\"}")
        clipboard("kept")
        search("$owned late"); open(id)
        compose.onNodeWithTag("snippet-argument-Who").performTextReplacement("words")
        val press = compose.onNodeWithTag("snippet-copy").assertIsEnabled().fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        compose.runOnUiThread { store.dialog = "shortcut-help"; press() }
        compose.waitForIdle()
        assertEquals("kept", copied())
    }

    @Test fun aSnippetWithNothingOnTheClipboardSaysSoInsteadOfCopying() {
        val id = add("quote", "Quote: {clipboard}")
        clipboard("")
        search("$owned quote"); open(id)
        compose.onNodeWithText("There is no clipboard text to fill in right now, so that part is empty.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("This is the text that will be copied.").assertExists()
        assertEquals("Nothing is copied yet", "", copied())
        compose.onNodeWithTag("snippet-copy").performClick(); compose.waitForIdle()
        assertEquals("Quote: ", copied())
        // With text there, it is copied at once again.
        clipboard("words")
        search("$owned quote"); open(id)
        compose.onNodeWithTag("snippet-copy").assertDoesNotExist()
        assertEquals("Quote: words", copied())
    }

    @Test fun searchSnippetsBrowsesOnlySnippetsAndOffersTheFirstOne() {
        val id = add("template", "Kept {date} as written")
        compose.runOnUiThread { compose.activity.execute(store.command("search-snippets")!!) }; compose.waitForIdle()
        assertEquals("Snippets", store.category)
        assertTrue(store.results().all { it.kind == Kind.SNIPPET })
        compose.runOnUiThread { store.actionCommand = store.command(id); store.dialog = "actions" }
        action("Copy template")
        assertEquals("Kept {date} as written", copied())
        search("nothing has this name")
        // On a small phone the notice "Copied to clipboard" would lie over this button.
        assertNull(store.message)
        compose.onNodeWithTag("empty-new-snippet").performClick(); compose.waitForIdle()
        compose.onNodeWithTag("editor-title").performTextReplacement("$owned draft")
        compose.onNodeWithTag("editor-body").performTextReplacement("Draft body")
        compose.activityRule.scenario.recreate(); compose.waitForIdle()
        compose.onNodeWithTag("editor-title").assertTextContains("$owned draft")
        compose.onNodeWithTag("editor-body").assertTextContains("Draft body")
    }

    @Test fun editingFromActionsClearsTheNoticeOfTheLastAction() {
        val id = add("notice", "Some text")
        compose.runOnUiThread { store.message = "Copied to clipboard"; store.actionCommand = store.command(id); store.dialog = "actions" }
        action("Edit snippet")
        compose.onNodeWithTag("editor-title").assertIsDisplayed()
        assertNull(store.message)
    }

    @Test fun snippetsSurviveExportPreviewMergeAndReplaceThroughTheBackupScreen() {
        val prefs = context.getSharedPreferences("palette", Context.MODE_PRIVATE)
        val before = prefs.getString("snippets", null)
        val file = File.createTempFile("snippet-backup-", ".json", context.cacheDir)
        fun saved() = JSONArray(prefs.getString("snippets", "[]")).let { all -> (0 until all.length()).map { all.getJSONObject(it).getString("title") } }
        fun titles() = store.snippets.map { it.title }
        fun load() {
            compose.runOnUiThread { store.beginBackup(); store.readBackup(android.net.Uri.fromFile(file)) }
            compose.waitUntil(10000) { !store.backupBusy }
            assertNotNull(store.backupError, store.backupDocument)
        }
        fun apply() {
            compose.onNodeWithTag("backup-review").performScrollTo().performClick()
            compose.onNodeWithTag("backup-confirm").performScrollTo().performClick()
            compose.waitUntil(10000) { !store.backupBusy && store.backupDocument == null }
        }
        try {
            compose.runOnUiThread { store.snippets.toList().forEach { store.delete(it.id) } }
            val first = add("first", "Line one\n{argument name=\"To\"}", "!zqfirst")
            val exported = store.snippets.single()
            compose.runOnUiThread {
                store.backupCategories = setOf(BackupCategory.SNIPPETS)
                store.prepareExport { store.writeExport(android.net.Uri.fromFile(file)) }
            }
            compose.waitUntil(10000) { store.message == "Backup exported" }
            assertEquals(listOf(exported), BackupCodec.decode(file.readText()).data.snippets)

            compose.runOnUiThread { store.delete(first) }
            add("second", "Kept by a merge")
            load()
            compose.onNodeWithTag("backup-inspect").performScrollTo().performClick()
            compose.onNodeWithTag("backup-contents").performScrollTo().performScrollToNode(hasText("Snippet · $owned first"))
            compose.onNodeWithText("Keyword: !zqfirst", substring = true).assertExists()
            compose.onNodeWithTag("backup-inspect").performScrollTo().performClick()
            apply()
            assertEquals(setOf("$owned first", "$owned second"), titles().toSet())
            assertEquals(titles(), saved())
            assertEquals(exported.copy(id = ""), store.snippets.single { it.title == "$owned first" }.copy(id = ""))

            load()
            compose.onNodeWithTag("backup-policy-REPLACE").performScrollTo().performClick()
            apply()
            assertEquals(listOf(exported), store.snippets.toList())
            assertEquals(listOf("$owned first"), saved())
        } finally {
            file.delete()
            compose.runOnUiThread {
                store.backupCategories = BackupCategory.entries.toSet()
                prefs.edit().apply { if (before == null) remove("snippets") else putString("snippets", before) }.commit()
            }
            compose.waitForIdle()
        }
    }
}
