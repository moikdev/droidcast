package dev.tinycast.android

import android.app.UiAutomation
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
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

/** Droidcast over a separate app with text fields, with its accessibility service switched on for the test. */
abstract class PasteDeviceTestBase {
    @get:Rule val compose = createEmptyComposeRule()
    protected val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    protected val device get() = UiDevice.getInstance(instrumentation)
    protected val context get() = instrumentation.targetContext
    protected val prefs get() = context.getSharedPreferences("palette", Context.MODE_PRIVATE)
    private val own get() = ComponentName(context, MenuSearchService::class.java)
    protected val fixture get() = instrumentation.context.packageName
    private val saved = mutableMapOf<String, String?>()
    private var originalServices = "null"
    private var originalEnabled = "null"
    private var originalFlags = 0
    private var captured = false
    /** Android leaves the notice window out of the window list because it takes no touches, so its announcement is checked. */
    protected val announced = LinkedBlockingQueue<String>()

    protected fun shell(value: String) = device.executeShellCommand(value).trim()
    private fun setting(name: String, value: String) {
        shell(if (value == "null") "settings delete secure $name" else "settings put secure $name $value")
        assertEquals(value, shell("settings get secure $name"))
    }
    /** Adds or removes only this service's entry; every other service keeps its place. */
    protected fun service(on: Boolean) {
        val others = shell("settings get secure enabled_accessibility_services").split(':').filter { it != "null" && it.isNotBlank() && ComponentName.unflattenFromString(it) != own }
        setting("enabled_accessibility_services", (others + if (on) listOf(own.flattenToString()) else emptyList()).joinToString(":").ifEmpty { "null" })
        if (on) setting("accessibility_enabled", "1") else if (others.isEmpty()) setting("accessibility_enabled", "0")
        until("service ${if (on) "connected" else "disconnected"}") { (MenuSearch.service != null) == on }
    }
    protected fun <T> onMain(block: () -> T): T { var value: T? = null; instrumentation.runOnMainSync { value = block() }; @Suppress("UNCHECKED_CAST") return value as T }
    protected fun until(what: String, condition: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 15_000
        while (!onMain(condition)) { assertTrue("Timed out: $what", SystemClock.uptimeMillis() < end); Thread.sleep(50) }
    }
    protected fun switch(on: Boolean) = onMain { PasteIntoApp.enable(context, on) }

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

    private fun palettes(vararg stages: Stage) = stages.flatMap { ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(it) }.filterIsInstance<MainActivity>()
    protected fun activity() = palettes(Stage.RESUMED).firstOrNull { !it.isFinishing }
    protected fun openFixture(focus: String, extras: String = "") {
        shell("am force-stop $fixture")
        shell("am start -W -n $fixture/dev.tinycast.android.PasteFixtureActivity --es focus $focus $extras")
        assertTrue(device.wait(Until.hasObject(By.pkg(fixture).text("Paste fixture")), 10_000))
        // The page is ready once its last field is on screen.
        assertTrue(device.wait(Until.hasObject(By.pkg(fixture).clazz("android.webkit.WebView").hasDescendant(By.clazz("android.widget.EditText"))), 15_000))
        Thread.sleep(700)
    }
    protected fun openPalette() {
        shell("am start -W -n ${context.packageName}/dev.tinycast.android.MainActivity")
        until("palette in front") { activity()?.let { it.window.decorView.hasWindowFocus() && !it.store.loading } == true }
        compose.waitForIdle()
    }
    protected fun enter() { device.pressKeyCode(KeyEvent.KEYCODE_ENTER) }
    protected fun closed() = until("palette closed") { activity() == null }
    protected fun destroyed() = until("palette destroyed") { palettes(Stage.CREATED, Stage.STARTED, Stage.RESUMED, Stage.PAUSED, Stage.STOPPED, Stage.RESTARTED).isEmpty() }
    /** In order: Message, Password, Shown password, Web field, Web password, Web editor. An empty native field shows its hint. */
    protected fun fields() = device.findObjects(By.pkg(fixture).clazz("android.widget.EditText")).map { it.text.orEmpty() }
    protected fun assertField(index: Int, expected: String) {
        val end = SystemClock.uptimeMillis() + 5000
        while (fields().getOrNull(index) != expected) { assertTrue("Field $index of ${fields()} should be $expected", SystemClock.uptimeMillis() < end); Thread.sleep(100) }
        Thread.sleep(500)
        assertEquals("Pasted once", expected, fields()[index])
    }
    internal fun assertNotice(result: PasteResult, where: String = "") = announced.poll(6, TimeUnit.SECONDS).let { assertEquals("$where, service ${MenuSearch.service != null}, ${fields()}", result.notice, it) }
    internal fun assertCopied(result: PasteResult, text: String = "PASTED") {
        assertNotice(result)
        assertFalse("${fields()}", fields().any { text in it })
        openPalette()
        assertEquals(text, clipboard())
    }
    protected fun clipboard() = onMain { activity()!!.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString() }
}
