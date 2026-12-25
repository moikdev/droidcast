package dev.tinycast.android

import android.os.Build
import android.os.SystemClock
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.view.inspector.WindowInspector
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import org.junit.Assert.assertEquals

/** What the keyboard is told about this field. Every Compose field shares one view, so focus is checked first. */
internal fun SemanticsNodeInteraction.assertAutoCorrect(name: String, expected: Boolean) {
    performClick(); assertIsFocused()
    assertFocusedAutoCorrect(name, expected)
}

/** The same check for whatever has the focus, such as a platform field inside a Compose screen. */
internal fun assertFocusedAutoCorrect(name: String, expected: Boolean) {
    val info = EditorInfo()
    // Compose starts the text session a moment after the field takes the focus.
    val deadline = SystemClock.uptimeMillis() + 3000
    var connected = false; var dialogHidden = false
    while (!connected) InstrumentationRegistry.getInstrumentation().runOnMainSync {
        val activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).single()
        // A dialog has a window of its own.
        val dialog = if (Build.VERSION.SDK_INT >= 29) WindowInspector.getGlobalWindowViews().firstOrNull { it.hasWindowFocus() } else null
        // Before Android 10 a test cannot reach the window of a dialog.
        if (Build.VERSION.SDK_INT < 29 && !activity.window.decorView.hasWindowFocus()) return@runOnMainSync run { dialogHidden = true; connected = true }
        connected = (dialog ?: activity.window.decorView).findFocus()?.onCreateInputConnection(info) != null
        check(connected || SystemClock.uptimeMillis() < deadline) { "$name has no editor" }
    }
    if (dialogHidden) return
    assertEquals("$name is a text field", InputType.TYPE_CLASS_TEXT, info.inputType and InputType.TYPE_MASK_CLASS)
    assertEquals("$name autocorrects", expected, info.inputType and InputType.TYPE_TEXT_FLAG_AUTO_CORRECT != 0)
    assertEquals("$name still allows suggestions and composition", 0, info.inputType and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
}
