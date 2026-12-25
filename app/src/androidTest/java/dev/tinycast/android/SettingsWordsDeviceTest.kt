package dev.tinycast.android

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
    /** The pages above use the device's own font, so this gives one row the large font and narrow card of a phone. */
    @Test fun aControlMovesUnderItsTitleOnlyWhenTheTitleWouldBreak() {
        var scale by mutableFloatStateOf(1f)
        compose.runOnUiThread { compose.activity.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale)) {
                SettingsRow(Modifier.width(315.dp).testTag("row"), gap = 16.dp, text = { Text("Android assistant", Modifier.testTag("title"), fontSize = 13.sp) }) {
                    TextButton({}, Modifier.testTag("control")) { Text("Choose Droidcast", fontSize = 12.sp) }
                }
            }
        } }
        fun bounds(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        compose.waitForIdle()
        assertTrue("At the normal size the control stays beside the title", bounds("control").left >= bounds("title").right)
        assertTrue(bounds("control").top < bounds("title").bottom)
        compose.runOnUiThread { scale = 2f }; compose.waitForIdle()
        assertTrue("At 200% the control is under the title", bounds("control").top >= bounds("title").bottom)
        assertTrue("The control stays inside the row", bounds("control").right <= bounds("row").right && bounds("control").bottom <= bounds("row").bottom)
        val title = layout(compose.onNodeWithTag("title", useUnmergedTree = true).fetchSemanticsNode())!!
        for (line in 0 until title.lineCount - 1) assertEquals("Lines end between words", ' ', title.layoutInput.text[title.getLineEnd(line) - 1])
    }
    @Test fun generalKeepsWordsWholeAndControlsInsideTheWindow() = check("general")
    @Test fun shortcutsKeepsWordsWholeAndControlsInsideTheWindow() = check("shortcuts")
    @Test fun foldersKeepsWordsWholeAndControlsInsideTheWindow() = check("folders")
    @Test fun backupKeepsWordsWholeAndControlsInsideTheWindow() = check("backup")
    @Test fun settingsFileKeepsWordsWholeAndControlsInsideTheWindow() = check("settings-file")
    @Test fun updatesKeepsWordsWholeAndControlsInsideTheWindow() = check("updates")
    @Test fun aboutKeepsWordsWholeAndControlsInsideTheWindow() = check("about")
}
