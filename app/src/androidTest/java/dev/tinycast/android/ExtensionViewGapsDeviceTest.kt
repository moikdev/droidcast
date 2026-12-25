package dev.tinycast.android

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.view.KeyEvent
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.tinycast.android.extensions.*
import java.io.File
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

/** Drafts, remembered values, focus and reset, dropdown icons, tooltips and Quick Look, through the shipping runtime and an owned bundle. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class ExtensionViewGapsDeviceTest {
    companion object {
        private const val ID = "view-gaps"
        private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
        private val target get() = instrumentation.targetContext
        private val directory get() = File(target.filesDir, "extensions/$ID")
        private val prefs get() = target.getSharedPreferences("extension-$ID", Context.MODE_PRIVATE)
        // The catalog scans once at startup, so the fixture must exist before the activity does.
        @BeforeClass @JvmStatic fun install() {
            remove()
            fun copy(path: String, file: File) {
                val children = instrumentation.context.assets.list(path).orEmpty()
                if (children.isEmpty()) instrumentation.context.assets.open(path).use { input -> file.outputStream().use(input::copyTo) }
                else { file.mkdirs(); children.forEach { copy("$path/$it", File(file, it)) } }
            }
            copy("extension-gaps", directory)
            File(directory, ".tinycast-store.json").writeText(StoreExtension(ID, ID, "Trip planner", "", "Droidcast tests", "test", "https://example.com", "", "", 4).json().toString())
        }
        @AfterClass @JvmStatic fun remove() {
            directory.deleteRecursively(); File(target.filesDir, "extension-data/$ID").deleteRecursively(); prefs.edit().clear().commit()
        }
    }
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val store get() = compose.activity.store
    private val catalog get() = store.extensions

    @Before fun ready() {
        compose.waitUntil(20_000) { !store.loading }
        prefs.edit().clear().commit(); compose.runOnUiThread { store.reset(); catalog.access.refresh(ID) }
    }
    @After fun leave() { compose.runOnUiThread { store.reset() }; compose.waitForIdle() }

    private fun open(name: String, draft: Boolean = false) {
        val extension = catalog.installed.single { it.listing.id == ID }
        compose.runOnUiThread { store.openExtension(extension, extension.commands.single { it.name == name }, draft) }
        compose.waitUntil(30_000) { catalog.runtimeTree?.let(::activeRoot) != null || catalog.runtimeError != null }
        assertNull(catalog.runtimeError, catalog.runtimeError); compose.waitForIdle()
    }
    private fun key(code: Int, meta: Int = 0) {
        val now = android.os.SystemClock.uptimeMillis()
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) instrumentation.sendKeySync(KeyEvent(now, now, action, code, 0, meta))
        compose.waitForIdle()
    }
    private fun back() { compose.onNodeWithTag("extension-back").performClick(); compose.waitUntil(5_000) { store.dialog == null }; compose.waitForIdle() }
    private fun shown(tag: String) = compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun text(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text
    private fun state(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription)
    private fun type(tag: String, value: String) { compose.onNodeWithTag(tag).performScrollTo().performTextReplacement(value); compose.waitForIdle() }
    private fun choose(option: String) {
        compose.onNodeWithTag("extension-choice-by").performScrollTo().performClick(); compose.onNodeWithText(option).performClick(); compose.waitForIdle()
    }
    private fun act(title: String) { compose.onNodeWithTag("extension-actions").performClick(); compose.waitForIdle()
        compose.onNodeWithTag("inline-menu-choices").performScrollToNode(hasText(title)); compose.onNodeWithText(title).performClick(); compose.waitForIdle()
    }
    /** Submits the form and returns the values its own onSubmit received. */
    private fun submit(): JSONObject {
        fun clip(): String { var text = ""; compose.runOnUiThread { text = compose.activity.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text.toString() }; return text }
        compose.runOnUiThread { compose.activity.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("test", "before")) }
        compose.onNodeWithTag("extension-primary").performClick()
        compose.waitUntil(10_000) { clip().startsWith("{") }; compose.waitForIdle(); return JSONObject(clip())
    }
    private fun capture(name: String) {
        val prefix = InstrumentationRegistry.getArguments().getString("viewsCapture") ?: return
        compose.waitForIdle(); Thread.sleep(500)
        val dir = target.getExternalFilesDir("extension-gaps")!!.apply { mkdirs() }
        androidx.test.uiautomator.UiDevice.getInstance(instrumentation).takeScreenshot(File(dir, "$prefix-$name.png"))
    }
    /** Waits for the file's own text, which the preview shows line by line. */
    private fun previewed(line: String) = compose.waitUntil("the preview shows $line", 10_000) {
        compose.onAllNodes(hasText(line, substring = true) and hasAnyAncestor(hasTestTag("file-stage")), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }
    private val row = "result-ext-draft:$ID/draft"

    @Test fun anUnsentFormComesBackFromItsOwnRowAndSubmittingRemovesIt() {
        open("draft"); compose.onNodeWithText("New trip").assertExists()
        type("extension-field-place", "Kyoto"); type("extension-field-notes", "Ryokan near the river"); type("extension-field-secret", "hunter2")
        choose("Plane"); compose.onNodeWithTag("extension-checkbox-flag").performScrollTo().performClick(); compose.waitForIdle()
        back()
        assertFalse("A password is never stored", prefs.all.toString().contains("hunter2"))
        compose.onNodeWithTag("results").performScrollToNode(hasText("Drafts")); compose.onNodeWithText("Drafts").assertIsDisplayed()
        compose.onNodeWithTag("results").performScrollToNode(hasTestTag(row))
        compose.onNodeWithTag(row).assertIsDisplayed().assertContentDescriptionContains("Draft · Kyoto • Ryokan near the river", substring = true)
        capture("draft-row")
        compose.onNodeWithTag(row).performClick()
        compose.waitUntil(30_000) { shown("extension-field-place") }
        compose.onNodeWithText("Draft opened, date is a date").assertExists()
        assertEquals("Kyoto", text("extension-field-place")); assertEquals("Ryokan near the river", text("extension-field-notes"))
        assertEquals("Plane", state("extension-choice-by")); compose.onNodeWithTag("extension-checkbox-flag").performScrollTo().assertIsOn()
        capture("draft-open")
        val values = submit()
        assertEquals("Kyoto", values.getString("place")); assertEquals("", values.getString("secret")); assertTrue(values.getString("day").startsWith("2027-01-0"))
        compose.waitUntil(5_000) { catalog.access[ID].drafts.isEmpty() }
        back(); assertFalse(shown(row)); assertNull(prefs.getString("form-draft-draft", null))
    }
    @Test fun theCommandsOwnRowStartsAfreshAndADraftCanBeDeleted() {
        open("draft"); type("extension-field-place", "Kyoto"); back()
        open("draft"); compose.onNodeWithText("New trip").assertExists(); assertEquals("Bandung", text("extension-field-place")); back()
        compose.runOnUiThread { store.selected = store.results().indexOfFirst { it.id == "ext-draft:$ID/draft" } }; compose.waitForIdle()
        compose.onNodeWithTag(row).performTouchInput { longClick() }; compose.waitForIdle()
        compose.onNodeWithTag("inline-menu").assertExists()
        compose.onNodeWithText("Pin command").assertDoesNotExist(); compose.onNodeWithText("Copy link").assertDoesNotExist()
        compose.onNodeWithText("Delete draft").performClick(); compose.waitForIdle()
        assertFalse(shown(row)); assertNull(prefs.getString("form-draft-draft", null))
    }
    @Test fun leavingThroughPopToRootOrFromANestedFormAloneKeepsNoDraft() {
        open("draft"); act("Open nested form"); compose.waitUntil(5_000) { shown("extension-field-nested") }
        compose.waitUntil("focus() from the form's first effect", 5_000) { compose.onAllNodes(hasTestTag("extension-field-nested") and isFocused()).fetchSemanticsNodes().isNotEmpty() }
        type("extension-field-nested", "Nested only"); compose.runOnUiThread { store.reset() }; compose.waitForIdle(); assertFalse(prefs.all.keys.any { it.startsWith("form-draft-") })
        open("draft"); type("extension-field-place", "Kyoto"); act("Leave without a draft")
        compose.waitUntil(5_000) { store.dialog == null }; compose.waitForIdle(); assertFalse(prefs.all.keys.any { it.startsWith("form-draft-") })
    }
    @Test fun submittingANewFormLeavesTheDraftAlone() {
        open("draft"); type("extension-field-place", "Kyoto"); back(); open("draft"); type("extension-field-place", "Nara"); submit(); back()
        assertEquals("Kyoto", catalog.access[ID].drafts["draft"]); compose.onNodeWithTag("results").performScrollToNode(hasTestTag(row))
        open("draft", draft = true); assertEquals("Kyoto", text("extension-field-place")); back()
    }
    @Test fun savedFormsThatCannotBeReadAreLeftOut() {
        prefs.edit().putString("form-draft-draft", "{").putString("form-draft-kept", "{\"summary\":\"No values\"}").putString("form-values-kept", "{\"bike\":").commit()
        compose.runOnUiThread { catalog.access.refresh(ID) }; assertEquals(mapOf("kept" to "No values"), catalog.access[ID].drafts)
        open("draft", draft = true); compose.onNodeWithText("New trip").assertExists(); back()
        open("kept", draft = true); assertEquals("City bike", text("extension-field-bike"))
    }
    @Test fun hidingTheAppKeepsTheDraft() {
        open("draft"); type("extension-field-place", "Kyoto")
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        assertTrue(prefs.getString("form-draft-draft", "")!!.contains("Kyoto"))
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
    }
    @Test fun fieldsRememberWhatWasSubmittedButNeverAPassword() {
        open("kept"); assertEquals("City bike", text("extension-field-bike"))
        type("extension-field-bike", "Touring bike"); type("extension-field-note", "Windy"); type("extension-field-owned", "theirs"); type("extension-field-pin", "4711")
        compose.onNodeWithTag("extension-checkbox-helmet").performScrollTo().performClick(); compose.waitForIdle(); back()
        open("kept"); assertEquals("Only submitting stores a value", "City bike", text("extension-field-bike"))
        type("extension-field-bike", "Touring bike"); type("extension-field-note", "Windy"); type("extension-field-owned", "theirs"); type("extension-field-pin", "4711")
        compose.onNodeWithTag("extension-checkbox-helmet").performScrollTo().performClick(); submit(); back()
        assertFalse(prefs.all.toString().contains("4711"))
        open("kept"); assertEquals("Touring bike", text("extension-field-bike")); assertEquals("", text("extension-field-note"))
        assertEquals("A value the extension controls wins", "mine", text("extension-field-owned")); assertEquals("", text("extension-field-pin"))
        compose.onNodeWithTag("extension-checkbox-helmet").performScrollTo().assertIsOn(); capture("stored")
        assertTrue("A restored date is a date again", submit().getString("day").startsWith("2027-01-0"))
    }
    @Test fun codeCanFocusAndResetFields() {
        open("draft"); type("extension-field-place", "Kyoto"); type("extension-field-notes", "x"); choose("On foot")
        compose.onNodeWithTag("extension-checkbox-flag").performScrollTo().performClick(); compose.waitForIdle()
        act("Focus notes"); compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("extension-field-notes") and isFocused()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("extension-field-notes").assertIsDisplayed()
        act("Focus travel choice"); compose.waitUntil("a button takes focus even in touch mode", 5_000) { compose.onAllNodes(hasTestTag("extension-choice-by") and isFocused()).fetchSemanticsNodes().isNotEmpty() }
        capture("focused-dropdown")
        act("Reset fields"); compose.waitUntil(5_000) { text("extension-field-place") == "Bandung" }
        assertEquals("", text("extension-field-notes")); assertEquals("Train", state("extension-choice-by")); compose.onNodeWithTag("extension-checkbox-flag").performScrollTo().assertIsOff()
    }
    /** Icons are decorative and carry no semantics, so their tint is what a test can see. */
    private fun tinted(tag: String, match: (Int) -> Boolean) = compose.onNodeWithTag(tag).captureToImage().asAndroidBitmap().let { image ->
        (0 until image.height).sumOf { y -> (0 until image.width).count { x -> match(image.getPixel(x, y)) } } > 40
    }
    @Test fun dropdownOptionsShowTheirIcons() {
        open("draft"); compose.onNodeWithTag("extension-choice-by").performScrollTo()
        compose.waitUntil("the blue train on the closed field", 10_000) { tinted("extension-choice-by") { Color.blue(it) > 190 && Color.red(it) < 120 } }
        compose.onNodeWithTag("extension-choice-by").performClick(); compose.waitForIdle()
        compose.waitUntil("the orange plane in the menu", 10_000) { tinted("inline-menu") { Color.red(it) > 200 && Color.green(it) in 90..175 && Color.blue(it) < 90 } }
        capture("dropdown-icons")
    }
    private fun bubble() = compose.onNodeWithTag("extension-tooltip", useUnmergedTree = true)
    private fun row(index: Int) = compose.onNodeWithTag("extension-row-$index")
    private fun described(index: Int, text: String) = compose.onAllNodes(hasContentDescription(text) and hasAnyAncestor(hasTestTag("extension-row-$index")), useUnmergedTree = true).onFirst()
    @Test fun tooltipsShowOnHoverAndLongPressAndAreSpoken() {
        open("tips")
        described(0, "Kyoto, Kyoto, Japan").assertExists(); described(0, "4 nights, 9 to 13 January").assertExists(); described(0, "By train").assertExists()
        described(0, "¥48k, Budget: ¥48,000").assertExists(); described(0, "Favorite").assertExists()
        // One word under the pointer explains itself.
        described(0, "¥48k, Budget: ¥48,000").performMouseInput { enter(center); advanceEventTime(50); moveBy(androidx.compose.ui.geometry.Offset(1f, 1f)) }
        compose.waitUntil(5_000) { shown("extension-tooltip") }; capture("tooltip-hover")
        described(0, "¥48k, Budget: ¥48,000").performMouseInput { exit() }
        compose.waitUntil(5_000) { !shown("extension-tooltip") }
        // A finger gets the whole row, and holding it is not a tap.
        compose.runOnUiThread { }; key(KeyEvent.KEYCODE_DPAD_DOWN); row(1).assertIsSelected()
        row(0).performTouchInput { down(center) }; compose.waitUntil(5_000) { shown("extension-tooltip") }; capture("tooltip-touch")
        row(0).performTouchInput { up() }; compose.waitForIdle(); row(1).assertIsSelected()
        compose.waitUntil(15_000) { !shown("extension-tooltip") }
        row(0).performClick(); compose.waitForIdle(); row(0).assertIsSelected()
        row(1).performTouchInput { longClick() }; compose.waitForIdle(); assertFalse("A row without tooltips shows none", shown("extension-tooltip")); row(1).assertIsSelected()
        compose.onNodeWithTag("extension-list-filter").performTouchInput { longClick() }; compose.waitUntil(5_000) { shown("extension-tooltip") }
        compose.onNodeWithTag("inline-menu").assertDoesNotExist()
    }
    @Test fun aTouchOnTheTooltipReachesTheRowUnderIt() {
        open("tips"); compose.onNodeWithTag("extension-list").performScrollToNode(hasTestTag("extension-row-3")); compose.waitForIdle(); row(3).performTouchInput { down(center) }; compose.waitUntil(5_000) { shown("extension-tooltip") }; row(3).performTouchInput { up() }
        val bubble = bubble().fetchSemanticsNode(); val middle = bubble.positionOnScreen + androidx.compose.ui.geometry.Offset(bubble.size.width / 2f, bubble.size.height / 2f)
        val covered = row(2).fetchSemanticsNode().let { it.positionOnScreen.y..it.positionOnScreen.y + it.size.height }; assertTrue("The bubble covers row 2", middle.y in covered)
        androidx.test.uiautomator.UiDevice.getInstance(instrumentation).click(middle.x.toInt(), middle.y.toInt())
        compose.waitUntil("the touch selects the row", 1_000) { row(2).fetchSemanticsNode().config.getOrNull(SemanticsProperties.Selected) == true }
        assertFalse("The next touch closes the tooltip", shown("extension-tooltip"))
    }
    @Test fun gridCellsExplainTheirPictureAndAccessory() {
        open("shelf"); compose.onNodeWithTag("extension-grid-cell-0").assertContentDescriptionEquals("Harbor, Harbor, taken in January, Favorite")
        compose.onNodeWithTag("extension-grid-cell-1").performTouchInput { down(center) }; compose.waitUntil(5_000) { shown("extension-tooltip") }; capture("tooltip-grid")
        compose.onNodeWithTag("extension-grid-cell-1").performTouchInput { up() }; compose.waitForIdle()
        compose.onNodeWithTag("extension-grid-cell-0").assertIsSelected()
        key(KeyEvent.KEYCODE_Y, KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON); compose.waitUntil(5_000) { shown("extension-quick-look") }
        assertFalse("An open tooltip does not stay behind the preview", shown("extension-tooltip")); previewed("<svg")
        key(KeyEvent.KEYCODE_ESCAPE); compose.waitUntil(5_000) { !shown("extension-quick-look") }; assertEquals("extension-run", store.dialog)
    }
    @Test fun quickLookShowsTheItemsOwnFileAndRefusesOthers() {
        open("tips"); val keys = KeyEvent.META_CTRL_ON
        key(KeyEvent.KEYCODE_Y, keys); previewed("Rain jacket")
        compose.onNodeWithTag("extension-quick-look-name").assertTextEquals("Packing list"); compose.onNodeWithText("Rain jacket").assertIsDisplayed(); capture("quick-look")
        key(KeyEvent.KEYCODE_Y, keys); compose.waitUntil(5_000) { !shown("extension-quick-look") }
        fun problem(expected: String) { key(KeyEvent.KEYCODE_DPAD_DOWN); key(KeyEvent.KEYCODE_Y, keys); compose.waitUntil(5_000) { shown("extension-quick-look-problem") }
            compose.onNodeWithTag("extension-quick-look-problem").assertTextEquals(expected) }
        problem("Extensions can only show files in their own package and data folder."); capture("quick-look-refused")
        compose.onNodeWithTag("extension-quick-look-close").performClick(); compose.waitForIdle()
        problem("This file does not exist."); key(KeyEvent.KEYCODE_ESCAPE)
        problem("This item has no file to preview."); key(KeyEvent.KEYCODE_BACK); compose.waitUntil(5_000) { !shown("extension-quick-look") }
        assertEquals("Closing the preview leaves the command open", "extension-run", store.dialog)
        row(0).performClick(); act("Quick Look"); previewed("Rain jacket")
    }
}
