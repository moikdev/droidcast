package dev.tinycast.android

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.StrictMode
import android.provider.DocumentsContract
import android.view.KeyEvent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The real sync engine and page against a document provider in another process, reached only through URI grants. */
@RunWith(AndroidJUnit4::class)
class SettingsFileDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<SettingsActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val control = Uri.parse("content://dev.tinycast.android.test.settingscontrol")
    private val store get() = compose.activity.store
    private val file by lazy { SettingsFile.get(context) }
    private var original = emptyMap<String, Any?>()

    @Before fun setup() {
        original = context.getSharedPreferences("palette", Context.MODE_PRIVATE).all.toMap()
        call("clear")
        compose.waitUntil(15_000) { !store.loading && !store.emoji.loading }
        compose.runOnUiThread { store.resetShortcuts(); store.emoji.saveGridColumns(6); compose.activity.selectPage("settings-file") }
        compose.waitUntil(5000) { file.loaded && !file.busy }
    }
    @After fun cleanup() {
        call("slow") { putLong("millis", 0) }
        compose.runOnUiThread { file.turnOff() }
        compose.waitUntil(15_000) { !file.busy && file.status == SettingsFileStatus.Off && file.question == null }
        restorePalettePreferences(context, original)
        call("clear")
        assertTrue("Turning off releases the file", context.contentResolver.persistedUriPermissions.none { it.uri.authority == "dev.tinycast.android.test.settingsdocuments" })
    }

    private fun call(method: String, id: String? = null, extras: Bundle.() -> Unit = {}): Bundle =
        context.contentResolver.call(control, method, id, Bundle().apply(extras))!!
    private fun put(id: String, text: String) = call("put", id) { putString("text", text) }
    private fun text(id: String) = call("get", id).getString("text")!!
    private fun writes() = call("writes").getInt("count")
    private fun pick(id: String, text: String, lasting: Boolean = true) {
        put(id, text); call("name", id) { putString("text", "$id.json") }
        call("grant", id) { putString("package", context.packageName); putBoolean("lasting", lasting) }
        val uri = DocumentsContract.buildDocumentUri("dev.tinycast.android.test.settingsdocuments", id)
        compose.runOnUiThread { file.picked(store, uri) }
        compose.waitUntil(10_000) { !file.busy && (file.question != null || file.pickError != null || file.name == "$id.json") }
        compose.waitForIdle()
    }
    private fun enable(id: String = "one"): String {
        pick(id, "")
        upToDate()
        return text(id)
    }
    private fun upToDate() { compose.waitUntil(10_000) { !file.busy && file.status is SettingsFileStatus.UpToDate }; compose.waitForIdle() }
    private fun returnToApp() {
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.waitForIdle(); compose.waitUntil(10_000) { !file.busy }; compose.waitForIdle()
    }
    private fun click(tag: String) { compose.onNodeWithTag(tag).performScrollTo().performClick(); compose.waitForIdle() }
    /** A check that starts by itself disables the buttons for a moment, and a click then does nothing. */
    private fun answer(tag: String) = compose.waitUntil(10_000) {
        if (!file.busy && file.question != null) click(tag)
        file.question == null
    }
    private fun grid(value: Int?) = compose.runOnUiThread { store.emoji.saveGridColumns(value) }
    private fun pins(id: String) = id in store.pins
    private fun settle() { Thread.sleep(1500); compose.waitUntil(10_000) { !file.busy } }

    @Test fun appChangesReachTheFileOnceAndOutsideEditsComeBackOnReturn() {
        val first = enable()
        assertTrue(first, first.contains("\"launcherShortcut\": \"ctrl+space\"")); assertTrue(first.contains("\"gridColumns\": 6"))
        val before = writes()
        compose.runOnUiThread { store.setAlias("backup", "vault") }
        compose.waitUntil(5000) { text("one").contains("\"alias\": \"vault\"") }
        settle()
        assertEquals("One change is one write, even though the provider reports it back", before + 1, writes())

        // Tabs, one-line objects and an unknown key: a person's own layout.
        val edited = "{\t\"emoji\":{\"gridColumns\":4,\"mine\":[1,2]},\n\n\"commands\":{\"builtIn\":{\"backup\":{\"alias\":\"safe\",\"shortcut\":\"alt+ctrl+b\"}}}}"
        put("one", edited)
        settle()
        assertEquals("Nothing is watched when the provider stays silent", 6, store.emoji.defaultGridColumns)
        returnToApp(); upToDate()
        assertEquals(4, store.emoji.defaultGridColumns); assertEquals("safe", store.aliases["backup"])
        assertEquals(KeyChord(KeyEvent.KEYCODE_B, ShortcutRules.CTRL or ShortcutRules.ALT), store.shortcutConfiguration.bindings["backup"])
        settle()
        assertEquals("Reading keeps the layout", edited, text("one")); assertEquals(before + 1, writes())
        compose.onNodeWithText("emoji.mine", substring = true, useUnmergedTree = true).performScrollTo().assertIsDisplayed()

        grid(5)
        compose.waitUntil(5000) { text("one").contains("\"gridColumns\": 5") }
        assertTrue("Unknown keys survive a write", text("one").contains("\"mine\": ["))
    }

    @Test fun aWriteThatArrivesTooLateDoesNotUndoNewerSettings() {
        enable()
        val before = writes()
        // Longer than the ten seconds one request may take, and the provider ignores the cancellation.
        call("slowWrites") { putLong("millis", 14_000) }
        grid(5)
        compose.waitUntil(20_000) { !file.busy && file.status is SettingsFileStatus.Unavailable }
        call("slowWrites") { putLong("millis", 0) }
        grid(7)
        compose.waitUntil(10_000) { text("one").contains("\"gridColumns\": 7") }; upToDate()
        assertEquals("Only the newer write has reached the file", before + 1, writes())
        compose.waitUntil(20_000) { writes() == before + 2 }
        settle(); returnToApp(); settle()
        assertEquals(7, store.emoji.defaultGridColumns)
        assertFalse("The late text is dropped", text("one").contains("\"gridColumns\": 5"))
    }

    @Test fun aProviderNotificationIsReadWithoutLeavingTheApp() {
        val first = enable()
        put("one", first.replace("\"gridColumns\": 6", "\"gridColumns\": 3")); call("notify", "one")
        compose.waitUntil(5000) { store.emoji.defaultGridColumns == 3 }
        settle(); assertEquals(3, store.emoji.defaultGridColumns)
    }

    @Test fun anExistingFileAsksFirstAndEitherSideCanWin() {
        val existing = "{ \"emoji\": { \"gridColumns\": 2 } }"
        pick("one", existing)
        compose.onNodeWithTag("settings-file-question").assertTextEquals("one.json already has settings")
        compose.onNodeWithText("Droidcast: 6", useUnmergedTree = true).assertExists(); compose.onNodeWithText("File: 2", useUnmergedTree = true).assertExists()
        assertEquals(6, store.emoji.defaultGridColumns); assertEquals(existing, text("one"))
        answer("settings-file-cancel")
        compose.waitUntil(5000) { file.question == null && !file.busy }
        compose.onNodeWithTag("settings-file-off").assertExists(); assertEquals(existing, text("one"))

        pick("one", existing); answer("settings-file-use"); upToDate()
        assertEquals(2, store.emoji.defaultGridColumns); assertEquals(existing, text("one"))
        assertEquals(6, file.history.first().values[SettingsFileSchema.GRID].let { SettingsFileSchema.show(it).toInt() })

        pick("two", "{ \"emoji\": { \"gridColumns\": 9 } }"); answer("settings-file-replace-first"); upToDate()
        assertEquals(2, store.emoji.defaultGridColumns); assertTrue(text("two").contains("\"gridColumns\": 2"))
        assertEquals("The former file is released", 1, context.contentResolver.persistedUriPermissions.count { it.uri.authority!!.endsWith("settingsdocuments") })
    }

    @Test fun aReplacementThatCouldNotBeWrittenNeverBringsTheFilesSettingsBack() {
        pick("one", "{ \"emoji\": { \"gridColumns\": 2 }, \"mine\": 1 }")
        call("refuseWrites") { putBoolean("on", true) }
        answer("settings-file-replace-first")
        compose.waitUntil(10_000) { !file.busy && file.status is SettingsFileStatus.Unavailable }
        assertTrue(text("one").contains("\"gridColumns\": 2"))
        returnToApp()
        assertEquals("The person chose to keep Droidcast's settings", 6, store.emoji.defaultGridColumns)
        call("refuseWrites") { putBoolean("on", false) }
        click("settings-file-check"); upToDate()
        assertEquals(6, store.emoji.defaultGridColumns); assertTrue(text("one").contains("\"gridColumns\": 6"))
    }

    @Test fun aNewFileThatCannotBeWrittenIsOnAndSaysWhy() {
        call("refuseWrites") { putBoolean("on", true) }
        pick("one", "")
        assertTrue("${file.status}", file.status is SettingsFileStatus.Unavailable); assertNull(file.pickError)
        compose.onNodeWithTag("settings-file-off").assertDoesNotExist()
        call("refuseWrites") { putBoolean("on", false) }
        click("settings-file-check"); upToDate()
        assertTrue(text("one").contains("\"gridColumns\": 6"))
    }

    /** A second engine, as after a restart, or with a history of its own when [directory] is given. */
    private fun withEngine(directory: File?, block: (SettingsFile) -> Unit) {
        lateinit var engine: SettingsFile
        compose.runOnUiThread { engine = if (directory == null) SettingsFile(context.applicationContext) else SettingsFile(context.applicationContext, directory) }
        try { block(engine) } finally {
            compose.runOnUiThread { engine.turnOff() }
            compose.waitUntil(15_000) { !engine.busy && engine.status == SettingsFileStatus.Off }
            directory?.deleteRecursively()
        }
    }

    @Test fun afterARestartTheFileIsNotCalledOffWhileItIsBeingChecked() {
        enable()
        call("slow") { putLong("millis", 1500) }
        withEngine(null) { engine ->
            val shown = mutableListOf<SettingsFileStatus>()
            compose.runOnUiThread { engine.resumed(store) }
            compose.waitUntil(15_000) { compose.runOnUiThread { if (engine.loaded) shown += engine.status }; engine.loaded && !engine.busy }
            call("slow") { putLong("millis", 0) }
            assertTrue("$shown", shown.isNotEmpty() && shown.none { it == SettingsFileStatus.Off })
        }
    }

    @Test fun everyWayAnAppChangeIsSyncedKeepsTheVersionBeforeIt() {
        fun settled(engine: SettingsFile) = compose.waitUntil(10_000) { !engine.busy && engine.status is SettingsFileStatus.UpToDate }
        fun start(engine: SettingsFile): String {
            put("one", ""); call("name", "one") { putString("text", "one.json") }
            call("grant", "one") { putString("package", context.packageName); putBoolean("lasting", true) }
            compose.runOnUiThread { engine.picked(store, DocumentsContract.buildDocumentUri("dev.tinycast.android.test.settingsdocuments", "one")) }
            settled(engine); return text("one")
        }
        fun columns(entry: EarlierSettings) = SettingsFileSchema.show(entry.values[SettingsFileSchema.GRID])
        val directory = File(context.cacheDir, "settings-file-history")
        withEngine(directory) { engine ->
            put("one", start(engine).replace("\"calculator\",", "")); grid(5)
            compose.waitUntil(10_000) { !pins("calculator") && text("one").contains("\"gridColumns\": 5") }; settled(engine)
            assertEquals("Changes on both sides in one check", listOf("5", "6"), engine.history.map(::columns))
        }
        grid(6)
        withEngine(directory) { engine ->
            start(engine); put("one", "{ broken"); grid(7)
            compose.waitUntil(10_000) { !engine.busy && engine.status is SettingsFileStatus.Unusable }
            compose.runOnUiThread { engine.replaceUnusable() }
            compose.waitUntil(10_000) { text("one").contains("\"gridColumns\": 7") }; settled(engine)
            assertEquals("Changes made while the file was broken", listOf("6"), engine.history.map(::columns))
        }
    }

    @Test fun turningOffLeavesARecentDocumentReadableOnlyWhileItIsListed() {
        enable()
        val uri = DocumentsContract.buildDocumentUri("dev.tinycast.android.test.settingsdocuments", "one")
        fun grant() = context.contentResolver.persistedUriPermissions.singleOrNull { it.uri == uri }
        lateinit var recent: String
        compose.runOnUiThread { recent = store.save("files", "one.json", uri.toString()); store.acquireRecentDocumentGrant(uri) }
        compose.waitForIdle()
        compose.runOnUiThread { file.turnOff() }
        compose.waitUntil(10_000) { !file.busy && file.status == SettingsFileStatus.Off }
        assertTrue(grant()!!.isReadPermission); assertFalse(grant()!!.isWritePermission)
        compose.runOnUiThread { store.delete(recent) }
        compose.waitUntil(5000) { grant() == null }
    }

    @Test fun aFileThatChangedWhileAskingIsShownAgainInsteadOfReplaced() {
        pick("one", "{ \"emoji\": { \"gridColumns\": 2 } }")
        put("one", "{ \"emoji\": { \"gridColumns\": 3 } }")
        click("settings-file-replace-first")
        compose.waitUntil(5000) { !file.busy && file.question?.changes?.firstOrNull()?.file == "3" }
        assertEquals("{ \"emoji\": { \"gridColumns\": 3 } }", text("one")); assertEquals(6, store.emoji.defaultGridColumns)
    }

    @Test fun badEditsKeepSettingsAndNameTheLine() {
        val first = enable()
        put("one", first.replace("\"gridColumns\": 6", "\"gridColumns\": \"many\"").replace("ctrl+space", "space"))
        returnToApp()
        assertEquals(6, store.emoji.defaultGridColumns); assertEquals(KeyChord(KeyEvent.KEYCODE_SPACE, ShortcutRules.CTRL), store.shortcutConfiguration.bindings[ShortcutRules.PALETTE])
        compose.onNodeWithTag("settings-file-status").assertTextContains("Up to date, except for 2 entries listed below.", substring = true)
        compose.onNodeWithTag("settings-file-issues").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Line 3 · general.launcherShortcut", useUnmergedTree = true).assertExists()
        compose.onNodeWithText(" · emoji.gridColumns", substring = true, useUnmergedTree = true).assertExists()

        val broken = "{\n  \"emoji\": {\n    \"gridColumns\": 4,\n  }\n}"
        put("one", broken); returnToApp()
        compose.onNodeWithTag("settings-file-status").assertTextContains("Line 4: remove the comma before }.", substring = true)
        grid(7); settle()
        assertEquals("A broken file is never overwritten on its own", broken, text("one")); assertEquals(7, store.emoji.defaultGridColumns)
        click("settings-file-replace"); back()
        compose.onNodeWithTag("settings-file-replace-confirm").assertDoesNotExist(); assertEquals(broken, text("one"))
        click("settings-file-replace"); click("settings-file-replace-confirm"); upToDate()
        assertTrue(text("one").contains("\"gridColumns\": 7"))
    }

    @Test fun changesOnBothSidesWaitForAChoice() {
        val first = enable()
        // Going to the background first keeps the app's change from being written before the outside edit.
        call("slow") { putLong("millis", 700) }
        grid(8); put("one", first.replace("\"gridColumns\": 6", "\"gridColumns\": 3"))
        compose.waitUntil(15_000) { !file.busy && file.status is SettingsFileStatus.Conflict }
        call("slow") { putLong("millis", 0) }
        assertEquals(8, store.emoji.defaultGridColumns); assertTrue(text("one").contains("\"gridColumns\": 3"))
        compose.onNodeWithText("Droidcast: 8", useUnmergedTree = true).assertExists(); compose.onNodeWithText("File: 3", useUnmergedTree = true).assertExists()
        // The file moves on before the answer: the new values are shown, not overwritten.
        put("one", first.replace("\"gridColumns\": 6", "\"gridColumns\": 2"))
        click("settings-file-keep-app")
        compose.waitUntil(5000) { !file.busy && (file.status as? SettingsFileStatus.Conflict)?.changes?.single()?.file == "2" }
        assertTrue(text("one").contains("\"gridColumns\": 2"))
        click("settings-file-keep-app"); upToDate()
        assertEquals(8, store.emoji.defaultGridColumns); assertTrue(text("one").contains("\"gridColumns\": 8"))

        call("slow") { putLong("millis", 700) }
        grid(9); put("one", first.replace("\"gridColumns\": 6", "\"gridColumns\": 4"))
        compose.waitUntil(15_000) { !file.busy && file.status is SettingsFileStatus.Conflict }
        call("slow") { putLong("millis", 0) }
        click("settings-file-keep-file"); upToDate()
        assertEquals(4, store.emoji.defaultGridColumns); assertTrue(text("one").contains("\"gridColumns\": 4"))
    }

    @Test fun lostAccessAndDeletionAreExplainedAndAnotherFileCanBeChosen() {
        enable()
        call("revoke", "one"); grid(5)
        compose.waitUntil(10_000) { !file.busy && file.status is SettingsFileStatus.Unavailable }
        compose.onNodeWithTag("settings-file-status").assertTextContains("can't open one.json", substring = true)
        assertTrue(text("one").contains("\"gridColumns\": 6")); assertEquals(5, store.emoji.defaultGridColumns)
        compose.onNodeWithTag("settings-file-open").performScrollTo().assertIsDisplayed(); compose.onNodeWithTag("settings-file-create").assertExists()
        enable("two"); assertTrue(text("two").contains("\"gridColumns\": 5"))

        call("delete", "two"); returnToApp()
        compose.waitUntil(5000) { file.status is SettingsFileStatus.Unavailable }
        assertThrows(Exception::class.java) { text("two") } // Not created again behind the user's back.
        pick("three", "{ \"emoji\": { \"gridColumns\": 9 } }"); answer("settings-file-use"); upToDate()
        assertEquals(9, store.emoji.defaultGridColumns)
    }

    @Test fun aRenamedDocumentThatKeepsItsIdentityStaysConnected() {
        enable()
        call("name", "one") { putString("text", "renamed.json") }
        returnToApp()
        compose.onNodeWithTag("settings-file-name").assertTextEquals("renamed.json")
        grid(5); compose.waitUntil(5000) { text("one").contains("\"gridColumns\": 5") }
    }

    @Test fun readOnlyAndOneTimeFilesAreRefusedWithAReason() {
        pick("readonly", "{}")
        compose.onNodeWithTag("settings-file-pick-error").assertTextContains("read-only", substring = true)
        pick("brief", "{}", lasting = false)
        compose.onNodeWithTag("settings-file-pick-error").assertTextContains("lasting access", substring = true)
        assertEquals(SettingsFileStatus.Off, file.status)
    }

    @Test fun aWriteThatStoppedPartwayIsFinishedLater() {
        val first = enable()
        call("cut") { putInt("bytes", 40) }
        grid(5)
        compose.waitUntil(10_000) { !file.busy && file.status is SettingsFileStatus.Unavailable }
        assertEquals(40, text("one").length)
        call("cut") { putInt("bytes", -1) }
        click("settings-file-check"); upToDate()
        assertEquals(first.replace("\"gridColumns\": 6", "\"gridColumns\": 5"), text("one")); assertEquals(5, store.emoji.defaultGridColumns)
    }

    private fun back() { compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }; compose.waitForIdle() }
    private fun grants() = context.contentResolver.persistedUriPermissions.count { it.uri.authority!!.endsWith("settingsdocuments") }

    @Test fun backAndEscapeCancelTheQuestionAndStayInSettings() {
        val existing = "{ \"emoji\": { \"gridColumns\": 2 } }"
        listOf<() -> Unit>(::back, { device.pressKeyCode(KeyEvent.KEYCODE_ESCAPE) }).forEach { leave ->
            pick("one", existing); assertNotNull(file.question); assertEquals(1, grants())
            leave()
            compose.waitUntil(5000) { file.question == null && !file.busy }
            compose.onNodeWithTag("settings-file-off").assertExists(); assertFalse(compose.activity.isFinishing)
            assertEquals("Access to the file is given back", 0, grants()); assertEquals(existing, text("one"))
        }
        // The same while another file is on.
        enable("two"); pick("one", existing); back()
        compose.waitUntil(5000) { file.question == null && !file.busy }
        assertEquals("two.json", file.name); assertEquals(1, grants())
        val before = text("two")
        grid(5); compose.waitUntil(10_000) { text("two") != before }; upToDate()
        returnToApp(); upToDate()
        click("settings-file-turn-off"); compose.waitUntil(5000) { file.status == SettingsFileStatus.Off && !file.busy }
        // Back closes the preview of earlier settings first.
        click("settings-file-restore-0")
        compose.waitUntil(5000) { compose.onAllNodesWithText("Cancel").fetchSemanticsNodes().isNotEmpty() }
        back(); compose.onNodeWithTag("settings-file-restore-0").assertExists(); assertFalse(compose.activity.isFinishing)
    }

    @Test fun aFileThatIsOnStaysInStepAfterARestartWithAnOpenQuestion() {
        val first = enable()
        pick("two", "{ \"emoji\": { \"gridColumns\": 2 } }")
        settle() // Choosing a file stores the app's settings, which makes the running engine check its file.
        put("one", first.replace("\"gridColumns\": 6", "\"gridColumns\": 3"))
        withEngine(null) { engine ->
            compose.runOnUiThread { engine.resumed(store) }
            compose.waitUntil(10_000) { !engine.busy && store.emoji.defaultGridColumns == 3 }
            assertEquals("two.json", engine.question!!.name); assertEquals("one.json", engine.name)
        }
    }

    @Test fun aSettingChangedWhileAskingIsShownBeforeTheFileIsUsed() {
        pick("one", "{ \"emoji\": { \"gridColumns\": 2 } }")
        grid(8); click("settings-file-use")
        compose.waitUntil(5000) { !file.busy && file.question?.changes?.singleOrNull()?.app == "8" }
        assertEquals(8, store.emoji.defaultGridColumns)
        answer("settings-file-use"); upToDate(); assertEquals(2, store.emoji.defaultGridColumns)
    }

    @Test fun aBrokenFileCanOnlyBeReplacedOnFirstUse() {
        pick("one", "{ \"emoji\": ")
        compose.onNodeWithTag("settings-file-question-error").assertTextContains("Line 1", substring = true)
        compose.onNodeWithTag("settings-file-use").assertDoesNotExist()
        answer("settings-file-replace-first"); upToDate()
        assertTrue(text("one").contains("\"gridColumns\": 6")); assertEquals(6, store.emoji.defaultGridColumns)
    }

    @Test fun turningOffStopsBothDirectionsAndTheHistoryButKeepsWhatIsThere() {
        val first = enable()
        grid(5); compose.waitUntil(10_000) { text("one").contains("\"gridColumns\": 5") }; upToDate()
        val written = text("one"); val history = file.history
        assertTrue(history.isNotEmpty())
        pick("readonly", "{}"); compose.onNodeWithTag("settings-file-pick-error").assertExists()
        click("settings-file-turn-off")
        compose.waitUntil(10_000) { !file.busy && file.status == SettingsFileStatus.Off }
        compose.onNodeWithTag("settings-file-pick-error").assertDoesNotExist()
        assertEquals(written, text("one")); assertEquals(5, store.emoji.defaultGridColumns)
        grid(7); settle(); assertEquals("The app's changes stay out of the file", written, text("one"))
        put("one", first.replace("\"gridColumns\": 6", "\"gridColumns\": 3")); returnToApp(); settle()
        assertEquals("The file's changes stay out of the app", 7, store.emoji.defaultGridColumns)
        assertEquals("Nothing is recorded while it is off", history, file.history)
        withEngine(null) { engine ->
            compose.runOnUiThread { engine.resumed(store) }
            compose.waitUntil(5000) { engine.loaded && !engine.busy }
            assertEquals("The list survives a restart", history, engine.history)
        }
    }

    @Test fun anUnconfirmedWriteNeverUndoesOrBlocksANewerChange() {
        enable()
        listOf(6, 7).forEach { newer ->
            call("loseAfterWrite") { putBoolean("on", true) }
            grid(5)
            compose.waitUntil(10_000) { !file.busy && file.status is SettingsFileStatus.Unavailable }
            assertTrue("The write itself arrived", text("one").contains("\"gridColumns\": 5"))
            grid(newer); settle()
            call("loseAfterWrite") { putBoolean("on", false) }
            click("settings-file-check"); upToDate()
            assertEquals(newer, store.emoji.defaultGridColumns); assertTrue(text("one").contains("\"gridColumns\": $newer"))
        }
        call("cut") { putInt("bytes", 40) }
        grid(5)
        compose.waitUntil(10_000) { !file.busy && file.status is SettingsFileStatus.Unavailable }
        assertEquals(40, text("one").length)
        call("cut") { putInt("bytes", -1) }
        grid(7); upToDate()
        assertEquals(7, store.emoji.defaultGridColumns); assertTrue(text("one").contains("\"gridColumns\": 7"))
    }

    @Test fun aChangeAfterAFailedMergeWinsOverTheValueTheFileBrought() {
        val first = enable()
        call("refuseWrites") { putBoolean("on", true) }
        put("one", first.replace("\"gridColumns\": 6", "\"gridColumns\": 4"))
        compose.runOnUiThread { store.togglePin("calculator") }
        compose.waitUntil(10_000) { !file.busy && file.status is SettingsFileStatus.Unavailable && store.emoji.defaultGridColumns == 4 }
        grid(6); settle()
        call("refuseWrites") { putBoolean("on", false) }
        click("settings-file-check"); upToDate()
        assertEquals(6, store.emoji.defaultGridColumns); assertFalse(pins("calculator"))
        text("one").let { assertTrue(it.contains("\"gridColumns\": 6")); assertFalse(it.contains("\"calculator\",")) }
    }

    @Test fun whileOffRestoringTellsTheWindowThatIsOpen() {
        val first = enable()
        put("one", first.replace("\"gridColumns\": 6", "\"gridColumns\": 3")); returnToApp(); upToDate()
        click("settings-file-turn-off"); compose.waitUntil(10_000) { !file.busy && file.status == SettingsFileStatus.Off }
        lateinit var other: PaletteStore
        compose.runOnUiThread { other = PaletteStore(compose.activity.application) }
        withEngine(null) { engine ->
            compose.runOnUiThread { engine.resumed(other) }
            compose.waitUntil(5000) { engine.loaded && !engine.busy }
            compose.runOnUiThread { engine.resumed(store); engine.restore(engine.history.first()) }
            compose.waitUntil(5000) { store.message == "Earlier settings restored" }
            assertNull(other.message); assertEquals(6, store.emoji.defaultGridColumns)
        }
    }

    @Test fun earlierSettingsCanBeRestoredAndReachTheFile() {
        val first = enable()
        put("one", first.replace("\"gridColumns\": 6", "\"gridColumns\": 3").replace("\"calculator\",", "")); returnToApp(); upToDate()
        assertEquals(3, store.emoji.defaultGridColumns); assertFalse(pins("calculator"))
        assertNull("The page shows this itself", store.message)
        click("settings-file-restore-0")
        compose.waitUntil(5000) { compose.onAllNodesWithTag("settings-file-restore-confirm").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("After restoring: 6", useUnmergedTree = true).assertExists()
        click("settings-file-restore-confirm")
        compose.waitUntil(5000) { store.emoji.defaultGridColumns == 6 && pins("calculator") }
        upToDate(); assertEquals(first, text("one"))
    }

    @Test fun userContentNeverReachesTheFile() {
        lateinit var note: String
        compose.runOnUiThread {
            note = store.save("notes", "Private title", "Private body")
            store.save("links", "Private link", "https://example.com/private", "privatealias")
            store.togglePin(note); store.setAlias(note, "privatenote")
            store.setShortcut(note, KeyChord(KeyEvent.KEYCODE_P, ShortcutRules.CTRL or ShortcutRules.ALT))
        }
        val first = enable()
        listOf("rivate", note, "ctrl+alt+p").forEach { assertFalse(it, first.contains(it)) }
        put("one", first.replace("\"alias\": null", "\"alias\": null").replace("\"gridColumns\": 6", "\"gridColumns\": 4")); returnToApp(); upToDate()
        assertTrue(pins(note)); assertEquals("privatenote", store.aliases[note]); assertNotNull(store.shortcutConfiguration.bindings[note])
    }

    @SdkSuppress(minSdkVersion = 28)
    @Test fun aSlowProviderNeverBlocksTheMainThreadAndTimesOut() {
        val violations = CopyOnWriteArrayList<String>()
        var policy: StrictMode.ThreadPolicy? = null
        compose.runOnUiThread {
            policy = StrictMode.getThreadPolicy()
            StrictMode.setThreadPolicy(StrictMode.ThreadPolicy.Builder().detectDiskReads().detectDiskWrites().penaltyListener({ it.run() }) { violations += it.stackTraceToString() }.build())
        }
        try {
            enable(); grid(4); compose.waitUntil(5000) { text("one").contains("\"gridColumns\": 4") }
            call("slow") { putLong("millis", 12_000) }
            compose.runOnUiThread { file.checkNow() }
            var worst = 0L
            repeat(20) {
                val asked = System.nanoTime()
                instrumentation.runOnMainSync {}
                worst = maxOf(worst, (System.nanoTime() - asked) / 1_000_000); Thread.sleep(50)
            }
            assertTrue("Main thread waited $worst ms", worst < 1500); assertTrue(file.busy)
            compose.waitUntil(15_000) { file.status is SettingsFileStatus.Unavailable }
            assertTrue((file.status as SettingsFileStatus.Unavailable).message.contains("did not answer in time"))
        } finally {
            call("slow") { putLong("millis", 0) }
            compose.runOnUiThread { StrictMode.setThreadPolicy(policy!!) }
        }
        assertEquals("", violations.filter { it.contains("dev.tinycast.android.SettingsFile") }.joinToString("\n"))
    }

    /** Real DocumentsUI and Android's own Downloads storage. The edit and the deletion come from the shell. */
    @SdkSuppress(minSdkVersion = 29)
    @Test fun systemPickerCreatesAFileThatCanBeEditedAndDeletedOutside() {
        val name = "droidcast-settings-${System.currentTimeMillis()}.json"
        val path = "/sdcard/Download/$name"
        fun shell(command: String) = device.executeShellCommand(command)
        try {
            click("settings-file-create")
            val field = device.wait(Until.findObject(By.res("android:id/title").clazz("android.widget.EditText")), 10_000)
            assertNotNull("File name field", field)
            if (!device.hasObject(By.res("com.google.android.documentsui", "breadcrumb_text").text("Downloads"))) {
                device.findObject(By.desc("Show roots"))?.click()
                device.wait(Until.findObject(By.res("android:id/title").text("Downloads")), 5000)?.click()
                device.waitForIdle()
            }
            device.wait(Until.findObject(By.res("android:id/title").clazz("android.widget.EditText")), 5000).text = name
            device.findObject(By.text("SAVE")).click()
            compose.waitUntil(20_000) { file.name == name && !file.busy && file.status is SettingsFileStatus.UpToDate }
            assertTrue(shell("cat $path").contains("\"gridColumns\": 6"))
            // An edit that lands before Droidcast has read its own text back would be a conflict.
            grid(5); compose.waitUntil(10_000) { shell("cat $path").contains("\"gridColumns\": 5") }; upToDate()
            shell("sed -i s/\"gridColumns\":.5/\"gridColumns\":3/ $path")
            assertTrue(shell("cat $path"), shell("cat $path").contains("\"gridColumns\":3"))
            returnToApp(); upToDate()
            assertEquals(3, store.emoji.defaultGridColumns); assertTrue("Hand edit kept", shell("cat $path").contains("\"gridColumns\":3"))
            shell("rm $path"); returnToApp()
            compose.waitUntil(10_000) { file.status is SettingsFileStatus.Unavailable }
            assertEquals(3, store.emoji.defaultGridColumns)
        } finally { shell("rm -f $path") }
    }
}
