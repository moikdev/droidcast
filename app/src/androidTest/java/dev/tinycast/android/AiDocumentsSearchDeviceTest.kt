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
            requests += head[0].split(' ')[1] to JSONObject(String(String(body).toByteArray(Charsets.ISO_8859_1)))
            replies.take()(it.getOutputStream())
        } } } } }
    }
    @After fun stop() { clean(); server.close() }
    private fun clean() {
        compose.runOnUiThread { store.reset(); ai.draft = ""; ai.deleteAll(); runBlocking { ai.remove() }; ai.library.content.presets.forEach { store.delete(it.id) } }
        compose.waitForIdle()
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
        compose.runOnUiThread { runBlocking { ai.configure(provider, AiEndpoint.parse(provider.format, "http://127.0.0.1:${server.localPort}/v1", true), "mock-key-88", model) } }
        compose.waitForIdle()
    }
    private fun run(id: String) { compose.runOnUiThread { compose.activity.execute(requireNotNull(store.command(id)) { "$id is not offered" }) }; compose.waitForIdle() }
    private fun shows(tag: String, text: String) = compose.waitUntil("\"$text\" in $tag", 10_000) { compose.onAllNodes(hasText(text, substring = true) and (hasTestTag(tag) or hasAnyAncestor(hasTestTag(tag)))).fetchSemanticsNodes().isNotEmpty() }
    private fun sent(): Pair<String, JSONObject> = requireNotNull(requests.poll(10, TimeUnit.SECONDS)) { "Nothing was sent" }
    private fun send(text: String) { compose.onNodeWithTag("ai-input").performTextReplacement(text); compose.onNodeWithTag("ai-send").performClick(); compose.waitForIdle() }
    private fun attach(vararg names: String) {
        compose.runOnUiThread { ai.attach(names.map { Uri.parse("content://${context.packageName}.test.aifiles/$it") }) }
        compose.waitUntil(20_000) { !ai.attaching }; compose.waitForIdle()
    }
    private fun JSONObject.parts(index: Int) = getJSONArray("messages").getJSONObject(index).getJSONArray("content")
    private fun pages(data: String): Int {
        val file = java.io.File(context.cacheDir, "sent.pdf").apply { writeBytes(Base64.decode(data, Base64.DEFAULT)) }
        try { return android.graphics.pdf.PdfRenderer(android.os.ParcelFileDescriptor.open(file, android.os.ParcelFileDescriptor.MODE_READ_ONLY)).use { it.pageCount } } finally { file.delete() }
    }

    @Test fun aPdfIsCheckedSentOnceAndNeverKept() {
        setUp(AiProvider.OPENAI); run("ai-chat")
        val before = context.cacheDir.list()!!.toSet()
        attach("3-pages.pdf", "large.pdf", "broken.pdf", "locked.pdf", "101-pages.pdf")
        assertEquals(listOf("3-pages.pdf"), ai.files.map { it.name })
        listOf("large.pdf is too large. A PDF can be up to 10 MB.", "broken.pdf isn't a PDF that this device can read.", "locked.pdf needs a password.", "101-pages.pdf has 101 pages").forEach { shows("ai-problem", it) }
        attach("98-pages.pdf"); shows("ai-problem", "up to 100 pages together"); assertEquals(1, ai.files.size)
        shows("ai-files", "PDF · 3 pages")
        assertEquals("Counting pages must leave no file behind", before, context.cacheDir.list()!!.toSet())
        assertTrue("Attaching must not send anything", requests.isEmpty())
        compose.activityRule.scenario.recreate(); shows("ai-files", "3-pages.pdf")

        replies += { it.write("HTTP/1.1 400 Bad Request\r\nContent-Type: application/json\r\nConnection: close\r\n\r\n{\"error\":{\"message\":\"no files\"}}".toByteArray()) }
        send("What does it say?"); shows("ai-note", "This model may not accept PDF files."); shows("ai-question-files", "3-pages.pdf")
        fun check(body: JSONObject) {
            assertEquals("text", body.parts(0).getJSONObject(0).get("type"))
            val file = body.parts(0).getJSONObject(1).also { assertEquals("file", it.get("type")) }.getJSONObject("file")
            assertEquals("3-pages.pdf", file.get("filename")); assertEquals(3, pages(file.getString("file_data").removePrefix("data:application/pdf;base64,")))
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
        setUp(AiProvider.ANTHROPIC); run("ai-chat"); attach("2-pages.pdf")
        replies += { it.say("""{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Read it"}}""", """{"type":"message_delta","delta":{"stop_reason":"end_turn"}}""", """{"type":"message_stop"}""", end = false) }
        send("Read this"); shows("ai-answer", "Read it")
        sent().second.parts(0).let {
            assertEquals("document", it.getJSONObject(0).get("type")); assertEquals("Read this", it.getJSONObject(1).get("text"))
            assertEquals(2, pages(it.getJSONObject(0).getJSONObject("source").getString("data")))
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
    }
}
