package dev.tinycast.android

import android.app.Activity
import android.app.Instrumentation
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.view.KeyEvent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class QuicklinkDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val store get() = compose.activity.store
    private var original = emptyMap<String, Any?>()
    private val opened = mutableListOf<Intent>()
    private val monitor = object : Instrumentation.ActivityMonitor() {
        override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
            // An unhandled scheme goes on to Android, which reports the missing app itself.
            if (intent.action != Intent.ACTION_VIEW || intent.scheme == "dc-nothing") return null
            opened += Intent(intent)
            return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
        }
    }

    @Before fun prepare() {
        original = context.getSharedPreferences("palette", Context.MODE_PRIVATE).all.toMap()
        compose.runOnUiThread { store.reset() }
        compose.waitForIdle()
        instrumentation.addMonitor(monitor)
    }
    @After fun restore() {
        instrumentation.removeMonitor(monitor)
        restorePalettePreferences(context, original)
    }
    private fun add(title: String, link: String, alias: String = ""): String {
        val id = compose.runOnUiThread { store.save("links", title, link, alias) }
        compose.waitForIdle()
        return id
    }
    private fun search(text: String) { compose.onNodeWithTag("search").performTextReplacement(text); compose.waitForIdle() }
    private fun open(id: String) { compose.onNodeWithTag("result-$id").performClick(); compose.waitForIdle() }
    private fun awaitOpened(): Intent {
        compose.waitUntil(5000) { compose.activityRule.scenario.state == Lifecycle.State.DESTROYED }
        return opened.single()
    }

    @Test fun createdWithNamedArgumentsThenFilledInAndOpenedEncoded() {
        search("Create a quicklink"); open("new-link")
        compose.onNodeWithTag("editor-title").performTextReplacement("Quicklink repo search")
        compose.onNodeWithTag("editor-body").performTextReplacement("javascript:alert(1)")
        compose.onNodeWithTag("save-editor").performClick()
        compose.onNodeWithText("Droidcast does not open javascript: links").assertIsDisplayed()
        compose.onNodeWithTag("editor-body").performTextReplacement("https://example.invalid/?q=&type={argument name=\"Type\" options=\"issues, code\"}")
        compose.onNodeWithTag("editor-body").performTextInputSelection(androidx.compose.ui.text.TextRange("https://example.invalid/?q=".length))
        compose.onNodeWithTag("snippet-insert").performClick()
        compose.onNodeWithTag("placeholder-Cursor position").assertDoesNotExist()
        compose.onNodeWithTag("placeholder-Another snippet").assertDoesNotExist()
        compose.onNodeWithTag("placeholder-Argument").performClick()
        compose.onNodeWithTag("save-editor").performClick(); compose.waitForIdle()
        val link = store.links.first { it.title == "Quicklink repo search" }
        assertEquals("https://example.invalid/?q={argument name=\"Name\"}&type={argument name=\"Type\" options=\"issues, code\"}", link.body)

        search("Quicklink repo search"); open(link.id)
        assertTrue(opened.isEmpty())
        compose.onNodeWithTag("quicklink-argument-Name").assertIsFocused().performTextReplacement("a b&c {date}")
        compose.onNodeWithTag("quicklink-argument-Type").performScrollTo().performClick()
        compose.onNodeWithTag("quicklink-option-code").performClick(); compose.waitForIdle()
        compose.activityRule.scenario.recreate(); compose.waitForIdle()
        compose.onNodeWithTag("quicklink-argument-Name").assertTextContains("a b&c {date}")
        val current = store
        open(link.id)
        assertEquals("https://example.invalid/?q=a%20b%26c%20%7Bdate%7D&type=code", awaitOpened().dataString)
        assertEquals(1, current.usage[link.id])
    }

    @Test fun selectedTextUsesTheFillInScreenAndItsPreview() {
        val id = add("Quicklink selection", "https://example.invalid/{argument name=\"Kind\"}?q={selection}")
        search("Quicklink selection"); open(id)
        compose.onNodeWithTag("snippet-copy").assertIsNotEnabled()
        compose.onNodeWithTag("snippet-argument-Kind").performTextReplacement("a/b")
        compose.onNodeWithTag("snippet-selection").performScrollTo().performTextReplacement("x&y")
        val expected = "https://example.invalid/a%2Fb?q=x%26y"
        compose.onNodeWithTag("snippet-preview-text").assertTextEquals(expected)
        compose.activityRule.scenario.recreate(); compose.waitForIdle()
        compose.onNodeWithTag("snippet-preview-text").assertTextEquals(expected)
        UiDevice.getInstance(instrumentation).pressKeyCode(KeyEvent.KEYCODE_ENTER, KeyEvent.META_CTRL_ON)
        assertEquals(expected, awaitOpened().dataString)
    }

    @Test fun aliasTextFillsTheFirstFieldAndOpensAtOnce() {
        add("Quicklink alias", "https://example.invalid/{argument name=\"Kind\" default=\"all\"}?q={argument name=\"Words\" | uppercase}", "qltest")
        search("qltest café & 日本")
        assertEquals("Quicklink alias", store.results().first().title)
        // This link is no search, so TalkBack must not call it one.
        assertEquals("café & 日本", store.results().first().subtitle)
        open(store.results().first().id)
        assertEquals("https://example.invalid/all?q=CAF%C3%89%20%26%20%E6%97%A5%E6%9C%AC", awaitOpened().dataString)
    }

    @Test fun theFillInScreenStartsAtTheFieldThatStillNeedsAValue() {
        fun starts(link: String, typed: String?, at: String) {
            val item = SavedItem("links:probe", "Quicklink focus", link)
            compose.runOnUiThread { store.snippetSession = SnippetSession(item, emptyList(), SnippetSession.capture(compose.activity, emptyList()), link = true, typed = typed); store.dialog = "snippet-fill" }
            compose.waitUntil(5000) { compose.onAllNodes(hasTestTag("snippet-argument-$at") and isFocused()).fetchSemanticsNodes().isNotEmpty() }
            // Filling it in keeps the focus there.
            compose.onNodeWithTag("snippet-argument-$at").performTextReplacement("typed"); compose.waitForIdle()
            compose.onNodeWithTag("snippet-argument-$at").assertIsFocused()
            compose.runOnUiThread { store.dialog = null; store.snippetSession = null }; compose.waitForIdle()
        }
        starts("https://example.invalid/{argument name=\"A\"}/{argument name=\"B\"}", "one", "B")
        starts("https://example.invalid/{argument name=\"Kind\" default=\"all\"}/{argument name=\"Words\"}", null, "Words")
        starts("https://example.invalid/{argument name=\"Kind\" default=\"all\"}", null, "Kind")
    }

    @Test fun clipboardLinkOpensAtOnceWithoutAskingForAnything() {
        val id = add("Quicklink clipboard", "https://example.invalid/?q={clipboard | trim}")
        compose.runOnUiThread { compose.activity.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("test", " x#y ")) }
        search("Quicklink clipboard"); open(id)
        assertEquals("https://example.invalid/?q=x%23y", awaitOpened().dataString)
    }

    @Test fun anEmptyClipboardIsNamedWhenItBreaksTheLink() {
        fun clipboard(text: String) = compose.runOnUiThread { compose.activity.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("test", text)) }
        val id = add("Quicklink call", "tel:{clipboard}")
        clipboard("")
        search("Quicklink call"); open(id)
        compose.onNodeWithTag("snippet-error").assertIsDisplayed()
        compose.onNodeWithTag("snippet-error-clipboard").assertIsDisplayed()
        compose.onNodeWithTag("snippet-copy").assertIsNotEnabled()
        assertTrue(opened.isEmpty())
        compose.runOnUiThread { store.dialog = null; store.snippetSession = null }; compose.waitForIdle()
        clipboard("5551234")
        open(id)
        assertEquals("tel:5551234", awaitOpened().dataString)
    }

    @Test fun theKeyboardsDoneKeyOpensTheFilledInLink() {
        val id = add("Quicklink done", "https://example.invalid/{argument name=\"Kind\"}?q={selection}")
        search("Quicklink done"); open(id)
        compose.onNodeWithTag("snippet-argument-Kind").performImeAction(); compose.waitForIdle()
        assertTrue("Nothing opens while a field is empty", opened.isEmpty())
        compose.onNodeWithTag("snippet-selection").performScrollTo().performTextReplacement("words")
        compose.onNodeWithTag("snippet-argument-Kind").performScrollTo().performTextReplacement("a b")
        compose.onNodeWithTag("snippet-argument-Kind").performImeAction()
        assertEquals("https://example.invalid/a%20b?q=words", awaitOpened().dataString)
    }

    @Test fun appLinkCarriesOnlyTheViewActionAndPackage() {
        val id = add("Quicklink scan", "intent://scan/{argument name=\"Code\"}#Intent;scheme=ZXing;package=com.example.scan;end")
        search("Quicklink scan"); open(id)
        compose.onNodeWithTag("quicklink-argument-Code").performTextReplacement("1;component=a/.B")
        compose.onNodeWithTag("quicklink-argument-Code").performImeAction()
        val intent = awaitOpened()
        assertEquals("zxing://scan/1%3Bcomponent%3Da%2F.B", intent.dataString)
        assertEquals("com.example.scan", intent.`package`)
        assertEquals(setOf(Intent.CATEGORY_BROWSABLE), intent.categories)
        assertNull(intent.component); assertNull(intent.selector); assertNull(intent.extras); assertNull(intent.clipData)
        assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK, intent.flags)
    }

    @Test fun missingAppIsExplainedAndTheTypedValueIsKept() {
        val id = add("Quicklink missing", "dc-nothing://open/{query}")
        search("Quicklink missing"); open(id)
        compose.onNodeWithTag("quicklink-argument-Argument").assertContentDescriptionEquals("Search terms, required").performTextReplacement("keep me")
        compose.onNodeWithTag("quicklink-argument-Argument").performImeAction()
        compose.onNodeWithText("No app on this device accepts dc-nothing: links.").assertIsDisplayed()
        compose.onNodeWithTag("quicklink-argument-Argument").assertTextContains("keep me")
        assertEquals(0, store.usage[id] ?: 0)
        assertNull(store.dialog); assertNull(store.snippetSession)
    }

    @Test fun aLatePressOpensNothingOnceAnotherQuicklinkIsOpen() {
        // The other fields sit beside the search; a selection still has the fill-in screen.
        val first = add("Quicklink first", "https://example.invalid/first/{selection}"); val second = add("Quicklink second", "https://example.invalid/second/{selection}")
        search("Quicklink first"); open(first)
        compose.onNodeWithTag("snippet-selection").performTextReplacement("words")
        val press = compose.onNodeWithTag("snippet-copy").assertIsEnabled().fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.OnClick].action!!
        compose.runOnUiThread { compose.activity.execute(store.command(second)!!); press() }
        compose.waitForIdle()
        assertTrue(opened.isEmpty()); assertEquals(0, store.usage[first] ?: 0); assertEquals(0, store.usage[second] ?: 0)
        compose.onNodeWithText("Quicklink second").assertExists()
        compose.onNodeWithTag("snippet-selection").performTextReplacement("words")
        compose.onNodeWithTag("snippet-copy").performClick()
        assertEquals("https://example.invalid/second/words", awaitOpened().dataString)
    }

    @Test fun aLinkTooLongToOpenIsNotSaved() {
        search("Create a quicklink"); open("new-link")
        compose.onNodeWithTag("editor-title").performTextReplacement("Quicklink long")
        compose.onNodeWithTag("editor-body").performTextReplacement("https://example.invalid/" + "a".repeat(LinkTarget.MAX_LENGTH))
        compose.onNodeWithTag("save-editor").performClick()
        compose.onNodeWithText(LinkTarget.TOO_LONG).assertIsDisplayed()
        assertTrue(store.links.none { it.title == "Quicklink long" })
    }

    @Test fun storedUnsafeLinkIsStillRefusedWhenOpened() {
        context.getSharedPreferences("palette", Context.MODE_PRIVATE).edit()
            .putString("links", """[{"id":"links:unsafe","title":"Quicklink unsafe","body":"file:///sdcard/x","alias":""}]""").commit()
        compose.waitUntil(5000) { store.links.any { it.id == "links:unsafe" } }
        search("Quicklink unsafe"); open("links:unsafe")
        compose.onNodeWithTag("snippet-error").assertTextEquals("Droidcast does not open file: links")
        compose.onNodeWithTag("snippet-copy").assertIsNotEnabled()
        assertTrue(opened.isEmpty())
    }

    @Test fun backupAcceptsNewLinksOldBackupsAndNothingUnsafe() {
        val links = listOf("https://example.com?q={query}", "mailto:{argument name=\"To\"}?subject={date}", "tel:5551234", "geo:0,0?q={clipboard}",
            "intent://x#Intent;scheme=zxing;package=com.example.scan;end").mapIndexed { index, link -> SavedItem("links:n$index", "Link $index", link) }
        val encoded = BackupCodec.encode(BackupData(links = links), setOf(BackupCategory.LINKS))
        assertEquals("Older versions can still read plain web links", 1, JSONObject(encoded).getInt("version"))
        assertEquals(links, BackupCodec.decode(encoded).data.links)
        val old = """{"format":"dev.droidcast.backup","version":1,"categories":{"LINKS":[{"id":"links:old","title":"Old","body":"http://例え.テスト/a b?q={query}","alias":"old"}]}}"""
        assertEquals(SavedItem("links:old", "Old", "http://例え.テスト/a b?q={query}", "old"), BackupCodec.decode(old).data.links.single())
        // Saved before the editor had a limit. It can't open, but it must not stop the whole backup either.
        val long = listOf(SavedItem("links:long", "Long", "https://example.com/" + "a".repeat(LinkTarget.MAX_LENGTH)))
        assertEquals(long, BackupCodec.decode(BackupCodec.encode(BackupData(links = long), setOf(BackupCategory.LINKS))).data.links)
        for (unsafe in listOf("javascript:alert(1)", "file:///sdcard/x", "content://a/b", "data:text/html,x", "intent://x#Intent;scheme=zxing;component=a.b/.C;end",
            "intent://x#Intent;scheme=file;end", "{clipboard | raw}", "https://")) {
            val root = JSONObject(encoded)
            root.getJSONObject("categories").getJSONArray("LINKS").getJSONObject(0).put("body", unsafe)
            assertThrows(unsafe, IllegalArgumentException::class.java) { BackupCodec.decode(root.toString()) }
        }
    }
}
