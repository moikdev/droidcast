package dev.tinycast.android

import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import dev.tinycast.android.extensions.*
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File

/** Uses the device's own size and font. Run at tablet, 800 dp and phone width, and with a 200% font. */
@RunWith(AndroidJUnit4::class)
class InterfaceSizeDeviceTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val preferences get() = context.getSharedPreferences("palette", Context.MODE_PRIVATE)
    private val density get() = context.resources.displayMetrics.density
    private var original = emptyMap<String, Any?>()
    private var scenario: ActivityScenario<out Activity>? = null

    @Before fun setup() {
        original = preferences.all.toMap()
        assertTrue(preferences.edit().remove(InterfaceSize.KEY).commit())
    }
    @After fun restore() {
        scenario?.close()
        restorePalettePreferences(context, original)
        File(context.cacheDir, "size-fixture").deleteRecursively()
        compose.runOnUiThread { InterfaceSize.current = InterfaceSize.of(original[InterfaceSize.KEY]) }
    }

    private inline fun <reified T : Activity> launch(): T {
        val launched = ActivityScenario.launch(T::class.java).also { scenario = it }
        var found: T? = null; launched.onActivity { found = it }
        compose.waitForIdle()
        return found!!
    }
    private fun palette(): MainActivity = launch<MainActivity>().also { activity ->
        compose.waitUntil(15000) { !activity.store.loading && compose.onAllNodesWithTag("results").fetchSemanticsNodes().isNotEmpty() }
    }
    private fun choose(size: InterfaceSize) { compose.runOnUiThread { InterfaceSize.choose(context, size) }; compose.waitForIdle() }
    private fun route(store: PaletteStore, dialog: String?) {
        compose.runOnUiThread { store.dialog = null; store.editing = null; store.dialog = dialog }
        compose.waitForIdle()
    }
    /** Not clipped by a scrolling parent, unlike the bounds of a node. */
    private fun place(node: SemanticsNode) = Rect(node.positionInRoot, node.size.toSize())
    private fun place(tag: String) = place(compose.onNodeWithTag(tag).fetchSemanticsNode())
    /** How many times larger than the system's a text is laid out. */
    private fun scaleOf(node: SemanticsNodeInteraction): Float {
        val results = mutableListOf<TextLayoutResult>()
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        return results.first().layoutInput.density.density / density
    }
    private fun textIn(tag: String) = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult) and
        (hasAnyAncestor(hasTestTag(tag)) or hasTestTag(tag)), useUnmergedTree = true).onFirst()
    private fun assertScale(what: String, size: InterfaceSize, tag: String) = assertEquals("$what at ${size.label}", size.scale, scaleOf(textIn(tag)), .001f)

    @Test fun settingsSavesTheChoiceAndKeepsItsOwnSize() {
        launch<SettingsActivity>()
        fun chip(size: InterfaceSize) = compose.onNodeWithTag("settings-interface-size-${size.id}").performScrollTo()
        chip(InterfaceSize.STANDARD).assertIsSelected()
        val before = InterfaceSize.entries.associateWith { chip(it).fetchSemanticsNode().size.height }
        chip(InterfaceSize.LARGER).performClick(); compose.waitForIdle()
        assertEquals("larger", preferences.getString(InterfaceSize.KEY, null))
        assertScale("Settings", InterfaceSize.STANDARD, "settings-interface-size-large")
        for (size in InterfaceSize.entries) {
            chip(size).assertHeightIsAtLeast(48.dp).assertTextEquals(size.label)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, size == InterfaceSize.LARGER))
            assertEquals("Settings must not resize", before[size], chip(size).fetchSemanticsNode().size.height)
        }
        // A new process starts from Default in memory, so only the stored choice can bring Larger back.
        compose.runOnUiThread { InterfaceSize.current = InterfaceSize.STANDARD }
        scenario!!.recreate(); compose.waitForIdle()
        chip(InterfaceSize.LARGER).assertIsSelected()
    }

    @Test fun openPaletteResizesAtOnceAndAfterRecreationWithoutLosingItsSearch() {
        val activity = palette()
        compose.onNodeWithTag("search").performTextReplacement("Create a note")
        compose.waitForIdle()
        val row = "result-${activity.store.results().first().id}"
        val keyboardButton = compose.onAllNodesWithTag("search-keyboard").fetchSemanticsNodes().size
        val standard = place(row).height; val header = place("palette-header").height
        assertScale("Search", InterfaceSize.STANDARD, "search")
        for (size in listOf(InterfaceSize.LARGE, InterfaceSize.LARGER)) {
            choose(size)
            scenario!!.onActivity { assertSame("Must apply without reopening", activity, it) }
            assertScale("Search", size, "search"); assertScale("Row", size, row)
            // Rounding to whole pixels, once for each part of a row.
            assertEquals("Row height at ${size.label}", standard * size.scale, place(row).height, 4f)
            assertEquals("Header height at ${size.label}", header * size.scale, place("palette-header").height, 4f)
            compose.onNodeWithTag("search").assertTextEquals("Create a note")
            // A larger interface must not turn a tablet into a phone, which would raise the keyboard on its own.
            assertEquals("Tablet layout", keyboardButton, compose.onAllNodesWithTag("search-keyboard").fetchSemanticsNodes().size)
            val palette = place("palette"); val window = compose.onRoot().fetchSemanticsNode().size
            assertTrue("$palette in $window", palette.left >= 0 && palette.right <= window.width && palette.bottom <= window.height)
            val keyboard = ViewCompat.getRootWindowInsets(activity.window.decorView)!!.getInsets(WindowInsetsCompat.Type.ime()).bottom
            assertTrue("$palette above a keyboard of $keyboard in $window", palette.bottom <= window.height - keyboard)
        }
        val live = place(row).size
        compose.runOnUiThread { InterfaceSize.current = InterfaceSize.STANDARD }
        scenario!!.recreate()
        compose.waitUntil(15000) { compose.onAllNodesWithTag(row).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        assertEquals("A palette resized while open must match a new one", live, place(row).size)
        choose(InterfaceSize.STANDARD)
        assertEquals("Default must return to the same pixels", standard, place(row).height, 0f)
        assertEquals(header, place("palette-header").height, 0f)
    }

    @Test fun selectedRowStaysInViewWhenTheSizeChanges() {
        val store = palette().store
        fun fullyShown(tag: String, list: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().firstOrNull()?.let(::place)
            ?.let { row -> place(list).let { row.top >= it.top - 1 && row.bottom <= it.bottom + 1 } } == true
        val results = store.results()
        val last = results.indices.last { fullyShown("result-${results[it].id}", "results") }
        compose.runOnUiThread { store.selected = last }; compose.waitForIdle()
        for (size in listOf(InterfaceSize.LARGER, InterfaceSize.STANDARD, InterfaceSize.LARGE)) {
            choose(size)
            assertEquals(last, store.selected)
            assertTrue("Selected row at ${size.label}", fullyShown("result-${results[last].id}", "results"))
        }
    }

    private fun shownIn(node: SemanticsNode, list: String) = place(list).let { place(node).top >= it.top - 1 && place(node).bottom <= it.bottom + 1 }
    /** Selects the last row that fits at Default, which a larger size pushes out. */
    private fun assertSelectionStays(what: String, list: String, row: (Int) -> String, select: (Int) -> Unit) {
        choose(InterfaceSize.STANDARD)
        val last = (0 until 200).last { index -> compose.onAllNodesWithTag(row(index)).fetchSemanticsNodes().singleOrNull()?.let { shownIn(it, list) } == true }
        assertTrue("$what needs more than $last rows on the screen", last > 0)
        select(last); compose.waitForIdle()
        for (size in listOf(InterfaceSize.LARGER, InterfaceSize.STANDARD, InterfaceSize.LARGE)) {
            choose(size)
            val chosen = compose.onAllNodesWithTag(row(last)).fetchSemanticsNodes().singleOrNull()
            assertTrue("$what at ${size.label}", chosen != null && chosen.config.getOrNull(SemanticsProperties.Selected) == true && shownIn(chosen, list))
        }
    }

    private fun assertExtensionSelectionStays(kind: String, list: String, row: String) {
        val directory = File(context.cacheDir, "size-fixture").apply { mkdirs() }
        File(directory, "show.js").writeText("""
            const React=require('react'); const {$kind}=require('@raycast/api');
            module.exports.default=()=>React.createElement($kind,null,Array.from({length:60},(_,i)=>React.createElement($kind.Item,{key:i,id:'i'+i,title:'Item '+i,content:'🌱'})));
        """.trimIndent())
        val extension = InstalledExtension(StoreExtension("size-fixture", "size", "Size fixture", "", "Droidcast tests", "test",
            "https://example.com", "", "", 1), directory, JSONObject("""{"commands":[{"name":"show","title":"Size fixture","mode":"view"}]}"""))
        val store = palette().store
        compose.runOnUiThread { store.openExtension(extension, extension.commands.single()) }
        compose.waitUntil(25000) { compose.onAllNodesWithTag("${row}0").fetchSemanticsNodes().isNotEmpty() || store.extensions.runtimeError != null }
        Assume.assumeFalse("This WebView is too old to run extensions", store.extensions.runtimeError == "The JavaScript engine could not pass the startup check.")
        assertNull(store.extensions.runtimeError)
        assertSelectionStays(kind, list, { "$row$it" }) { compose.onNodeWithTag("$row$it").performClick() }
    }
    /** Run these at phone size too: on a tablet the list grows with its rows. */
    @Test fun selectedExtensionRowStaysInViewWhenTheSizeChanges() = assertExtensionSelectionStays("List", "extension-list", "extension-row-")
    @Test fun selectedExtensionCellStaysInViewWhenTheSizeChanges() = assertExtensionSelectionStays("Grid", "extension-grid", "extension-grid-cell-")

    @Test fun theNoteWindowScalesButItsTextDoesNot() {
        assertTrue(preferences.edit().putString(InterfaceSize.KEY, "larger").commit())
        launch<NoteActivity>()
        assertScale("Note window button", InterfaceSize.LARGER, "note-preview"); assertScale("Note title", InterfaceSize.STANDARD, "editor-title")
        compose.onNodeWithTag("note-menu").performClick(); compose.waitForIdle()
        assertScale("Note menu", InterfaceSize.LARGER, "inline-menu")
    }

    @Test fun aServerEditorFollowsTheScreenItOpensFrom() {
        val store = palette().store
        choose(InterfaceSize.LARGER)
        route(store, "ai-setup")
        compose.onNodeWithTag("mcp-add-server").performScrollTo().performClick(); compose.waitForIdle()
        assertScale("Server editor in the palette", InterfaceSize.LARGER, "mcp-editor-save")
        compose.onNodeWithTag("mcp-editor-save").assertIsDisplayed(); compose.onNodeWithTag("mcp-editor-cancel").performClick()
        route(store, null); scenario!!.close()
        val settings = launch<SettingsActivity>()
        compose.runOnUiThread { settings.selectPage("ai") }; compose.waitForIdle()
        compose.onNodeWithTag("mcp-add-server").performScrollTo().performClick(); compose.waitForIdle()
        assertScale("Server editor in Settings", InterfaceSize.STANDARD, "mcp-editor-save")
    }

    @Test fun everyControlKeeps48DpAtEverySize() {
        val store = palette().store
        for (size in InterfaceSize.entries) {
            choose(size)
            for (screen in listOf(null, "actions", "note", "snippet", "emoji", "extensions")) {
                compose.runOnUiThread { store.actionCommand = store.command("calculator") }
                route(store, screen)
                val small = compose.onAllNodes(hasClickAction() and !hasSetTextAction()).fetchSemanticsNodes().filter { node ->
                    // A row cut by the edge of its list is reached by scrolling; measure its full size.
                    val target = node.touchBoundsInRoot.size.let { Size(maxOf(it.width, node.size.width.toFloat()), maxOf(it.height, node.size.height.toFloat())) }
                    target.height < 48 * density - 1 || target.width < 48 * density - 1
                }
                assertTrue("$screen at ${size.label}: ${small.map { it.config to it.size }}", small.isEmpty())
            }
        }
    }

    @Test fun menusEditorsAndEmojiScaleButTheTextOfANoteDoesNot() {
        val activity = palette(); val store = activity.store
        val body = mutableListOf<Float>()
        for (size in InterfaceSize.entries) {
            choose(size)
            compose.runOnUiThread { store.actionCommand = store.command("calculator") }
            route(store, "actions"); assertScale("Menu", size, "inline-menu")
            val menu = place("inline-menu"); val palette = place("palette")
            assertTrue("Menu $menu in $palette at ${size.label}", menu.left >= palette.left && menu.right <= palette.right + 1 && menu.top >= palette.top && menu.bottom <= palette.bottom + 1)
            route(store, "snippet"); assertScale("Snippet editor", size, "editor-title"); assertScale("Snippet footer", size, "save-editor")
            route(store, "note"); assertScale("Note header", size, "note-preview")
            assertScale("Note title", InterfaceSize.STANDARD, "editor-title")
            compose.waitUntil(5000) { compose.runOnUiThread { activity.findViewById<android.view.View>(R.id.note_text) != null } }
            compose.runOnUiThread { body += activity.noteField().textSize }
            route(store, "emoji"); assertScale("Emoji", size, "emoji-filter")
        }
        assertEquals("The text of a note keeps its size: $body", 1, body.distinct().size)
    }

    @Test fun replaceWithEmojiScales() {
        assertTrue(preferences.edit().putString(InterfaceSize.KEY, "larger").commit())
        // The activity replaces its intent to drop the selected text, so ActivityScenario cannot track it.
        context.startActivity(Intent(context, EmojiSelectionActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        var emoji: Activity? = null
        compose.waitUntil(10000) {
            compose.runOnUiThread { emoji = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).firstOrNull { it is EmojiSelectionActivity } }
            emoji != null
        }
        try { assertEquals(1.2f, scaleOf(compose.onNodeWithText("Replace with emoji")), .001f) }
        finally { compose.runOnUiThread { emoji!!.finish() } }
    }

    @Test fun extensionViewsAndTheirDialogWindowsScale() {
        val directory = File(context.cacheDir, "size-fixture").apply { mkdirs() }
        File(directory, "show.js").writeText("""
            const React=require('react'); const {Form}=require('@raycast/api');
            module.exports.default=()=>React.createElement(Form,null,
              React.createElement(Form.DatePicker,{id:'day',title:'Due date'}),
              React.createElement(Form.TagPicker,{id:'tag',title:'Tags'},React.createElement(Form.TagPicker.Item,{value:'a',title:'First'})),
              React.createElement(Form.FilePicker,{id:'file',title:'Files'}));
        """.trimIndent())
        val extension = InstalledExtension(StoreExtension("size-fixture", "size", "Size fixture", "", "Droidcast tests", "test",
            "https://example.com", "", "", 1), directory, JSONObject("""{"commands":[{"name":"show","title":"Size fixture","mode":"view"}]}"""))
        val activity = palette(); val store = activity.store
        choose(InterfaceSize.LARGER)
        compose.runOnUiThread { store.openExtension(extension, extension.commands.single()) }
        compose.waitUntil(25000) { store.extensions.runtimeTree != null || store.extensions.runtimeError != null }
        Assume.assumeFalse("This WebView is too old to run extensions", store.extensions.runtimeError == "The JavaScript engine could not pass the startup check.")
        assertNull(store.extensions.runtimeError)
        // The calendar has a fixed width, so its dialog grows only as far as the window allows.
        val calendar = (activity.resources.configuration.screenWidthDp / 400f).coerceIn(1f, 1.2f)
        for ((kind, id, scale, close) in listOf(listOf("tags", "tag", 1.2f, "done"), listOf("files", "file", 1.2f, "done"), listOf("date", "day", calendar, "cancel"))) {
            val open = "extension-$kind-$id"; val dialog = "extension-$kind-dialog-$id"
            assertEquals(open, 1.2f, scaleOf(textIn(open)), .001f)
            compose.onNodeWithTag(open).performScrollTo().performClick(); compose.waitForIdle()
            assertEquals(dialog, scale as Float, scaleOf(textIn(dialog)), .001f)
            val shown = compose.onNodeWithTag(dialog).fetchSemanticsNode()
            val window = activity.window.decorView
            assertTrue("$dialog ${shown.boundsInWindow}", shown.size.width <= window.width && shown.size.height <= window.height)
            if (kind == "date") {
                val days = compose.onAllNodes(hasClickAction() and hasAnyAncestor(hasTestTag("extension-date-calendar-day")), useUnmergedTree = true).fetchSemanticsNodes()
                assertTrue("${days.size} days", days.size >= 28)
                val frame = place(shown)
                assertTrue("Every day inside the dialog", days.all { place(it).left >= frame.left && place(it).right <= frame.right })
            }
            compose.onNodeWithTag("extension-$kind-$close-$id").performClick()
            compose.waitUntil(5000) { compose.onAllNodesWithTag(dialog).fetchSemanticsNodes().isEmpty() }
        }
    }
}
