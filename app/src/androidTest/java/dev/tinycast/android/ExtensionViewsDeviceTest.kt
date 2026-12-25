package dev.tinycast.android

import android.content.ClipData
import android.content.ClipboardManager
import android.view.KeyEvent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.tinycast.android.extensions.*
import java.io.File
import java.time.Year
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The owned bundle under androidTest/assets/extension-views, run by the real runtime and drawn by the native views. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class ExtensionViewsDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val catalog get() = compose.activity.store.extensions
    private val directory get() = File(instrumentation.targetContext.cacheDir, "extension-views-fixture")

    @Before fun install() {
        clean()
        fun copy(path: String, target: File) {
            val children = instrumentation.context.assets.list(path).orEmpty()
            if (children.isEmpty()) instrumentation.context.assets.open(path).use { input -> target.outputStream().use(input::copyTo) }
            else { target.mkdirs(); children.forEach { copy("$path/$it", File(target, it)) } }
        }
        copy("extension-views", directory)
        compose.waitUntil(10_000) { !compose.activity.store.loading }
    }
    @After fun clean() {
        compose.activityRule.scenario.onActivity { it.store.extensions.close(); it.store.dialog = null }
        compose.waitForIdle()
        directory.deleteRecursively()
        instrumentation.targetContext.getSharedPreferences("extension-view-fixture", 0).edit().clear().commit()
    }
    private fun open(name: String) {
        val extension = InstalledExtension(StoreExtension("view-fixture", "view-fixture", "View fixture", "", "Droidcast tests", "test", "", "", "", 5),
            directory, JSONObject(File(directory, "package.json").readText()))
        compose.activityRule.scenario.onActivity { it.store.openExtension(extension, extension.commands.first { command -> command.name == name }) }
        compose.waitUntil(25_000) { catalog.runtimeTree != null || catalog.runtimeError != null }
        org.junit.Assume.assumeFalse("This WebView is too old to run extensions", catalog.runtimeError == "The JavaScript engine could not pass the startup check.")
        assertNull(catalog.runtimeError, catalog.runtimeError); compose.waitForIdle()
    }
    private fun root() = requireNotNull(activeRoot(catalog.runtimeTree))
    private fun key(code: Int, meta: Int = 0) {
        val now = android.os.SystemClock.uptimeMillis()
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) instrumentation.sendKeySync(KeyEvent(now, now, action, code, 0, meta))
        compose.waitForIdle()
    }
    private fun copied(expected: String) {
        var text = ""
        try { compose.waitUntil(5_000) {
            compose.runOnUiThread { text = compose.activity.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text.toString() }
            text == expected
        } } catch (_: ComposeTimeoutException) { assertEquals(expected, text) }
    }
    private fun clearClipboard() = compose.runOnUiThread {
        compose.activity.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("test", "before"))
    }
    /** With the keyboard open the menu is short, and its later rows have to be scrolled to. */
    private fun menuRow(index: Int): SemanticsNodeInteraction {
        compose.onNode(hasScrollToNodeAction() and hasAnyAncestor(hasTestTag("inline-menu"))).performScrollToNode(hasTestTag("extension-action-$index"))
        return compose.onNodeWithTag("extension-action-$index")
    }
    private fun shown(tag: String) = compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun inRow(index: Int, matcher: SemanticsMatcher) =
        compose.onAllNodes(matcher and hasAnyAncestor(hasTestTag("extension-row-$index")), useUnmergedTree = true)
    /** The committed pixel at the middle of a node, not a loader's report. */
    private fun pixel(node: SemanticsNodeInteraction, x: Float = .5f, y: Float = .5f): Int = node.captureToImage().asAndroidBitmap().let {
        it.getPixel((it.width * x).toInt().coerceAtMost(it.width - 1), (it.height * y).toInt().coerceAtMost(it.height - 1))
    }
    /** Row icons are decorative and carry no semantics, so these are the pixels in their 24 dp box. */
    private fun iconPixels(index: Int): List<Int> {
        compose.onNodeWithTag("extension-list").performScrollToNode(hasTestTag("extension-row-$index"))
        val image = compose.onNodeWithTag("extension-row-$index").captureToImage().asAndroidBitmap()
        val density = compose.activity.resources.displayMetrics.density
        val left = (14 * density).toInt(); val side = (24 * density).toInt(); val top = (image.height - side) / 2
        return (0 until side).flatMap { y -> (0 until side).map { x -> image.getPixel(left + x, top + y) } }
    }
    private fun centre(pixels: List<Int>) = kotlin.math.sqrt(pixels.size.toDouble()).toInt().let { pixels[it / 2 * it + it / 2] }
    private fun capture(name: String) {
        val prefix = InstrumentationRegistry.getArguments().getString("viewsCapture") ?: return
        compose.waitForIdle(); Thread.sleep(400)
        val dir = instrumentation.targetContext.getExternalFilesDir("extension-views")!!.apply { mkdirs() }
        androidx.test.uiautomator.UiDevice.getInstance(instrumentation).takeScreenshot(File(dir, "$prefix-$name.png"))
    }

    @Test fun rowsShowSectionsIconsPicturesFallbacksAndAccessories() {
        open("rows")
        compose.onNodeWithText("Pictures").assertIsDisplayed()
        fun Int.isRed() = android.graphics.Color.red(this) > 200 && android.graphics.Color.green(this) < 110
        compose.waitUntil(10_000) { iconPixels(0).count { it.isRed() } > 40 }
        inRow(0, hasText("none")).onFirst().assertIsDisplayed(); inRow(0, hasContentDescription("Starred")).onFirst().assertExists()
        compose.waitUntil("the reused white centre of the package SVG", 10_000) { centre(iconPixels(1)) == 0xffffffff.toInt() }
        inRow(1, hasText("3d")).onFirst().assertExists(); inRow(1, hasText("in 1w")).onFirst().assertExists()
        compose.waitUntil("the @dark file", 10_000) { centre(iconPixels(2)) == 0xffa855f7.toInt() }
        compose.waitUntil("the circle mask", 10_000) { iconPixels(3).let { it.first() != 0xff1e5096.toInt() && 0xff1e5096.toInt() in it } }
        compose.waitUntil("the fallback icon", 10_000) { iconPixels(4).count { it == 0xffffffff.toInt() } > 40 }
        compose.waitUntil("the unavailable mark", 10_000) { iconPixels(5).toSet().size > 1 }
        assertTrue("A refused SVG draws nothing of its own", iconPixels(5).none { it.isRed() })
        capture("list-icons")
        compose.onNodeWithTag("extension-list").performScrollToNode(hasTestTag("extension-row-6"))
        inRow(6, hasText("Number and emoji")).onFirst().assertExists(); assertTrue(iconPixels(6).count { it == 0xffffffff.toInt() } > 10)
    }
    @Test fun theDarkFileIsNotUsedInLightMode() {
        val before = Appearance.mode
        try {
            compose.runOnUiThread { Appearance.mode = AppearanceMode.LIGHT }
            open("rows")
            compose.waitUntil("the plain file", 10_000) { centre(iconPixels(2)) == 0xffffffff.toInt() }
            Thread.sleep(1_500); assertEquals(0xffffffff.toInt(), centre(iconPixels(2)))
            compose.runOnUiThread { Appearance.mode = AppearanceMode.DARK }
            compose.waitUntil("the @dark file after the switch", 10_000) { centre(iconPixels(2)) == 0xffa855f7.toInt() }
        } finally { compose.runOnUiThread { Appearance.mode = before } }
    }
    @Test fun lateRowsLeaveTheMenuOnItsRowAndAMissingRowClosesIt() {
        open("late"); clearClipboard()
        // A tap just after a view opens or a menu closes is sometimes lost, so it is repeated.
        fun menu() = compose.waitUntil(10_000) { if (!shown("inline-menu")) compose.onNodeWithTag("extension-actions").performClick(); compose.waitForIdle(); shown("inline-menu") }
        inRow(0, hasContentDescription("Favourite")).onFirst().assertExists(); inRow(0, hasContentDescription("42, Votes")).onFirst().assertExists()
        key(KeyEvent.KEYCODE_DPAD_DOWN); key(KeyEvent.KEYCODE_E, KeyEvent.META_CTRL_ON); menu()
        compose.waitUntil(10_000) { root().nodes("List.Item").size == 4 }; compose.waitForIdle()
        compose.onNodeWithTag("extension-row-2").assertIsSelected()
        compose.onNodeWithTag("inline-menu-heading").assertTextEquals("Two")
        compose.onNodeWithTag("extension-action-0").performClick(); copied("late:Two")
        menu()
        // With the keyboard open the menu shows two rows, and the third exists only after scrolling.
        compose.onNode(hasScrollToNodeAction() and hasAnyAncestor(hasTestTag("inline-menu"))).performScrollToNode(hasTestTag("extension-action-2"))
        compose.onNodeWithTag("extension-action-2").performClick(); compose.waitForIdle(); menu()
        compose.waitUntil(10_000) { root().nodes("List.Item").size == 3 }; compose.waitForIdle()
        compose.onNodeWithTag("inline-menu").assertDoesNotExist()
        compose.onNodeWithTag("extension-row-2").assertIsSelected() // The next row takes the place, but nothing ran on it.
    }
    @Test fun nextPagesLoadWhileScrollingAndKeysKeepTheSelectionVisible() {
        open("rows")
        repeat(30) { key(KeyEvent.KEYCODE_DPAD_DOWN) }
        compose.waitUntil(10_000) { root().nodes("List.Item").size >= 43 }
        compose.waitUntil(5_000) { shown("extension-row-30") }
        compose.onNodeWithTag("extension-row-30").assertIsSelected().assertIsDisplayed()
        compose.waitForIdle(); val loaded = root().nodes("List.Item").size
        Thread.sleep(500); assertEquals("One request per page", loaded, root().nodes("List.Item").size)
        compose.onNodeWithTag("extension-list").performScrollToNode(hasTestTag("extension-row-${loaded - 1}"))
        compose.waitUntil(10_000) { root().nodes("List.Item").size > loaded }
    }
    @Test fun theDropdownFiltersAndItsStoredChoiceReturns() {
        open("rows")
        compose.onNodeWithTag("extension-list-filter").assertTextContains("Everything", substring = true).performClick()
        capture("list-dropdown")
        compose.onNodeWithTag("extension-list-filter-2").performClick()
        compose.waitUntil(5_000) { root().nodes("List.Section").size == 1 }
        compose.onNodeWithText("Person 01").assertIsDisplayed()
        compose.activityRule.scenario.onActivity { it.store.extensions.close(); it.store.dialog = null }; compose.waitForIdle()
        open("rows")
        compose.waitUntil(5_000) { root().nodes("List.Section").size == 1 }
        compose.onNodeWithTag("extension-list-filter").assertTextContains("People", substring = true)
    }
    @Test fun submenusShortcutsAndDatesRunTheirOwnActions() {
        open("rows"); clearClipboard()
        compose.onNodeWithTag("extension-actions").performClick()
        compose.waitUntil(5_000) { shown("inline-menu") }
        menuRow(2).assertTextContains("Set priority…").performClick(); compose.waitForIdle()
        compose.onNodeWithTag("inline-menu-heading").assertTextEquals("Set priority")
        menuRow(0).assertTextContains("High")
        compose.waitUntil("the red dot beside High", 5_000) {
            val row = menuRow(0).captureToImage().asAndroidBitmap()
            (0 until row.width / 4).any { row.getPixel(it, row.height / 2) == 0xffef4444.toInt() }
        }
        capture("action-submenu")
        key(KeyEvent.KEYCODE_ESCAPE)
        menuRow(0).assertTextContains("Copy name") // Back to the parent, not out of the menu.
        menuRow(2).performClick(); compose.waitForIdle()
        menuRow(1).performClick()
        compose.waitUntil(5_000) { inRow(0, hasText("Medium")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("inline-menu").assertDoesNotExist()
        key(KeyEvent.KEYCODE_L, KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON); copied("link:Built-in icon")
        clearClipboard(); key(KeyEvent.KEYCODE_ENTER, KeyEvent.META_CTRL_ON); copied("link:Built-in icon") // Ctrl+Enter is the second action.
        key(KeyEvent.KEYCODE_E, KeyEvent.META_CTRL_ON); menuRow(2).assertTextContains("Low").performClick()
        compose.waitUntil(5_000) { inRow(0, hasText("Low")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("extension-actions").performClick(); menuRow(3).performClick()
        compose.waitUntil(5_000) { shown("extension-date-dialog-action") }
        compose.onAllNodes(hasClickAction() and hasAnyAncestor(hasTestTag("extension-date-calendar-action")) and hasText("15", substring = true)).onFirst().performClick()
        compose.onNodeWithTag("extension-date-confirm-action").performClick()
        compose.waitUntil(5_000) { inRow(0, hasText(Year.now().toString())).fetchSemanticsNodes().isNotEmpty() }
        assertFalse(shown("extension-date-dialog-action"))
    }
    @Test fun gridSectionsKeepTheirOwnColumnsShapeAndFill() {
        open("cells")
        fun bounds(index: Int) = compose.onNodeWithTag("extension-grid-cell-$index").fetchSemanticsNode().boundsInRoot
        val wide = (1..4).takeWhile { shown("extension-grid-cell-$it") && kotlin.math.abs(bounds(it).top - bounds(0).top) < 2 }.size + 1
        val iconWidth = bounds(0).width
        compose.onNodeWithTag("extension-grid").performScrollToNode(hasTestTag("extension-grid-cell-11"))
        compose.waitUntil(10_000) { shown("extension-grid-image-10") && shown("extension-grid-image-11") }
        assertEquals("Columns are equally wide", bounds(10).width, bounds(11).width, 1.5f)
        assertEquals("Two columns share a row", bounds(10).top, bounds(11).top, 1f)
        assertTrue("$wide icon columns are narrower than two picture columns", wide > 2 && bounds(10).width > iconWidth * 1.4f)
        val filled = compose.onNodeWithTag("extension-grid-image-10", useUnmergedTree = true)
        assertEquals("A filled picture reaches its left edge", 0xff1e5096.toInt(), pixel(filled, .02f, .3f))
        capture("grid-sections")
        compose.onNodeWithTag("extension-grid").performScrollToNode(hasTestTag("extension-grid-cell-14"))
        compose.waitUntil(10_000) { shown("icon-image-16") }
        compose.onNodeWithTag("extension-grid-cell-14").assertExists()
        compose.onNodeWithText("File icons are unavailable on Android", useUnmergedTree = true).assertExists()
    }
    @Test fun picturesAnExtensionDrawsInItsDataFolderAreShownAndAnothersAreNot() {
        val other = File(instrumentation.targetContext.filesDir, "extension-data/other-fixture").apply { mkdirs() }
        try {
            File(other, "drawn.svg").writeText("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10"><rect width="10" height="10" fill="red"/></svg>""")
            open("drawn")
            compose.waitUntil(10_000) { shown("extension-grid-image-0") && shown("extension-grid-image-error-1") }
            // The picture and the small icon beside the title show the same file.
            fun pictures() = listOf("extension-grid-image-0", "extension-detail-image-content").map { pixel(compose.onNodeWithTag(it, useUnmergedTree = true)) }
            compose.waitUntil(10_000) { shown("extension-detail-image-content") }
            assertEquals(List(2) { 0xff1e5096.toInt() }, pictures())
            // The command draws it again under the same name and renders. Nothing else on screen changes the source.
            key(KeyEvent.KEYCODE_ENTER)
            compose.waitUntil(10_000) { compose.onAllNodesWithText("Drawn again: 1", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
            runCatching { compose.waitUntil(5_000) { pictures().all { it == 0xff96501e.toInt() } } }
            assertEquals(List(2) { 0xff96501e.toInt() }, pictures())
        } finally {
            other.deleteRecursively(); File(other.parentFile, "view-fixture").deleteRecursively()
        }
    }
    @Test fun aPictureDrawnAgainWithTheSameNameSizeAndTimeIsReadAgain() {
        val data = File(instrumentation.targetContext.cacheDir, "drawn-again").apply { mkdirs() }; val file = File(data, "drawn.svg")
        fun draw(color: String) {
            file.writeText("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10"><rect width="10" height="10" fill="$color"/></svg>""")
            assertTrue(file.setLastModified(1_700_000_000_000))
        }
        try {
            ExtensionDetailImages(directory, data).use { images ->
                fun color() = runBlocking { images.load(file.path, 64) }.getPixel(32, 32)
                draw("#1e5096"); assertEquals(0xff1e5096.toInt(), color())
                draw("#96501e"); assertEquals(0xff96501e.toInt(), color())
            }
        } finally { data.deleteRecursively() }
    }
    @Test fun gridPagesArriveByScrollingAndDownKeepsItsPlaceBetweenSections() {
        open("cells")
        repeat(10) { key(KeyEvent.KEYCODE_DPAD_RIGHT) }; clearClipboard(); key(KeyEvent.KEYCODE_ENTER); copied("cell:Filled")
        key(KeyEvent.KEYCODE_DPAD_DOWN); key(KeyEvent.KEYCODE_ENTER); copied("cell:Circle")
        val before = root().nodes("Grid.Item").size
        compose.onNodeWithTag("extension-grid").performScrollToNode(hasTestTag("extension-grid-cell-${before - 1}"))
        compose.waitUntil(10_000) { root().nodes("Grid.Item").size > before }
    }
    @Test fun formulasLinkTitlesAndMetadataIconsAreReadable() {
        open("page")
        compose.waitUntil(10_000) { shown("extension-markdown-formula") }
        compose.onNodeWithText("The area is A = π r²", substring = true).assertExists()
        compose.onNodeWithTag("extension-markdown-formula").assertTextEquals("x = (−b ± √(b² − 4ac))/(2a)")
        compose.onNodeWithText("It costs $5 and $6.", substring = true).assertExists()
        compose.onNodeWithTag("extension-markdown-formula-source").assertTextContains("pmatrix", substring = true)
        compose.onNodeWithTag("extension-link-title").assertTextEquals("reference link: Circle geometry, chapter 2")
        try { compose.waitUntil(10_000) { shown("icon-check-circle-16") && shown("icon-compass-16") } } catch (error: Throwable) {
            File(instrumentation.targetContext.filesDir, "fail.txt").writeText(compose.onRoot(useUnmergedTree = true).printToString() + "\n" + root().toString(1))
            androidx.test.uiautomator.UiDevice.getInstance(instrumentation).takeScreenshot(File(instrumentation.targetContext.filesDir, "fail.png")); throw error }
        compose.onNodeWithText("Ink").assertExists()
        capture("detail-math-meta")
    }
    @Test fun onceOneIconIsReadEveryOtherIsReadyWithoutWaiting() {
        runBlocking { assertNotNull(ExtensionIcons.load(instrumentation.targetContext, "compass-16")) }
        assertNotNull(ExtensionIcons.cached("airplane-16"))
        assertNull(ExtensionIcons.cached("not-an-icon-16"))
    }
    @Test fun formDescriptionLinkAndCtrlEnterWork() {
        open("fields"); clearClipboard()
        compose.onNodeWithText("About").assertIsDisplayed(); compose.onNodeWithTag("extension-form-link").assertIsDisplayed()
        capture("form-link")
        compose.onNodeWithTag("extension-choice-city").performClick(); compose.onNodeWithText("Osaka").performClick(); compose.waitForIdle()
        compose.onNodeWithTag("extension-field-name").performClick()
        key(KeyEvent.KEYCODE_ENTER, KeyEvent.META_CTRL_ON); copied("saved:Sari:osaka")
        compose.waitForIdle(); Thread.sleep(300)
        assertEquals("Releasing the keys leaves the form open", "Form", activeRoot(catalog.runtimeTree)?.optString("type"))
    }
    @Test fun aViewWithNoNativeCounterpartSaysSo() {
        open("tray")
        compose.onNodeWithTag("extension-unsupported-view").assertTextEquals("Droidcast cannot show this command’s MenuBarExtra view.")
        capture("unsupported-view")
    }
    /** Android's own JSON reads a null as the word "null", which the JVM tests cannot show. */
    @Test fun textAnExtensionSetsToNullIsMissingRatherThanTheWordNull() {
        assertEquals("7", rowAccessories(JSONObject("""{"props":{"accessories":[{"text":"7","tooltip":null}]}}""")).single().description)
        val section = gridSections(JSONObject("""{"type":"Grid","props":{},"children":[{"id":1,"type":"Grid.Section","props":{"title":null,"subtitle":null},
            "children":[{"id":2,"type":"Grid.Item","props":{"title":null,"subtitle":null}}]}]}"""), "").single()
        assertEquals(listOf("", "", "", ""), listOf(section.title, section.subtitle, section.items.single().title, section.items.single().subtitle))
    }
}
