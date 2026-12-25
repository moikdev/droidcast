package dev.tinycast.android

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.widget.EditText
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.UiDevice
import dev.tinycast.android.extensions.*
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class AppearanceDeviceTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val device get() = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private val preferences get() = context.getSharedPreferences("palette", Context.MODE_PRIVATE)
    private var original = emptyMap<String, Any?>()
    private var scenario: ActivityScenario<out Activity>? = null

    @Before fun setup() {
        original = preferences.all.toMap()
        night(false)
        assertTrue(preferences.edit().remove(Appearance.KEY).commit())
    }
    @After fun restore() {
        scenario?.close()
        restorePalettePreferences(context, original)
        device.setOrientationNatural()
        night(false)
        File(context.cacheDir, "appearance-fixture").deleteRecursively()
        compose.runOnUiThread { Appearance.mode = AppearanceMode.of(original[Appearance.KEY]) }
    }

    private fun night(on: Boolean) { device.executeShellCommand("cmd uimode night ${if (on) "yes" else "no"}") }
    private fun store(mode: AppearanceMode) { assertTrue(preferences.edit().putString(Appearance.KEY, mode.id).commit()) }
    private inline fun <reified T : Activity> launch(): ActivityScenario<T> =
        ActivityScenario.launch(T::class.java).also { scenario = it; compose.waitForIdle() }
    private fun ActivityScenario<out Activity>.activity(): Activity { var found: Activity? = null; onActivity { found = it }; return found!! }
    private fun ActivityScenario<out Activity>.lightBars(): Pair<Boolean, Boolean> {
        var bars = false to false
        onActivity { WindowCompat.getInsetsController(it.window, it.window.decorView).run { bars = isAppearanceLightStatusBars to isAppearanceLightNavigationBars } }
        return bars
    }
    /** Mean luminance of what is really drawn for a node. */
    private fun brightness(node: SemanticsNodeInteraction): Float {
        // The on-screen keyboard can shrink the window mid-capture, which leaves the bottom of the picture empty.
        lateinit var pixels: PixelMap
        compose.waitUntil(10000) {
            val bounds = node.fetchSemanticsNode().boundsInWindow
            pixels = node.captureToImage().toPixelMap()
            compose.waitForIdle()
            bounds == node.fetchSemanticsNode().boundsInWindow
        }
        var sum = 0f; var count = 0
        for (x in 0 until pixels.width step 7) for (y in 0 until pixels.height step 7) { sum += pixels[x, y].luminance(); count++ }
        return sum / count
    }
    private fun assertLight(tag: String) = brightness(compose.onNodeWithTag(tag)).let { assertTrue("$tag should be light, was $it", it > .7f) }
    private fun assertDark(tag: String) = brightness(compose.onNodeWithTag(tag)).let { assertTrue("$tag should be dark, was $it", it < .15f) }
    private fun choose(mode: AppearanceMode) {
        compose.onNodeWithTag("settings-appearance-${mode.id}").performScrollTo().performClick()
        compose.waitForIdle()
    }

    @Test fun choosingAModeRepaintsOpenSettingsAtOnceAndIsReadBackByANewWindow() {
        val settings = launch<SettingsActivity>()
        compose.onNodeWithTag("settings-appearance-dark").performScrollTo().assertIsSelected()
        assertDark("settings-frame")
        assertEquals(false to false, settings.lightBars())
        val opened = settings.activity()

        choose(AppearanceMode.LIGHT)
        assertSame("The choice must apply without reopening Settings", opened, settings.activity())
        assertLight("settings-frame")
        assertEquals(true to true, settings.lightBars())
        for (mode in AppearanceMode.entries) compose.onNodeWithTag("settings-appearance-${mode.id}").performScrollTo()
            .assertIsDisplayed().assertHeightIsAtLeast(48.dp).assertTextEquals(mode.label)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, mode == AppearanceMode.LIGHT))

        // A new process starts from Dark in memory, so only the stored choice can bring Light back.
        compose.runOnUiThread { Appearance.mode = AppearanceMode.DARK }
        settings.recreate(); compose.waitForIdle()
        assertLight("settings-frame")
        assertEquals(true to true, settings.lightBars())

        choose(AppearanceMode.DARK)
        assertDark("settings-frame")
        assertEquals(false to false, settings.lightBars())
        assertEquals("dark", preferences.getString(Appearance.KEY, null))
    }

    @Test fun systemModeChangesTheOpenPaletteAndKeepsItsQueryThroughRotation() {
        store(AppearanceMode.SYSTEM)
        val main = launch<MainActivity>()
        compose.waitUntil(10000) { compose.onAllNodesWithTag("palette").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("search").performTextReplacement("Create a note")
        compose.waitForIdle()
        assertLight("palette"); assertEquals(true to true, main.lightBars())

        fun follow(dark: Boolean) {
            night(dark)
            compose.waitUntil(10000) {
                (main.activity().resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES) == dark &&
                    runCatching { compose.onNodeWithTag("palette").fetchSemanticsNode() }.isSuccess
            }
            compose.waitForIdle()
            compose.onNodeWithTag("search").assertTextEquals("Create a note")
            assertEquals(!dark to !dark, main.lightBars())
        }
        follow(dark = true); assertDark("palette")
        // Android 8 lets no translucent activity ask for an orientation, so turn the device.
        device.setOrientationLeft()
        compose.waitUntil(10000) { runCatching { compose.onNodeWithTag("palette").fetchSemanticsNode() }.isSuccess }
        compose.waitForIdle(); assertDark("palette")
        follow(dark = false); assertLight("palette")
        compose.onNodeWithTag("search").assertTextEquals("Create a note")
    }

    @Test fun pinnedModesIgnoreTheSystemAndReachMenusEditorsAndConfirmations() {
        night(true); store(AppearanceMode.LIGHT)
        val main = launch<MainActivity>()
        compose.waitUntil(10000) { compose.onAllNodesWithTag("palette").fetchSemanticsNodes().isNotEmpty() }
        assertLight("palette")
        val store = (main.activity() as MainActivity).store
        compose.waitUntil(10000) { !store.loading }
        compose.runOnUiThread { store.actionCommand = store.command("calculator"); store.dialog = "actions" }
        compose.waitForIdle(); assertLight("inline-menu")
        for (route in listOf("note", "snippet", "shortcut-help", "extensions", "emoji", "delete")) {
            // The confirmation names the item it would delete; nothing is deleted here.
            compose.runOnUiThread { store.dialog = null; store.editing = null; store.actionCommand = Command("notes:fixture", "Fixture", "", Kind.NOTE); store.dialog = route }
            compose.waitForIdle()
            if (route == "delete") compose.onNodeWithTag("confirm-delete").assertExists()
            assertLight(when (route) { "extensions" -> "extension-palette"; "emoji" -> "emoji-palette"; else -> "palette-screen" })
        }
        store(AppearanceMode.DARK)
        compose.runOnUiThread { Appearance.mode = AppearanceMode.DARK; store.dialog = "note" }
        compose.waitForIdle(); assertDark("palette-screen")
        night(false); compose.waitForIdle()
        assertDark("palette-screen")
    }

    @Test fun aLongNoteStaysReadableWhenTheModeChangesWhileItIsOpen() {
        val main = launch<MainActivity>()
        val store = (main.activity() as MainActivity).store
        compose.waitUntil(10000) { !store.loading }
        // Long notes use Android's own text field, which does not redraw with Compose.
        fun field(): EditText = main.activity().findViewById(R.id.note_text)
        try {
            compose.runOnUiThread { store.noteDrafts.open(null).body = "word ".repeat(4_000); store.dialog = "note" }
            compose.waitForIdle()
            val opened = field()
            for (mode in listOf(AppearanceMode.LIGHT, AppearanceMode.DARK)) {
                compose.runOnUiThread { Appearance.mode = mode }
                compose.waitForIdle()
                assertSame("The field keeps its cursor and undo history", opened, field())
                assertEquals("$mode text", PaletteTheme.ink.toArgb(), opened.currentTextColor)
                assertEquals("$mode placeholder", PaletteTheme.secondary.toArgb(), opened.currentHintTextColor)
            }
        } finally { compose.runOnUiThread { store.noteDrafts.run { discard(open(null)) } } }
    }

    @Test fun theNoteWindowFollowsTheChoice() {
        store(AppearanceMode.LIGHT)
        val window = launch<NoteActivity>()
        assertLight("note-window"); assertEquals(true to true, window.lightBars())
        compose.runOnUiThread { Appearance.mode = AppearanceMode.DARK }
        compose.waitForIdle()
        assertDark("note-window"); assertEquals(false to false, window.lightBars())
    }

    @Test fun systemModeChangesOpenSettingsAndKeepsThePage() {
        store(AppearanceMode.SYSTEM)
        val settings = launch<SettingsActivity>()
        settings.onActivity { it.selectPage("about") }
        compose.waitForIdle(); assertLight("settings-frame")
        night(true)
        compose.waitUntil(10000) { Appearance.dark && runCatching { compose.onNodeWithTag("settings-frame").fetchSemanticsNode() }.isSuccess }
        compose.waitForIdle(); assertDark("settings-frame")
        compose.onNodeWithTag("settings-nav-about").assertIsSelected()
    }

    @Test fun theAreaAroundThePaletteStaysClearInEveryMode() {
        for (mode in listOf(AppearanceMode.LIGHT, AppearanceMode.DARK)) {
            store(mode)
            val main = launch<MainActivity>()
            main.onActivity {
                val pixel = android.graphics.Bitmap.createBitmap(1, 1, android.graphics.Bitmap.Config.ARGB_8888)
                it.window.decorView.background?.run { setBounds(0, 0, 1, 1); draw(android.graphics.Canvas(pixel)) }
                assertEquals("$mode window fill", 0, pixel.getPixel(0, 0))
                val style = it.theme.obtainStyledAttributes(intArrayOf(android.R.attr.windowIsTranslucent, android.R.attr.backgroundDimEnabled))
                try { assertTrue("$mode shows the app behind", style.getBoolean(0, false)); assertFalse("$mode dims it", style.getBoolean(1, true)) } finally { style.recycle() }
            }
            main.close()
        }
    }

    @Test fun aBackupLeavesTheColorModeOut() {
        store(AppearanceMode.LIGHT)
        val main = launch<MainActivity>()
        val store = (main.activity() as MainActivity).store
        compose.waitUntil(10000) { !store.loading && !store.emoji.loading }
        val categories = BackupCategory.entries.toSet()
        val file = File(context.cacheDir, "appearance-backup.json")
        try {
            compose.runOnUiThread { file.writeText(BackupCodec.encode(store.backupSnapshot(), categories)) }
            assertFalse(file.readText().contains("appearance"))
            compose.runOnUiThread { store.readBackup(android.net.Uri.fromFile(file)) }
            compose.waitUntil(10000) { store.dialog == "backup-preview" && !store.backupBusy }
            compose.runOnUiThread { store.restoreCategories = categories; store.restorePolicy = RestorePolicy.REPLACE; store.applyBackup() }
            compose.waitUntil(15000) { !store.backupBusy && store.dialog != "backup-preview" }
            assertNull(store.backupError)
            assertEquals("light", preferences.getString(Appearance.KEY, null)); assertFalse(Appearance.dark)
        } finally { file.delete() }
    }

    @Test fun replaceWithEmojiFollowsTheChoice() {
        store(AppearanceMode.LIGHT)
        // The activity replaces its intent to drop the selected text, so ActivityScenario cannot track it.
        context.startActivity(Intent(context, EmojiSelectionActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        var emoji: Activity? = null
        compose.waitUntil(10000) {
            compose.runOnUiThread { emoji = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).firstOrNull { it is EmojiSelectionActivity } }
            emoji != null
        }
        try {
            // Opened without an editor, it shows its explanation on the same surface.
            assertTrue(brightness(compose.onRoot()) > .7f)
            compose.runOnUiThread {
                val bars = WindowCompat.getInsetsController(emoji!!.window, emoji!!.window.decorView)
                assertTrue(bars.isAppearanceLightStatusBars && bars.isAppearanceLightNavigationBars)
            }
        } finally { compose.runOnUiThread { emoji!!.finish() } }
    }

    @Test fun extensionsReceiveTheModeAndTheirVariantsSwitchWhileOpen() {
        store(AppearanceMode.LIGHT)
        val directory = File(context.cacheDir, "appearance-fixture").apply { mkdirs() }
        File(directory, "show.js").writeText("""
            const React=require('react'); const {Grid,environment}=require('@raycast/api');
            module.exports.default=()=>React.createElement(Grid,{columns:3},React.createElement(Grid.Section,{title:'Runs in '+environment.appearance},
              React.createElement(Grid.Item,{id:'swatch',title:'Swatch',content:{color:{light:'#ffcc00',dark:'#003366'}}})));
        """.trimIndent())
        val extension = InstalledExtension(StoreExtension("appearance-fixture", "appearance", "Appearance fixture", "", "Droidcast tests", "test",
            "https://example.com", "", "", 1), directory, JSONObject("""{"commands":[{"name":"show","title":"Appearance fixture","mode":"view"}]}"""))
        val store = (launch<MainActivity>().activity() as MainActivity).store
        compose.waitUntil(10000) { !store.loading }
        compose.runOnUiThread { store.openExtension(extension, extension.commands.single()) }
        compose.waitUntil(25000) { store.extensions.runtimeTree != null || store.extensions.runtimeError != null }
        Assume.assumeFalse("This WebView is too old to run extensions", store.extensions.runtimeError == "The JavaScript engine could not pass the startup check.")
        assertNull(store.extensions.runtimeError)
        compose.onNodeWithText("Runs in light").assertExists()
        compose.onNodeWithContentDescription("Color #ffcc00", useUnmergedTree = true).assertExists()
        compose.runOnUiThread { Appearance.mode = AppearanceMode.DARK }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Color #003366", useUnmergedTree = true).assertExists()
        // The command read its mode when it started and keeps it until it is opened again.
        compose.onNodeWithText("Runs in light").assertExists()
    }
}
