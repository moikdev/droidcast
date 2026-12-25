package dev.tinycast.android

import android.content.ClipboardManager
import android.content.Intent
import android.view.KeyEvent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Configurator
import android.app.UiAutomation
import org.junit.Assert.*
import org.junit.Before
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PaletteDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val device get() = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    @Before fun reset() {
        Configurator.getInstance().uiAutomationFlags = UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES
        compose.activityRule.scenario.onActivity {
            (it.store.notes + it.store.links + it.store.clips).filter { item -> item.title in listOf("Device test note", "Android docs test", "Shared clip test", "Persistence test") }.forEach { item -> it.store.delete(item.id) }
            it.store.reset()
        }
        compose.waitForIdle()
    }
    @After fun removeTestFixtures() {
        if (compose.activityRule.scenario.state == androidx.lifecycle.Lifecycle.State.DESTROYED) return
        compose.activityRule.scenario.onActivity {
            it.store.dialog = null
            (it.store.notes + it.store.links + it.store.clips + it.store.files).filter { item -> item.title in listOf("Device test note", "Android docs test", "Shared clip test", "Persistence test", "tinycast-test-image.png") }.forEach { item -> it.store.delete(item.id) }
            it.store.reset()
        }
        compose.waitForIdle()
    }
    private fun search(text: String) { compose.onNodeWithTag("search").performTextReplacement(text); compose.waitForIdle() }
    private fun key(code: Int, ctrl: Boolean = false) { device.pressKeyCode(code, if (ctrl) KeyEvent.META_CTRL_ON else 0); compose.waitForIdle() }

    // Android 15 and older send Back as a key. Compose used that press to take the cursor out of the field, and the form stayed.
    @Test fun oneBackClosesTheKeyboardAndTheNextLeavesTheForm() {
        fun keyboard() = compose.runOnUiThread { androidx.core.view.ViewCompat.getRootWindowInsets(compose.activity.window.decorView)
            ?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime()) == true }
        fun settle() = repeat(15) { compose.waitForIdle(); android.os.SystemClock.sleep(60) }
        listOf("new-snippet" to "Create a snippet", "new-link" to "Create a quicklink", "new-note" to "Create a note").forEach { (id, title) ->
            search(title)
            compose.onNodeWithTag("result-$id").performClick()
            compose.waitUntil(10_000) { compose.activity.store.dialog != null && keyboard() }
            settle() // The keyboard slides in, and the palette's own may still be leaving.
            device.pressBack()
            compose.waitUntil(5000) { !keyboard() }
            assertNotNull("$title stays open while its keyboard closes", compose.activity.store.dialog)
            settle()
            device.pressBack()
            compose.waitUntil(5000) { compose.activity.store.dialog == null }
            assertEquals("Only the form closes", androidx.lifecycle.Lifecycle.State.RESUMED, compose.activityRule.scenario.state)
        }
    }

    // A message lies over the lowest row or button for a few seconds.
    @Test fun aTapPutsAMessageAway() {
        compose.mainClock.autoAdvance = false
        try {
            compose.runOnUiThread { compose.activity.store.message = "Fixture message" }
            compose.mainClock.advanceTimeBy(400)
            compose.onNodeWithText("Fixture message").assertIsDisplayed().performTouchInput { click() }
            compose.mainClock.advanceTimeBy(600)
            compose.onNodeWithText("Fixture message").assertDoesNotExist()
            assertNull(compose.activity.store.message)
        } finally { compose.mainClock.autoAdvance = true }
    }

    // Command names, aliases and links are not prose, so the keyboard must not rewrite them.
    @Test fun searchesAliasesAndLinksAreNotAutocorrected() {
        fun check(tag: String, scroll: Boolean = false, autoCorrect: Boolean = false) {
            val field = compose.onNodeWithTag(tag)
            if (scroll) field.performScrollTo()
            field.assertAutoCorrect(tag, autoCorrect)
        }
        fun open(id: String, title: String) { compose.activityRule.scenario.onActivity { it.execute(Command(id, title, "")) }; compose.waitForIdle() }
        check("search")
        open("new-link", "Create a quicklink")
        check("editor-title", scroll = true, autoCorrect = true)
        check("editor-body", scroll = true); check("editor-alias", scroll = true)
        // Notes are prose and keep it.
        open("new-note", "Create a note")
        assertFocusedAutoCorrect("the text of a note", true)
        check("editor-title", autoCorrect = true)
        // What goes into a link is a search or a name. What goes into a snippet is prose.
        for (link in listOf(true, false)) {
            compose.activityRule.scenario.onActivity {
                it.store.snippetSession = SnippetSession(SavedItem("probe", "Docs", "https://example.com/?q={argument name=\"Words\"}"), emptyList(), SnippetSession.capture(it, emptyList()), link)
                it.store.dialog = "snippet-fill"
            }
            compose.waitForIdle()
            check("snippet-argument-Words", autoCorrect = !link)
            compose.activityRule.scenario.onActivity { it.store.dialog = null }; compose.waitForIdle()
        }
        compose.activityRule.scenario.onActivity { it.store.editing = null; it.store.actionCommand = it.store.command("calculator"); it.store.dialog = "alias" }
        check("alias-field")
        open("emoji", "Search emoji"); check("emoji-search")
        open("extensions", "Raycast Store"); check("store-search")
        compose.activityRule.scenario.onActivity { it.store.dialog = null }
        search("Calculator")
        key(KeyEvent.KEYCODE_K, true)
        check("inline-menu-search")
    }
    @Test fun newFindsTheCommandsThatCreateSomething() {
        for ((query, id) in listOf("new note" to "new-note", "new quicklink" to "new-link", "new snippet" to "new-snippet", "new custom command" to "new-custom-command", "new event" to CalendarCommands.CREATE)) {
            search(query); assertEquals(query, id, compose.activity.store.results().first().id)
        }
    }
    @Test fun splitWordStillFindsTheCommand() {
        search("Create a quick link")
        assertEquals("new-link", compose.activity.store.results().first().id)
    }
    @Test fun discoversRealInstalledApps() {
        compose.waitUntil(15000) { compose.activity.store.apps.isNotEmpty() }
        search("@settings")
        compose.onAllNodesWithText("Settings", useUnmergedTree = true)[0].assertIsDisplayed()
        assertTrue(compose.activity.store.results().all { it.kind == Kind.APP })
    }
    @Test fun calculatorResultCopiesToSystemClipboard() {
        search("(24 + 6) * 8")
        compose.onNodeWithTag("result-result").assertExists().performClick()
        compose.activityRule.scenario.onActivity {
            assertEquals("240", it.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text.toString())
        }
    }
    @Test fun conversionShowsAccurateResult() { search("10 km to mi"); compose.onNodeWithTag("result-result").assertTextContains("6.213711922 mi") }
    @Test fun keyboardCreatesAndSavesNote() {
        key(KeyEvent.KEYCODE_N, true)
        compose.onNodeWithTag("editor-title").performTextReplacement("Device test note")
        compose.runOnUiThread { compose.activity.noteField().setText("Written on the Android tablet.") }
        key(KeyEvent.KEYCODE_S, true)
        compose.onNodeWithTag("editor-title").assertDoesNotExist()
        search("#Device test note")
        compose.onAllNodesWithText("Device test note", useUnmergedTree = true)[0].assertIsDisplayed()
        compose.onNodeWithTag("result-${compose.activity.store.notes.first { it.title == "Device test note" }.id}").performClick(); compose.waitForIdle()
        compose.runOnUiThread { assertEquals("Written on the Android tablet.", compose.activity.noteText()) }
        key(KeyEvent.KEYCODE_ESCAPE)
    }
    @Test fun quicklinkCreationAndArgumentEncoding() {
        search("Create a quicklink")
        compose.onNodeWithTag("result-new-link").performClick()
        compose.onNodeWithTag("editor-title").performTextReplacement("Android docs test")
        compose.onNodeWithTag("editor-body").performTextReplacement("https://developer.android.com/s/results?q={query}")
        compose.onNodeWithTag("editor-alias").performTextReplacement("docs")
        compose.onNodeWithTag("save-editor").performClick()
        search("docs compose tablet")
        compose.activityRule.scenario.onActivity {
            val result = it.store.results().first()
            assertEquals("Android docs test", result.title)
            assertEquals("https://developer.android.com/s/results?q=compose%20tablet", result.payload)
        }
    }
    @Test fun quicklinkRejectsInvalidUrl() {
        search("Create a quicklink"); compose.onNodeWithTag("result-new-link").performClick()
        compose.onNodeWithTag("editor-title").performTextReplacement("Invalid")
        compose.onNodeWithTag("editor-body").performTextReplacement("javascript:alert(1)")
        compose.onNodeWithTag("save-editor").performClick()
        compose.onNodeWithText("Droidcast does not open javascript: links").assertIsDisplayed()
    }
    @Test fun arrowNavigationAndPinShortcut() {
        search("Calculator")
        val before = compose.activity.store.pins.contains("calculator")
        key(KeyEvent.KEYCODE_D, true)
        assertEquals(!before, compose.activity.store.pins.contains("calculator"))
        key(KeyEvent.KEYCODE_D, true)
        search("")
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals(1, compose.activity.store.selected)
        key(KeyEvent.KEYCODE_DPAD_UP)
        assertEquals(0, compose.activity.store.selected)
    }
    @Test fun keyboardActionsAndEscape() {
        search("Calculator"); key(KeyEvent.KEYCODE_K, true)
        compose.onNodeWithTag("action-Set alias").assertIsDisplayed()
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        key(KeyEvent.KEYCODE_ESCAPE)
        compose.onNodeWithTag("action-Set alias").assertDoesNotExist()
        key(KeyEvent.KEYCODE_ESCAPE)
        assertEquals("", compose.activity.store.query)
    }
    /** Android 8 shows a search button there, newer versions a search field. */
    private fun rootSettingsSearch() = androidx.test.uiautomator.By.pkg("com.android.settings").let {
        if (android.os.Build.VERSION.SDK_INT >= 28) it.text("Search Settings")
        else it.desc(java.util.regex.Pattern.compile("search.*", java.util.regex.Pattern.CASE_INSENSITIVE)).clickable(true)
    }
    @Test fun launchingSettingsWorks() {
        compose.activityRule.scenario.onActivity { it.startActivity(Intent(android.provider.Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)) }
        val settingsSearch = device.wait(androidx.test.uiautomator.Until.findObject(rootSettingsSearch()), 7000)
        assertNotNull("Root Settings search entry", settingsSearch)
        settingsSearch!!.click()
        assertTrue("Warm Settings search must open", device.wait(androidx.test.uiautomator.Until.hasObject(androidx.test.uiautomator.By.clazz("android.widget.EditText")), 7000))
        device.executeShellCommand("am start -W -n dev.tinycast.android/.MainActivity")
        compose.waitForIdle()
        search("Android settings"); compose.onNodeWithTag("result-settings").performClick()
        device.wait(androidx.test.uiautomator.Until.hasObject(androidx.test.uiautomator.By.pkg("com.android.settings")), 5000)
        assertEquals("com.android.settings", device.currentPackageName)
        assertTrue("Root command must leave the warm search page", device.wait(androidx.test.uiautomator.Until.hasObject(rootSettingsSearch()), 7000))
        device.waitForIdle()
        val evidence = java.io.File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir, "shortcut-evidence").apply { mkdirs() }
        device.takeScreenshot(java.io.File(evidence, "root-settings.png"))
        device.pressBack()
    }
    @Test fun sharedTextCanBeSavedAndSearched() {
        val initialIntent = Intent(compose.activity.intent)
        compose.activityRule.scenario.onActivity {
            it.onNewIntent(Intent(it, MainActivity::class.java).setAction(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "Useful shared tablet text"))
        }
        // Shared text is reviewed before it can be saved.
        compose.waitUntil(5000) { compose.activity.store.dialog == "text-input" }
        compose.onNodeWithTag("text-input-content").assertTextContains("Useful shared tablet text")
        compose.onNodeWithTag("text-input-save-clip").performScrollTo().performClick()
        compose.waitUntil(5000) { compose.activity.store.dialog == "clip" }
        compose.onNodeWithTag("editor-title").performTextReplacement("Shared clip test")
        compose.onNodeWithTag("save-editor").performClick()
        search("Useful shared tablet")
        compose.onAllNodesWithText("Shared clip test", useUnmergedTree = true)[0].assertIsDisplayed()
        compose.activityRule.scenario.onActivity { it.intent = initialIntent }
    }
    @Test fun storageSurvivesRepositoryRecreation() {
        compose.activityRule.scenario.onActivity {
            val id = it.store.save("notes", "Persistence test", "Survives recreation")
            it.store.togglePin(id)
            it.store.setAlias(id, "persist")
            val recreated = PaletteStore(it.application)
            assertTrue(recreated.notes.any { n -> n.id == id && n.body == "Survives recreation" })
            assertTrue(id in recreated.pins)
            assertEquals("persist", recreated.aliases[id])
            it.store.delete(id)
        }
    }
    @Test fun actionMenuCanSetAliasAndDeleteNote() {
        var id = ""
        compose.activityRule.scenario.onActivity { id = it.store.save("notes", "Device test note", "Alias and deletion fixture") }
        search("#Device test note")
        key(KeyEvent.KEYCODE_K, true)
        compose.onNodeWithTag("action-Set alias").assertIsDisplayed()
        // Shared alias/delete component regression. Separate settings routing has its own device tests.
        compose.activityRule.scenario.onActivity { it.store.dialog = "alias" }
        compose.onNodeWithTag("alias-field").performTextReplacement("testmemo")
        compose.onNodeWithTag("save-alias").performClick()
        search("testmemo")
        assertEquals(id, compose.activity.store.results().first().id)
        key(KeyEvent.KEYCODE_K, true)
        // Walk to the row by keyboard, however many actions come before it.
        fun deleteSelected() = compose.onAllNodes(hasTestTag("action-Delete from Droidcast") and isSelected()).fetchSemanticsNodes().isNotEmpty()
        for (step in 0 until 30) { if (deleteSelected()) break; key(KeyEvent.KEYCODE_DPAD_DOWN) }
        compose.onNodeWithTag("action-Delete from Droidcast").assertIsSelected().assertIsDisplayed()
        key(KeyEvent.KEYCODE_ENTER)
        compose.onNodeWithTag("confirm-delete").performClick()
        // Its copy among the deleted notes is written first.
        compose.waitUntil(5000) { compose.activity.store.notes.none { it.id == id } }
        assertFalse(id in compose.activity.store.aliases)
    }
    @Test fun documentPickerGrantsAndStoresRecentFile() {
        search("Open a document")
        compose.onNodeWithTag("result-browse-files").performClick()
        assertTrue(device.wait(androidx.test.uiautomator.Until.hasObject(androidx.test.uiautomator.By.pkg(documentPickerPackage())), 5000))
        val menu = device.findObject(androidx.test.uiautomator.By.desc("Show roots"))
        menu?.click()
        device.waitForIdle()
        val downloads = device.findObject(androidx.test.uiautomator.UiSelector().resourceId("android:id/title").text("Downloads"))
        assertTrue("Downloads picker root", downloads.waitForExists(5000))
        downloads.click()
        assertTrue(device.wait(androidx.test.uiautomator.Until.gone(androidx.test.uiautomator.By.text("Open from")), 5000))
        val pickerSearch = device.wait(androidx.test.uiautomator.Until.findObject(androidx.test.uiautomator.By.descContains("Search")), 5000)
        assertNotNull("Document picker search control", pickerSearch)
        pickerSearch!!.click()
        val query = device.wait(androidx.test.uiautomator.Until.findObject(androidx.test.uiautomator.By.res(java.util.regex.Pattern.compile(".*:id/search_src_text"))), 5000)
        assertNotNull("Document picker search field", query)
        query!!.text = "tinycast-test-image.png"
        device.pressKeyCode(KeyEvent.KEYCODE_ENTER)
        val file = device.wait(androidx.test.uiautomator.Until.findObject(androidx.test.uiautomator.By.res("android:id/title").text("tinycast-test-image.png")), 5000)
        assertNotNull("Push the test image into /sdcard/Download before running", file)
        file!!.click()
        try {
            compose.waitUntil(5000) { compose.activity.store.files.any { it.title == "tinycast-test-image.png" } }
        } catch (error: Throwable) {
            device.takeScreenshot(java.io.File(compose.activity.filesDir, "picker-failure.png"))
            device.dumpWindowHierarchy(java.io.File(compose.activity.filesDir, "picker-failure.xml"))
            throw error
        }
        val saved = compose.activity.store.files.first { it.title == "tinycast-test-image.png" }
        // The row appears first; lasting access follows once the reference is safely on disk.
        compose.waitUntil(5000) { compose.activity.contentResolver.persistedUriPermissions.any { grant -> grant.uri.toString() == saved.body && grant.isReadPermission } }
        search("tinycast-test-image")
        compose.onNodeWithTag("result-${saved.id}").performClick()
        assertTrue(device.wait(androidx.test.uiautomator.Until.hasObject(androidx.test.uiautomator.By.pkg("com.google.android.apps.photos")), 5000))
        device.pressBack()
    }
}
