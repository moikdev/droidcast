package dev.tinycast.android

import android.app.Activity
import android.content.Context
import androidx.compose.ui.semantics.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

/** What TalkBack is given: a name and a role for each control, plus the states and headings people navigate by. */
@RunWith(AndroidJUnit4::class)
class TalkBackSemanticsDeviceTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private var original = emptyMap<String, Any?>()
    private var scenario: ActivityScenario<out Activity>? = null

    @Before fun setup() { original = context.getSharedPreferences("palette", Context.MODE_PRIVATE).all.toMap() }
    @After fun restore() { scenario?.close(); restorePalettePreferences(context, original) }

    private fun SemanticsNode.name() = (config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
        config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }).joinToString(" ").trim()

    private fun auditControls(screen: String) {
        compose.waitForIdle()
        val controls = compose.onAllNodes(hasClickAction() or isToggleable() or hasSetTextAction()).fetchSemanticsNodes()
        assertTrue("$screen has no controls", controls.isNotEmpty())
        val problems = controls.mapNotNull { node ->
            val id = node.config.getOrNull(SemanticsProperties.TestTag) ?: node.name().ifEmpty { "node at ${node.boundsInRoot}" }
            val editor = SemanticsActions.SetText in node.config
            // An untagged glyph such as an arrow or a dash is not a name.
            when {
                node.name().none(Char::isLetterOrDigit) && node.config.getOrNull(SemanticsProperties.EditableText).isNullOrBlank() -> "$id has no name"
                !editor && SemanticsProperties.Role !in node.config -> "$id has no role"
                else -> null
            }
        }
        assertEquals("$screen: ${problems.joinToString("; ")}", 0, problems.size)
    }
    private fun headings() = compose.onAllNodes(isHeading()).fetchSemanticsNodes().map { it.name() }

    private fun palette(): PaletteStore {
        var store: PaletteStore? = null
        scenario = ActivityScenario.launch(MainActivity::class.java).also { it.onActivity { activity -> store = activity.store } }
        compose.waitUntil(10000) { !store!!.loading }
        compose.runOnUiThread { store!!.reset() }
        compose.waitForIdle()
        return store!!
    }

    @Test fun paletteNamesItsControlsSectionsAndSelection() {
        val store = palette()
        auditControls("Palette")
        compose.onNodeWithTag("search").assertTextContains("Search for apps and commands…")
        assertTrue(headings().toString(), "Favorites" in headings())
        compose.onNodeWithTag("palette-backdrop").assertContentDescriptionEquals("Dismiss Droidcast")
        compose.onNodeWithTag("palette-menu").assertContentDescriptionEquals("Droidcast menu")
        assertEquals(1, compose.onAllNodes(isSelected() and hasAnyAncestor(hasTestTag("results"))).fetchSemanticsNodes().size)
        compose.onNodeWithTag("search").performTextReplacement("= 2+3")
        auditControls("Calculator result")
        compose.onNodeWithTag("result-result").assertIsSelected().assertContentDescriptionContains("Result 5", substring = true)
        compose.runOnUiThread { store.editing = null; store.dialog = "note" }
        auditControls("Note editor")
        assertEquals(listOf("Create a note"), headings())
    }

    @Test fun menusAnnounceTheirTitleCurrentChoiceAndUnavailableActions() {
        val store = palette()
        compose.onNodeWithTag("palette-menu").performClick()
        auditControls("Category menu")
        compose.onNodeWithTag("inline-menu").assert(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Droidcast"))
        compose.onNodeWithTag("filter-All").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Checked"))
        compose.onNodeWithTag("filter-Apps").assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
        compose.onNodeWithTag("filter-All").performClick(); compose.waitForIdle()

        compose.runOnUiThread { store.search("= 1/3"); store.actionCommand = store.results().first(); store.dialog = "actions" }
        auditControls("Actions menu")
        compose.onNodeWithTag("inline-menu").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.PaneTitle))
        compose.onNodeWithTag("inline-menu-search").assertTextContains("Search for actions…")
        compose.onNodeWithTag("action-Copy Answer").assertIsSelected().assertIsEnabled()
            .assertContentDescriptionEquals("Copy Answer. Shortcut Enter")
        compose.onNodeWithContentDescription("Close menu").assertHasClickAction()
    }

    @Test fun emojiPickerNamesItsControlsAndMarksUnavailableActions() {
        val store = palette()
        compose.runOnUiThread { store.dialog = "emoji" }
        compose.waitUntil(10000) { !store.emoji.loading }
        auditControls("Emoji")
        compose.onNodeWithTag("emoji-backdrop").assertContentDescriptionEquals("Close")
        compose.onNodeWithTag("emoji-actions").performClick()
        auditControls("Emoji actions")
        // Actual size does nothing until the grid has been zoomed.
        compose.onNodeWithTag("inline-menu-choices").performScrollToNode(hasTestTag("emoji-actual-size"))
        compose.onNodeWithTag("emoji-actual-size").assertIsNotEnabled()
        compose.onNodeWithTag("inline-menu-choices").performScrollToNode(hasTestTag("emoji-action-copy"))
        compose.onNodeWithTag("emoji-action-copy").assertIsEnabled()
    }

    @Test fun settingsNamesEveryControlAndMarksTheOpenPage() {
        scenario = ActivityScenario.launch(SettingsActivity::class.java)
        var store: PaletteStore? = null
        scenario!!.onActivity { store = (it as SettingsActivity).store }
        compose.waitUntil(10000) { !store!!.loading && !store!!.folderSearch.loading }
        val pages = mapOf("general" to "General", "shortcuts" to "Shortcuts", "folders" to "Folders", "backup" to "Backup", "settings-file" to "Settings file", "updates" to "Updates", "about" to "About")
        for ((page, title) in pages) {
            scenario!!.onActivity { (it as SettingsActivity).selectPage(page) }
            auditControls("Settings $title")
            assertTrue("$title: ${headings()}", title in headings())
            for (other in pages.keys) compose.onNodeWithTag("settings-nav-$other")
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, other == page))
        }
        scenario!!.onActivity { (it as SettingsActivity).selectPage("general") }
        compose.waitForIdle()
        assertTrue(headings().toString(), headings().containsAll(listOf("APPEARANCE", "ACTIVATION")))
        compose.onNodeWithTag("settings-edit-global").assertContentDescriptionEquals("Change global shortcut")
        compose.onNodeWithTag("settings-search").assertTextContains("Search settings").performTextReplacement("dark")
        auditControls("Settings search results")
        compose.onNode(hasText("General") and hasText("Settings page")).performClick()
        compose.onNodeWithTag("settings-appearance").performScrollTo().assertIsDisplayed()
    }
}
