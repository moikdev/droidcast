package dev.tinycast.android

import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.TextRange
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.tinycast.android.extensions.*
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File

/** Turns the device and changes its size, density, font and colors for real while an owned extension runs. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class ExtensionRotationDeviceTest {
    companion object {
        private const val ID = "rotation-fixture"
        private val target get() = InstrumentationRegistry.getInstrumentation().targetContext
        private val directory get() = File(target.filesDir, "extensions/$ID")
        private val saved get() = target.getSharedPreferences("extension-$ID", Context.MODE_PRIVATE)
        // The catalog scans once at startup, so the fixture must exist before the activity does.
        @BeforeClass @JvmStatic fun install() {
            remove(); assertTrue(directory.mkdirs())
            val count = "const {LocalStorage}=api,count=async()=>{const n=1+Number(await LocalStorage.getItem('runs')||0);await LocalStorage.setItem('runs',n);return n};"
            File(directory, "send.js").writeText("const api=require('@raycast/api');$count module.exports.default=async()=>{await api.showHUD('Sent '+await count())};")
            File(directory, "read.js").writeText("""
                const React=require('react'),api=require('@raycast/api'),h=React.createElement;$count
                const text=Array.from({length:80},(_,i)=>'Line '+(i+1)).join('\n\n');
                const Reply=()=>h(api.Form,{actions:h(api.ActionPanel,null,h(api.Action.SubmitForm,{title:'Send',onSubmit:()=>{}}))},h(api.Form.TextField,{id:'reply',title:'Reply'}));
                module.exports.default=()=>{
                  const [answer,setAnswer]=React.useState('none');
                  React.useEffect(()=>{count().then(()=>api.showToast({title:'New message',primaryAction:{title:'Mark read',onAction:t=>{t.title='Marked read';t.primaryAction=undefined}}}))},[]);
                  const ask=async()=>setAnswer(await api.confirmAlert({title:'Delete it?'})?'deleted':'kept');
                  return h(api.List,{searchBarPlaceholder:answer},Array.from({length:60},(_,i)=>h(api.List.Item,{key:i,id:'m'+(i+1),title:'Message '+(i+1),actions:h(api.ActionPanel,null,
                    h(api.Action.Push,{title:'Open',target:h(api.Detail,{markdown:text})}),h(api.Action.Push,{title:'Reply',target:h(Reply)}),h(api.Action,{title:'Delete',onAction:ask}))})));
                };""")
            File(directory, "package.json").writeText("""{"name":"$ID","commands":[{"name":"send","title":"Send","mode":"no-view"},{"name":"read","title":"Read","mode":"view"}]}""")
            File(directory, ".tinycast-store.json").writeText(StoreExtension(ID, ID, "Rotation fixture", "", "Test", "test", "https://example.com", "", "", 2).json().toString())
        }
        @AfterClass @JvmStatic fun remove() {
            directory.deleteRecursively(); File(target.filesDir, "extension-data/$ID").deleteRecursively(); saved.edit().clear().commit()
        }
    }
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val screen = ScreenChanges { compose.activity }
    private val store get() = compose.activity.store
    private val catalog get() = store.extensions
    private val extension get() = catalog.installed.single { it.listing.id == ID }

    @Before fun ready() { compose.waitUntil(20000) { !store.loading }; saved.edit().clear().commit() }
    @After fun restore() {
        screen.restore()
        if (!compose.activity.isDestroyed) compose.runOnUiThread { store.reset() }
    }

    private fun runs() = JSONObject(saved.getString("local", "{}")!!).optInt("runs")
    private fun run(command: String) {
        compose.runOnUiThread { store.reset(); catalog.launch(extension, extension.commands.single { it.name == command }, emptyMap()); store.dialog = "extension-run" }
        compose.waitUntil(30000) { catalog.runtimeError != null || runs() == 1 && catalog.runtimeReady && (command == "send" || catalog.runtimeToast != null) }
        assertNull(catalog.runtimeError, catalog.runtimeError); compose.waitForIdle()
    }
    /** Waits until the window has the new configuration, and long enough for a command to start again. */
    private fun change(name: String, act: ScreenChanges.() -> Unit) {
        screen.change { act() }
        val end = System.currentTimeMillis() + 2500
        while (System.currentTimeMillis() < end) { compose.waitForIdle(); assertEquals("$name ran the command again", 1, runs()); Thread.sleep(100) }
    }
    private fun turn() = change("turning") { turn() }
    private fun turnBack() = change("turning back") { turnBack() }
    private fun title() = activeRoot(catalog.runtimeTree)?.optString("type")
    private fun webViews(view: View = compose.activity.window.decorView): Int = (if (view is WebView) 1 else 0) +
        ((view as? ViewGroup)?.let { group -> (0 until group.childCount).sumOf { webViews(group.getChildAt(it)) } } ?: 0)
    private fun action(title: String) {
        compose.onNodeWithTag("extension-actions").performClick()
        compose.waitUntil(5000) { compose.onAllNodesWithTag("inline-menu-search").fetchSemanticsNodes().isNotEmpty() }
        // The on-screen keyboard can leave room for two actions only.
        compose.onNodeWithTag("inline-menu-search").performTextReplacement(title); compose.waitForIdle()
        compose.onAllNodes(hasText(title) and !hasSetTextAction()).onLast().performClick(); compose.waitForIdle()
    }

    @Test fun noChangeOfTheScreenRunsAFinishedCommandAgain() {
        run("send")
        val window = compose.activity
        turn(); turnBack()
        change("a smaller window") { shell("wm size 1080x1600") }
        change("the full window") { shell("wm size reset") }
        change("dark mode") { shell("cmd uimode night yes") }
        change("light mode") { shell("cmd uimode night no") }
        change("larger text") { shell("settings put system font_scale 1.3") }
        change("normal text") { shell("settings put system font_scale 1.0") }
        change("larger display size") { shell("wm density ${window.resources.configuration.densityDpi * 5 / 4}") }
        change("normal display size") { shell("wm density reset") }
        assertSame(window, compose.activity)
        compose.onNodeWithTag("extension-status").assertTextEquals("Sent 1")
        compose.onNodeWithTag("extension-completion-return").performClick(); compose.waitForIdle()
        assertNull(catalog.running); compose.runOnUiThread { assertEquals("the engine is gone", 0, webViews()) }
    }

    /** A connected keyboard, a bold text setting and a new wallpaper cannot be made here on every version. */
    @Test fun androidKeepsTheWindowForEveryChangeItNames() {
        val handled = target.packageManager.getActivityInfo(compose.activity.componentName, PackageManager.GET_META_DATA).configChanges
        val names = mapOf("keyboard" to ActivityInfo.CONFIG_KEYBOARD, "keyboardHidden" to ActivityInfo.CONFIG_KEYBOARD_HIDDEN, "navigation" to ActivityInfo.CONFIG_NAVIGATION,
            "touchscreen" to ActivityInfo.CONFIG_TOUCHSCREEN, "orientation" to ActivityInfo.CONFIG_ORIENTATION, "screenSize" to ActivityInfo.CONFIG_SCREEN_SIZE,
            "smallestScreenSize" to ActivityInfo.CONFIG_SMALLEST_SCREEN_SIZE, "screenLayout" to ActivityInfo.CONFIG_SCREEN_LAYOUT, "density" to ActivityInfo.CONFIG_DENSITY,
            "uiMode" to ActivityInfo.CONFIG_UI_MODE, "colorMode" to ActivityInfo.CONFIG_COLOR_MODE, "fontScale" to ActivityInfo.CONFIG_FONT_SCALE, "locale" to ActivityInfo.CONFIG_LOCALE,
            "layoutDirection" to ActivityInfo.CONFIG_LAYOUT_DIRECTION, "fontWeightAdjustment" to 0x10000000, "grammaticalGender" to 0x8000, "assetsPaths" to Int.MIN_VALUE)
        assertEquals(emptySet<String>(), names.filterValues { handled and it == 0 }.keys)
    }

    @Test fun typedTextChosenRowScrollAndToastButtonStay() {
        run("read")
        compose.onNodeWithTag("extension-search").performTextInput("Message")
        compose.onNodeWithTag("extension-search").performTextInputSelection(TextRange(2, 5))
        compose.onNodeWithTag("extension-search").performKeyInput { repeat(40) { pressKey(androidx.compose.ui.input.key.Key.DirectionDown) } }
        compose.waitForIdle()
        fun check() {
            compose.onNodeWithTag("extension-search").assertTextEquals("Message").assertIsFocused()
            assertEquals(TextRange(2, 5), compose.onNodeWithTag("extension-search").fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange])
            compose.onNodeWithTag("extension-row-40").assertIsDisplayed().assertIsSelected()
        }
        check(); turn(); check(); turnBack(); check()
        change("dark mode") { shell("cmd uimode night yes") }; check()
        compose.onNodeWithTag("extension-toast-action-0").assertTextEquals("Mark read").performClick()
        compose.waitUntil(10000) { catalog.runtimeToast?.title == "Marked read" }
        compose.runOnUiThread { assertEquals(1, webViews()); store.reset() }; compose.waitForIdle()
        compose.runOnUiThread { assertEquals("the engine is gone", 0, webViews()) }
    }

    @Test fun anotherLanguageAndLargerTextKeepTheCommandAndWhatWasTyped() {
        val window = compose.activity
        fun choose(language: AppLanguage?) = compose.runOnUiThread { Languages.choose(language) }
        fun height() = compose.onNodeWithTag("extension-row-1").fetchSemanticsNode().size.height
        run("read")
        compose.onNodeWithTag("extension-search").performTextInput("Message")
        compose.onNodeWithTag("extension-search").performKeyInput { pressKey(androidx.compose.ui.input.key.Key.DirectionDown) }; compose.waitForIdle()
        val normal = height()
        fun check(search: String) {
            assertSame(window, compose.activity)
            compose.onNodeWithTag("extension-search").assertTextEquals("Message").assertIsFocused()
            compose.onNodeWithTag("extension-row-1").assertIsSelected()
            compose.onNodeWithTag("extension-actions").performClick()
            compose.waitUntil(5000) { compose.onAllNodesWithTag("inline-menu").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(search, substring = true, useUnmergedTree = true).assertExists()
            // On a phone the first Back closes the keyboard of the menu's search.
            compose.waitUntil(5000) {
                val closed = compose.onAllNodesWithTag("inline-menu").fetchSemanticsNodes().isEmpty()
                if (!closed) compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
                closed
            }
        }
        try {
            check("Search for actions")
            change("German") { choose(AppLanguage.GERMAN) }; assertEquals("de", window.resources.configuration.locales[0].language); check("Nach Aktionen suchen")
            change("larger text") { shell("settings put system font_scale 1.5") }; assertTrue("${height()} after $normal", height() > normal); check("Nach Aktionen suchen")
            change("the device's language") { choose(null) }; check("Search for actions")
            change("normal text") { shell("settings put system font_scale 1.0") }; assertEquals(normal, height()); check("Search for actions")
            compose.runOnUiThread { assertEquals(1, webViews()) }
        } finally { choose(null) }
    }

    @Test fun anOpenedPageKeepsItsPlaceAndAFormItsText() {
        run("read")
        action("Open"); compose.waitUntil(10000) { title() == "Detail" }
        val page = hasAnyAncestor(hasTestTag("extension-detail")) and SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollBy)
        compose.onNode(page).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 900f) }; compose.waitForIdle()
        fun place() = compose.onNode(page).fetchSemanticsNode().config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)!!.value()
        assertTrue(place() > 500f)
        turn(); assertEquals("Detail", title()); assertTrue("scrolled to ${place()}", place() > 500f)
        compose.onNodeWithTag("extension-back").performClick(); compose.waitUntil(10000) { title() == "List" }; compose.waitForIdle()
        action("Reply"); compose.waitUntil(10000) { title() == "Form" }; compose.waitForIdle()
        compose.onNodeWithTag("extension-field-reply").performTextInput("On my way")
        turnBack(); assertEquals("Form", title())
        compose.onNodeWithTag("extension-field-reply").assertTextContains("On my way").assertIsFocused()
    }

    @Test fun anOpenQuestionStaysAndIsAnsweredOnce() {
        run("read")
        action("Delete")
        compose.waitUntil(10000) { compose.onAllNodesWithTag("extension-prompt").fetchSemanticsNodes().isNotEmpty() }
        val asked = catalog.prompts.current!!
        turn(); turnBack()
        change("larger display size") { shell("wm density ${compose.activity.resources.configuration.densityDpi * 5 / 4}") }
        assertSame(asked, catalog.prompts.current)
        compose.waitUntil(5000) { compose.onNodeWithTag("extension-prompt-confirm").assertIsDisplayed().performClick(); compose.waitForIdle(); catalog.prompts.current == null }
        compose.waitUntil(10000) { activeRoot(catalog.runtimeTree)?.props()?.optString("searchBarPlaceholder") == "deleted" }
    }

    @Test fun aStoppedEngineABackupPageAndUninstallingEndTheCommand() {
        run("read"); turn()
        compose.runOnUiThread {
            fun find(view: View): WebView? = view as? WebView ?: (view as? ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { find(group.getChildAt(it)) } }
            find(compose.activity.window.decorView)!!.loadUrl("chrome://crash")
        }
        compose.waitUntil(20000) { catalog.runtimeError != null }
        turnBack()
        assertEquals("The JavaScript engine stopped. Close this command and try again.", catalog.runtimeError)
        compose.runOnUiThread { assertEquals(0, webViews()) }

        saved.edit().clear().commit(); run("read"); turn()
        compose.runOnUiThread { store.beginBackup() }; compose.waitForIdle()
        turnBack(); compose.runOnUiThread { assertEquals(0, webViews()) }

        saved.edit().clear().commit(); run("read"); turn()
        val moved = File(target.cacheDir, "rotation-fixture-copy").apply { deleteRecursively() }
        assertTrue(directory.copyRecursively(moved))
        try {
            compose.runOnUiThread { store.uninstallExtension(extension) }
            compose.waitUntil(10000) { catalog.busy == null && catalog.installed.none { it.listing.id == ID } }; compose.waitForIdle()
            assertNull(catalog.running); compose.runOnUiThread { assertEquals(0, webViews()) }
        } finally { directory.deleteRecursively(); assertTrue(moved.renameTo(directory)); runBlocking { catalog.loadInstalled() } }
    }
}
