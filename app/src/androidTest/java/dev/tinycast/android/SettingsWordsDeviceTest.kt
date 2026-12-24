package dev.tinycast.android

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Uses the device's own size and font. Run at phone size with a 200% font for the narrowest case. */
@RunWith(AndroidJUnit4::class)
class SettingsWordsDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<SettingsActivity>()

    private fun layout(node: SemanticsNode): TextLayoutResult? = compose.runOnUiThread {
        mutableListOf<TextLayoutResult>().also { node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(it) }.firstOrNull()
    }

    private fun check(page: String) {
        compose.runOnUiThread { compose.activity.selectPage(page) }
        compose.waitForIdle()
        // Pages scroll but are not lazy, except the command list, so every row is laid out.
        val inside = hasAnyAncestor(hasTestTag("settings-workspace"))
        val layouts = compose.onAllNodes(inside, useUnmergedTree = true).fetchSemanticsNodes().mapNotNull(::layout)
        assertTrue("$page has ${layouts.size} texts", layouts.size > 8)
        val broken = layouts.flatMap { result ->
            val text = result.layoutInput.text.text
            (0 until result.lineCount - 1).map { result.getLineEnd(it) }
                .filter { it in 1 until text.length && text[it - 1].isLetterOrDigit() && text[it].isLetterOrDigit() }.map { text }
        }.distinct()
        assertEquals("$page texts broken inside a word", emptyList<String>(), broken)
        val scrolls = hasAnyAncestor(SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange))
        val width = compose.activity.window.decorView.width
        val outside = compose.onAllNodes(inside and !scrolls, useUnmergedTree = true).fetchSemanticsNodes()
            .filter { it.positionInWindow.x < 0 || it.positionInWindow.x + it.size.width > width }
        assertTrue("$page outside the window: ${outside.map { it.config }}", outside.isEmpty())
    }
    @Test fun generalKeepsWordsWholeAndControlsInsideTheWindow() = check("general")
    @Test fun shortcutsKeepsWordsWholeAndControlsInsideTheWindow() = check("shortcuts")
    @Test fun foldersKeepsWordsWholeAndControlsInsideTheWindow() = check("folders")
    @Test fun backupKeepsWordsWholeAndControlsInsideTheWindow() = check("backup")
    @Test fun settingsFileKeepsWordsWholeAndControlsInsideTheWindow() = check("settings-file")
    @Test fun updatesKeepsWordsWholeAndControlsInsideTheWindow() = check("updates")
    @Test fun aboutKeepsWordsWholeAndControlsInsideTheWindow() = check("about")
}
