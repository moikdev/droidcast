package dev.tinycast.android

import android.content.ClipData
import android.content.ClipboardManager
import android.os.SystemClock
import android.view.KeyEvent
import android.view.Window
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.tinycast.android.extensions.*
import java.io.File
import java.util.Collections
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Typing that runs ahead of a slow extension. Edits enter the app's own input connection, so no test driver can drop them. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class ExtensionTypingDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val catalog get() = compose.activity.store.extensions
    private val directory get() = File(instrumentation.targetContext.cacheDir, "extension-typing-fixture")

    @Before fun install() {
        clean(); directory.mkdirs()
        for (name in listOf("package.json", "typing.js", "finder.js"))
            instrumentation.context.assets.open("extension-views/$name").use { input -> File(directory, name).outputStream().use(input::copyTo) }
        compose.waitUntil(10_000) { !compose.activity.store.loading }
    }
    @After fun clean() {
        compose.activityRule.scenario.onActivity { it.store.extensions.close(); it.store.dialog = null }
        compose.waitForIdle(); directory.deleteRecursively()
    }
    private fun open(name: String) {
        val extension = InstalledExtension(StoreExtension("typing-fixture", "view-fixture", "View fixture", "", "Droidcast tests", "test", "", "", "", 7),
            directory, JSONObject(File(directory, "package.json").readText()))
        compose.activityRule.scenario.onActivity { it.store.openExtension(extension, extension.commands.first { command -> command.name == name }) }
        compose.waitUntil(25_000) { catalog.runtimeTree != null || catalog.runtimeError != null }
        org.junit.Assume.assumeFalse("This WebView is too old to run extensions", catalog.runtimeError == "The JavaScript engine could not pass the startup check.")
        assertNull(catalog.runtimeError, catalog.runtimeError); compose.waitForIdle()
    }
    /**
     * Edits the focused field the way a keyboard does. Android retires a connection when it restarts input, and a retired
     * one refuses edits; a keyboard then uses the new one, and so does this, so no edit is ever silently dropped here.
     */
    private inner class Typist(tag: String) {
        private var connection = connect(tag)
        private fun connect(tag: String?): InputConnection {
            if (tag != null) { compose.onNodeWithTag(tag).run { if (tag != "extension-search") performScrollTo(); performClick() }; compose.waitForIdle() }
            return compose.runOnUiThread { requireNotNull(compose.activity.window.decorView.findFocus()?.onCreateInputConnection(EditorInfo())) }
        }
        /** Faster than the extension answers. The test clock draws only when asked, so each edit also draws, as the app itself does. */
        fun edit(block: InputConnection.() -> Boolean) {
            if (!compose.runOnUiThread { connection.block() }) {
                connection = connect(null)
                assertTrue("A live connection accepts the edit", compose.runOnUiThread { connection.block() })
            }
            SystemClock.sleep(25); compose.waitForIdle()
        }
        fun type(text: String) = text.forEach { char -> edit { commitText(char.toString(), 1) } }
    }
    private fun connection(tag: String) = Typist(tag)
    private fun shown(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().config[SemanticsProperties.EditableText].text
    private fun returned(id: String) = activeRoot(catalog.runtimeTree)?.children()?.firstOrNull { it.props().optString("id") == id }?.props()?.optString("value")
    /** Both sides agree for a full second. A shorter match can be an old answer that happens to equal the new text. */
    private fun settled(id: String, expected: String) {
        val tag = "extension-field-$id"; val end = SystemClock.uptimeMillis() + 15_000; var since = 0L
        while (SystemClock.uptimeMillis() < end) {
            compose.waitForIdle(); val now = SystemClock.uptimeMillis()
            if (returned(id) != expected || (id != "secret" && shown(tag) != expected)) since = 0
            else if (since == 0L) since = now else if (now - since > 1_000) return
            SystemClock.sleep(50)
        }
        assertEquals("The extension has every edit of $id", expected, returned(id))
        if (id != "secret") assertEquals("The field shows every edit of $id", expected, shown(tag))
        fail("$id never stayed at $expected")
    }
    private fun clipboard(): String { var text = ""; compose.runOnUiThread { text = compose.activity.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text.toString() }; return text }
    private fun press(code: Int, meta: Int = 0) {
        val now = SystemClock.uptimeMillis()
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) assertTrue(instrumentation.uiAutomation.injectInputEvent(KeyEvent(now, now, action, code, 0, meta), true))
        SystemClock.sleep(25); compose.waitForIdle()
    }
    private fun capture(name: String) {
        compose.waitForIdle(); SystemClock.sleep(300)
        androidx.test.uiautomator.UiDevice.getInstance(instrumentation).takeScreenshot(File(instrumentation.targetContext.getExternalFilesDir(null), "$name.png"))
    }
    private fun run(action: String) {
        compose.onNodeWithTag("extension-actions").performClick(); compose.waitForIdle()
        compose.onNodeWithTag("inline-menu-choices").performScrollToNode(hasText(action))
        compose.onNode(hasText(action) and hasAnyAncestor(hasTestTag("inline-menu-choices"))).performClick(); compose.waitForIdle()
    }

    @Test fun quickTypingReachesTheExtensionWholeAndIsNeverUndone() {
        open("typing"); val field = connection("extension-field-name")
        val seen = JSONArray(); val typed = "Demo text 12"
        typed.forEach { char -> field.edit { commitText(char.toString(), 1) }; seen.put("typed '$char', field shows '${shown("extension-field-name")}'") }
        SystemClock.sleep(3_000); capture("typed-demo"); run("Copy trace")
        compose.waitUntil(5_000) { clipboard().startsWith("trace:") }
        // The evidence for the cause: what was typed, what the extension was sent, and what it returned.
        File(instrumentation.targetContext.getExternalFilesDir(null), "typing-trace.json")
            .writeText(JSONObject().put("typed", seen).put("extension", JSONArray(clipboard().removePrefix("trace:"))).toString(1))
        settled("name", typed)
    }
    @Test fun everyTextFieldKeepsQuickTypingAndSubmitsIt() {
        open("typing")
        for ((id, text) in listOf("upper" to "mixed Case", "secret" to "s3cret pass", "notes" to "two words", "free" to "uncontrolled")) {
            connection("extension-field-$id").type(text); settled(id, if (id == "upper") text.uppercase() else text)
        }
        compose.waitForIdle(); compose.onNodeWithTag("extension-primary").performClick()
        compose.waitUntil(5_000) { clipboard().startsWith("saved:") }
        assertEquals("""["","MIXED CASE","s3cret pass","two words","uncontrolled","fixed"]""", clipboard().removePrefix("saved:"))
    }
    @Test fun hardwareKeysArriveInOrder() {
        open("typing"); connection("extension-field-name"); val arrived = Collections.synchronizedList(mutableListOf<Int>())
        compose.runOnUiThread {
            val window = compose.activity.window; val original = window.callback
            window.callback = object : Window.Callback by original {
                override fun dispatchKeyEvent(event: KeyEvent): Boolean { if (event.action == KeyEvent.ACTION_DOWN) arrived += event.keyCode; return original.dispatchKeyEvent(event) }
            }
        }
        val word = "quicktyping"
        for (char in word) press(KeyEvent.KEYCODE_A + (char - 'a'))
        SystemClock.sleep(200)
        // Some keyboards commit letters themselves instead of passing the key on, so only a shortfall in the field counts.
        settled("name", word); assertTrue("Keys passed on by the keyboard: $arrived", arrived.size in listOf(0, word.length))
    }
    @Test fun deletionCaretEditsAndPasteSurviveLateAnswers() {
        open("typing"); val field = connection("extension-field-name")
        field.type("abcdefgh"); repeat(4) { field.edit { deleteSurroundingText(1, 0) } }; settled("name", "abcd")
        field.edit { setSelection(2, 2) }; field.type("XYZ"); settled("name", "abXYZcd")
        field.edit { deleteSurroundingText(1, 1) }; field.type("-"); settled("name", "abXY-d")
        compose.runOnUiThread { compose.activity.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("test", " café 🌱 ")) }
        press(KeyEvent.KEYCODE_V, KeyEvent.META_CTRL_ON); field.type("end"); settled("name", "abXY- café 🌱 endd")
        run("Clear name"); settled("name", "")
    }
    /** Under a keyboard that never edits: the installed one may end a composition it did not start. */
    @Test fun compositionSurvivesLateAnswers() {
        fun shell(command: String) = androidx.test.uiautomator.UiDevice.getInstance(instrumentation).executeShellCommand(command).trim()
        val original = shell("settings get secure default_input_method"); val quiet = "${instrumentation.context.packageName}/dev.tinycast.android.NativeInputTestIme"
        try {
            shell("ime enable $quiet"); shell("ime set $quiet")
            open("typing")
            for ((id, expected) in listOf("name" to "日本語", "notes" to "日本語", "free" to "日本語")) {
                val field = connection("extension-field-$id")
                for (step in listOf("に", "にh", "にほ", "にほn", "にほん", "日本")) field.edit { setComposingText(step, 1) }
                field.edit { finishComposingText() }; field.type("語"); settled(id, expected)
            }
        } finally { shell("ime set $original"); shell("ime disable $quiet") }
    }
    @Test fun aRejectedEditStillRestoresTheExtensionsText() {
        open("typing"); connection("extension-field-fixed").type("abc"); settled("fixed", "fixed")
    }
    @Test fun aSearchTheExtensionRewritesKeepsEveryLetter() {
        open("finder"); connection("extension-search").type("quick find")
        try { compose.waitUntil(8_000) { shown("extension-search") == "QUICK FIND" } } catch (_: ComposeTimeoutException) { }
        SystemClock.sleep(300); assertEquals("QUICK FIND", shown("extension-search"))
        assertEquals("Searching QUICK FIND", activeRoot(catalog.runtimeTree)!!.nodes("List.Item").single().props().optString("title"))
    }
    private fun searchBecomes(expected: String) {
        try { compose.waitUntil(8_000) { shown("extension-search") == expected && compose.onAllNodesWithText("Searching $expected").fetchSemanticsNodes().isNotEmpty() } }
        catch (_: ComposeTimeoutException) { assertEquals(expected, shown("extension-search")); fail("The extension never searched $expected") }
        SystemClock.sleep(400); assertEquals(expected, shown("extension-search"))
    }
    @Test fun aRewrittenSearchKeepsTheCaretWhereItWas() {
        open("finder"); val field = connection("extension-search"); field.type("abef"); searchBecomes("ABEF")
        field.edit { setSelection(2, 2) }; field.type("c"); searchBecomes("ABCEF"); field.type("d"); searchBecomes("ABCDEF")
    }
    /** The last searches all get the same answer, so the extension's own state stops changing. */
    @Test fun aSearchTheExtensionCutsShortShowsItsAnswer() {
        open("finder"); connection("extension-search").type("quick finder")
        try { compose.waitUntil(8_000) { shown("extension-search") == "QUICK FIND" } } catch (_: ComposeTimeoutException) { }
        assertEquals("QUICK FIND", shown("extension-search"))
    }
}
