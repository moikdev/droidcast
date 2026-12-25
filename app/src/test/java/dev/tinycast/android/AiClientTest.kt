package dev.tinycast.android

import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Runs the real client against a socket on this machine. No provider is contacted. */
class AiClientTest {
    @get:Rule val english = EnglishText()
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val requests = java.util.concurrent.LinkedBlockingQueue<String>()
    @After fun close() = server.close()

    private fun respond(work: (OutputStream, Socket) -> Unit) = thread(isDaemon = true) {
        runCatching {
            server.accept().use { socket ->
                val input = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1) // one character per byte
                val head = generateSequence(input::readLine).takeWhile(String::isNotEmpty).toList()
                val length = head.firstOrNull { it.startsWith("Content-Length", true) }?.substringAfter(':')?.trim()?.toInt() ?: 0
                val body = CharArray(length); var read = 0
                while (read < length) read += input.read(body, read, length - read)
                requests += (head + String(String(body).toByteArray(Charsets.ISO_8859_1))).joinToString("\n")
                work(socket.getOutputStream(), socket)
            }
        }
    }
    private fun OutputStream.send(text: String) { write(text.toByteArray()); flush() }
    private fun OutputStream.head(status: String = "200 OK", type: String = "text/event-stream", extra: String = "") =
        send("HTTP/1.1 $status\r\nContent-Type: $type\r\n${extra}Connection: close\r\n\r\n")
    private fun client(format: AiFormat = AiFormat.OPENAI, read: Int = 3000, total: Long = 10_000) =
        AiClient(AiEndpoint.parse(format, "http://127.0.0.1:${server.localPort}/v1", true), "secret-key", 2000, read, total)
    private val request = AiRequest("mock", listOf(AiTurn(true, "héllo")))
    private fun failure(client: AiClient = client(), seen: MutableList<String> = mutableListOf()) =
        assertThrows(AiFailure::class.java) { runBlocking { client.reply(request) { seen += it } } }.message!!

    @Test fun streamsAReplyThatArrivesInAwkwardPieces() = runBlocking {
        respond { out, _ ->
            out.head()
            "data: {\"choices\":[{\"delta\":{\"content\":\"Olá 👋\"}}]}\n\n: keep-alive\n\ndata: {\"choices\":[{\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n".toByteArray()
                .forEach { out.write(it.toInt()); out.flush() }
        }
        val seen = mutableListOf<String>()
        assertEquals(AiOutcome(true), client().reply(request) { seen += it })
        assertEquals("Olá 👋", seen.last())
        val sent = requests.take()
        assertTrue(sent, sent.startsWith("POST /v1/chat/completions ") && sent.contains("Authorization: Bearer secret-key") && sent.contains("User-Agent: Droidcast") && sent.contains("héllo"))
    }

    @Test fun anthropicUsesItsOwnAddressAndVersion() = runBlocking {
        respond { out, _ ->
            out.head()
            out.send("event: content_block_delta\ndata: {\"type\":\"content_block_delta\",\"delta\":{\"type\":\"text_delta\",\"text\":\"Hi\"}}\n\nevent: message_stop\ndata: {\"type\":\"message_stop\"}\n\n")
        }
        assertTrue(client(AiFormat.ANTHROPIC).reply(request) { }.complete)
        val sent = requests.take()
        assertTrue(sent, sent.startsWith("POST /v1/messages ") && sent.contains("anthropic-version: 2026-10-21"))
    }

    @Test fun aLongReplyIsShownLessOften() {
        val start = "x".repeat(150_000)
        respond { out, _ ->
            out.head(); out.send("data: {\"choices\":[{\"delta\":{\"content\":\"$start\"}}]}\n\n")
            repeat(50) { Thread.sleep(20); out.send("data: {\"choices\":[{\"delta\":{\"content\":\"y\"}}]}\n\n") }
            out.send("data: {\"choices\":[{\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n")
        }
        val seen = mutableListOf<Int>()
        runBlocking { client().reply(request) { if (it.length >= start.length) seen += it.length } }
        assertEquals(start.length + 50, seen.last())
        assertTrue("Shown ${seen.size} times in a second", seen.size <= 4)
    }

    @Test fun theRequestIsBuiltOffTheCallersThread() = runBlocking {
        val caller = Thread.currentThread(); var builder: Thread? = null
        val turns = object : AbstractList<AiTurn>() {
            override val size = 1
            override fun get(index: Int): AiTurn { builder = Thread.currentThread(); return AiTurn(true, "hi") }
        }
        respond { out, _ -> out.head(); out.send("data: {\"choices\":[{\"delta\":{\"content\":\"Hi\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n") }
        client().reply(AiRequest("mock", turns)) { }
        assertTrue(builder != null && builder !== caller)
    }

    @Test fun aTruncatedStreamKeepsItsTextButFails() {
        respond { out, _ -> out.head(); out.send("data: {\"choices\":[{\"delta\":{\"content\":\"Half an ans\"}}]}\n\ndata: {\"choi") }
        val seen = mutableListOf<String>()
        assertEquals("The connection closed before the reply finished.", failure(seen = seen))
        assertEquals("Half an ans", seen.last())
    }

    @Test fun webPagesRedirectsAndProviderErrorsAreExplained() {
        respond { out, _ -> out.head(type = "text/html"); out.send("<html>Sign in to Wi-Fi</html>") }
        assertTrue(failure().startsWith("This address didn't answer with an AI reply."))
        respond { out, _ -> out.head("302 Found", extra = "Location: http://127.0.0.1:${server.localPort}/elsewhere\r\n") }
        assertTrue(failure().startsWith("This address redirects"))
        respond { out, _ -> out.head("429 Too Many Requests", "application/json", "Retry-After: 7\r\n"); out.send("{\"error\":{\"message\":\"Slow down secret-key\"}}") }
        assertEquals("Rate limit reached. Try again in 7 seconds.\nSlow down [redacted]", failure())
        respond { out, _ -> out.head("401 Unauthorized", "application/json"); out.send("{\"error\":{\"message\":\"no\"}}") }
        assertTrue(failure().startsWith("The provider rejected this API key."))
        // The redirect was not followed with the key attached: every request asked for the same address.
        assertEquals(4, requests.size); assertTrue(requests.all { it.startsWith("POST /v1/chat/completions ") })
    }

    @Test fun aSilentOrEndlessServerIsGivenUpOn() {
        val hold = CountDownLatch(1)
        respond { out, _ -> out.head(); hold.await(10, TimeUnit.SECONDS) }
        assertEquals("127.0.0.1 took too long to answer. Try again.", failure(client(read = 200)))
        hold.countDown()
        respond { out, _ -> out.head(); while (true) { out.send(": still here\n\n"); Thread.sleep(10) } }
        assertEquals("This reply took too long, so Droidcast stopped it.", failure(client(total = 300)))
        respond { out, _ -> out.head(); val junk = ": ${"x".repeat(60_000)}\n"; while (true) out.send(junk) }
        assertEquals("The provider sent too much data, so Droidcast stopped it.", failure())
    }

    @Test fun aModelListIsNotWaitedForAsLongAsAReply() {
        fun client() = AiClient(AiEndpoint.parse(AiFormat.OPENAI, "http://127.0.0.1:${server.localPort}/v1", true), "secret-key", 2000, 60_000, 60_000, listMillis = 300)
        val hold = CountDownLatch(1)
        val works = listOf<(OutputStream) -> Unit>({ hold.await(10, TimeUnit.SECONDS) }, { out -> while (true) { out.send(" "); Thread.sleep(10) } })
        for (work in works) {
            respond { out, _ -> out.head(type = "application/json"); work(out) }
            val started = System.nanoTime()
            assertEquals("127.0.0.1 took too long to answer. Try again.", assertThrows(AiFailure::class.java) { runBlocking { client().models() } }.message)
            assertTrue((System.nanoTime() - started) / 1_000_000 < 5000)
        }
        hold.countDown()
    }

    @Test fun anUnreachableServerIsExplained() {
        val client = client(); server.close()
        assertEquals("Couldn't reach 127.0.0.1. Check your connection and the address.", failure(client))
    }

    @Test fun cancellingClosesAConnectionThatIsWaiting() = runBlocking {
        val waiting = CountDownLatch(1); val closed = CountDownLatch(1)
        respond { out, socket ->
            out.head(); out.send("data: {\"choices\":[{\"delta\":{\"content\":\"A\"}}]}\n\n"); waiting.countDown()
            runCatching { socket.getInputStream().read() }; closed.countDown()
        }
        val seen = mutableListOf<String>()
        val job = launch(Dispatchers.Default) { client(read = 60_000).reply(request) { seen += it } }
        withContext(Dispatchers.IO) { assertTrue(waiting.await(5, TimeUnit.SECONDS)) }
        withTimeout(5000) { while (seen.isEmpty()) delay(10); job.cancelAndJoin() }
        withContext(Dispatchers.IO) { assertTrue("The socket stayed open", closed.await(5, TimeUnit.SECONDS)) }
        assertEquals(listOf("A"), seen)
    }

    @Test fun aStoppedReplyIsNotReportedAsCutOff() = runBlocking {
        respond { out, _ -> out.head(); out.send("data: {\"choices\":[{\"delta\":{\"content\":\"A\"}}]}\n\n") }
        val ended = CompletableDeferred<Throwable>()
        launch(Dispatchers.Default) {
            val asked = coroutineContext.job
            try { client().reply(request) { Thread.sleep(200); asked.cancel() } } catch (failure: Throwable) { ended.complete(failure) }
        }
        val failure = withTimeout(5000) { ended.await() }
        assertTrue(failure.toString(), failure is CancellationException)
    }

    @Test fun listsModels() = runBlocking {
        respond { out, _ -> out.head(type = "application/json"); out.send("{\"data\":[{\"id\":\"mock-small\"}]}") }
        assertEquals(listOf("mock-small"), client().models().map { it.id })
        assertTrue(requests.take().startsWith("GET /v1/models "))
        respond { out, _ -> out.head(type = "application/json"); val junk = "x".repeat(60_000); while (true) out.send(junk) }
        assertTrue(assertThrows(AiFailure::class.java) { runBlocking { client().models() } }.message!!.startsWith("The model list is too long"))
    }
}
