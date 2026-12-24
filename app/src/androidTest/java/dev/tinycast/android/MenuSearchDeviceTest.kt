package dev.tinycast.android

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import android.content.ComponentName
import android.view.KeyEvent
import android.view.accessibility.AccessibilityManager
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MenuSearchDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val device get() = UiDevice.getInstance(instrumentation)
    private val context get() = instrumentation.targetContext
    private val own get() = ComponentName(context, MenuSearchService::class.java)
    private val fixture get() = instrumentation.context.packageName
    private var originalServices = "null"
    private var originalEnabled = "null"
    private var originalFlags = 0
    private var captured = false

    private fun shell(value: String) = device.executeShellCommand(value).trim()
    private fun setting(name: String, value: String) {
        shell(if (value == "null") "settings delete secure $name" else "settings put secure $name $value")
        assertEquals(value, shell("settings get secure $name"))
    }
    /** Adds or removes only this service's entry; every other service keeps its place. */
    private fun service(on: Boolean) {
        val others = shell("settings get secure enabled_accessibility_services").split(':').filter { it != "null" && it.isNotBlank() && ComponentName.unflattenFromString(it) != own }
        setting("enabled_accessibility_services", (others + if (on) listOf(own.flattenToString()) else emptyList()).joinToString(":").ifEmpty { "null" })
        if (on) setting("accessibility_enabled", "1")
        else if (others.isEmpty()) setting("accessibility_enabled", "0")
        until("service ${if (on) "connected" else "disconnected"}") { (MenuSearch.service != null) == on }
    }
    private fun <T> onMain(block: () -> T): T { var value: T? = null; instrumentation.runOnMainSync { value = block() }; @Suppress("UNCHECKED_CAST") return value as T }
    private fun until(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (!onMain(condition)) { assertTrue("Timed out: $what", System.currentTimeMillis() < end); Thread.sleep(50) }
    }

    @Before fun setup() {
        originalFlags = Configurator.getInstance().uiAutomationFlags
        // Ordinary UI automation switches every accessibility service off.
        Configurator.getInstance().uiAutomationFlags = UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES
        Assume.assumeTrue("Dedicated emulator only", shell("getprop ro.kernel.qemu") == "1" &&
            // Android 8 names the emulator in the older property.
            InstrumentationRegistry.getArguments().getString("dedicatedAvd", "Tinycast_Tablet_API_36") in listOf(shell("getprop ro.boot.qemu.avd_name"), shell("getprop ro.kernel.qemu.avd_name")))
        originalServices = shell("settings get secure enabled_accessibility_services")
        originalEnabled = shell("settings get secure accessibility_enabled")
        captured = true
        service(false)
        compose.runOnUiThread { compose.activity.store.reset() }
    }
    @After fun restore() {
        try {
            if (captured) {
                setting("enabled_accessibility_services", originalServices)
                setting("accessibility_enabled", originalEnabled)
            }
            onMain { MenuSearch.lifetime = 120_000 }
            shell("am force-stop $fixture")
        } finally { Configurator.getInstance().uiAutomationFlags = originalFlags }
    }

    private fun openFixture(screen: String = "actions") {
        shell("am start -W -n $fixture/dev.tinycast.android.ActionFixtureActivity --es screen $screen")
        assertTrue(device.wait(Until.hasObject(By.pkg(fixture).depth(0)), 10_000))
        if (screen == "actions") assertTrue(device.wait(Until.hasObject(By.text("Last: none")), 10_000))
    }
    /** Opens the palette over whatever is in front and runs the command the way a person does. */
    private fun run() {
        shell("am start -W -n ${context.packageName}/dev.tinycast.android.MainActivity")
        until("palette in front") { compose.activity.window.decorView.hasWindowFocus() }
        compose.waitUntil(15_000) { !compose.activity.store.loading }
        compose.onNodeWithTag("search").performTextReplacement("Search app actions")
        compose.onNodeWithTag("result-menu-search").performClick()
    }
    private fun paletteReturned() {
        until("palette returned") { MenuSearch.state !is MenuSearchState.Working && compose.activity.window.decorView.hasWindowFocus() }
        compose.waitForIdle()
    }
    private fun list(): MenuSearchState.Ready {
        run(); paletteReturned()
        val state = onMain { MenuSearch.state }
        assertTrue((state as? MenuSearchState.Message)?.title ?: "$state", state is MenuSearchState.Ready)
        return state as MenuSearchState.Ready
    }
    private fun change(to: String) { shell("am broadcast -a dev.tinycast.android.test.CHANGE_ACTIONS --es to $to"); Thread.sleep(700) }
    private fun assertMessage(title: String) { paletteReturned(); compose.onNodeWithTag("menu-search-message", useUnmergedTree = true).assertTextEquals(title) }
    private fun assertFixture(last: String) = assertTrue("Expected Last: $last", device.wait(Until.hasObject(By.pkg(fixture).text("Last: $last")), 10_000))
    private val fixtureName get() = context.packageManager.run { getApplicationLabel(getApplicationInfo(fixture, 0)).toString() }
    private fun choose(title: String, detail: String? = null) {
        val matcher = hasTestTag("menu-action") and hasText(title) and (detail?.let { hasText(it) } ?: hasTestTag("menu-action"))
        // The keyboard can still be opening, which shortens the list and drops the row again.
        var place: androidx.compose.ui.geometry.Rect? = null
        var since = 0L
        compose.waitUntil(10_000) {
            if (compose.onAllNodes(matcher).fetchSemanticsNodes().isEmpty()) compose.onNodeWithTag("menu-search-list").performScrollToNode(matcher)
            val now = compose.onAllNodes(matcher).fetchSemanticsNodes().singleOrNull()?.boundsInRoot
            if (now != place) { place = now; since = System.currentTimeMillis() }
            now != null && System.currentTimeMillis() - since > 400
        }
        compose.onNode(matcher).performClick()
    }
    private fun paletteClosed() {
        val end = System.currentTimeMillis() + 15_000
        while (compose.activityRule.scenario.state != Lifecycle.State.DESTROYED) {
            assertTrue("Timed out: palette closed", System.currentTimeMillis() < end)
            Thread.sleep(50)
        }
    }

    @Test fun offUntilTurnedOnAndSeparateFromTheKeyboardService() {
        openFixture(); run(); compose.waitForIdle()
        compose.onNodeWithText("This is off. Droidcast can’t read other apps.").assertIsDisplayed()
        compose.onNodeWithTag("menu-search-enable").assertIsDisplayed()
        assertEquals(MenuSearchState.Idle, onMain { MenuSearch.state })
        val installed = context.getSystemService(AccessibilityManager::class.java).installedAccessibilityServiceList
            .filter { it.resolveInfo.serviceInfo.packageName == context.packageName }.associateBy { it.resolveInfo.serviceInfo.name }
        val content = AccessibilityServiceInfo.CAPABILITY_CAN_RETRIEVE_WINDOW_CONTENT
        assertEquals(0, installed.getValue(PaletteShortcutService::class.java.name).capabilities and content)
        val reader = installed.getValue(MenuSearchService::class.java.name)
        assertEquals("Reads windows and nothing else", content, reader.capabilities)
        assertEquals("Observes no events", 0, reader.eventTypes)
    }

    @Test fun listsActionsWithoutPrivateTextAndRunsACustomActionFromTheKeyboard() {
        service(true); openFixture()
        val ready = list()
        assertEquals(fixtureName, ready.app); assertFalse(ready.truncated)
        // Before Android 11 a switch says its state in its text too.
        val rows = ready.actions.map { "${it.title.removeSuffix(" OFF")}|${it.detail}|${it.kind}|${it.checked}" }
        listOf("Delete|Last: none, Invoice 12|TAP|null", "Delete|Contract 7|TAP|null", "Message from Ann|Contract 7|HOLD|null",
            "Mark as done|Message from Ann|CUSTOM|null", "Alerts|Contract 7|TAP|false").forEach { assertTrue("$it in $rows", it in rows) }
        listOf("typed-by-user", "hunter2", "•").forEach { secret -> assertFalse(secret, ready.actions.any { action -> listOf(action.title, action.detail, action.next.orEmpty()).any { secret in it } }) }
        compose.onNodeWithTag("menu-search-field").performTextReplacement("mark done")
        compose.waitForIdle()
        device.pressKeyCode(KeyEvent.KEYCODE_ENTER)
        assertFixture("marked as done"); paletteClosed()
        assertEquals(MenuSearchState.Idle, onMain { MenuSearch.state })
        val saved = context.dataDir.walkTopDown().filter { it.isFile }.filter { file -> file.readBytes().toString(Charsets.ISO_8859_1).contains("Contract 7") }.toList()
        assertTrue("Screen text was written to $saved", saved.isEmpty())
    }

    @Test fun pressesTheChosenOneOfTwoEqualButtons() {
        service(true); openFixture(); list()
        choose("Delete", "Contract 7")
        assertFixture("Delete Contract 7"); paletteClosed()
    }

    @Test fun holdsAControl() {
        service(true); openFixture(); list()
        choose("Message from Ann", "Touch and hold")
        assertFixture("held message"); paletteClosed()
    }

    @Test fun readsAnOpenMenuButNeverOpensOne() {
        service(true); openFixture()
        assertFalse(list().actions.any { it.title == "Share copy" })
        choose("More")
        assertTrue(device.wait(Until.hasObject(By.text("Share copy")), 10_000)); paletteClosed()
    }

    @Test fun refusesAControlThatChanged() {
        service(true); openFixture(); list()
        change("swap")
        choose("Delete", "Last: none, Invoice 12")
        assertMessage("This control changed or is gone")
        compose.onNodeWithTag("inline-back").performClick(); compose.waitForIdle()
        compose.runOnUiThread { compose.activity.finish() }
        assertFixture("none")
    }

    @Test fun refusesAnotherWindowAndAClosedApp() {
        service(true); openFixture(); list()
        change("recreate"); choose("More")
        assertMessage("$fixtureName opened or closed a window")
        compose.onNodeWithTag("menu-search-read").performClick(); paletteReturned()
        compose.onNodeWithTag("menu-search-list").assertIsDisplayed()
        change("close"); choose("OK")
        assertMessage("$fixtureName is no longer in front")
    }

    @Test fun enterOnTheBackButtonGoesBackAndPressesNothing() {
        service(true); openFixture(); list()
        compose.onNodeWithTag("menu-search-field").assertIsFocused()
        device.pressKeyCode(KeyEvent.KEYCODE_TAB, KeyEvent.META_SHIFT_ON); compose.waitForIdle()
        compose.onNodeWithTag("inline-back").assertIsFocused()
        device.pressKeyCode(KeyEvent.KEYCODE_ENTER)
        compose.waitUntil(10_000) { compose.activity.store.dialog == null }
        // Pressing something in the other app starts by moving the palette out of its way.
        Thread.sleep(1500); compose.waitForIdle()
        assertTrue("The palette stepped aside", compose.activity.window.decorView.hasWindowFocus())
        compose.onNodeWithTag("search").assertIsDisplayed()
        compose.runOnUiThread { compose.activity.finish() }
        assertFixture("none")
    }

    @Test fun saysWhenThereIsNothingToRead() {
        service(true); openFixture("empty"); run()
        assertMessage("No actions found in $fixtureName")
        shell("am force-stop $fixture"); device.pressHome(); run()
        assertMessage("No app behind Droidcast")
    }

    @Test fun aScreenTooLargeToReadSaysSoAndSoon() {
        service(true); openFixture("huge-button"); assertTrue(list().truncated)
        compose.onNodeWithTag("menu-search-field").performTextReplacement("zzz")
        compose.onNodeWithTag("menu-search-note").assertTextEquals("No matching actions in $fixtureName. This screen is large, so only part of it was read.")
        shell("am force-stop $fixture"); openFixture("huge"); run()
        val start = System.currentTimeMillis()
        assertMessage("No actions found in $fixtureName")
        val took = System.currentTimeMillis() - start
        compose.onNodeWithTag("menu-search-reason", useUnmergedTree = true).assertTextContains("only part of it was read", substring = true)
        assertTrue("The palette was away for $took ms", took < 9000)
    }

    /** Android 8's keyboard keeps the last word underlined, which must not stop the arrows or Enter. */
    @Test fun arrowsAndEnterWorkRightAfterTyping() {
        service(true); openFixture(); list()
        compose.onNodeWithTag("menu-search-field").assertIsFocused()
        shell("input text Message")
        compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("menu-search-field") and hasText("Message", ignoreCase = true)).fetchSemanticsNodes().isNotEmpty() }
        // The first match is the message itself, the second its own action.
        device.pressKeyCode(KeyEvent.KEYCODE_DPAD_DOWN); compose.waitForIdle()
        compose.onNode(hasTestTag("menu-action") and hasText("Mark as done")).assertIsSelected()
        device.pressKeyCode(KeyEvent.KEYCODE_ENTER)
        assertFixture("marked as done"); paletteClosed()
    }

    @Test fun givesUpOnAnAppThatDoesNotAnswer() {
        service(true); openFixture(); list()
        shell("am broadcast -a dev.tinycast.android.test.CHANGE_ACTIONS --es to hang")
        choose("More")
        paletteReturned()
        val message = onMain { MenuSearch.state } as MenuSearchState.Message
        assertTrue(message.title, message.title in setOf("$fixtureName did not answer", "$fixtureName is no longer in front"))
        assertTrue(message.text, message.text.endsWith("Droidcast did not press anything."))
    }

    @Test fun rotationKeepsTheListAndEverythingElseDropsIt() {
        service(true); openFixture(); val ready = list()
        compose.activityRule.scenario.recreate(); compose.waitForIdle()
        assertSame(ready, onMain { MenuSearch.state })
        compose.onNodeWithTag("inline-back").performClick(); compose.waitForIdle()
        assertEquals("Closing", MenuSearchState.Idle, onMain { MenuSearch.state })

        list(); device.pressHome()
        until("dropped when the palette leaves the screen") { MenuSearch.state == MenuSearchState.Idle }

        openFixture(); list(); service(false)
        assertEquals("Turning the service off", MenuSearchState.Idle, onMain { MenuSearch.state })
        compose.waitForIdle()
        compose.onNodeWithTag("menu-search-enable").assertIsDisplayed()

        service(true); onMain { MenuSearch.lifetime = 1500 }
        run(); until("expired") { (MenuSearch.state as? MenuSearchState.Message)?.title == "This list expired" }
    }

    @Test fun findsAndOpensARealSettingsScreen() {
        Assume.assumeTrue("Settings looks different on Android 8", android.os.Build.VERSION.SDK_INT > 27)
        service(true)
        // Settings can still have its search page on top from earlier use.
        shell("am start -W -S --activity-clear-task -a android.settings.SETTINGS")
        assertTrue(device.wait(Until.hasObject(By.pkg("com.android.settings").textStartsWith("Search")), 10_000))
        val ready = list()
        assertEquals("com.android.settings", ready.packageName)
        compose.onNodeWithTag("menu-search-field").performTextReplacement("connected devices")
        choose("Connected devices"); paletteClosed()
        assertTrue(device.wait(Until.hasObject(By.pkg("com.android.settings").textContains("Pair new device")), 10_000))
    }
}
