package dev.tinycast.android

import android.content.Context
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The switch, the question before it and the excluded apps in Settings > General. Android's own approval is not given here. */
@RunWith(AndroidJUnit4::class)
class SnippetTypingSettingsDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<SettingsActivity>()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private var original = emptyMap<String, Any?>()

    private fun reset() = compose.runOnUiThread { SnippetTyping.excluded(context).forEach { SnippetTyping.exclude(context, it, false) }; SnippetTyping.enable(context, false) }
    @Before fun setup() {
        original = context.getSharedPreferences("palette", Context.MODE_PRIVATE).all.toMap()
        reset(); compose.waitUntil(15_000) { !compose.activity.store.loading && compose.activity.store.apps.size > 1 }
        compose.runOnUiThread { compose.activity.selectPage("general") }
        compose.onNodeWithTag("settings-typing").performScrollTo()
    }
    @After fun restore() { reset(); restorePalettePreferences(context, original) }

    @Test fun asksBeforeItIsTurnedOn() {
        compose.onNodeWithTag("settings-typing").assertIsOff().assertTouchHeightIsEqualTo(androidx.compose.ui.unit.Dp(48f)).performClick()
        compose.onNodeWithTag("typing-question").assertIsDisplayed()
        compose.onNodeWithTag("typing-question-cancel").assertIsDisplayed().assertIsFocused().performClick()
        compose.onNodeWithTag("settings-typing").assertIsOff(); assertFalse(SnippetTyping.enabled(context))
        compose.onNodeWithTag("settings-typing-service").assertDoesNotExist()

        compose.onNodeWithTag("settings-typing").performClick()
        // Turning the device keeps the question open.
        compose.activityRule.scenario.recreate(); compose.waitUntil(15_000) { compose.onAllNodesWithTag("typing-question").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("typing-question-turn-on").assertIsDisplayed().performClick()
        compose.onNodeWithTag("settings-typing").assertIsOn(); assertTrue(SnippetTyping.enabled(context))
        compose.onNodeWithTag("settings-typing-service").performScrollTo().assertIsDisplayed().assertTextEquals("Enable service")
        assertNull("Android still has to approve it", SnippetTyping.service)
        compose.onNodeWithTag("settings-typing").performScrollTo().performClick().assertIsOff(); assertFalse(SnippetTyping.enabled(context))
    }
    @Test fun appsCanBeExcludedAndIncludedAgain() {
        compose.runOnUiThread { SnippetTyping.enable(context, true); SnippetTyping.exclude(context, "com.example.gone", true) }
        compose.onNodeWithText("com.example.gone").performScrollTo().assertIsDisplayed()
        val app = compose.activity.store.apps.first { AppTarget.parse(it.payload).profile == null }
        val name = AppTarget.parse(app.payload).packageName
        compose.onNodeWithTag("settings-typing-exclude").performScrollTo().performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("typing-exclude-$name").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("typing-exclude-$name").performScrollTo().performClick()
        compose.onNodeWithTag("settings-typing-include-$name").performScrollTo().assertIsDisplayed()
        assertEquals(setOf(name, "com.example.gone"), SnippetTyping.excluded(context)); assertFalse(SnippetTyping.watches(context, name)); assertTrue(SnippetTyping.watches(context, "com.example.other"))
        compose.onNodeWithTag("settings-typing-include-$name").performClick()
        compose.onNodeWithTag("settings-typing-include-$name").assertDoesNotExist()
        assertEquals(setOf("com.example.gone"), SnippetTyping.excluded(context)); assertTrue(SnippetTyping.watches(context, name))
    }
}
