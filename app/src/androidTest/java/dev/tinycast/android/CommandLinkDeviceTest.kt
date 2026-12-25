package dev.tinycast.android

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.UiDevice
import dev.tinycast.android.extensions.StoreExtension
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Links are sent by the shell user, which Droidcast sees the way it sees any other app. */
@RunWith(AndroidJUnit4::class)
class CommandLinkDeviceTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val device get() = UiDevice.getInstance(instrumentation)
    private val owned = "Link test"
    private val extensionId = "link-test-extension"
    private val extensionFiles get() = File(context.filesDir, "extensions/$extensionId")

    private fun <T> main(block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        var value: T? = null; instrumentation.runOnMainSync { value = block() }; @Suppress("UNCHECKED_CAST") return value as T
    }
    private fun activity(): MainActivity? = main {
        ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).filterIsInstance<MainActivity>().singleOrNull { !it.isFinishing }
    }
    private val store get() = activity()!!.store
    private fun shell(command: String) = device.executeShellCommand(command)
    private fun send(link: String) { shell("am start -W -a android.intent.action.VIEW -d $link") }
    private fun await(what: String, condition: () -> Boolean) = try { compose.waitUntil(20_000, condition) } catch (e: ComposeTimeoutException) { throw AssertionError(what, e) }
    /** False too while one activity makes way for the next, when there is no screen to look at. */
    private fun shown(tag: String) = runCatching { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)
    private fun ready() = await("palette ready") { activity()?.let { !it.store.loading && it.hasWindowFocus() } == true }
    private fun open() { context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); ready() }
    private fun question(title: String) {
        await("question for $title") { shown("link-once") }
        compose.onNodeWithTag("link-title").assertTextEquals(title)
    }
    private fun answer(tag: String) {
        await("$tag enabled") { runCatching { compose.onNodeWithTag(tag).assertIsEnabled() }.isSuccess }
        compose.onNodeWithTag(tag).performClick(); compose.waitForIdle()
    }
    private fun clipboard(text: String) = main { context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("test", text)) }
    private fun copied() = main { context.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString() }
    private fun url(id: String) = CommandLink.url(id)!!
    private fun messageIs(text: String) = await(text) { activity()?.store?.message == text }

    @Before fun reset() { clean(); open() }
    @After fun clean() {
        open()
        val store = store
        main {
            store.reset(); store.commandLinks.clear()
            store.commandLinks.allowed.keys.forEach(store.commandLinks::remove)
            (store.notes + store.links + store.snippets).filter { it.title.startsWith(owned) }.forEach { store.delete(it.id) }
        }
        finish()
        extensionFiles.deleteRecursively()
    }
    private fun finish() { activity()?.let { main { it.finish() } }; await("palette closed") { activity() == null } }

    @Test fun anOutsideLinkAsksEveryTimeAndCancelRunsNothing() {
        finish()
        send("droidcast://command/calculator") // Starts a new palette, whose commands are still loading.
        question("Calculator")
        assertEquals("", store.query)
        answer("link-once")
        assertEquals("= ", store.query)
        send("droidcast://command/calculator")
        question("Calculator")
        assertEquals("", store.query)
        answer("link-cancel")
        await("back to the sender") { activity() == null }
    }

    @Test fun alwaysAllowCoversOneCommandUntilItChangesOrIsRemoved() {
        val id = main { store.save("snippets", "$owned snippet", "First") }
        clipboard("untouched")
        send(url(id)); question("$owned snippet"); assertEquals("untouched", copied())
        // A title can say anything, so the question shows the text that would replace the clipboard.
        compose.onNodeWithTag("link-detail").assertTextContains("First", substring = true)
        answer("link-always"); assertEquals("First", copied())
        assertFalse(BackupCodec.encode(store.backupSnapshot(), BackupCategory.entries.toSet()).contains(CommandLinks.KEY))

        clipboard("untouched")
        send(url(id)); await("ran without asking") { copied() == "First" }
        assertFalse(shown("link-once"))

        main { store.save("snippets", "$owned snippet", "Second", id = id) }
        clipboard("untouched")
        send(url(id)); question("$owned snippet"); assertEquals("untouched", copied())
        answer("link-always"); assertEquals("Second", copied())

        main { store.delete(id) }
        clipboard("untouched")
        send(url(id)); messageIs(CommandLinkPolicy.UNAVAILABLE)
        assertFalse(shown("link-once")); assertEquals("untouched", copied())
    }

    @Test fun textIsShownPlainlyThenStartsANoteThatSavesItself() {
        main { store.commandLinks.clear() }
        val text = "pay \u202Ecod.exe\nsecond line"
        send("${url("new-note")}?fallbackText=${Uri.encode(text)}")
        question("Create a note")
        compose.onNodeWithTag("link-always").assertDoesNotExist()
        compose.onNodeWithTag("link-value-Text").assertTextEquals("pay [U+202E]cod.exe\nsecond line")
        compose.onNodeWithText("which saves itself", substring = true).assertExists()
        main { store.notes.filter { it.body == text }.forEach { store.delete(it.id) } }
        answer("link-once")
        assertEquals(text, main { activity()!!.noteText() })
        await("the note saved itself") { store.notes.any { it.body == text } }
        main { store.notes.filter { it.body == text }.forEach { store.delete(it.id) } }
    }

    @Test fun enterAndEscapeCancelAndASearchLinkFillsTheSearch() {
        for (key in listOf(android.view.KeyEvent.KEYCODE_ENTER, android.view.KeyEvent.KEYCODE_ESCAPE)) {
            // Buttons take no focus while the screen is being touched. A key press ends that.
            device.pressKeyCode(android.view.KeyEvent.KEYCODE_DPAD_DOWN)
            send("droidcast://search?fallbackText=zebra"); question("Search Droidcast")
            await("Cancel has the focus") { runCatching { compose.onNodeWithTag("link-cancel").assertIsFocused() }.isSuccess }
            device.pressKeyCode(key)
            await("back to the sender") { activity() == null }
        }
        send("droidcast://search?fallbackText=zebra"); question("Search Droidcast"); assertEquals("", store.query)
        answer("link-once")
        assertEquals("zebra", store.query)
    }

    @Test fun aNewQuicklinkAndANewSnippetStartWithTheLinksText() {
        for ((id, title, text) in listOf(Triple("new-link", "Create a quicklink", "https://example.com/a"), Triple("new-snippet", "Create a snippet", "Hello there"))) {
            send("${url(id)}?fallbackText=${Uri.encode(text)}"); question(title); answer("link-once")
            compose.onNodeWithTag("editor-body").assertTextContains(text)
            compose.onNodeWithTag("editor-title").performTextReplacement("$owned $id")
            compose.onNodeWithTag("save-editor").performScrollTo().performClick(); compose.waitForIdle()
        }
        assertEquals("https://example.com/a", store.links.single { it.title == "$owned new-link" }.body)
        assertEquals("Hello there", store.snippets.single { it.title == "$owned new-snippet" }.body)
        assertTrue((store.links + store.snippets).all { CommandLink.url(it.id) != null })
    }

    @Test fun textFillsAQuicklinkAndASnippetButOpensAndCopiesNothing() {
        val (link, snippet) = main {
            store.save("links", "$owned search", "https://example.com/?q={query}") to
                store.save("snippets", "$owned reply", "Hi {argument name=\"Who\"}, {argument name=\"Tone\" options=\"warm, brief\"} {clipboard}")
        }
        clipboard("untouched")
        send("${url(link)}?fallbackText=a%26b"); question("$owned search"); answer("link-once")
        compose.onNodeWithTag("snippet-preview-text").assertTextEquals("https://example.com/?q=a%26b")
        // Every field has a default, so a tap opens this one at once. A link's text must not.
        val ready = main { store.save("links", "$owned ready", "https://example.com/?q={argument name=\"q\" default=\"x\"}&c={clipboard}") }
        // Without text too, or a page could send the clipboard to that address whenever it likes.
        send(url(ready)); question("$owned ready")
        compose.onNodeWithTag("link-always").assertDoesNotExist(); answer("link-cancel"); open()
        send("${url(ready)}?fallbackText=mine"); question("$owned ready")
        compose.onNodeWithTag("link-always").assertDoesNotExist()
        answer("link-once")
        compose.onNodeWithTag("snippet-preview-text").assertTextEquals("https://example.com/?q=mine&c=untouched")
        send("${url(snippet)}?arguments=${Uri.encode("""{"Who":"Sari","Tone":"brief"}""")}")
        question("$owned reply"); answer("link-once")
        compose.onNodeWithTag("snippet-preview-text").assertTextEquals("Hi Sari, brief untouched")
        assertEquals("untouched", copied())
        send("${url(snippet)}?arguments=${Uri.encode("""{"Who":"Sari","Tone":"rude"}""")}")
        messageIs(CommandLinkPolicy.NO_INPUT)
        assertFalse(shown("link-once"))
    }

    @Test fun aCustomCommandLinkShowsWhatItDoesAndAlwaysAsks() {
        val long = "Hello there. ".repeat(20)
        val item = main {
            store.custom.save(CustomDraft(title = "$owned send", spec = CustomSpec(CustomAction.SEND, "com.example.missing", text = "${long}Rent is due")))
        }
        try {
            send(url(item.id)); question("$owned send")
            compose.onNodeWithTag("link-detail").assertTextContains("com.example.missing", substring = true).assertTextContains("Rent is due", substring = true)
            compose.onNodeWithTag("link-always").assertDoesNotExist()
            // Edited while the question was open, so the answer was about something else.
            main { store.custom.save(CustomDraft(id = item.id, title = "$owned send", spec = CustomSpec(CustomAction.SEND, "com.example.missing", text = "${long}Changed"))) }
            answer("link-once")
            messageIs(CommandLinkPolicy.CHANGED)
        } finally { main { store.custom.remove(item.id) } }
    }

    @Test fun aSecondLinkNeitherReplacesTheQuestionNorDiscardsAnOpenForm() {
        main { store.editing = null; store.dialog = "snippet" }
        compose.waitForIdle()
        compose.onNodeWithTag("editor-body").performTextReplacement("my draft")
        send("droidcast://command/calculator"); question("Calculator")
        compose.onNodeWithText("This closes the form you have open. Anything typed there is lost.").assertExists()
        send("droidcast://command/emoji"); send("droidcast://nonsense")
        await("told about it") { compose.onAllNodesWithText("Another link was ignored while this was open.").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("link-title").assertTextEquals("Calculator")
        answer("link-cancel")
        compose.onNodeWithTag("editor-body").assertTextContains("my draft")
    }

    @Test fun aLinkOverAnOpenNoteLosesNothingTyped() {
        main { store.editing = null; store.dialog = "note" }
        compose.waitForIdle()
        compose.onNodeWithTag("editor-title").performTextReplacement("$owned open note")
        main { activity()!!.noteField().setText("typed just now") }
        send("droidcast://command/calculator"); question("Calculator")
        compose.onNodeWithText("Anything typed there is lost.", substring = true).assertDoesNotExist()
        answer("link-once")
        await("the open note is saved") { store.notes.any { it.title == "$owned open note" && it.body == "typed just now" } }
        // The next link's text starts a note of its own.
        send("${url("new-note")}?fallbackText=second"); question("Create a note"); answer("link-once")
        assertEquals("second", main { activity()!!.noteText() })
        await("both are saved") { store.notes.any { it.body == "second" } && store.notes.any { it.body == "typed just now" } }
        assertTrue(store.notes.toString(), store.notes.all { CommandLink.url(it.id) != null })
        main { store.notes.filter { it.body == "second" }.forEach { store.delete(it.id) } }
    }

    @Test fun theQuestionSurvivesRecreationAndAnAnsweredLinkDoesNotRunAgain() {
        send("droidcast://command/calculator"); question("Calculator")
        main { activity()!! }.let { main { it.recreate() } }; ready()
        question("Calculator"); answer("link-once")
        main { store.search("something else") }
        main { activity()!! }.let { main { it.recreate() } }; ready()
        assertEquals("something else", store.query)
        assertFalse(shown("link-once"))
    }

    @Test fun hostileLinksAreRefusedByTheRealJsonParserToo() {
        listOf("droidcast://command/web", "droidcast://files/1", "droidcast://search?fallbackText=%FF", "droidcast://search?confirm=1", "droidcast://system:80/wifi",
            "droidcast://search?fallbackText=" + "a".repeat(CommandLink.MAX_TEXT + 1)).forEach { link ->
            main { store.message = null }
            send(link); messageIs(CommandLinkPolicy.INVALID)
            assertFalse(link.take(60), shown("link-once"))
        }
        fun arguments(json: String) = CommandLink.parse("droidcast://ext/a/b?arguments=${Uri.encode(json)}")
        assertEquals(mapOf("a" to "b}", "n" to "1"), arguments("""{"a":"b}","n":1}""")!!.arguments)
        listOf("[".repeat(8000), "{\"a\":".repeat(1500), "{\"a\":{}}", "{\"a\":\"b\"} x", "{'a':'b'}", "{\"a\":\"b\"}//", "{\"a\":\"\\u0000\"}", "nul").forEach {
            assertNull(it.take(40), arguments(it))
        }
    }

    @Test fun onlyDroidcastCanSendAHomeScreenTap() {
        val id = main { store.save("snippets", "$owned pinned", "Pinned text") }
        clipboard("untouched")
        val direct = shell("am start -W -n ${context.packageName}/dev.tinycast.android.PinnedCommandActivity -a ${PinnedCommands.ACTION} --es ${PinnedCommands.COMMAND} $id")
        val forged = "am start -W -n ${context.packageName}/dev.tinycast.android.MainActivity -a ${PinnedCommands.ACTION} --es ${PinnedCommands.COMMAND} $id --es dev.droidcast.pinned_token guess"
        shell(forged)
        messageIs(CommandLinkPolicy.EXPIRED)
        send("droidcast://command/calculator"); question("Calculator")
        shell(forged)
        await("forged tap ignored") { store.commandLinks.question?.ignored == 1 }
        question("Calculator"); answer("link-cancel")
        await("palette closed") { activity() == null }; open() // Android lets only a focused app read the clipboard.
        assertEquals("untouched", copied())
        assertFalse(direct, direct.contains("Status: ok"))

        PinnedCommands.open(context, id)
        await("own shortcut ran") { copied() == "Pinned text" }
        assertFalse(shown("link-once"))
        assertTrue("a tap is not a grant", store.commandLinks.allowed.isEmpty())
        main { store.delete(id) }
        PinnedCommands.open(context, id)
        messageIs(CommandLinkPolicy.UNAVAILABLE)
    }

    @Test fun anExtensionCommandFillsItsArgumentsAndWaitsForRun() {
        finish()
        fun argument(name: String, type: String) = JSONObject().put("name", name).put("type", type)
        val command = JSONObject().put("name", "greet").put("title", "$owned greet").put("mode", "view")
            .put("arguments", JSONArray(listOf(argument("who", "text"), argument("token", "password"))))
        extensionFiles.mkdirs()
        File(extensionFiles, "package.json").writeText(JSONObject().put("name", "link-test").put("title", owned).put("commands", JSONArray(listOf(command))).toString())
        File(extensionFiles, "greet.js").writeText("module.exports.default = () => null")
        File(extensionFiles, ".tinycast-store.json").writeText(StoreExtension(extensionId, "link-test", owned, "", "Droidcast tests", "test", "", "", "", 1).json().toString())
        val link = url("ext:$extensionId/greet")
        send("$link?arguments=${Uri.encode("""{"token":"x"}""")}")
        messageIs(CommandLinkPolicy.NO_INPUT)
        send("$link?fallbackText=Sari"); question("$owned greet")
        answer("link-once")
        compose.onNodeWithTag("argument-who").assertTextContains("Sari")
        assertEquals("extension-setup", store.dialog)
    }

    @Test fun copyLinkGivesTheRowsLinkAndSettingsRemovesAnAllowedOne() {
        main { store.actionCommand = store.command("calculator"); store.dialog = "actions" }
        compose.waitForIdle()
        await("Copy link tapped") { // The menu shrinks while the keyboard arrives, which can scroll the row away again.
            runCatching {
                compose.onNodeWithTag("inline-menu-choices").performScrollToNode(hasTestTag("action-Copy link"))
                compose.onNodeWithTag("action-Copy link").performClick()
            }.isSuccess
        }
        compose.waitForIdle()
        val link = copied()
        assertEquals("droidcast://command/calculator", link)
        send(link); question("Calculator"); answer("link-always")
        assertEquals(setOf("calculator"), store.commandLinks.allowed.keys)

        context.startActivity(Intent(context, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        await("settings") { shown("settings-link-remove-calculator") }
        compose.onNodeWithTag("settings-link-remove-calculator").performScrollTo().performClick()
        compose.onNodeWithTag("settings-links-summary").assertTextContains("None yet", substring = true)
        send(link); question("Calculator")
        assertTrue(context.getSharedPreferences("palette", Context.MODE_PRIVATE).getString(CommandLinks.KEY, "")!!.length <= 2)
    }
}
