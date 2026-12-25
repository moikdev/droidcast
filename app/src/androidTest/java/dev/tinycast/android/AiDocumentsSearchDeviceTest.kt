package dev.tinycast.android

import android.net.Uri
import android.util.Base64
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** PDF files, web search and pinned chats against a mock server inside this test. No provider or search engine is contacted. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class AiDocumentsSearchDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val store get() = compose.activity.store
    private val ai get() = store.ai
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    /** The path and body of each request. */
    private val requests = LinkedBlockingQueue<Pair<String, JSONObject>>()
    private val replies = LinkedBlockingQueue<(java.io.OutputStream) -> Unit>()

    @Before fun start() {
        clean()
        thread(isDaemon = true) { while (!server.isClosed) runCatching { val socket = server.accept(); thread(isDaemon = true) { runCatching { socket.use {
            val input = it.getInputStream().bufferedReader(Charsets.ISO_8859_1)
            val head = generateSequence(input::readLine).takeWhile(String::isNotEmpty).toList()
            val length = head.first { line -> line.startsWith("Content-Length", true) }.substringAfter(':').trim().toInt()
            val body = CharArray(length); var read = 0
            while (read < length) read += input.read(body, read, length - read)
            if (asksForATitle(String(body))) return@use
            requests += head[0].split(' ')[1] to JSONObject(String(String(body).toByteArray(Charsets.ISO_8859_1)))
            replies.take()(it.getOutputStream())
        } } } } }
    }
    @After fun stop() { clean(); server.close() }
    private fun clean() {
        compose.runOnUiThread { store.reset(); ai.draft = ""; ai.find(""); runBlocking { ai.remove() }; ai.library.content.presets.forEach { store.delete(it.id) } }
        // Deleting all keeps pinned chats, so each one is deleted here.
        compose.waitUntil(10_000) { ai.chats != null }
        compose.runOnUiThread { ai.chats!!.forEach { ai.delete(it.id, "") }; ai.newChat() }
        compose.waitUntil(10_000) { ai.chats!!.isEmpty() }
    }
    private fun java.io.OutputStream.say(vararg events: String, end: Boolean = true) {
        write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n".toByteArray())
        events.forEach { write("data: $it\n\n".toByteArray()) }
        if (end) write("data: [DONE]\n\n".toByteArray())
        flush()
    }
    private fun chat(text: String) = JSONObject().put("choices", JSONArray().put(JSONObject().put("delta", JSONObject().put("content", text)).put("finish_reason", "stop"))).toString()
    private fun answer(text: String) { replies += { it.say(chat(text)) } }
    private fun setUp(provider: AiProvider, model: AiModel = AiModel("mock", "mock")) {
        compose.runOnUiThread { runBlocking { ai.configure(provider, AiEndpoint.parse(provider.format, "http://127.0.0.1:${server.localPort}/v1", true), "mock-key-88", model) }; ai.rules.suggests = false }
        compose.waitForIdle()
    }
    private fun run(id: String) { compose.runOnUiThread { compose.activity.execute(requireNotNull(store.command(id)) { "$id is not offered" }) }; compose.waitForIdle() }
    private fun shows(tag: String, text: String) = try {
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(text, substring = true) and (hasTestTag(tag) or hasAnyAncestor(hasTestTag(tag)))).fetchSemanticsNodes().isNotEmpty() }
    } catch (_: ComposeTimeoutException) { throw AssertionError("No \"$text\" in $tag. Problem: ${ai.problem?.text}. Attached: ${ai.files.map { it.name }}. Chat: ${ai.chat.messages.map { listOf(it.text, it.state, it.note, it.fileNames) }}") }
    private fun sent(): Pair<String, JSONObject> = requireNotNull(requests.poll(10, TimeUnit.SECONDS)) { "Nothing was sent" }
    private fun send(text: String) {
        compose.onNodeWithTag("ai-input").performTextReplacement(text)
        // The keyboard can still be moving the button, so this presses it without aiming.
        compose.onNodeWithTag("ai-send").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); compose.waitForIdle() }
    private fun attach(vararg names: String) {
        compose.runOnUiThread { ai.attach(names.map { Uri.parse("content://${context.packageName}.test.aifiles/$it") }) }
        compose.waitUntil(20_000) { !ai.attaching }; compose.waitForIdle()
    }
    private fun JSONObject.parts(index: Int) = getJSONArray("messages").getJSONObject(index).getJSONArray("content")
    private fun JSONObject.bytes(key: String) = Base64.decode(getString(key).removePrefix("data:application/pdf;base64,"), Base64.DEFAULT)

    @Test fun aPdfIsCheckedSentOnceAndNeverKept() {
        setUp(AiProvider.OPENAI); run("ai-chat")
        val before = context.cacheDir.list()!!.toSet()
        attach("3-pages.pdf", "large.pdf"); shows("ai-problem", "large.pdf is too large. A PDF can be up to 10 MB.")
        assertEquals(listOf("3-pages.pdf"), ai.files.map { it.name }); shows("ai-files", "3-pages.pdf")
        if (AiDocuments.readerWorks(context)) {
            shows("ai-files", "PDF · 3 pages")
            attach("101-pages.pdf"); shows("ai-problem", "101-pages.pdf has 101 pages"); attach("98-pages.pdf"); shows("ai-problem", "up to 100 pages together")
            attach("broken.pdf"); shows("ai-problem", "broken.pdf isn't a PDF that this device can read.")
            // Android 8 can't read any file after that one, so the next are attached without a page count.
            attach("locked.pdf")
            if (AiDocuments.readerWorks(context)) shows("ai-problem", "locked.pdf needs a password.")
            else { attach("text.pdf"); shows("ai-problem", "text.pdf isn't a PDF"); compose.runOnUiThread { ai.files.removeAll { it.name == "locked.pdf" } }; attach("2-pages.pdf"); assertEquals(0, ai.files.removeAt(1).pages) }
        }
        assertEquals(1, ai.files.size)
        assertEquals("Counting pages must leave no file behind", before, context.cacheDir.list()!!.toSet())
        assertTrue("Attaching must not send anything", requests.isEmpty())
        compose.activityRule.scenario.recreate(); shows("ai-files", "3-pages.pdf")

        replies += { it.write("HTTP/1.1 400 Bad Request\r\nContent-Type: application/json\r\nConnection: close\r\n\r\n{\"error\":{\"message\":\"no files\"}}".toByteArray()) }
        val pdf = ai.files.single().pdf!!
        send("What does it say?"); shows("ai-note", "This model may not accept PDF files. Start a new chat with another model, or send the message without them.")
        assertEquals("The name stays, for the saved chat", listOf("3-pages.pdf"), ai.chat.messages[0].fileNames)
        fun check(body: JSONObject) {
            assertEquals("text", body.parts(0).getJSONObject(0).get("type"))
            val file = body.parts(0).getJSONObject(1).also { assertEquals("file", it.get("type")) }.getJSONObject("file")
            assertEquals("3-pages.pdf", file.get("filename")); assertArrayEquals(pdf, file.bytes("file_data"))
        }
        check(sent().second)
        // The same chat must not send the file to a provider that takes none, and must not leave it out either.
        setUp(AiProvider.CUSTOM); compose.onNodeWithTag("ai-retry").performClick()
        shows("ai-problem", "only to OpenAI, Anthropic and OpenRouter"); assertTrue(requests.isEmpty()); assertEquals(2, ai.chat.messages.size)
        setUp(AiProvider.OPENAI); answer("Three pages"); compose.onNodeWithTag("ai-retry").performClick()
        shows("ai-answer", "Three pages"); check(sent().second)
        answer("Yes"); send("Sure?"); shows("ai-answer", "Yes")
        assertEquals("What does it say?", sent().second.getJSONArray("messages").getJSONObject(0).get("content"))
        assertTrue(ai.chat.messages.all { it.files.isEmpty() })
        context.dataDir.walkTopDown().filter { it.isFile && it.length() < 5_000_000 }.forEach { assertFalse(it.path, String(it.readBytes(), Charsets.ISO_8859_1).contains("%PDF-1")) }
    }

    @Test fun aPdfGoesToAnthropicAsADocumentAndIsRefusedWhereItCannotWork() {
        setUp(AiProvider.ANTHROPIC); run("ai-chat"); attach("2-pages.pdf"); val pdf = ai.files.single().pdf!!
        replies += { it.say("""{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Read it"}}""", """{"type":"message_delta","delta":{"stop_reason":"end_turn"}}""", """{"type":"message_stop"}""", end = false) }
        send("Read this"); shows("ai-answer", "Read it")
        sent().second.parts(0).let {
            assertEquals("document", it.getJSONObject(0).get("type")); assertEquals("Read this", it.getJSONObject(1).get("text"))
            assertArrayEquals(pdf, it.getJSONObject(0).getJSONObject("source").bytes("data"))
        }
        compose.onNodeWithTag("ai-new").performClick(); attach("2-pages.pdf")
        // Changing the provider after attaching must not send the file somewhere that can't read it.
        setUp(AiProvider.GEMINI); send("And here?"); shows("ai-problem", "only to OpenAI, Anthropic and OpenRouter")
        assertTrue(requests.isEmpty()); assertEquals("And here?", ai.draft); assertEquals(1, ai.files.size)
        compose.onNodeWithTag("ai-file-remove").performClick()
        attach("2-pages.pdf"); assertTrue(ai.files.isEmpty()); shows("ai-problem", "only to OpenAI, Anthropic and OpenRouter")
        setUp(AiProvider.OPENROUTER, AiModel("a/b", "a/b", documents = false)); attach("2-pages.pdf"); shows("ai-problem", "a/b doesn't accept PDF files.")
        setUp(AiProvider.OPENROUTER, AiModel("a/b", "a/b")); attach("2-pages.pdf"); shows("ai-problem", "Choose it again from the provider's list.")
        setUp(AiProvider.OPENROUTER, AiModel("a/b", "a/b", documents = true)); attach("2-pages.pdf"); assertEquals(1, ai.files.size)
        answer("Routed"); send("Go"); shows("ai-answer", "Routed")
        assertEquals("native", sent().second.getJSONArray("plugins").getJSONObject(0).getJSONObject("pdf").get("engine"))
        // This chat has started, so a model chosen now would not reach it.
        compose.onNodeWithTag("ai-new").performClick(); setUp(AiProvider.OPENROUTER, AiModel("a/b", "a/b", documents = false)); answer("Hi"); send("Hello"); shows("ai-answer", "Hi")
        attach("2-pages.pdf"); shows("ai-problem", "a/b doesn't accept PDF files, and this chat keeps its model. Start a new chat with another one.")
    }

    // Web search

    private fun words(text: String) = JSONObject().put("type", "response.output_text.delta").put("delta", text).toString()
    private fun found(id: String, query: String) = """{"type":"response.output_item.done","item":{"id":"$id","type":"web_search_call","status":"completed","action":{"type":"search","query":"$query"}}}"""
    private val started = """{"type":"response.output_item.added","item":{"id":"a","type":"web_search_call","status":"in_progress"}}"""
    private val completed = """{"type":"response.completed","response":{"output":[]}}"""
    private fun toggle() = compose.onNodeWithTag("ai-search-toggle")
    private fun openSaved(title: String) {
        run("ai-chats"); compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("ai-chat-row") and hasText(title)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasTestTag("ai-chat-row") and hasText(title)).performClick()
        compose.waitUntil(10_000) { ai.chat.title == title }; compose.waitForIdle()
    }

    @Test fun webSearchIsOffUntilTheUserTurnsItOnForAChat() {
        setUp(AiProvider.OPENAI); run("ai-chat")
        toggle().assertIsNotSelected().assertTextContains("Web search: off"); compose.onNodeWithTag("ai-search-note").assertDoesNotExist()
        answer("Plain"); send("Weather?"); shows("ai-answer", "Plain")
        sent().let { (path, body) -> assertEquals("/v1/chat/completions", path); assertFalse(body.has("tools")) }
        compose.onNodeWithTag("ai-sources").assertDoesNotExist()

        toggle().performClick(); toggle().assertIsSelected(); shows("ai-search-note", "OpenAI can send words from this chat to a web search.")
        assertTrue("Turning it on must not send anything", requests.isEmpty())
        val searched = CountDownLatch(1); val go = CountDownLatch(1)
        replies += { it.say(started, end = false); searched.countDown(); go.await(20, TimeUnit.SECONDS)
            listOf(found("a", "weather in Paris"), words("Sunny ([weather.example](https://weather.example/paris)). See https://b.example/2"), completed).forEach { event -> it.write("data: $event\n\n".toByteArray()) }; it.flush() }
        send("And now?"); shows("ai-search", "Searching the web…")
        compose.activityRule.scenario.recreate(); shows("ai-search", "Searching the web…"); go.countDown()
        shows("ai-search", "Searched the web"); shows("ai-search", "weather in Paris"); compose.waitUntil(10_000) { compose.onAllNodesWithTag("ai-source").fetchSemanticsNodes().size == 2 }
        sent().let { (path, body) -> assertEquals("/v1/responses", path); assertEquals("web_search", body.getJSONArray("tools").getJSONObject(0).get("type")); assertFalse(body.getBoolean("store")) }
        compose.onAllNodesWithTag("ai-source").assertCountEquals(2)[0].assertContentDescriptionEquals("Source: weather.example").assertHeightIsAtLeast(androidx.compose.ui.unit.Dp(48f))

        compose.onNodeWithTag("ai-new").performClick(); toggle().assertTextContains("Web search: off")
        openSaved("Weather?"); toggle().assertIsSelected(); shows("ai-search", "weather in Paris"); compose.waitUntil(10_000) { compose.onAllNodesWithTag("ai-source").fetchSemanticsNodes().size == 2 }
        toggle().performClick(); compose.onNodeWithTag("ai-new").performClick(); openSaved("Weather?"); toggle().assertIsNotSelected()
        answer("Off"); send("Third"); shows("ai-answer", "Off"); assertEquals("/v1/chat/completions", sent().first)
    }

    @Test fun aLongSiteAddressIsShownToItsEnd() {
        setUp(AiProvider.OPENAI); run("ai-chat"); toggle().performClick()
        replies += { it.say(words("[Bank](https://bank.example/) and [Bank](https://bank.example.${"login.".repeat(12)}evil.example/)"), completed, end = false) }
        send("Where?"); compose.waitUntil(10_000) { compose.onAllNodesWithTag("ai-source").fetchSemanticsNodes().size == 2 }
        val (short, long) = compose.onAllNodesWithTag("ai-source").fetchSemanticsNodes().map { it.size.height }
        assertTrue("The end of a long address must not be cut: $short, $long", long > short)
    }

    @Test fun aSearchCanBeStoppedAndIsNeverSavedAsRunning() {
        setUp(AiProvider.OPENAI); run("ai-chat"); toggle().performClick()
        val hold = CountDownLatch(1)
        replies += { it.say(started, end = false); hold.await(20, TimeUnit.SECONDS) }
        send("Look"); shows("ai-search", "Searching the web…"); compose.onNodeWithTag("ai-stop").performScrollTo().performClick(); shows("ai-search", "Web search stopped"); hold.countDown()
        sent()
        // The connection is lost during a search.
        replies += { it.say(started, words("Half"), end = false) }
        compose.onNodeWithTag("ai-retry").performClick(); shows("ai-note", "The connection closed before the reply finished."); shows("ai-search", "Web search stopped"); shows("ai-answer", "Half")
        compose.onNodeWithTag("ai-new").performClick(); openSaved("Look"); shows("ai-search", "Web search stopped")
    }

    @Test fun searchIsHiddenWhereTheProviderHasNoneAndStaysOff() {
        setUp(AiProvider.OPENAI); run("ai-chat"); toggle().performClick()
        replies += { it.say(words("One"), completed, end = false) }
        send("First"); shows("ai-answer", "One"); compose.onNodeWithTag("ai-no-sources").assertDoesNotExist()
        assertEquals("/v1/responses", sent().first)
        for (provider in listOf(AiProvider.CUSTOM, AiProvider.GEMINI)) {
            setUp(provider); toggle().assertDoesNotExist(); compose.onNodeWithTag("ai-search-note").assertDoesNotExist()
            answer("From ${provider.id}"); send("Next"); shows("ai-answer", "From ${provider.id}")
            sent().let { (path, body) -> assertEquals("/v1/chat/completions", path); assertFalse(body.toString().contains("web_search")) }
        }
    }

    @Test fun anthropicSearchCanBeRefusedAndTurnedOff() {
        setUp(AiProvider.ANTHROPIC); run("ai-chat"); toggle().performClick()
        replies += { it.write("HTTP/1.1 400 Bad Request\r\nContent-Type: application/json\r\nConnection: close\r\n\r\n{\"error\":{\"message\":\"web search is not enabled\"}}".toByteArray()) }
        send("News"); shows("ai-note", "Turn web search off to send without it.")
        assertEquals("web_search_20250305", sent().second.getJSONArray("tools").getJSONObject(0).get("type"))
        toggle().performClick()
        replies += { it.say("""{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Plain"}}""", """{"type":"message_delta","delta":{"stop_reason":"end_turn"}}""", """{"type":"message_stop"}""", end = false) }
        compose.onNodeWithTag("ai-retry").performClick(); shows("ai-answer", "Plain"); assertFalse(sent().second.has("tools"))
    }

    @Test fun aPresetCanStartChatsWithSearchOnAndBackupsLeaveThatOut() {
        setUp(AiProvider.OPENAI); run("ai-library")
        compose.onNodeWithTag("ai-add-preset").performScrollTo().performClick()
        compose.onNodeWithTag("ai-edit-name").performTextReplacement("News"); compose.onNodeWithTag("ai-edit-text").performTextReplacement("Look it up.")
        compose.onNodeWithTag("ai-edit-search").performScrollTo().assertIsOff().performClick().assertIsOn(); compose.onNodeWithTag("ai-edit-save").performClick()
        val preset = ai.library.content.presets.single(); assertTrue(preset.search); shows("ai-library-preset", "Web search")
        val backup = BackupCodec.encode(store.backupSnapshot(), setOf(BackupCategory.AI))
        assertEquals(6, JSONObject(backup).get("version")); assertFalse(BackupCodec.decode(backup).data.ai.presets.single().search)
        run("ai-chat"); toggle().assertIsNotSelected()
        fun pick() { compose.onNodeWithTag("ai-preset").performScrollTo().performClick(); compose.onNodeWithTag(preset.id).performClick(); compose.waitForIdle() }
        pick(); toggle().assertIsSelected(); shows("ai-search-note", "OpenAI can send")
        toggle().performClick(); toggle().assertIsNotSelected()
        // A new process must not turn the search on again.
        fun next(): Ai = compose.runOnUiThread { Ai::class.java.getDeclaredConstructor(android.app.Application::class.java).apply { isAccessible = true }.newInstance(context.applicationContext) as Ai }
        next().let { assertEquals("News", it.preset?.name); assertFalse(it.searching) }
        answer("Plain"); send("Hi"); shows("ai-answer", "Plain"); assertEquals("/v1/chat/completions", sent().first)
        compose.onNodeWithTag("ai-new").performClick(); pick()
        next().let { assertEquals("News", it.preset?.name); assertTrue(it.searching) }
        replies += { it.say(words("Searched"), completed, end = false) }
        send("Again"); shows("ai-answer", "Searched"); assertEquals("Look it up.", sent().also { assertEquals("/v1/responses", it.first) }.second.get("instructions"))
        // A provider without search: the switch is hidden, and saving the preset keeps it.
        setUp(AiProvider.CUSTOM); compose.runOnUiThread { store.editAi(preset.id) }; compose.waitForIdle()
        compose.onNodeWithTag("ai-edit-search").assertDoesNotExist(); compose.onNodeWithTag("ai-edit-save").performClick()
        assertTrue(ai.library.content.presets.single().search)
    }

    @Test fun chatsSavedBeforeSearchAndPinsStillOpen() {
        val name = "ai-upgrade-test.db"; context.deleteDatabase(name)
        context.openOrCreateDatabase(name, 0, null).use {
            it.execSQL("CREATE TABLE chat (id TEXT PRIMARY KEY, title TEXT NOT NULL, updated INTEGER NOT NULL, settings TEXT)")
            it.execSQL("CREATE TABLE message (chat TEXT NOT NULL REFERENCES chat(id) ON DELETE CASCADE, position INTEGER NOT NULL, user INTEGER NOT NULL, text TEXT NOT NULL, state TEXT NOT NULL, note TEXT, files TEXT, tools TEXT, PRIMARY KEY (chat, position))")
            it.execSQL("INSERT INTO chat VALUES ('a', 'Old', 5, NULL)"); it.execSQL("INSERT INTO message VALUES ('a', 0, 0, 'hi', 'COMPLETE', NULL, '[\"a.txt\"]', '[[\"Docs\",\"read\",\"done\"]]')")
            it.version = 3
        }
        // SQLiteOpenHelper is AutoCloseable only from API 29.
        val chats = AiChatStore(context, name)
        java.io.Closeable(chats::close).use {
            val old = AiSavedMessage(false, "hi", AiMessageState.COMPLETE, null, listOf("a.txt"), listOf(AiSavedTool("Docs", "read", "done")))
            assertEquals(listOf(old), chats.messages("a")); assertEquals(AiSavedChat("a", "Old", 5), chats.chat("a"))
            val searched = old.copy(searches = listOf(AiSearchUse("rain", AiSearchUse.State.DONE))); val none = old.copy(searches = emptyList())
            chats.put(AiSavedChat("a", "Old", 6, search = true), 1, listOf(old, searched, none))
            assertEquals(listOf(old, searched, none), chats.messages("a")); assertTrue(chats.chat("a")!!.search)
            // Damaged details must not keep the chat from opening.
            chats.writableDatabase.execSQL("UPDATE message SET files = '[\"a.txt', tools = '[7]', searches = '[[\"rain\",\"LATER\"]]'")
            assertEquals(List(3) { AiSavedMessage(false, "hi", AiMessageState.COMPLETE, null, searches = emptyList()) }, chats.messages("a"))
        }
        context.deleteDatabase(name)
    }

    // Pinned chats

    @Test fun pinnedChatsSurviveTheLimitAndDeletingAll() {
        val name = "ai-pin-test.db"; context.deleteDatabase(name)
        val chats = AiChatStore(context, name)
        val message = listOf(AiSavedMessage(true, "x", AiMessageState.COMPLETE, null))
        java.io.Closeable(chats::close).use {
            chats.put(AiSavedChat("old", "Old", 1), 0, message); chats.setPinned("old", true)
            repeat(AiChatStore.MAX_CHATS + 1) { chats.put(AiSavedChat("n$it", "n", 10L + it), 0, message) }
            assertEquals(AiChatStore.MAX_CHATS + 1, chats.chats("").size); assertEquals("old", chats.chats("")[0].id); assertNull(chats.chat("n0"))
            assertEquals("The newest chat is the one to come back to", "n${AiChatStore.MAX_CHATS}", chats.recent()!!.id)
            chats.put(AiSavedChat("old", "Old", 999), 1, message + message); assertTrue("Writing to a chat keeps its pin", chats.chat("old")!!.pinned)
            chats.deleteAll(); assertEquals(listOf("old"), chats.chats("").map { it.id }); assertEquals(2, chats.messages("old").size)
            chats.setPinned("old", false); chats.deleteAll(); assertFalse(chats.any())
        }
        context.deleteDatabase(name)
    }

    @Test fun chatsArePinnedFromTheListAndDeleteAllKeepsThem() {
        setUp(AiProvider.CUSTOM); run("ai-chat")
        listOf("First", "Second", "Third").forEach { answer("Re $it"); send(it); shows("ai-answer", "Re $it"); compose.onNodeWithTag("ai-new").performClick() }
        run("ai-chats"); compose.waitUntil(10_000) { ai.chats?.size == 3 }; compose.waitForIdle()
        compose.onNodeWithText("Pinned").assertDoesNotExist()
        compose.onNodeWithContentDescription("Pin First").assertHeightIsAtLeast(androidx.compose.ui.unit.Dp(48f)).performClick()
        compose.waitUntil(10_000) { ai.chats!!.map { it.title } == listOf("First", "Third", "Second") }
        compose.onNodeWithText("Pinned").assertExists(); compose.onNodeWithText("Other chats").assertExists(); compose.onNodeWithContentDescription("Unpin First").assertExists()
        openSaved("First"); run("ai-chats")
        compose.onNodeWithTag("ai-chats").performScrollToNode(hasTestTag("ai-delete-all")); compose.onNodeWithTag("ai-delete-all").performClick(); compose.onNodeWithText("Delete every chat that isn't pinned?").assertExists()
        compose.onNodeWithTag("ai-confirm-delete-all").performClick()
        compose.waitUntil(10_000) { ai.chats!!.map { it.title } == listOf("First") }
        assertEquals("An open pinned chat stays open", "First", ai.chat.title); compose.onNodeWithTag("ai-delete-all").assertDoesNotExist()
        compose.onNodeWithContentDescription("Unpin First").performClick(); compose.waitUntil(10_000) { !ai.chats!!.single().pinned }
        compose.onNodeWithTag("ai-chats").performScrollToNode(hasTestTag("ai-delete-all")); compose.onNodeWithTag("ai-delete-all").performClick(); compose.onNodeWithText("Delete every saved chat?").assertExists(); compose.onNodeWithTag("ai-confirm-delete-all").performClick()
        compose.waitUntil(10_000) { ai.chats!!.isEmpty() }; assertTrue(ai.chat.messages.isEmpty())
    }
}
