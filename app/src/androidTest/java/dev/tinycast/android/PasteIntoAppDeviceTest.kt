package dev.tinycast.android

import android.app.UiAutomation
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PasteIntoAppDeviceTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val device get() = UiDevice.getInstance(instrumentation)
    private val context get() = instrumentation.targetContext
    private val prefs get() = context.getSharedPreferences("palette", Context.MODE_PRIVATE)
    private val own get() = ComponentName(context, MenuSearchService::class.java)
    private val fixture get() = instrumentation.context.packageName
    private val saved = mutableMapOf<String, String?>()
    private var originalServices = "null"
    private var originalEnabled = "null"
    private var originalFlags = 0
    private var captured = false
    /** Android leaves the notice window out of the window list because it takes no touches, so its announcement is checked. */
    private val announced = LinkedBlockingQueue<String>()

    private fun shell(value: String) = device.executeShellCommand(value).trim()
    private fun setting(name: String, value: String) {
        shell(if (value == "null") "settings delete secure $name" else "settings put secure $name $value")
        assertEquals(value, shell("settings get secure $name"))
    }
    /** Adds or removes only this service's entry; every other service keeps its place. */
    private fun service(on: Boolean) {
        val others = shell("settings get secure enabled_accessibility_services").split(':').filter { it != "null" && it.isNotBlank() && ComponentName.unflattenFromString(it) != own }
        setting("enabled_accessibility_services", (others + if (on) listOf(own.flattenToString()) else emptyList()).joinToString(":").ifEmpty { "null" })
        if (on) setting("accessibility_enabled", "1") else if (others.isEmpty()) setting("accessibility_enabled", "0")
        until("service ${if (on) "connected" else "disconnected"}") { (MenuSearch.service != null) == on }
    }
    private fun <T> onMain(block: () -> T): T { var value: T? = null; instrumentation.runOnMainSync { value = block() }; @Suppress("UNCHECKED_CAST") return value as T }
    private fun until(what: String, condition: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 15_000
        while (!onMain(condition)) { assertTrue("Timed out: $what", SystemClock.uptimeMillis() < end); Thread.sleep(50) }
    }
    private fun switch(on: Boolean) = onMain { PasteIntoApp.enable(context, on) }

    @Before fun setup() {
        originalFlags = Configurator.getInstance().uiAutomationFlags
        // Ordinary UI automation switches every accessibility service off.
        Configurator.getInstance().uiAutomationFlags = UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES
        Assume.assumeTrue("Dedicated emulator only", shell("getprop ro.kernel.qemu") == "1" &&
            shell("getprop ro.boot.qemu.avd_name").ifEmpty { shell("getprop ro.kernel.qemu.avd_name") } == InstrumentationRegistry.getArguments().getString("dedicatedAvd", "Tinycast_Tablet_API_36"))
        if (!prefs.contains("pasteIntoApps")) assertFalse("Pasting starts off", onMain { PasteIntoApp.enabled(context) })
        originalServices = shell("settings get secure enabled_accessibility_services")
        originalEnabled = shell("settings get secure accessibility_enabled")
        listOf("clips", "snippets").forEach { saved[it] = prefs.getString(it, null) }
        captured = true
        instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES).setOnAccessibilityEventListener {
            if (it.eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED && it.packageName == context.packageName) announced += it.text.joinToString()
        }
        seed("clips", "Paste test clip", "PASTED")
        seed("snippets", "Paste test plain", "Snippet text")
        seed("snippets", "Paste test form", "Hi {argument name=\"Name\"}")
        service(true); switch(true)
    }
    private fun seed(kind: String, title: String, body: String) {
        val items = JSONArray(prefs.getString(kind, "[]"))
        items.put(JSONObject().put("id", "$kind:${title.replace(' ', '-')}").put("title", title).put("body", body).put("alias", ""))
        assertTrue(prefs.edit().putString(kind, items.toString()).commit())
    }
    @After fun restore() {
        try {
            if (captured) {
                instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES).setOnAccessibilityEventListener(null)
                switch(false)
                onMain { activity()?.finish() }
                prefs.edit().apply { saved.forEach { (key, value) -> putString(key, value) } }.commit()
                setting("enabled_accessibility_services", originalServices)
                setting("accessibility_enabled", originalEnabled)
            }
            shell("am force-stop $fixture"); device.pressHome()
        } finally { Configurator.getInstance().uiAutomationFlags = originalFlags }
    }

    private fun activity() = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).filterIsInstance<MainActivity>().firstOrNull { !it.isFinishing }
    private fun openFixture(focus: String, extras: String = "") {
        shell("am force-stop $fixture")
        shell("am start -W -n $fixture/dev.tinycast.android.PasteFixtureActivity --es focus $focus $extras")
        assertTrue(device.wait(Until.hasObject(By.pkg(fixture).text("Paste fixture")), 10_000))
        // The page is ready once its last field is on screen.
        assertTrue(device.wait(Until.hasObject(By.pkg(fixture).clazz("android.webkit.WebView").hasDescendant(By.clazz("android.widget.EditText"))), 15_000))
        Thread.sleep(700)
    }
    private fun openPalette() {
        shell("am start -W -n ${context.packageName}/dev.tinycast.android.MainActivity")
        until("palette in front") { activity()?.let { it.window.decorView.hasWindowFocus() && !it.store.loading } == true }
        compose.waitForIdle()
    }
    private fun select(title: String) {
        // Enter waits while the on-screen keyboard still underlines the last word. The space ends that word.
        compose.onNodeWithTag("search").performTextReplacement("$title "); compose.waitForIdle()
        assertEquals(title, onMain { activity()!!.store.results().first().title })
    }
    private fun enter() { device.pressKeyCode(KeyEvent.KEYCODE_ENTER) }
    private fun closed() = until("palette closed") { activity() == null }
    /** In order: Message, Password, Shown password, Web field, Web password, Web editor. An empty native field shows its hint. */
    private fun fields() = device.findObjects(By.pkg(fixture).clazz("android.widget.EditText")).map { it.text.orEmpty() }
    private fun assertField(index: Int, expected: String) {
        val end = SystemClock.uptimeMillis() + 5000
        while (fields().getOrNull(index) != expected) { assertTrue("Field $index of ${fields()} should be $expected", SystemClock.uptimeMillis() < end); Thread.sleep(100) }
        Thread.sleep(500)
        assertEquals("Pasted once", expected, fields()[index])
    }
    private fun assertNotice(result: PasteResult, where: String = "") = announced.poll(6, TimeUnit.SECONDS).let { assertEquals("$where, service ${MenuSearch.service != null}, ${fields()}", result.notice, it) }
    private fun assertCopied(result: PasteResult, text: String = "PASTED") {
        assertNotice(result)
        assertFalse("${fields()}", fields().any { text in it })
        openPalette()
        assertEquals(text, clipboard())
    }
    private fun clipboard() = onMain { activity()!!.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString() }

    @Test fun enterReplacesTheSelectionOnceHoweverOftenItIsPressed() {
        openFixture("plain", "--es text Hello_world --ei from 0 --ei until 5"); openPalette(); select("Paste test clip")
        compose.onNodeWithTag("primary-action", useUnmergedTree = true).assertExists()
        onMain {
            val palette = activity()!!
            repeat(3) { palette.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)); palette.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER)) }
        }
        closed(); assertField(0, "PASTED_world")
        // The palette can be opened and used again over the same field.
        openPalette(); select("Paste test plain"); enter(); closed()
        assertField(0, "PASTEDSnippet text_world")
    }

    @Test fun pastesIntoAWebPageField() {
        for (browser in listOf(false, true)) {
            openFixture("webselect", "--ez browser $browser"); openPalette(); select("Paste test clip")
            compose.onNodeWithTag("result-clips:Paste-test-clip").performClick()
            closed(); assertField(3, "PASTED world")
        }
    }

    @Test fun pastesAFilledInSnippetIntoAWebEditor() {
        openFixture("webrich"); openPalette(); select("Paste test form"); enter()
        compose.onNodeWithTag("snippet-argument-Name").performTextReplacement("Sari")
        compose.onNodeWithTag("snippet-copy").assertIsEnabled()
        compose.onNodeWithTag("snippet-paste").performClick()
        closed(); assertEquals("Hi Sari", device.wait(Until.findObject(By.pkg(fixture).text("Hi Sari")), 5000)?.text)
    }

    /** The app behind may be the one that opened the link. */
    @Test fun aLinkedSnippetIsOnlyCopied() {
        fun open(link: String) {
            openFixture("plain")
            shell("am start -W -a android.intent.action.VIEW -d $link -p ${context.packageName}")
            // The palette resolves the link in an effect, which only runs while the test drives the Compose clock.
            compose.waitUntil(15_000) { onMain { activity()?.store?.commandLinks?.question != null } }
            onMain { activity()!!.apply { store.commandLinks.approve(store, ::execute, store.commandLinks.question!!, always = false) } }
            compose.waitForIdle()
        }
        open("droidcast://snippets/Paste-test-plain")
        until("copied") { activity()?.store?.message == "Copied to clipboard" }
        assertEquals("Snippet text", clipboard()); assertFalse("${fields()}", fields().any { "Snippet text" in it })
        onMain { activity()!!.finish() }; closed()
        open("droidcast://snippets/Paste-test-form?fallbackText=Sari")
        compose.onNodeWithTag("snippet-paste").assertDoesNotExist()
        compose.onNodeWithTag("snippet-copy").performClick()
        until("copied") { activity()?.store?.message == "Copied to clipboard" }
        assertEquals("Hi Sari", clipboard()); assertFalse("${fields()}", fields().any { "Sari" in it })
    }

    @Test fun pastesATappedEmoji() {
        openFixture("plain"); openPalette()
        onMain { activity()!!.store.apply { emoji.search("rocket"); dialog = "emoji" } }
        compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("rocket, ", substring = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithContentDescription("rocket, ", substring = true).onFirst().performClick()
        closed(); assertField(0, "🚀")
    }

    @Test fun neverPastesIntoAPasswordField() {
        for (focus in listOf("password", "shown", "webpassword")) {
            openFixture(focus, "--ez browser true"); openPalette(); select("Paste test clip"); enter(); closed()
            assertNotice(PasteResult.PASSWORD, focus)
            // A password field reports dots, so look at its length instead of its text.
            assertEquals(focus, listOf("Password", "Shown password"), fields().subList(1, 3))
            assertFalse(focus, fields().any { it.length == "PASTED".length })
        }
        openPalette(); assertEquals("PASTED", clipboard())
    }

    @Test fun copiesWhenNoFieldIsSelected() {
        openFixture("none"); openPalette(); select("Paste test clip"); enter(); closed()
        assertCopied(PasteResult.NO_FIELD)
    }

    @Test fun copiesWhenOpenedOverTheHomeScreen() {
        shell("am force-stop $fixture"); device.pressHome(); Thread.sleep(1000)
        openPalette(); select("Paste test clip"); enter(); closed()
        assertCopied(PasteResult.NO_FIELD)
    }

    @Test fun copiesWhenTheAppBehindChanged() {
        openFixture("plain"); openPalette(); select("Paste test clip")
        // Another window of the same app, with a selected text field of its own.
        shell("am broadcast -a dev.tinycast.android.test.CHANGE_PASTE --es to dialog"); Thread.sleep(700)
        enter(); closed()
        assertCopied(PasteResult.OTHER_WINDOW)

        openFixture("plain"); openPalette(); select("Paste test clip")
        shell("am broadcast -a dev.tinycast.android.test.CHANGE_PASTE --es to close"); Thread.sleep(700)
        enter(); closed()
        assertCopied(PasteResult.OTHER_WINDOW)
    }

    @Test fun ctrlEnterAndTheActionsMenuCopyAndStayOpen() {
        openFixture("plain"); openPalette(); select("Paste test clip")
        onMain { activity()!!.dispatchKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER, 0, KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON)) }
        compose.waitForIdle(); assertEquals("PASTED", clipboard())
        select("Paste test plain")
        compose.onNodeWithTag("actions-button").performClick()
        compose.onNodeWithTag("action-Paste Snippet").assertIsDisplayed()
        compose.onNodeWithTag("action-Copy Snippet").performClick()
        compose.waitForIdle(); assertEquals("Snippet text", clipboard())
        onMain { activity()!!.finish() }; closed(); assertField(0, "Message")
    }

    @Test fun onlyCopiesWhileTheSwitchOrTheServiceIsOff() {
        openFixture("plain")
        switch(false); openPalette(); select("Paste test clip"); enter(); compose.waitForIdle()
        assertEquals("PASTED", clipboard()); compose.onNodeWithTag("search").assertIsDisplayed()
        onMain { activity()!!.finish() }; closed(); assertField(0, "Message")

        // Turned off in Android settings while the palette is open.
        switch(true); openPalette(); select("Paste test plain"); service(false); enter(); compose.waitForIdle()
        assertEquals("Snippet text", clipboard()); compose.onNodeWithTag("search").assertIsDisplayed()
        onMain { activity()!!.finish() }; closed(); assertField(0, "Message")
    }

    @Test fun endsWithoutPastingWhenTheServiceStopsDuringTheWait() {
        openFixture("plain")
        // Window -1 never comes back, so the wait is still running when the service goes away.
        onMain { PasteIntoApp.start(context, -1) }
        service(false); Thread.sleep(2500)
        assertField(0, "Message")
    }

    @Test fun anAppThatAnswersTooLateGetsNoPasteAfterTheMessage() {
        openFixture("plain")
        val window = checkNotNull(onMain { PasteIntoApp.windowInFront(context) })
        onMain { context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("test", "PASTED")) }
        shell("am broadcast -a dev.tinycast.android.test.CHANGE_PASTE --es to stall"); Thread.sleep(500)
        onMain { PasteIntoApp.start(context, window) }
        assertNotice(PasteResult.NO_ANSWER)
        Thread.sleep(2500)
        assertField(0, "Message")
    }

    @Test fun pastesIntoTheHalfOfASplitScreenThatWasInUse() {
        shell("am start -W -S -a android.settings.SETTINGS"); openFixture("plain")
        if (Build.VERSION.SDK_INT < 32) {
            assertTrue(testAutomation().performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN))
            Thread.sleep(2000); shell("am start -a android.settings.SETTINGS")
        } else {
            val task = Regex("""Task\{\S+ #(\d+)[^}]*com\.android\.settings""").find(shell("dumpsys activity activities"))!!.groupValues[1]
            shell("dumpsys activity service SystemUIService WMShell splitscreen moveToSideStage $task 1")
        }
        assertTrue(device.wait(Until.hasObject(By.pkg("com.android.settings")), 10_000)); Thread.sleep(2000)
        try {
            device.findObject(By.pkg(fixture).clazz("android.widget.EditText")).click(); Thread.sleep(1000)
            assertTrue("Both apps are on screen", device.hasObject(By.pkg("com.android.settings")) && device.hasObject(By.pkg(fixture)))
            openPalette(); select("Paste test clip"); enter(); closed()
            assertField(0, "PASTED")
        } finally { device.pressHome(); shell("am force-stop com.android.settings") }
    }

    @Test fun theSwitchInSettingsSaysWhatIsMissing() {
        switch(false); service(false)
        context.startActivity(Intent(context, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("settings-paste").fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty() }
        compose.onNodeWithTag("settings-paste").performScrollTo().assertIsOff().performClick().assertIsOn()
        compose.onNodeWithText("Droidcast only copies.", substring = true).assertExists()
        assertTrue(prefs.getBoolean("pasteIntoApps", false))
        service(true); compose.waitForIdle()
        compose.onNodeWithText("On in Android Accessibility settings.", substring = true).assertExists()
        compose.onNodeWithTag("settings-paste").performScrollTo().performClick().assertIsOff()
        onMain { ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).forEach { it.finish() } }
    }
}
