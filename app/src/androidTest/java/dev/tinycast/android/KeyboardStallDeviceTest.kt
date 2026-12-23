package dev.tinycast.android

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import android.os.Build
import android.os.SystemClock
import android.view.KeyEvent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Android can accept a request to show the keyboard and never show it. A test keyboard makes that happen on demand. */
@RunWith(AndroidJUnit4::class)
class KeyboardStallDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val device get() = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private val testPackage = InstrumentationRegistry.getInstrumentation().context.packageName
    private val ime = "$testPackage/dev.tinycast.android.StallingTestIme"
    private var previous = ""

    private fun visible() = compose.runOnUiThread {
        ViewCompat.getRootWindowInsets(compose.activity.window.decorView)!!.isVisible(WindowInsetsCompat.Type.ime())
    }
    private fun press(label: String) {
        compose.waitUntil(5000) { compose.onAllNodesWithContentDescription(label).fetchSemanticsNodes().size == 1 }
        compose.onNodeWithContentDescription(label).performClick()
    }
    @Before fun useTheTestKeyboard() {
        assumeTrue("The retry needs Android 11", Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
        assumeTrue("The keyboard button is on wide screens", compose.activity.resources.configuration.screenWidthDp >= 700)
        previous = device.executeShellCommand("settings get secure default_input_method").trim()
        device.executeShellCommand("ime enable $ime")
        assertTrue(device.executeShellCommand("ime set $ime").contains("selected"))
        compose.waitUntil(15000) { !compose.activity.store.loading }
    }
    @After fun restoreTheKeyboard() {
        if (previous.isNotEmpty()) device.executeShellCommand("ime set $previous")
        device.executeShellCommand("ime disable $ime")
    }
    /** Presses Show while the test keyboard ignores the request. */
    private fun stall() {
        press("Show on-screen keyboard"); compose.waitUntil(10000) { visible() }
        press("Hide on-screen keyboard"); compose.waitUntil(10000) { !visible() }
        Thread.sleep(2000) // Once its window is gone, Android waits for the keyboard to draw again.
        val armed = device.executeShellCommand("am broadcast -a ${StallingTestIme.STALL} -p $testPackage")
        assertTrue(armed, armed.contains("result=${StallingTestIme.ARMED}"))
        press("Show on-screen keyboard")
    }
    private fun staysHidden(reason: String) {
        repeat(30) { Thread.sleep(100); assertFalse(reason, visible()) }
    }
    @Test fun aPressThatAndroidDropsIsAskedAgain() {
        stall()
        Thread.sleep(1000)
        assertFalse("The first request must stall for this test to mean anything", visible())
        compose.waitUntil("The keyboard appears without another press", 5000) { visible() }
    }
    @Test fun pressingAgainDoesNotPostponeTheRetry() {
        stall()
        val start = SystemClock.uptimeMillis()
        // Without a retry the fault lasts about ten seconds, so repeated presses must not keep restarting the wait.
        while (!visible() && SystemClock.uptimeMillis() - start < 4500) {
            compose.onAllNodesWithContentDescription("Show on-screen keyboard").fetchSemanticsNodes().firstOrNull()
                ?.config?.getOrNull(SemanticsActions.OnClick)?.action?.let { compose.runOnUiThread { it() } }
            Thread.sleep(500)
        }
        compose.waitUntil(1000) { visible() }
    }
    @Test fun leavingTheSearchFieldCancelsTheRetry() {
        stall()
        device.pressKeyCode(KeyEvent.KEYCODE_TAB)
        compose.waitUntil(1000) { runCatching { compose.onNodeWithTag("search").assertIsNotFocused() }.isSuccess }
        staysHidden("The keyboard must not open once focus has left the search field")
    }
    @Test fun openingAMenuCancelsTheRetry() {
        stall()
        compose.onNodeWithTag("palette-menu").performClick()
        compose.waitForIdle()
        device.pressKeyCode(KeyEvent.KEYCODE_ESCAPE)
        staysHidden("The keyboard must not open after a menu was used")
    }
}
