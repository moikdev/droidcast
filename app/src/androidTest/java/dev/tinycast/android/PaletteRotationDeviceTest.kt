package dev.tinycast.android

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

/** Android keeps the palette's window when the screen changes, so its pages have to follow by themselves. */
@RunWith(AndroidJUnit4::class)
class PaletteRotationDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val store get() = compose.activity.store
    private val screen = ScreenChanges { compose.activity }
    private var original = emptyMap<String, Any?>()

    @Before fun phone() {
        compose.waitUntil(20000) { !store.loading }
        original = context.getSharedPreferences("palette", Context.MODE_PRIVATE).all.toMap()
        // Android 8 does not pass a new display size on to an open activity.
        org.junit.Assume.assumeTrue(android.os.Build.VERSION.SDK_INT >= 28)
        screen.shell("wm size 1080x2340"); screen.shell("wm density 420")
        compose.waitUntil(15000) { compose.activity.resources.configuration.run { densityDpi == 420 && screenWidthDp < 600 } }; compose.waitForIdle()
    }
    @After fun restore() {
        screen.restore()
        if (!compose.activity.isDestroyed) compose.runOnUiThread { store.reset() }
        restorePalettePreferences(context, original)
    }
    private fun turn() { screen.change { turn() }; compose.waitForIdle() }
    private fun turnBack() { screen.change { turnBack() }; compose.waitForIdle() }
    private fun keyboard() = compose.runOnUiThread { ViewCompat.getRootWindowInsets(compose.activity.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == true }

    @Test fun theLauncherAndItsKeyboardFollowTheSizeOfTheWindow() {
        fun opensWithoutKeyboard() = compose.activity.window.attributes.softInputMode and WindowManager.LayoutParams.SOFT_INPUT_MASK_STATE == WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
        fun wide() = compose.onAllNodesWithTag("search-keyboard").fetchSemanticsNodes().isNotEmpty()
        val search = compose.onNodeWithTag("search")
        search.performClick(); search.performTextReplacement("note")
        compose.waitUntil(10000) { keyboard() }
        assertFalse(opensWithoutKeyboard()); assertFalse(wide())
        repeat(2) {
            turn(); compose.waitUntil(5000) { wide() && !keyboard() }; search.assertTextEquals("note").assertIsDisplayed().assertIsFocused()
            turnBack(); compose.waitUntil(10000) { !wide() && keyboard() }; search.assertTextEquals("note").assertIsFocused()
        }
        screen.change { shell("wm size 2560x1600"); shell("wm density 320") }
        compose.waitUntil(10000) { compose.activity.resources.configuration.run { densityDpi == 320 && smallestScreenWidthDp >= 600 } }; compose.waitForIdle()
        assertTrue(opensWithoutKeyboard()); assertTrue(wide())
    }

    @Test fun aQuicklinksFieldKeepsItsTextAndTheTypingWhenItMoves() {
        org.junit.Assume.assumeTrue("With large text a turned phone has no room for the field, and Enter opens the full page", compose.activity.resources.configuration.fontScale <= 1.3f)
        val id = compose.runOnUiThread { store.save("links", "Rotation link", "https://example.invalid/?q={argument name=\"Words\"}") }
        compose.onNodeWithTag("search").performTextReplacement("Rotation link"); compose.waitForIdle()
        compose.onNodeWithTag("result-$id").performClick(); compose.waitForIdle()
        val field = compose.onNodeWithTag("quicklink-argument-Words")
        field.assertIsFocused().performTextInput("a b")
        fun shown() = compose.waitUntil(5000) { runCatching { field.assertIsDisplayed() }.isSuccess }
        turn(); shown(); field.assertTextContains("a b").assertIsFocused()
        turnBack(); shown(); field.assertTextContains("a b").assertIsFocused()
    }

    @Test fun aNoteIsDrawnAtTheNewTextAndDisplaySize() {
        fun find(view: View): NoteField? = view as? NoteField ?: (view as? ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { find(group.getChildAt(it)) } }
        fun size() = compose.runOnUiThread { find(compose.activity.window.decorView)!!.textSize }
        compose.runOnUiThread { store.editing = null; store.dialog = "note" }; compose.waitForIdle()
        compose.runOnUiThread { find(compose.activity.window.decorView)!!.append("Rotation draft") }
        val normal = size()
        turn(); assertEquals(normal, size())
        screen.change { shell("settings put system font_scale 1.3") }; compose.waitForIdle()
        assertTrue("${size()} after $normal", size() > normal * 1.15f)
        screen.change { shell("settings put system font_scale 1.0") }; compose.waitForIdle(); assertEquals(normal, size())
        screen.change { shell("wm density 320") }; compose.waitForIdle(); assertEquals(normal * 320 / 420, size(), .6f)
        assertEquals("Rotation draft", compose.runOnUiThread { find(compose.activity.window.decorView)!!.text.toString() })
    }
}
