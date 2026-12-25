package dev.tinycast.android

import android.app.UiAutomation
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import java.time.LocalDate
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Types keywords in a separate app, with the service switched on for the test. */
@RunWith(AndroidJUnit4::class)
class SnippetTypingDeviceTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val device get() = UiDevice.getInstance(instrumentation)
    private val context get() = instrumentation.targetContext
    private val prefs get() = context.getSharedPreferences("palette", Context.MODE_PRIVATE)
    private val own get() = ComponentName(context, SnippetTypingService::class.java)
    private val fixture get() = instrumentation.context.packageName
    private val clipboard get() = context.getSystemService(ClipboardManager::class.java)
    /** Android 13 and later edit through the accessibility input method, older versions through the field's node. */
    private val inputMethod = Build.VERSION.SDK_INT >= 33
    private val settings = listOf("enabled_accessibility_services", "accessibility_enabled", "default_input_method")
    private val saved = mutableMapOf<String, String>()
    private var savedSnippets: String? = null
    private var flags = 0
    private var captured = false
    private var runs = 0

    private fun shell(value: String) = device.executeShellCommand(value).trim()
    private fun setting(name: String, value: String) = shell(if (value == "null") "settings delete secure $name" else "settings put secure $name $value")
    private fun <T> onMain(block: () -> T): T { var value: T? = null; instrumentation.runOnMainSync { value = block() }; @Suppress("UNCHECKED_CAST") return value as T }
    private fun until(what: () -> String, condition: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 10_000
        while (!condition()) { assertTrue("Timed out: ${what()}", SystemClock.uptimeMillis() < end); Thread.sleep(50) }
    }
    private fun service(on: Boolean) {
        val others = shell("settings get secure enabled_accessibility_services").split(':').filter { it != "null" && it.isNotBlank() && ComponentName.unflattenFromString(it) != own }
        setting("enabled_accessibility_services", (others + if (on) listOf(own.flattenToString()) else emptyList()).joinToString(":").ifEmpty { "null" })
        if (on) setting("accessibility_enabled", "1")
        until({ "service on=$on" }) { onMain { (SnippetTyping.service != null) == on } }
    }

    @Before fun setup() {
        flags = Configurator.getInstance().uiAutomationFlags
        // Ordinary UI automation switches every accessibility service off.
        Configurator.getInstance().uiAutomationFlags = UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES
        assumeTrue("Dedicated emulator only", shell("getprop ro.kernel.qemu") == "1" && emulatorName(device) == InstrumentationRegistry.getArguments().getString("dedicatedAvd", "Tinycast_Tablet_API_36"))
        settings.forEach { saved[it] = shell("settings get secure $it") }
        savedSnippets = prefs.getString("snippets", null); captured = true
        val items = JSONArray()
        listOf("!sig" to "Kind regards", "!signature" to "Longest", "sig" to "Shortest", "!full" to "On {date format=yyyy-MM-dd} {snippet:!sig} {uuid} {argument name=\"To\" default=\"team\" | uppercase}",
            "!mid" to "Dear {cursor},\nthanks", "!clip" to "[{clipboard | trim}]", "!ask" to "Hi {argument name=\"Name\"}", "!pick" to "{argument name=\"Tone\" options=\"warm, brief\"}", "!sel" to "Look: {selection}",
            "住所" to "Address").forEachIndexed { index, (keyword, body) ->
            items.put(JSONObject().put("id", "snippets:${UUID(0, index.toLong())}").put("title", keyword).put("body", body).put("alias", keyword))
        }
        assertTrue(prefs.edit().putString("snippets", items.toString()).commit())
        onMain { SnippetTyping.excluded(context).forEach { SnippetTyping.exclude(context, it, false) }; SnippetTyping.enable(context, true) }
        service(true)
    }
    @After fun restore() {
        try {
            if (!captured) return
            onMain { palette()?.finish(); SnippetTyping.exclude(context, fixture, false); SnippetTyping.enable(context, false) }
            prefs.edit().apply { if (savedSnippets == null) remove("snippets") else putString("snippets", savedSnippets) }.commit()
            keyboard(null)
            settings.forEach { setting(it, saved.getValue(it)) }
            shell("am force-stop $fixture"); device.pressHome()
        } finally { Configurator.getInstance().uiAutomationFlags = flags }
    }

    private fun palette() = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).filterIsInstance<MainActivity>().firstOrNull()
    private fun keyboard(name: String?) {
        listOf("English", "Japanese").forEach { shell("ime ${if (it == name) "enable" else "disable"} $fixture/dev.tinycast.android.ComposingTestIme\$$it") }
        shell("ime set ${name?.let { "$fixture/dev.tinycast.android.ComposingTestIme\$$it" } ?: saved.getValue("default_input_method")}")
    }
    /** Spaces in [text] are written as underscores. */
    private fun open(focus: String, text: String = "", cursor: Int = text.length) {
        // The package is not stopped, because its test keyboard may be in use.
        shell("am start -W -f 0x10008000 -n $fixture/dev.tinycast.android.TypingFixtureActivity --ei run ${++runs} --es focus $focus" + if (text.isEmpty()) "" else " --es text $text --ei cursor $cursor")
        assertTrue(device.wait(Until.hasObject(By.pkg(fixture).text("Typing ready $runs")), 15_000))
        Thread.sleep(800)
    }
    /** All keys at once, far faster than a person. */
    private fun burst(text: String) { shell("input text $text") }
    private val keys = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD)
    private fun type(text: String, gap: Long = 30) = keys.getEvents(text.toCharArray()).forEach { event ->
        assertTrue(testAutomation().injectInputEvent(KeyEvent.changeTimeRepeat(event, SystemClock.uptimeMillis(), 0), false))
        if (event.action == KeyEvent.ACTION_UP && !KeyEvent.isModifierKey(event.keyCode)) Thread.sleep(gap)
    }
    private val fieldNames = listOf("web", "webarea", "webshort", "webpassword", "webrich")
    private fun field(focus: String): String {
        fun look() = device.findObjects(By.pkg(fixture).clazz("android.widget.EditText")).getOrNull(maxOf(0, fieldNames.indexOf(focus)))?.text.orEmpty()
        // Now and then the test sees an old copy of a web page, without its fields.
        return look().ifEmpty { testAutomation().clearCacheForTest(); look() }
    }
    private fun assertField(focus: String, expected: String) {
        until({ "$focus is «${field(focus)}» instead of «$expected»" }) { field(focus) == expected }
        // Nothing may change it again, such as a second expansion.
        Thread.sleep(if (inputMethod) 400 else 900); assertEquals(focus, expected, field(focus))
    }
    private fun undo() { device.pressKeyCode(KeyEvent.KEYCODE_Z, KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON); Thread.sleep(300) }
    private fun copy(text: String?) {
        // Only the app in front may use the clipboard.
        shell("am start -W -n ${context.packageName}/dev.tinycast.android.MainActivity"); until({ "palette in front" }) { onMain { palette()?.hasWindowFocus() == true } }
        onMain { if (text == null) clipboard.resetClipboardForTest() else clipboard.setPrimaryClip(ClipData.newPlainText("t", text)); palette()!!.finish() }
    }
    private fun copied(): String {
        shell("am start -W -n ${context.packageName}/dev.tinycast.android.MainActivity"); until({ "palette in front" }) { onMain { palette()?.hasWindowFocus() == true } }
        return onMain { clipboard.primaryClip!!.getItemAt(0).text.toString().also { palette()!!.finish() } }
    }

    @Test fun expandsInTheMiddleOfATextAndTypingGoesOnAfterIt() {
        open("plain", "one__two", 4); type("!SiG"); assertField("plain", "one Kind regards two")
        type("x"); assertField("plain", "one Kind regardsx two")
        type(" sig"); assertField("plain", "one Kind regardsx Shortest two")
        // As in Tinycast, a keyword expands as soon as it is complete. The longest one wins if the keys come faster than that.
        open("plain"); type("!sig"); assertField("plain", "Kind regards"); type("nature"); assertField("plain", "Kind regardsnature")
        open("plain"); burst("!signature"); until({ field("plain") }) { field("plain") in setOf("Longest", "Kind regardsnature") }
    }
    @Test fun fillsInEverythingThatNeedsNoAnswer() {
        open("plain"); type("!full")
        until({ field("plain") }) { field("plain").startsWith("On ") }
        assertTrue(field("plain"), Regex("On ${LocalDate.now()} Kind regards [0-9a-f-]{36} TEAM").matches(field("plain")))
    }
    @Test fun leavesTheCursorWhereTheSnippetSays() {
        open("plain", "Note:_.", 6); type("!mid"); assertField("plain", "Note: Dear ,\nthanks."); type("Sari"); assertField("plain", "Note: Dear Sari,\nthanks.")
    }
    @Test fun expandsInWebFields() {
        for (focus in listOf("web", "webarea", "webrich")) {
            // Android 8's own WebView does not say where the cursor is, so there the keyword stays.
            open(focus, "one__two", 4); type("!sig")
            val bold = if (focus == "webrich") "Bold" else ""
            assertField(focus, if (inputMethod) "${bold}one Kind regards two" else "${bold}one !sig two")
            type("x"); assertField(focus, if (inputMethod) "${bold}one Kind regardsx two" else "${bold}one !sigx two")
            if (!inputMethod) continue
            open(focus, "one__two", 4); type("!mid"); 
            until({ "$focus is «${field(focus)}»" }) { "Dear ," in field(focus) }
            // A one-line field drops the line break or makes it a space.
            type("Sari"); until({ "$focus is «${field(focus)}»" }) { Regex("${bold}one Dear Sari,\\s*thanks two").matches(field(focus)) }
        }
    }
    @Test fun undoBringsTheKeywordBack() {
        assumeTrue("Before Android 13 a field may lose its undo history", inputMethod)
        for (focus in listOf("plain", "web", "webarea", "webrich")) {
            open(focus, "one__two", 4); type("!sig"); until({ field(focus) }) { "one Kind regards two" in field(focus) }
            var presses = 0
            while ("one !sig two" !in field(focus)) { assertTrue("$focus: ${field(focus)}", ++presses < 5); undo() }
        }
    }
    @Test fun neverReadsPasswordFields() {
        for (focus in listOf("password", "shown", "webpassword")) {
            open(focus); type("!sig"); Thread.sleep(1000)
            assertEquals("$focus: ${field(focus)}", 4, field(focus).length)
        }
        if (inputMethod) { open("raw"); type("!sig"); assertField("raw", "!sig") }
    }
    @Test fun doesNothingInExcludedAppsAndInDroidcast() {
        onMain { SnippetTyping.exclude(context, fixture, true) }
        open("plain"); type("!sig"); assertField("plain", "!sig")
        onMain { SnippetTyping.exclude(context, fixture, false) }
        open("plain"); type("!sig"); assertField("plain", "Kind regards")
        shell("am start -W -n ${context.packageName}/dev.tinycast.android.MainActivity"); until({ "palette in front" }) { onMain { palette()?.hasWindowFocus() == true } }
        Thread.sleep(500); type("!sig"); until({ "typed in the palette" }) { onMain { palette()!!.store.query } == "!sig" }
        Thread.sleep(500); assertEquals("!sig", onMain { palette()!!.store.query })
    }
    @Test fun leavesAKeywordAloneThatNeedsAnAnswer() {
        copy(null)
        for (keyword in listOf("!ask", "!pick", "!sel", "!clip")) { open("plain", "Hello_"); type(keyword); assertField("plain", "Hello $keyword") }
    }
    @Test fun fillsInTheClipboardAndLeavesItAsItWas() {
        copy(" from clip ")
        for (focus in if (inputMethod) listOf("plain", "web") else listOf("plain")) {
            open(focus, "one__two", 4); type("!clip"); assertField(focus, "one [from clip] two"); type("x"); assertField(focus, "one [from clip]x two")
        }
        open("plain"); type("!sig"); assertField("plain", "Kind regards")
        assertEquals(" from clip ", copied())
    }
    @Test fun textThatWasNotTypedIsNotAKeyword() {
        copy("!sig"); open("plain", "one_"); device.pressKeyCode(KeyEvent.KEYCODE_V, KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON)
        assertField("plain", "one !sig")
        // Already there, and the cursor only passes it.
        open("plain", "!sig_two", 3); device.pressKeyCode(KeyEvent.KEYCODE_DPAD_RIGHT); device.pressKeyCode(KeyEvent.KEYCODE_DPAD_RIGHT); assertField("plain", "!sig two")
        open("plain", "!si"); type("g"); assertField("plain", "!sig")
    }
    @Test fun aFieldThatRefusesKeepsTheKeyword() {
        for (focus in if (inputMethod) listOf("short", "webshort") else listOf("short")) {
            open(focus, "a__b", 2); type("!sig"); assertField(focus, "a !sig b"); type("x"); assertField(focus, "a !sigx b")
        }
    }
    @Test fun formattingBeforeAndroid13IsNotLost() {
        assumeTrue(!inputMethod)
        open("bold", "Hello_"); type("!sig"); assertField("bold", "Hello !sig")
    }
    /** Whether the keyword expands may differ, but no key may be lost or end up in the wrong place. */
    @Test fun typingStraightOnLosesNothing() {
        val places = if (inputMethod) listOf("plain", "web", "webrich") else listOf("plain")
        for (focus in places) for (keyword in listOf("!sig", "!mid")) {
            val seen = mutableMapOf<String, Int>()
            // The next key comes before, while and after the keyword is replaced. Older versions wait for a pause instead.
            for (gap in if (inputMethod) 0L..60L step 5 else 0L..300L step 50) {
                open(focus, "a__z", 2); type(keyword); Thread.sleep(gap); type("more", 25); Thread.sleep(1000)
                until({ "$focus has no text" }) { field(focus).isNotEmpty() }
                seen.merge(field(focus).removePrefix("Bold").replace("\n", "|"), 1, Int::plus)
            }
            android.util.Log.i("SnippetTypingDeviceTest", "typing on, $focus $keyword: $seen")
            val whole = if (keyword == "!sig") Regex("a (!sig|Kind regards)more z") else Regex("a (!midmore|Dear more,[| ]?thanks) z")
            assertTrue("$focus: $seen", seen.keys.all(whole::matches))
            if (inputMethod) assertTrue("$focus never expanded: $seen", seen.keys.any { keyword !in it })
            else { assertEquals("$seen", 1, seen.size); assertTrue("$seen", keyword in seen.keys.single()) }
        }
    }
    @Test fun veryFastTypingLosesNothing() {
        val seen = mutableMapOf<String, Int>()
        repeat(30) {
            open("plain", "a__z", 2); burst("!sig%smore"); Thread.sleep(1000)
            seen.merge(field("plain"), 1, Int::plus)
        }
        android.util.Log.i("SnippetTypingDeviceTest", "fast typing: $seen")
        // Two keys can change places at this speed, but none is lost or typed twice, and the text around them stays.
        fun letters(text: String) = text.toList().sorted()
        assertTrue("$seen", seen.keys.all { it.startsWith("a ") && it.endsWith(" z") && letters(it.replace("Kind regards", "!sig")) == letters("a !sig more z") })
    }
    @Test fun aWordTheKeyboardHoldsExpandsButAConversionDoesNot() {
        fun ime(vararg parts: String) = parts.forEach { shell("am broadcast -a dev.tinycast.android.test.IME_TYPE --es ${it.replace(":", " ")}"); Thread.sleep(300) }
        keyboard("English"); open("plain", "one__two", 4)
        ime("commit:!", "compose:s", "compose:si", "compose:sig"); assertField("plain", "one Kind regards two")
        ime("compose:x", "compose:xy", "commit:xyz"); assertField("plain", "one Kind regardsxyz two")

        keyboard("Japanese"); open("plain", "one__two", 4)
        ime("compose:!s", "compose:!si", "compose:!sig"); assertField("plain", "one !sig two")
        ime("commit:!sig"); assertField("plain", if (inputMethod) "one Kind regards two" else "one !sig two")
        open("plain", "one__two", 4)
        ime("compose:じ", "compose:じゅうしょ", "compose:住所"); assertField("plain", "one 住所 two")
        ime("commit:住所"); assertField("plain", if (inputMethod) "one Address two" else "one 住所 two")
    }
    /** Taps the keys of the device's own keyboard, which underlines the word and keeps it until it ends. */
    @Test fun worksWithTheOnScreenKeyboard() {
        val shown = shell("settings get secure show_ime_with_hard_keyboard")
        try {
            setting("show_ime_with_hard_keyboard", "1")
            open("plain", "one__two", 4)
            val ime = saved.getValue("default_input_method").substringBefore('/')
            fun tap(key: String): Boolean = device.wait(Until.findObject(By.pkg(ime).desc(java.util.regex.Pattern.compile(key, java.util.regex.Pattern.CASE_INSENSITIVE))), 5_000)?.run { click(); Thread.sleep(150); true } == true
            device.findObject(By.pkg(fixture).clazz("android.widget.EditText")).let { if (!device.hasObject(By.pkg(ime).desc("s"))) { shell("input keyevent KEYCODE_DPAD_CENTER") } }
            assumeTrue("This keyboard does not name its keys", tap("s"))
            tap("i"); tap("g"); assertField("plain", "one Shortest two")
            tap("o"); tap("k"); tap("Space"); until({ field("plain") }) { field("plain").trimEnd().let { it == "one Shortestok  two" || it == "one Shortestok two" } }
        } finally { setting("show_ime_with_hard_keyboard", shown) }
    }
    @Test fun turningItOffStopsTheServiceAndNoBackupOrSettingsFileTurnsItOn() {
        open("plain"); type("!sig"); assertField("plain", "Kind regards")
        onMain { SnippetTyping.enable(context, false) }
        until({ "Android withdrew its approval" }) { own.flattenToString() !in shell("settings get secure enabled_accessibility_services") && onMain { SnippetTyping.service == null } }
        // Approved in Android again, but still off in Droidcast.
        service(true); open("plain"); type("!sig"); assertField("plain", "!sig")
        // Lost while it is on in Droidcast.
        onMain { SnippetTyping.enable(context, true) }; service(false); open("plain"); type("!sig"); assertField("plain", "!sig")

        shell("am start -W -n ${context.packageName}/dev.tinycast.android.MainActivity"); until({ "palette in front" }) { onMain { palette()?.store?.loading == false } }
        val exported = onMain { BackupCodec.encode(palette()!!.store.backupSnapshot(), BackupCategory.entries.toSet()) }
        assertFalse("expandTyped" in exported)
    }

    /** What Android 12 and older do in a web page with an up-to-date WebView, tried here on the WebView of Android 13 or later. */
    @Test fun nodeActionsReplaceAKeywordInACurrentWebView() {
        assumeTrue(inputMethod); service(false)
        val result = TemplateEngine.expand("Kind {cursor}regards", TemplateEngine.Context({ "" }, "", java.time.ZonedDateTime.now(), java.util.Locale.US, { "" }))
        fun node(): AccessibilityNodeInfo = testAutomation().run {
            clearCacheForTest(); val page = findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            PasteIntoApp.firstInTree(page, { true }, { it.isFocused && it.isEditable }, { it.childCount }) { node, index -> node.getChild(index) }!!
        }
        for (focus in listOf("web", "webarea")) {
            open(focus, "one__two", 4); type("!sig"); assertField(focus, "one !sig two")
            assertFalse("changed meanwhile", FieldNode.replace(node(), "one !si two", 7, 4, result))
            assertTrue(FieldNode.replace(node(), "one !sig two", 8, 4, result)); assertField(focus, "one Kind regards two")
            type("x"); assertField(focus, "one Kind xregards two")
        }
        open("webrich", "one__two", 4); type("!sig"); assertField("webrich", "Boldone !sig two")
        assertFalse("would lose the bold word", FieldNode.replace(node(), "Boldone !sig two", 12, 4, result)); assertField("webrich", "Boldone !sig two")
    }
}
