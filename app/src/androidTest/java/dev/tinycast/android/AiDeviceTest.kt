package dev.tinycast.android

import android.app.Activity
import android.content.ClipboardManager
import android.content.Intent
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Drives the real screens and network client against a mock server inside this test. No provider is contacted. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class AiDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val store get() = compose.activity.store
    private val ai get() = store.ai
    private val key = "mock-key-7f3a9c"
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val requests = LinkedBlockingQueue<String>()
    private val replies = LinkedBlockingQueue<(OutputStream) -> Unit>()
    @Volatile private var beforeModels: () -> Unit = {}

    @Before fun start() {
        clean()
        thread(isDaemon = true) { while (!server.isClosed) runCatching { val socket = server.accept(); thread(isDaemon = true) { runCatching { socket.use {
            val input = it.getInputStream().bufferedReader(Charsets.ISO_8859_1) // one character per byte
            val head = generateSequence(input::readLine).takeWhile(String::isNotEmpty).toList()
            val length = head.firstOrNull { line -> line.startsWith("Content-Length", true) }?.substringAfter(':')?.trim()?.toInt() ?: 0
            val body = CharArray(length); var read = 0
            while (read < length) read += input.read(body, read, length - read)
            val text = String(String(body).toByteArray(Charsets.ISO_8859_1))
            if (asksForATitle(text)) return@use
            requests += head.joinToString("\n") + "\n\n" + text
            val out = it.getOutputStream()
            if (head[0].startsWith("GET")) { beforeModels(); out.head("application/json", body = """{"data":[{"id":"mock-chat"},{"id":"mock-other"}]}""") } else replies.take()(out)
        } } } } }
    }
    @After fun stop() { clean(); server.close() }
    private fun clean() {
        compose.runOnUiThread { store.reset(); ai.draft = ""; ai.deleteAll(); runBlocking { ai.remove() } }
        compose.waitForIdle()
    }

    private fun OutputStream.head(type: String = "text/event-stream", status: String = "200 OK", body: String = "") {
        write("HTTP/1.1 $status\r\nContent-Type: $type\r\nConnection: close\r\n\r\n$body".toByteArray()); flush()
    }
    private fun OutputStream.say(text: String) { write("data: ${JSONObject().put("choices", org.json.JSONArray().put(JSONObject().put("delta", JSONObject().put("content", text))))}\n\n".toByteArray()); flush() }
    private fun OutputStream.end() { write("data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n".toByteArray()); flush() }
    private fun answer(text: String) { replies += { out -> out.head(); out.say(text); out.end() } }

    private fun setUp() {
        compose.runOnUiThread { runBlocking {
            ai.configure(AiProvider.CUSTOM, AiEndpoint.parse(AiFormat.OPENAI, "http://127.0.0.1:${server.localPort}/v1", true), key, AiModel("mock-chat", "mock-chat"))
        }; ai.rules.suggests = false }
        compose.waitForIdle()
    }
    private fun run(id: String) { compose.runOnUiThread { compose.activity.execute(requireNotNull(store.command(id)) { "$id is not offered" }) }; compose.waitForIdle() }
    private fun shows(tag: String, text: String) = compose.waitUntil(10_000) { compose.onAllNodes(hasText(text, substring = true) and (hasTestTag(tag) or hasAnyAncestor(hasTestTag(tag)))).fetchSemanticsNodes().isNotEmpty() }
    private fun send(text: String) { compose.onNodeWithTag("ai-input").performTextReplacement(text); compose.onNodeWithTag("ai-send").performClick() }
    private fun offered() = context.packageManager.queryIntentActivities(Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain"), 0).any { it.activityInfo.name == TextActionActivity::class.java.name }
    private fun field(tag: String) = compose.onNodeWithTag(tag).performScrollTo()

    @Test fun offUntilSetUpThenChatsAreSavedFoundAndDeleted() {
        assertEquals(listOf("ai-setup"), store.commands().map { it.id }.filter { it.startsWith("ai-") })
        assertFalse(offered())
        run("ai-setup")
        compose.onNodeWithTag("ai-setup-disclosure").assertTextContains("api.openai.com receives", substring = true)
        field("ai-model").performTextReplacement("some-model"); field("ai-save").performClick()
        shows("ai-setup-error", "Enter your API key.")
        field("ai-provider-custom").performClick()
        field("ai-address").performTextReplacement("http://192.168.0.2/v1"); field("ai-save").performClick()
        shows("ai-setup-error", "Only a server on this device can use http://")
        field("ai-address").performTextReplacement("http://127.0.0.1:${server.localPort}/v1"); field("ai-save").performClick()
        shows("ai-setup-error", "Allow the unencrypted connection")
        field("ai-local-http").performClick()
        field("ai-key").performTextReplacement(key)
        compose.waitForIdle()
        assertTrue(compose.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
        compose.activityRule.scenario.recreate()
        field("ai-models").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("ai-model-mock-chat").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("ai-model-mock-chat").performClick()
        field("ai-save").performClick()
        shows("ai-disclosure", "are sent to 127.0.0.1 (mock-chat)")
        assertTrue(compose.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE == 0)
        assertTrue(offered())
        compose.runOnUiThread { ai.rules.suggests = false }
        requests.clear()

        answer("The **capital** is Paris.")
        send("Capital of France?")
        shows("ai-answer", "The capital is Paris.")
        val first = requests.poll(5, TimeUnit.SECONDS)!!
        assertTrue(first, first.contains("Authorization: Bearer $key") && first.contains("\"model\":\"mock-chat\""))
        assertNull("The notice from the setup leaves room for the reply", store.message)
        compose.onNodeWithTag("ai-copy").performClick()
        compose.runOnUiThread { assertEquals("The **capital** is Paris.", compose.activity.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString()) }
        answer("About 2 million.")
        send("Population?")
        shows("ai-answer", "About 2 million.")
        assertEquals(3, JSONObject(requests.poll(5, TimeUnit.SECONDS)!!.substringAfter("\n\n")).getJSONArray("messages").length())

        // Neither the key nor a chat may leave through a backup, and the key is never stored as text.
        val backup = BackupCodec.encode(store.backupSnapshot(), BackupCategory.entries.toSet())
        assertFalse(backup.contains(key) || backup.contains("Paris") || backup.contains("127.0.0.1"))
        context.dataDir.walkTopDown().filter { it.isFile && it.length() < 5_000_000 }.forEach { assertFalse(it.path, String(it.readBytes(), Charsets.ISO_8859_1).contains(key)) }

        compose.onNodeWithTag("ai-new").performClick()
        compose.onNodeWithTag("ai-disclosure").assertIsDisplayed()
        compose.onNodeWithTag("ai-open-chats").performClick()
        compose.onNodeWithTag("ai-chats-search").assertAutoCorrect("Chat search", false)
        compose.onNodeWithTag("ai-chats-search").performTextReplacement("100%")
        shows("ai-chats-empty", "No chats match")
        compose.onNodeWithTag("ai-chats-search").performTextReplacement("MILLION")
        compose.waitUntil(5000) { compose.onAllNodesWithTag("ai-chat-row").fetchSemanticsNodes().size == 1 }
        compose.onNodeWithTag("ai-chat-row").performClick()
        shows("ai-answer", "About 2 million.")
        compose.onNodeWithTag("ai-open-chats").performClick()
        compose.waitUntil(5000) { compose.onAllNodesWithTag("ai-chat-row").fetchSemanticsNodes().size == 1 }
        compose.onNodeWithTag("ai-chat-delete").performClick()
        compose.onNodeWithTag("ai-confirm-delete").performClick()
        shows("ai-chats-empty", "No saved chats yet.")
        compose.runOnUiThread { assertTrue(ai.chat.messages.isEmpty()) }
    }

    @Test fun theChatCardOffersSetupThenOpensASavedChatAndHidesTitles() {
        val layout = store.widgets.layout
        fun show() { compose.runOnUiThread { store.reset(); store.widgets.edit { WidgetLayout().add("aiChats") } }; compose.waitForIdle() }
        fun spoken(text: String) = compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("widget-aiChats") and hasContentDescription(text, substring = true)).fetchSemanticsNodes().isNotEmpty() }
        val card = compose.onNodeWithTag("widget-aiChats")
        try {
            show(); spoken("Set up AI to start a chat")
            card.performClick(); compose.waitForIdle()
            assertEquals("ai-setup", store.dialog)
            setUp(); show(); spoken("No saved chats")
            run("ai-chat"); answer("Paris."); send("Capital of France?"); shows("ai-answer", "Paris.")
            val id = ai.chat.id
            compose.runOnUiThread { ai.newChat() }; show(); spoken("Capital of France?")
            card.performClick()
            compose.waitUntil(10_000) { ai.chat.id == id }
            assertEquals("ai-chat", store.dialog); shows("ai-answer", "Paris.")
            compose.runOnUiThread { store.widgets.hideTitles(true) }; show(); spoken("1 chat, titles hidden")
            card.assert(hasContentDescription("Capital", substring = true).not())
            card.performClick(); compose.waitForIdle()
            assertEquals("ai-chats", store.dialog)
        } finally { compose.runOnUiThread { store.widgets.hideTitles(false); store.reset(); store.widgets.edit { layout } } }
    }

    @Test fun theChatCardSaysWhenSavedChatsCannotBeRead() {
        val layout = store.widgets.layout
        val database = (Ai::class.java.getDeclaredField("saved").apply { isAccessible = true }.get(ai) as AiChatStore).writableDatabase
        setUp()
        compose.waitUntil(10_000) { compose.runOnUiThread<Boolean> { ai.chats != null } }
        database.execSQL("ALTER TABLE chat RENAME TO chat_away")
        try {
            compose.runOnUiThread {
                Ai::class.java.getDeclaredMethod("setChats", List::class.java).apply { isAccessible = true }.invoke(ai, null)
                store.reset(); store.widgets.edit { WidgetLayout().add("aiChats") }
            }
            compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("widget-aiChats") and hasContentDescription("Your saved chats couldn’t be read.", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        } finally {
            database.execSQL("ALTER TABLE chat_away RENAME TO chat")
            compose.runOnUiThread { store.reset(); store.widgets.edit { layout } }
        }
    }

    @Test fun aReplySurvivesRotationAndCanBeStoppedRetriedOrExplained() {
        setUp(); run("ai-chat")
        val closed = CountDownLatch(1)
        replies += { out -> out.head(); out.say("Partial"); try { while (true) { Thread.sleep(50); out.write(":\n".toByteArray()); out.flush() } } finally { closed.countDown() } }
        send("Hello")
        shows("ai-answer", "Partial")
        compose.activityRule.scenario.recreate()
        shows("ai-answer", "Partial")
        compose.onNodeWithTag("ai-stop").performClick()
        shows("ai-note", "Stopped.")
        assertTrue("Stop must close the connection", closed.await(5, TimeUnit.SECONDS))
        requests.clear()

        replies += { out -> out.head("application/json", "401 Unauthorized", """{"error":{"message":"Incorrect key $key"}}""") }
        compose.onNodeWithTag("ai-retry").performClick()
        shows("ai-note", "Incorrect key [redacted]")
        replies += { out -> out.head(); out.say("Cut o") }
        compose.onNodeWithTag("ai-retry").performClick()
        shows("ai-note", "The connection closed before the reply finished.")
        shows("ai-answer", "Cut o")
        answer("Finished")
        compose.onNodeWithTag("ai-retry").performClick()
        shows("ai-answer", "Finished")
        requests.forEach { assertEquals("A partial reply was sent back", 1, JSONObject(it.substringAfter("\n\n")).getJSONArray("messages").length()) }

        server.close()
        send("Anyone there?")
        shows("ai-note", "Couldn't reach 127.0.0.1.")
        compose.runOnUiThread { runBlocking { ai.remove() } }
        compose.onNodeWithTag("ai-set-up").assertIsDisplayed()
        assertFalse(offered())
        compose.runOnUiThread { assertTrue(store.command("ai-chat") == null && store.command("ai-chats") != null) }
    }

    @Test fun aReaderKeepsTheirPlaceWhileAReplyGrowsFinishesAndRotates() {
        // Taken early, because connecting is what turns announcements on.
        val accessibility = InstrumentationRegistry.getInstrumentation().uiAutomation
        setUp(); run("ai-chat")
        val more = CountDownLatch(1); val finish = CountDownLatch(1)
        replies += { out -> out.head(); out.say((1..120).joinToString("\n\n") { "Line $it" }); more.await(20, TimeUnit.SECONDS)
            out.say((1..40).joinToString("") { "\n\nLater $it" }); finish.await(20, TimeUnit.SECONDS); out.end() }
        send("Write a lot")
        shows("ai-answer", "Line 120")
        compose.onNodeWithTag("ai-messages").performTouchInput { swipeDown(durationMillis = 500) }
        compose.waitForIdle()
        fun top() = compose.onNodeWithTag("ai-answer").fetchSemanticsNode().positionInRoot.y
        val before = top()
        more.countDown()
        shows("ai-answer", "Later 40")
        compose.waitForIdle()
        assertEquals("The text moved while it was being read", before, top(), 2f)
        // Nothing on screen says that a reply finished, so TalkBack is told.
        accessibility.executeAndWaitForEvent({ finish.countDown(); compose.waitUntil(10_000) { compose.onAllNodesWithTag("ai-copy").fetchSemanticsNodes().isNotEmpty() }; compose.waitForIdle() },
            { it.eventType == AccessibilityEvent.TYPE_ANNOUNCEMENT && it.text.toString().contains("Reply finished") }, 10_000)
        compose.onNodeWithTag("ai-copy").assertIsNotDisplayed()
        compose.activityRule.scenario.recreate()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("ai-copy").fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        compose.onNodeWithTag("ai-copy").assertIsNotDisplayed()
    }

    @Test fun aFailureThatArrivesAfterStopIsIgnored() {
        setUp(); run("ai-chat")
        val fail = CountDownLatch(1)
        replies += { out -> fail.await(20, TimeUnit.SECONDS); out.head("application/json", "401 Unauthorized", "{}") }
        send("Hello")
        shows("ai-replying", "Replying")
        requests.poll(5, TimeUnit.SECONDS)
        // The failure is waiting for the main thread when Stop is pressed.
        compose.runOnUiThread { fail.countDown(); Thread.sleep(1500); ai.stop() }
        compose.waitForIdle()
        shows("ai-note", "Stopped.")
        compose.runOnUiThread { assertEquals(AiMessageState.STOPPED, ai.chat.messages.last().state) }
    }

    @Test fun aReplyWithTooManyPartsForMarkdownStaysReadable() {
        setUp(); run("ai-chat")
        // More parts than the Markdown view accepts, in far fewer characters than a reply may have.
        val text = (1..6000).joinToString("\n") { "- word $it" }
        answer(text); send("List words")
        compose.waitUntil(30_000) { compose.onAllNodesWithTag("ai-copy").fetchSemanticsNodes().isNotEmpty() }
        Thread.sleep(2000); compose.waitForIdle()
        compose.onNodeWithTag("extension-markdown-unavailable").assertDoesNotExist()
        shows("ai-answer", "- word 6000")
    }

    @Test fun aSearchSurvivesRotationAndADraftSurvivesTheProcess() {
        setUp(); run("ai-chat")
        compose.onNodeWithTag("ai-input").performTextReplacement("Not sent yet")
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        // What the next process starts with.
        fun next() = compose.runOnUiThread { Ai::class.java.getDeclaredConstructor(android.app.Application::class.java).apply { isAccessible = true }.newInstance(context.applicationContext) as Ai }
        assertEquals("Not sent yet", next().draft)
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        answer("Sent."); compose.onNodeWithTag("ai-send").performClick()
        shows("ai-answer", "Sent.")
        assertEquals("A sent message must not come back", "", next().draft)
        compose.onNodeWithTag("ai-open-chats").performClick()
        compose.onNodeWithTag("ai-chats-search").performTextReplacement("nothing like this")
        shows("ai-chats-empty", "No chats match")
        compose.activityRule.scenario.recreate()
        shows("ai-chats-empty", "No chats match “nothing like this”.")
    }

    @Test fun aReplyWhoseLastSaveFailedIsSavedWithTheNextMessage() {
        setUp()
        val finish = CountDownLatch(1)
        replies += { out -> out.head(); out.say("Whole "); finish.await(20, TimeUnit.SECONDS); out.say("answer"); out.end() }
        compose.runOnUiThread { ai.draft = "first"; ai.send() }
        compose.waitUntil(10_000) { ai.chat.messages.lastOrNull()?.text == "Whole " }
        // Another connection holds the file, so saving fails the way it does when storage is full.
        android.database.sqlite.SQLiteDatabase.openDatabase(context.getDatabasePath("ai-chats.db").path, null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE).use { other ->
            other.beginTransaction()
            finish.countDown()
            compose.waitUntil(20_000) { ai.problem != null }
            other.endTransaction()
        }
        answer("Second"); compose.runOnUiThread { ai.draft = "next"; ai.send() }
        compose.waitUntil(10_000) { ai.chat.messages.size == 4 && !ai.chat.replying }
        val chats = AiChatStore(context)
        java.io.Closeable(chats::close).use {
            compose.waitUntil(10_000) { chats.messages(ai.chat.id).lastOrNull()?.text == "Second" }
            assertEquals(AiSavedMessage(false, "Whole answer", AiMessageState.COMPLETE, null), chats.messages(ai.chat.id)[1])
        }
    }

    @Test fun setupFinishesAfterItsScreenClosesAndShowsAChangeMadeElsewhere() {
        run("ai-setup")
        val endpoint = AiEndpoint.parse(AiFormat.OPENAI, "http://127.0.0.1:${server.localPort}/v1", true)
        compose.runOnUiThread {
            val screen = CoroutineScope(Job() + Dispatchers.Main.immediate)
            screen.launch { ai.configure(AiProvider.CUSTOM, endpoint, key, AiModel("mock-chat", "mock-chat")) }
            screen.cancel()
        }
        compose.waitUntil(10_000) { ai.config?.endpoint == endpoint }
        field("ai-model").assertTextContains("mock-chat")
        field("ai-address").assertTextContains(endpoint.base)
        compose.runOnUiThread { runBlocking { ai.remove() } }
        compose.waitForIdle()
        field("ai-address").assertTextContains("https://api.openai.com/v1")
    }

    @Test fun leavingSettingsDropsWhatWasTypedButRotationKeepsIt() {
        setUp(); run("ai-setup")
        val address = ai.config!!.endpoint.base
        field("ai-provider-anthropic").performClick()
        field("ai-key").performTextReplacement("typed-key")
        compose.activityRule.scenario.recreate()
        compose.waitForIdle()
        field("ai-address").assertTextContains("https://api.anthropic.com", substring = true)
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_ESCAPE)
        compose.waitUntil(5000) { store.dialog == null }; compose.waitForIdle()
        run("ai-setup")
        field("ai-address").assertTextContains(address); field("ai-model").assertTextContains("mock-chat")
        field("ai-key").assertTextContains("A key is saved", substring = true)
        assertTrue("The typed key is still in the form", compose.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE == 0)

        // A list that was still loading must not open over the next visit.
        val asked = CountDownLatch(1); val release = CountDownLatch(1)
        beforeModels = { asked.countDown(); release.await(10, TimeUnit.SECONDS) }
        field("ai-models").performClick()
        assertTrue(asked.await(10, TimeUnit.SECONDS))
        compose.onNodeWithTag("inline-back").performClick(); compose.waitForIdle()
        run("ai-setup"); release.countDown()
        Thread.sleep(500); compose.waitForIdle()
        compose.onNodeWithTag("ai-setup-busy").assertDoesNotExist()
        compose.onNodeWithTag("ai-model-mock-chat").assertDoesNotExist()
        field("ai-save").performClick()
        compose.waitUntil(10_000) { store.dialog == "ai-chat" }
        assertEquals("AI settings saved", store.message)
    }

    @Test fun hardwareKeysSendAddALineRunAnActionAndClose() {
        val keys = InstrumentationRegistry.getInstrumentation()
        fun press(code: Int, meta: Int = 0) {
            val now = SystemClock.uptimeMillis()
            for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) keys.sendKeySync(KeyEvent(now, now, action, code, 0, meta, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD))
            compose.waitForIdle()
        }
        // Before Android 11 the on-screen keyboard uses the first Escape to close itself.
        fun escape() {
            press(KeyEvent.KEYCODE_ESCAPE)
            if (android.os.Build.VERSION.SDK_INT < 30) { SystemClock.sleep(500); compose.waitForIdle(); if (store.dialog != null) press(KeyEvent.KEYCODE_ESCAPE) }
            compose.waitUntil(5000) { store.dialog == null }
        }
        setUp(); run("ai-chat"); requests.clear()
        compose.onNodeWithTag("ai-input").performClick().performTextReplacement("One")
        press(KeyEvent.KEYCODE_ENTER, KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON)
        // The on-screen keyboard gets the key first, and can hand it on late.
        compose.waitUntil(5000) { ai.draft != "One" }
        SystemClock.sleep(300); compose.waitForIdle() // The on-screen keyboard answers late.
        assertEquals("One\n", ai.draft); assertTrue(requests.isEmpty())
        answer("Sent."); press(KeyEvent.KEYCODE_ENTER)
        assertEquals("Enter did not send", "", ai.draft)
        shows("ai-answer", "Sent.")
        escape()
        run("ai-fix"); requests.clear()
        compose.onNodeWithTag("text-action-input").performClick().performTextReplacement("teh cat")
        answer("the cat"); press(KeyEvent.KEYCODE_ENTER, KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON)
        shows("text-action-result", "the cat")
        escape()
    }

    @Test fun anUnfinishedOrCutOffResultNeverReplacesTheSelection() {
        setUp()
        val result = select("teh cat", readOnly = false) {
            fun run() = compose.onNodeWithTag("text-action-run").performClick()
            fun onlyCopies(copy: String) {
                compose.onNodeWithTag("text-action-replace").assertDoesNotExist()
                compose.onNodeWithTag("text-action-copy").assertTextContains(copy)
            }
            replies += { out -> out.head(); out.say("the c"); while (true) { Thread.sleep(50); out.write(":\n".toByteArray()); out.flush() } }
            run(); shows("text-action-result", "the c")
            compose.onNodeWithTag("text-action-replace").assertDoesNotExist()
            compose.onNodeWithTag("text-action-stop").performClick()
            shows("text-action-note", "Stopped."); onlyCopies("Copy partial result")
            replies += { out -> out.head(); out.say("the ca") }
            compose.onNodeWithTag("text-action-run").assertTextContains("Try again"); run()
            shows("text-action-note", "The connection closed before the reply finished."); onlyCopies("Copy partial result")
            replies += { out -> out.head("application/json", "401 Unauthorized", """{"error":{"message":"Bad key"}}""") }
            run(); shows("text-action-note", "Bad key")
            compose.onNodeWithTag("text-action-replace").assertDoesNotExist()
            replies += { out -> out.head(); out.say("the cat sat"); out.write("data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"length\"}]}\n\ndata: [DONE]\n\n".toByteArray()); out.flush() }
            run(); shows("text-action-note", "length limit"); onlyCopies("Copy")
            answer("the cat"); run()
            compose.waitUntil(10_000) { compose.onAllNodesWithTag("text-action-replace").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("text-action-replace").performClick()
        }
        assertEquals("the cat", result.data!!.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT).toString())
    }

    @Test fun aModelListThatArrivesAfterAnotherProviderIsPickedIsDropped() {
        val asked = CountDownLatch(1); val release = CountDownLatch(1)
        beforeModels = { asked.countDown(); release.await(10, TimeUnit.SECONDS) }
        run("ai-setup")
        field("ai-provider-custom").performClick()
        field("ai-address").performTextReplacement("http://127.0.0.1:${server.localPort}/v1")
        field("ai-local-http").performClick()
        field("ai-models").performClick()
        assertTrue(asked.await(10, TimeUnit.SECONDS))
        field("ai-provider-openai").performClick()
        release.countDown()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("ai-setup-busy").fetchSemanticsNodes().isEmpty() }
        compose.waitForIdle()
        compose.onNodeWithTag("ai-model-mock-chat").assertDoesNotExist()
    }

    @Test fun aSlowModelListCanBeStoppedAndDoesNotHoldUpATypedModel() {
        val release = CountDownLatch(1)
        beforeModels = { release.await(30, TimeUnit.SECONDS) }
        run("ai-setup")
        field("ai-provider-custom").performClick()
        field("ai-address").performTextReplacement("http://127.0.0.1:${server.localPort}/v1")
        field("ai-local-http").performClick()
        field("ai-models").performClick()
        shows("ai-setup-busy", "Loading models…")
        field("ai-models").assertTextContains("Stop loading").performClick()
        compose.onNodeWithTag("ai-setup-busy").assertDoesNotExist()
        field("ai-models").assertTextContains("Choose from the provider's list…").performClick()
        shows("ai-setup-busy", "Loading models…")
        field("ai-model").performTextReplacement("typed-model")
        field("ai-save").assertIsEnabled().performClick()
        shows("ai-disclosure", "are sent to 127.0.0.1 (typed-model)")
        release.countDown()
    }

    @Test fun aChatOnItsWayToTheScreenNeverReplacesANewerChoice() {
        setUp()
        fun saved(text: String): String {
            answer("Answer to $text"); compose.runOnUiThread { ai.newChat(); ai.draft = text; ai.send() }
            compose.waitUntil(10_000) { compose.runOnUiThread { ai.chat.messages.lastOrNull()?.state == AiMessageState.COMPLETE } }
            return compose.runOnUiThread { ai.chat.id }
        }
        val first = saved("first"); val second = saved("second")
        fun listed() { compose.runOnUiThread { ai.find("") }; compose.waitUntil(10_000) { ai.chats?.any { it.id == first } == true } }
        /** The saved messages arrive while [work] runs, or after it. */
        fun after(work: () -> Unit): AiChat {
            listed(); compose.runOnUiThread { ai.newChat(); ai.open(first); work() }
            compose.waitForIdle(); Thread.sleep(500); compose.waitForIdle()
            return compose.runOnUiThread { ai.chat }
        }
        assertEquals("It opens when nothing else happens", first, after {}.id)
        assertEquals(second, after { ai.open(second) }.id)
        assertTrue(after { ai.newChat() }.messages.isEmpty())
        answer("Newer"); assertTrue(after { ai.draft = "mine"; ai.send() }.messages.any { it.user && it.text == "mine" })
        // Asking again in the chat that is open keeps it open.
        val asked = compose.runOnUiThread { ai.newChat(); answer("One"); ai.draft = "ask"; ai.send(); ai.chat }
        compose.waitUntil(10_000) { compose.runOnUiThread { !asked.replying } }
        listed(); answer("Two"); compose.runOnUiThread { ai.open(first); ai.retry() }
        compose.waitUntil(10_000) { compose.runOnUiThread { !asked.replying } }; Thread.sleep(500); compose.waitForIdle()
        assertSame(asked, ai.chat); assertEquals("Two", asked.messages.last().text)
        assertTrue(after { ai.delete(first, "") }.messages.isEmpty())
        assertNull(ai.problem)
        compose.waitUntil(10_000) { ai.chats?.none { it.id == first } == true }
    }

    @Test fun deletingTheLastChatDuringASearchRemovesTheCommandAndALaterRequestStopsTheAction() {
        setUp()
        answer("Only answer"); compose.runOnUiThread { ai.draft = "only"; ai.send() }
        compose.waitUntil(10_000) { compose.runOnUiThread { ai.chat.messages.lastOrNull()?.state == AiMessageState.COMPLETE } }
        val id = ai.chat.id
        compose.runOnUiThread { ai.find("only") }
        compose.waitUntil(10_000) { ai.chats?.size == 1 }
        assertTrue(ai.hasChats)
        compose.runOnUiThread { ai.delete(id, "only") }
        compose.waitUntil(10_000) { !ai.hasChats }

        replies += { out -> out.head(); out.say("half"); Thread.sleep(3000) }
        compose.runOnUiThread { store.receiveTextReview(TextInputOrigin.SHARE) { TextIntentPayload("their going home", true) } }
        compose.runOnUiThread { store.openTextAction(TextAction.FIX.id, "their going home"); store.textAction!!.run() }
        val running = requireNotNull(store.textAction)
        assertEquals(AiMessageState.REPLYING, running.state)
        compose.runOnUiThread { store.receiveTextReview(TextInputOrigin.SHARE) { TextIntentPayload("another text", true) } }
        assertNull(store.textAction)
        assertNotEquals(AiMessageState.REPLYING, running.state)
    }

    @Test fun anAliasNamedAiStillBelongsToItsOwner() {
        val link = compose.runOnUiThread { store.save("links", "AI test link", "https://example.com", "ai") }
        try {
            setUp()
            assertEquals(link, store.commands().single { it.alias == "ai" }.id)
            // Planning a restore refuses when two commands share an alias. This mirrors PaletteStore.restorePlan().
            compose.runOnUiThread {
                val now = store.backupSnapshot()
                val document = BackupCodec.decode(BackupCodec.encode(now, setOf(BackupCategory.NOTES)))
                BackupPlanner.plan(now, document, setOf(BackupCategory.NOTES), RestorePolicy.MERGE, store.commands().filter { it.id != link }.associate { it.id to it.alias })
            }
        } finally { compose.runOnUiThread { store.delete(link) } }
    }

    @Test fun deletedChatsLeaveNoTextBehindAndAFailedSaveIsCompletedLater() {
        val name = "ai-test.db"; context.deleteDatabase(name)
        fun message(user: Boolean, text: String) = AiSavedMessage(user, text, AiMessageState.COMPLETE, null)
        val chats = AiChatStore(context, name)
        java.io.Closeable(chats::close).use {
            val secret = "forget-this-sentence"
            val messages = listOf(message(true, "$secret ".repeat(500)), message(false, "answer"), message(true, "next"), message(false, "last"))
            // The save of the first two never happened, as when storage was full.
            chats.put(AiSavedChat("a", "a", 1), 1, messages.take(2))
            assertEquals(messages.take(2), chats.messages("a"))
            chats.put(AiSavedChat("a", "a", 1), 3, messages)
            assertEquals(messages, chats.messages("a"))
            fun left() = context.getDatabasePath(name).parentFile!!.listFiles()!!.filter { it.name.startsWith(name) }
                .filter { String(it.readBytes(), Charsets.ISO_8859_1).contains(secret) }.map { it.name }
            assertEquals(listOf(name), left())
            chats.delete("a")
            assertEquals(emptyList<String>(), left()); assertFalse(chats.any())
        }
        context.deleteDatabase(name)
    }

    @Test fun typingASearchDoesNotQueueOneScanPerKey() {
        // SQLiteOpenHelper is AutoCloseable only from API 29.
        val chats = AiChatStore(context)
        java.io.Closeable(chats::close).use { repeat(60) { chats.put(AiSavedChat("big$it", "Big $it", 1L + it), 0, listOf(AiSavedMessage(false, "x".repeat(200_000), AiMessageState.COMPLETE, null))) } }
        fun time(work: () -> Unit): Long { val start = System.nanoTime(); compose.runOnUiThread(work)
            compose.waitUntil(60_000) { ai.chats?.size == 1 }; return (System.nanoTime() - start) / 1_000_000 }
        val one = time { ai.find("Big 7") }
        compose.runOnUiThread { ai.find("") }
        compose.waitUntil(10_000) { ai.chats?.size == 60 }
        val many = time { repeat(100) { ai.find("none $it") }; ai.find("Big 8") }
        assertTrue("One search took $one ms, 101 took $many ms", many < one * 5 + 1000)
    }

    @Test fun storageRepairsInterruptedRepliesAndKeepsItsLimit() {
        val name = "ai-test.db"; context.deleteDatabase(name)
        // SQLiteOpenHelper is AutoCloseable only from API 29.
        val chats = AiChatStore(context, name)
        java.io.Closeable(chats::close).use {
            chats.put(AiSavedChat("a", "100% sure", 1), 0, listOf(AiSavedMessage(true, "hi", AiMessageState.COMPLETE, null), AiSavedMessage(false, "half", AiMessageState.REPLYING, null)))
            chats.repair()
            assertEquals(AiSavedMessage(false, "half", AiMessageState.FAILED, KeptText(R.string.ai_the_reply_was_interrupted)), chats.messages("a")[1])
            assertEquals(1, chats.chats("0%").size); assertEquals(0, chats.chats("_%_x").size)
            repeat(AiChatStore.MAX_CHATS) { chats.put(AiSavedChat("n$it", "n", 10L + it), 0, listOf(AiSavedMessage(true, "x", AiMessageState.COMPLETE, null))) }
            assertEquals(AiChatStore.MAX_CHATS, chats.chats("").size); assertTrue(chats.messages("a").isEmpty())
            // A clock set back must not delete the chat being written.
            chats.put(AiSavedChat("past", "past", 0), 0, listOf(AiSavedMessage(true, "x", AiMessageState.COMPLETE, null)))
            assertEquals(1, chats.messages("past").size)
        }
        context.deleteDatabase(name)
    }

    @Test fun theSavedKeyWorksOnlyForTheAddressItWasEnteredFor() {
        setUp()
        val other = AiEndpoint.parse(AiFormat.OPENAI, "https://other.example/v1", false)
        compose.runOnUiThread {
            val refused = assertThrows(AiFailure::class.java) { runBlocking { ai.configure(AiProvider.CUSTOM, other, "", AiModel("m", "m")) } }
            assertTrue(refused.message!!.startsWith("Enter an API key for this address."))
            assertEquals("127.0.0.1", ai.config!!.endpoint.host)
        }
        // Even code that asks directly cannot decrypt it for another address.
        val keys = AiKeyStore(context.getSharedPreferences("ai", 0))
        assertEquals(key, keys.read(ai.config!!.endpoint))
        assertThrows(AiFailure::class.java) { keys.read(other) }
        compose.runOnUiThread { runBlocking { ai.remove() } }
        assertTrue(context.getSharedPreferences("ai", 0).all.isEmpty())
    }

    /** ActivityScenario follows an activity by its intent, which this one replaces to forget the selected text. */
    private fun select(text: String, readOnly: Boolean, work: () -> Unit): ActivityResult {
        val result = LinkedBlockingQueue<ActivityResult>()
        compose.runOnUiThread {
            compose.activity.activityResultRegistry.register("ai-test", ActivityResultContracts.StartActivityForResult(), result::add)
                .launch(Intent(context, TextActionActivity::class.java).setAction(Intent.ACTION_PROCESS_TEXT).setType("text/plain")
                    .putExtra(Intent.EXTRA_PROCESS_TEXT, text).putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, readOnly))
        }
        compose.waitUntil(10_000) { selection() != null }
        work()
        return requireNotNull(result.poll(10, TimeUnit.SECONDS)) { "The selection activity did not return" }
    }
    private fun selection(): TextActionActivity? {
        var found: TextActionActivity? = null
        compose.runOnUiThread { found = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).filterIsInstance<TextActionActivity>().firstOrNull { it.hasWindowFocus() } }
        return found
    }

    @Test fun textActionsRunOnReviewedTextAndReplaceOnlyAnEditableSelection() {
        setUp()
        compose.runOnUiThread { store.receiveTextReview(TextInputOrigin.SHARE) { TextIntentPayload("their going home", true) } }
        compose.onNodeWithTag("text-input-ai").performScrollTo().performClick()
        compose.onNodeWithTag("text-action-input").assertTextContains("their going home")
        assertTrue("Opening an action must not send anything", requests.isEmpty())
        answer("They're going home")
        compose.onNodeWithTag("text-action-run").performClick()
        shows("text-action-result", "They're going home")
        assertTrue(requests.poll(5, TimeUnit.SECONDS)!!.contains("Correct spelling"))
        compose.onNodeWithTag("text-action-replace").assertDoesNotExist()
        compose.onNodeWithTag("text-action-ai-translate").performScrollTo().performClick()
        compose.onNodeWithTag("text-action-result").assertDoesNotExist()
        compose.onNodeWithTag("text-action-language").performTextReplacement("French")
        answer("Ils rentrent chez eux")
        compose.onNodeWithTag("text-action-run").performClick()
        shows("text-action-result", "Ils rentrent")
        assertTrue(requests.poll(5, TimeUnit.SECONDS)!!.contains("into French"))
        compose.onNodeWithTag("text-action-copy").performClick()
        compose.runOnUiThread { assertEquals("Ils rentrent chez eux", compose.activity.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString()) }

        val edited = select(" teh cat\n", readOnly = false) {
            answer("A cat."); compose.onNodeWithTag("text-action-ai-summarize").performClick(); compose.onNodeWithTag("text-action-run").performClick()
            shows("text-action-result", "A cat.")
            compose.onNodeWithTag("text-action-replace").assertDoesNotExist()
            compose.onNodeWithTag("text-action-ai-fix").performScrollTo().performClick()
            answer("the cat"); compose.onNodeWithTag("text-action-run").performClick()
            shows("text-action-result", "the cat")
            val before = selection()!!
            assertFalse("The selected text stayed on the intent", before.intent.hasExtra(Intent.EXTRA_PROCESS_TEXT))
            compose.runOnUiThread { before.recreate() }
            compose.waitUntil(10_000) { selection().let { it != null && it !== before } }
            compose.onNodeWithTag("text-action-replace").performClick()
        }
        assertEquals(Activity.RESULT_OK, edited.resultCode)
        assertEquals(" the cat\n", edited.data!!.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT).toString())
        val readOnly = select("teh cat", readOnly = true) {
            answer("the cat"); compose.onNodeWithTag("text-action-run").performClick()
            shows("text-action-result", "the cat")
            compose.onNodeWithTag("text-action-replace").assertDoesNotExist()
            compose.onNodeWithTag("inline-back").performClick()
        }
        assertEquals(Activity.RESULT_CANCELED, readOnly.resultCode)
    }
}
