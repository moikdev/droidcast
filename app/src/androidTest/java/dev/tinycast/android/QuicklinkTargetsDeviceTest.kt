package dev.tinycast.android

import android.app.Activity
import android.app.Instrumentation
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.view.KeyEvent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import java.util.UUID
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Fields beside the search, the chosen app, files and folders, fallbacks and reviewed text. Files use Android's real picker. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class QuicklinkTargetsDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private val context get() = instrumentation.targetContext
    private val store get() = compose.activity.store
    private val picker = "com.google.android.documentsui"
    private val gone = "com.example.droidcast.gone"
    private val name = "Droidcast-quicklink-${UUID.randomUUID()}"
    private var original = emptyMap<String, Any?>()
    private var grants = emptySet<Uri>()
    private var media: Uri? = null
    private var folderMade = false
    private val opened = mutableListOf<Intent>()
    private var catchPicker = false
    private val monitor = object : Instrumentation.ActivityMonitor() {
        override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
            // A missing app goes on to Android, which reports it itself.
            if (intent.`package` == gone || !(intent.action == Intent.ACTION_VIEW || catchPicker && intent.action == Intent.ACTION_OPEN_DOCUMENT)) return null
            opened += Intent(intent)
            return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
        }
    }

    @Before fun prepare() {
        original = context.getSharedPreferences("palette", Context.MODE_PRIVATE).all.toMap()
        grants = context.contentResolver.persistedUriPermissions.map { it.uri }.toSet()
        compose.waitUntil(15_000) { !store.loading && !store.folderSearch.loading }
        compose.runOnUiThread { store.reset() }
        compose.waitForIdle()
        instrumentation.addMonitor(monitor)
    }
    @After fun restore() {
        instrumentation.removeMonitor(monitor)
        repeat(4) { if (device.currentPackageName == picker) { device.pressBack(); device.wait(Until.gone(By.pkg(picker)), 1000) } }
        context.contentResolver.persistedUriPermissions.filter { it.uri !in grants }
            .forEach { context.contentResolver.releasePersistableUriPermission(it.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        media?.let { context.contentResolver.delete(it, null, null) }
        if (folderMade) device.executeShellCommand("rm -rf /sdcard/Download/$name")
        restorePalettePreferences(context, original)
    }

    private fun add(title: String, link: String): String {
        val id = compose.runOnUiThread { store.save("links", title, link) }
        compose.waitForIdle()
        return id
    }
    private fun search(text: String) { compose.onNodeWithTag("search").performTextReplacement(text); compose.waitForIdle() }
    private fun click(tag: String) { compose.onNodeWithTag(tag).performClick(); compose.waitForIdle() }
    private fun press(key: Int, meta: Int = 0) { device.pressKeyCode(key, meta); compose.waitForIdle() }
    private fun field(name: String) = compose.onNodeWithTag("quicklink-argument-$name")
    /** Keys and closing menus move focus a few frames later on a slow device. */
    private fun focused(tag: String): SemanticsNodeInteraction {
        compose.waitUntil(5000) { compose.onAllNodes(hasTestTag(tag) and isFocused()).fetchSemanticsNodes().isNotEmpty() }
        return compose.onNodeWithTag(tag)
    }
    private fun focusedField(name: String) = focused("quicklink-argument-$name")
    private fun awaitOpened(): Intent {
        compose.waitUntil(8000) { opened.isNotEmpty() && compose.activityRule.scenario.state == Lifecycle.State.DESTROYED }
        return opened.single()
    }
    private fun action(label: String) {
        compose.onNodeWithTag("inline-menu-choices").performScrollToNode(hasTestTag("action-$label"))
        click("action-$label")
    }
    private fun placement() = ArgumentPlacement.of(compose.activity.resources.configuration)

    @Test fun fieldsWorkFromTheKeyboardWithoutMovingTheSearch() {
        val id = add("Quicklink keys", "https://example.invalid/{argument name=\"One\"}/{argument name=\"Two\"}/{argument name=\"Three\" default=\"3\"}")
        val before = compose.onNodeWithTag("search").fetchSemanticsNode().positionInWindow
        search("Quicklink keys")
        if (placement() == ArgumentPlacement.HEADER) field("One").assertIsDisplayed() else field("One").assertDoesNotExist()
        focused("search")
        press(KeyEvent.KEYCODE_ENTER)
        assertTrue(opened.isEmpty())
        focusedField("One").performTextInput("a b")
        press(KeyEvent.KEYCODE_TAB)
        focusedField("Two")
        press(KeyEvent.KEYCODE_DEL)
        focusedField("One").assertTextContains("a b")
        press(KeyEvent.KEYCODE_ESCAPE)
        focused("search").assertTextContains("Quicklink keys")
        press(KeyEvent.KEYCODE_TAB); focusedField("One")
        press(KeyEvent.KEYCODE_ENTER)
        focusedField("Two").performTextInput("c/d")
        press(KeyEvent.KEYCODE_TAB); focusedField("Three")
        press(KeyEvent.KEYCODE_TAB, KeyEvent.META_SHIFT_ON); focusedField("Two")
        press(KeyEvent.KEYCODE_TAB, KeyEvent.META_SHIFT_ON); focusedField("One")
        press(KeyEvent.KEYCODE_TAB, KeyEvent.META_SHIFT_ON); focused("search")
        assertEquals(before, compose.onNodeWithTag("search").fetchSemanticsNode().positionInWindow)
        val current = store
        press(KeyEvent.KEYCODE_ENTER)
        assertEquals("https://example.invalid/a%20b/c%2Fd/3", awaitOpened().dataString)
        assertEquals(1, current.usage[id])
    }

    @Test fun fieldsAreReadableByTouchAndTalkBack() {
        val id = add("Quicklink touch", "https://example.invalid/{argument name=\"Words\"}/{argument name=\"Sort\" options=\"new, old\"}/{argument name=\"Page\" default=\"1\"}")
        search("Quicklink touch"); click("result-$id")
        focusedField("Words").assertContentDescriptionEquals("Words, required")
        field("Page").assertContentDescriptionEquals("Page, optional, uses 1 when empty")
        for (tag in listOf("Words", "Sort", "Page")) field(tag).assertHeightIsAtLeast(48.dp)
        for (typed in listOf("", "text", "")) {
            field("Words").performTextReplacement(typed)
            assertEquals("Same height with \"$typed\"", field("Sort").fetchSemanticsNode().size.height, field("Words").fetchSemanticsNode().size.height)
        }
        field("Sort").performScrollTo().assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Nothing chosen"))
        field("Sort").performClick(); click("quicklink-option-old")
        focusedField("Sort").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "old"))
        field("Words").assert(SemanticsMatcher.expectValue(SemanticsProperties.Error, "Words is required"))
        click("result-$id")
        assertTrue(opened.isEmpty())
        focusedField("Words").performTextInput("x")
        // A choice also opens and answers from the keyboard.
        press(KeyEvent.KEYCODE_TAB); focusedField("Sort")
        press(KeyEvent.KEYCODE_DEL); field("Sort").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Nothing chosen"))
        press(KeyEvent.KEYCODE_ENTER); compose.onNodeWithTag("quicklink-option-new").assertIsDisplayed()
        press(KeyEvent.KEYCODE_ENTER)
        focusedField("Sort").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "new"))
        press(KeyEvent.KEYCODE_ENTER)
        assertEquals("https://example.invalid/x/new/1", awaitOpened().dataString)
    }

    @Test fun anEmptyChoiceCountsAsAnAnswer() {
        val id = add("Quicklink none", "https://example.invalid/{argument name=\"Sort\" options=\"new, old\"}/{argument name=\"Sort\" default=\"\" options=\"new, old\"}/end")
        search("Quicklink none"); click("result-$id")
        focusedField("Sort").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Nothing chosen"))
        assertTrue(opened.isEmpty())
        field("Sort").performClick()
        compose.onNodeWithTag("quicklink-option-").assertTextEquals("None")
        click("quicklink-option-")
        focusedField("Sort").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "None"))
        press(KeyEvent.KEYCODE_ENTER)
        assertEquals("https://example.invalid///end", awaitOpened().dataString)
    }

    @Test fun fieldsFitAtEveryInterfaceSizeAndDoNotCorrectWords() {
        val before = InterfaceSize.current
        try {
            val id = add("Quicklink size", "https://example.invalid/{argument name=\"Words\"}/{argument name=\"Sort\" options=\"new, old\"}")
            for (size in InterfaceSize.entries) {
                compose.runOnUiThread { store.reset(); InterfaceSize.current = size }; compose.waitForIdle()
                search("Quicklink size"); click("result-$id")
                val placement = placement()
                if (placement == ArgumentPlacement.NONE) { compose.onNodeWithTag("snippet-argument-Words").assertExists(); continue }
                focusedField("Words").assertAutoCorrect("Words", false)
                val palette = compose.onNodeWithTag("palette").fetchSemanticsNode().boundsInWindow
                val fields = compose.onNodeWithTag("quicklink-arguments").fetchSemanticsNode().boundsInWindow
                assertTrue("$size $fields in $palette", fields.left >= palette.left && fields.right <= palette.right)
                val search = compose.onNodeWithTag("search").fetchSemanticsNode().boundsInWindow
                assertTrue("$size leaves room to type", search.width >= 180 * context.resources.displayMetrics.density)
                assertTrue("$size", if (placement == ArgumentPlacement.HEADER) fields.left >= search.right else fields.top >= search.bottom)
            }
        } finally { compose.runOnUiThread { InterfaceSize.current = before } }
    }

    // A link's values are searches and names. A snippet's are prose.
    @Test fun theFillInScreenCorrectsWordsForSnippetsOnly() {
        for ((kind, corrects) in listOf("links" to false, "snippets" to true)) {
            val body = "https://example.invalid/{selection}/{argument name=\"Words\"}"
            val id = compose.runOnUiThread { store.reset(); store.save(kind, "Quicklink words $kind", body) }
            compose.waitForIdle()
            search("Quicklink words $kind"); click("result-$id")
            for (tag in listOf("snippet-selection", "snippet-argument-Words")) compose.onNodeWithTag(tag).performScrollTo().assertAutoCorrect("$kind $tag", corrects)
        }
        assertTrue(opened.isEmpty())
    }

    @Test fun sharedTextReplacesAFormAndItsProblem() {
        val id = add("Quicklink replaced", QuicklinkApps.join("https://example.com/{selection}", gone))
        search("Quicklink replaced"); click("result-$id")
        compose.onNodeWithTag("snippet-selection").performTextInput("typed"); click("snippet-copy")
        compose.onNodeWithTag("quicklink-problem").assertIsDisplayed()
        // The filled-in form is still underneath, so a link from outside waits for an answer first.
        assertTrue(CommandLinks.hasForm(store))
        compose.runOnUiThread { store.receiveTextReview(TextInputOrigin.SHARE) { TextIntentPayload("shared", true) } }
        compose.waitForIdle()
        assertNull(store.quicklinkProblem); assertNull(store.snippetSession)
        compose.onNodeWithTag("text-input-quicklink").assertExists()
    }

    @Test fun typingAnotherSearchPutsTheFieldsAway() {
        val id = add("Quicklink leave", "https://example.invalid/{query}")
        search("Quicklink leave"); click("result-$id")
        focusedField("Argument")
        search("settings")
        field("Argument").assertDoesNotExist()
        compose.onNodeWithTag("search").assertTextContains("settings")
        assertTrue(opened.isEmpty())
    }

    @Test fun theChosenAppIsSavedWithTheLinkAndUsed() {
        val expected = QuicklinkApps.accepting(context, LinkTarget.parse("https://example.com").intent()).first()
        search("Create a quicklink"); click("result-new-link")
        compose.onNodeWithTag("editor-title").performTextReplacement("Quicklink app")
        compose.onNodeWithTag("editor-body").performTextReplacement("example.com/{query}")
        compose.onNodeWithTag("quicklink-app").performScrollTo().performClick()
        compose.waitUntil(8000) { compose.onAllNodesWithTag("quicklink-app-${expected.id}").fetchSemanticsNodes().isNotEmpty() }
        click("quicklink-app-${expected.id}")
        compose.onNodeWithTag("quicklink-app").assertTextContains(expected.label)
        click("save-editor")
        val saved = store.links.first { it.title == "Quicklink app" }
        assertEquals("intent://example.com/{query}#Intent;scheme=https;package=${expected.id};end", saved.body)
        val backup = BackupCodec.encode(BackupData(links = listOf(saved)), setOf(BackupCategory.LINKS))
        assertEquals(listOf(saved), BackupCodec.decode(backup).data.links)
        search("Quicklink app"); compose.onNodeWithTag("result-${saved.id}").assertContentDescriptionContains("https://example.com/{query}", substring = true)
        click("result-${saved.id}")
        field("Argument").performTextInput("a b"); press(KeyEvent.KEYCODE_ENTER)
        awaitOpened().let { assertEquals("https://example.com/a%20b", it.dataString); assertEquals(expected.id, it.`package`); assertNull(it.component) }
    }

    /** The test app takes this address from other apps, but does not offer it to browsers. Android 12 and later leave such an app out themselves. */
    @SdkSuppress(maxSdkVersion = 30)
    @Test fun onlyAppsThatCanOpenTheLinkAreOffered() {
        val address = "https://quicklink.invalid/a"
        val fixture = instrumentation.context.packageName
        assertTrue(QuicklinkApps.accepting(context, Intent(Intent.ACTION_VIEW, Uri.parse(address))).any { it.id == fixture })
        search("Create a quicklink"); click("result-new-link")
        compose.onNodeWithTag("editor-body").performTextReplacement(address)
        compose.onNodeWithTag("quicklink-app").performScrollTo().performClick()
        compose.waitUntil(8000) { compose.onAllNodes(hasTestTag("quicklink-app-default") or hasTestTag("quicklink-app-problem")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("quicklink-app-$fixture").assertDoesNotExist()
    }

    @Test fun fieldsRunTheirOwnQuicklinkWhenALaterResultMovesTheList() {
        val id = add("Quicklink moved", "https://example.invalid/{argument name=\"One\"}/{argument name=\"Two\"}")
        search("Quicklink moved"); click("result-$id")
        focusedField("One").performTextInput("a")
        val other = add("Quicklink moved", "https://example.invalid/other")
        assertEquals("Another row is selected now", other, store.results()[store.selected].id)
        press(KeyEvent.KEYCODE_ENTER)
        assertEquals("Quicklink moved", store.query); assertTrue(opened.isEmpty())
        focusedField("Two").performTextInput("b")
        press(KeyEvent.KEYCODE_ENTER)
        assertEquals("https://example.invalid/a/b", awaitOpened().dataString)
    }

    @Test fun typedValuesMoveToTheFillInScreenWhenTheFieldsNoLongerFit() {
        val id = add("Quicklink turned", "https://example.invalid/{argument name=\"Words\"}/{argument name=\"Sort\" options=\"new, old\"}")
        search("Quicklink turned"); click("result-$id")
        focusedField("Words").performTextInput("a b")
        field("Sort").performScrollTo().performClick(); click("quicklink-option-old")
        compose.runOnUiThread {
            val session = SnippetSession(store.links.first { it.id == id }, emptyList(), SnippetSession.capture(compose.activity, emptyList()), link = true)
            assertEquals(QuicklinkArguments.Step.FILL, store.quicklinkArguments.next(store, session, ArgumentPlacement.NONE))
            assertEquals("https://example.invalid/a%20b/old", (session.expansion as SnippetExpansion.Ready).text)
        }
    }

    @Test fun sharedTextWithTwoLinesFillsAFieldAndAsksForTheRest() {
        val id = add("Quicklink shared", "https://example.invalid/{argument name=\"Kind\" options=\"note, task\"}?q={argument name=\"Text\"}")
        compose.runOnUiThread { store.receiveTextReview(TextInputOrigin.SHARE) { TextIntentPayload("one\ntwo", true) }; store.dialog = "text-input" }
        compose.waitForIdle()
        compose.onNodeWithTag("text-input-quicklink").performScrollTo().performClick(); compose.waitForIdle()
        click("text-quicklink-$id")
        if (placement() != ArgumentPlacement.NONE) {
            focusedField("Kind"); assertTrue(opened.isEmpty())
            field("Kind").performClick(); click("quicklink-option-task")
            focusedField("Kind"); press(KeyEvent.KEYCODE_ENTER)
            assertEquals("https://example.invalid/task?q=one%0Atwo", awaitOpened().dataString)
        }
    }

    @Test fun aMissingAppOffersTheDefaultOne() {
        val id = add("Quicklink gone", QuicklinkApps.join("https://example.com/a", gone))
        search("Quicklink gone"); click("result-$id")
        compose.onNodeWithTag("quicklink-problem").assertTextEquals("The app it opens with is not installed: $gone")
        assertEquals(0, store.usage[id] ?: 0)
        click("quicklink-problem-edit")
        compose.onNodeWithTag("editor-body").assertTextContains("https://example.com/a")
        compose.onNodeWithTag("quicklink-app").assertTextContains("$gone (not installed)")
        click("cancel-editor")
        search("Quicklink gone"); click("result-$id"); click("quicklink-problem-fix")
        awaitOpened().let { assertEquals("https://example.com/a", it.dataString); assertNull(it.`package`) }
    }

    @Test fun theKeysShownInActionsOpenTheDefaultAppFromTheList() {
        add("Quicklink keys shown", QuicklinkApps.join("https://example.com/a", gone))
        search("Quicklink keys shown")
        press(KeyEvent.KEYCODE_ENTER, KeyEvent.META_CTRL_ON)
        awaitOpened().let { assertEquals("https://example.com/a", it.dataString); assertNull(it.`package`) }
    }

    @Test fun typedTextIsOfferedToQuicklinks() {
        val id = add("Quicklink fallback", QuicklinkApps.join("https://example.com/?q={query}", gone))
        val plain = add("Quicklink plain", "https://example.com")
        search("zebra & co")
        compose.onNodeWithTag("results").performScrollToNode(hasTestTag("result-fallback-$id"))
        compose.onNodeWithText("Use “zebra & co” with…").assertExists()
        assertTrue(store.results().none { it.id == "fallback-$plain" })
        assertTrue("Quicklinks never outrank a result", store.results().indexOfFirst { it.id == "web" } < store.results().indexOfFirst { it.id == "fallback-$id" })
        compose.onNodeWithTag("result-fallback-$id").performSemanticsAction(SemanticsActions.OnLongClick); compose.waitForIdle()
        action("Pin command")
        assertTrue(id in store.pins)
        compose.onNodeWithTag("results").performScrollToNode(hasTestTag("result-fallback-$id"))
        compose.onNodeWithTag("result-fallback-$id").performSemanticsAction(SemanticsActions.OnLongClick); compose.waitForIdle()
        compose.onNodeWithTag("inline-menu-choices").performScrollToNode(hasTestTag("action-Open with default app"))
        press(KeyEvent.KEYCODE_ENTER, KeyEvent.META_CTRL_ON)
        awaitOpened().let { assertEquals("https://example.com/?q=zebra%20%26%20co", it.dataString); assertNull(it.`package`) }
    }

    @Test fun reviewedTextFillsAChosenQuicklink() {
        val id = add("Quicklink reviewed", "https://example.invalid/?q={selection}")
        compose.runOnUiThread { store.receiveTextReview(TextInputOrigin.SHARE) { TextIntentPayload("first line\n& second", true) }; store.dialog = "text-input" }
        compose.waitForIdle()
        compose.onNodeWithTag("text-input-quicklink").performScrollTo().performClick(); compose.waitForIdle()
        assertTrue(opened.isEmpty())
        val current = store
        click("text-quicklink-$id")
        assertEquals("https://example.invalid/?q=first%20line%0A%26%20second", awaitOpened().dataString)
        assertNull(current.textReview); assertNull(current.extensions.reviewedText.preview)
    }

    @Test fun aRestoredFileQuicklinkAsksForItsFile() {
        val file = add("Quicklink restored", QuicklinkFile("report 1.pdf", false).body)
        search("Quicklink restored"); click("result-$file")
        compose.waitUntil(8000) { store.dialog == "link-problem" }
        compose.onNodeWithTag("quicklink-problem").assertTextContains("report 1.pdf", substring = true).assertTextContains("Backups keep its name", substring = true)
        compose.onNodeWithText("Choose file").assertIsDisplayed()
        press(KeyEvent.KEYCODE_ESCAPE)
        assertNull(store.dialog); assertTrue(opened.isEmpty())
    }

    private fun makeFile() {
        media = requireNotNull(context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "$name.txt"); put(MediaStore.MediaColumns.MIME_TYPE, "text/plain"); put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/")
        }))
        context.contentResolver.openOutputStream(media!!)!!.use { it.write("quicklink fixture".toByteArray()) }
    }
    private fun tapNow(selector: androidx.test.uiautomator.BySelector) = try { device.findObject(selector)?.click() != null }
        catch (_: androidx.test.uiautomator.StaleObjectException) { false }
    private fun tapPicker(text: String) {
        val end = android.os.SystemClock.uptimeMillis() + 10_000
        while (!tapNow(By.pkg(picker).text(text))) { if (android.os.SystemClock.uptimeMillis() > end) missingControl(text); device.waitForIdle(300) }
    }
    private fun missingControl(text: String): Nothing {
        device.takeScreenshot(java.io.File(context.filesDir, "quicklink-picker.png"))
        throw AssertionError("No picker control: $text")
    }
    /** The picker opens wherever it was last used, so go to Downloads until [text] is listed. */
    private fun tapInDownloads(text: String) {
        assertTrue("Android's file picker opens", device.wait(Until.hasObject(By.pkg(picker)), 20_000))
        val end = android.os.SystemClock.uptimeMillis() + 20_000
        while (true) {
            device.waitForIdle()
            if (tapNow(By.pkg(picker).text(text))) return
            // A folder picker can start at the storage root, which lists the same place as "Download".
            tapNow(By.res("android:id/title").text("Downloads")) || tapNow(By.res("android:id/title").text("Download")) || tapNow(By.desc("Show roots"))
            if (android.os.SystemClock.uptimeMillis() > end) missingControl(text)
            Thread.sleep(700)
        }
    }
    private fun awaitEditorFile(title: String) = compose.waitUntil(15_000) {
        compose.onAllNodes(hasTestTag("quicklink-file") and hasText(title)).fetchSemanticsNodes().isNotEmpty() && compose.activity.hasWindowFocus()
    }
    /** Creates a file quicklink the way a person does. */
    private fun pickFile(): SavedItem {
        makeFile()
        search("Create a quicklink"); click("result-new-link")
        compose.onNodeWithTag("quicklink-choose-file").performScrollTo().performClick()
        tapInDownloads("$name.txt")
        awaitEditorFile("$name.txt")
        compose.onNodeWithTag("editor-title").assertTextContains("$name.txt")
        click("save-editor")
        val saved = store.links.first { it.title == "$name.txt" }
        assertEquals("droidcast-file:$name.txt", saved.body)
        compose.waitUntil(8000) { reads(saved) }
        return saved
    }
    private fun address(item: SavedItem) = store.quicklinkFiles.address(item)?.let(Uri::parse)
    private fun reads(item: SavedItem) = context.contentResolver.persistedUriPermissions.any { it.uri == address(item) && it.isReadPermission }

    @SdkSuppress(minSdkVersion = 31)
    @Test fun aPickedFileOpensAndItsAddressStaysOutOfBackups() {
        val saved = pickFile()
        val uri = address(saved)!!
        assertEquals("content", uri.scheme)
        val backup = BackupCodec.encode(BackupData(links = store.links), setOf(BackupCategory.LINKS))
        assertFalse(backup, "content:" in backup || uri.authority!! in backup)
        compose.activityRule.scenario.recreate(); compose.waitForIdle()
        search(saved.title); click("result-${saved.id}")
        awaitOpened().let {
            assertEquals(uri, it.data); assertEquals("text/plain", it.type)
            assertTrue(it.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0); assertEquals(0, it.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
    }

    @SdkSuppress(minSdkVersion = 31)
    @Test fun aDeletedFileIsExplainedAndUnusedAccessIsGivenUp() {
        val saved = pickFile()
        val uri = address(saved)
        compose.runOnUiThread { store.duplicateQuicklink(saved.id) }
        val copy = store.links.first { it.title == "${saved.title} copy" }
        assertEquals(uri, address(copy))
        compose.runOnUiThread { store.delete(saved.id) }
        compose.runOnUiThread { store.message = null }
        device.waitForIdle(); Thread.sleep(1000)
        assertTrue("The copy still uses it", reads(copy))
        context.contentResolver.delete(media!!, null, null); media = null
        search(copy.title); click("result-${copy.id}")
        compose.waitUntil(10_000) { store.dialog == "link-problem" }
        compose.onNodeWithTag("quicklink-problem").assertTextContains("can't reach", substring = true)
        assertTrue(opened.isEmpty())
        press(KeyEvent.KEYCODE_ESCAPE)
        compose.runOnUiThread { store.delete(copy.id) }
        compose.waitUntil(8000) { context.contentResolver.persistedUriPermissions.none { it.uri == uri } }
    }

    @SdkSuppress(minSdkVersion = 31)
    @Test fun aPickedFolderOpensInAndroidsPicker() {
        folderMade = true
        device.executeShellCommand("mkdir -p /sdcard/Download/$name")
        search("Create a quicklink"); click("result-new-link")
        compose.onNodeWithTag("quicklink-choose-folder").performScrollTo().performClick()
        tapInDownloads(name); tapPicker("USE THIS FOLDER"); tapPicker("ALLOW")
        awaitEditorFile(name)
        compose.onNodeWithTag("quicklink-app").assertDoesNotExist()
        click("save-editor")
        val saved = store.links.first { it.title == name }
        assertEquals("droidcast-folder:$name", saved.body)
        compose.waitUntil(8000) { reads(saved) }
        catchPicker = true
        search(name); click("result-${saved.id}")
        compose.waitUntil(8000) { opened.isNotEmpty() }
        @Suppress("DEPRECATION") val initial = opened.single().getParcelableExtra<Uri>(DocumentsContract.EXTRA_INITIAL_URI)
        assertEquals(QuicklinkFiles.treeDocument(address(saved)!!), initial)
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, opened.single().action)
        val uri = address(saved)
        compose.runOnUiThread { store.delete(saved.id) }
        compose.waitUntil(8000) { context.contentResolver.persistedUriPermissions.none { it.uri == uri } }
    }
}
