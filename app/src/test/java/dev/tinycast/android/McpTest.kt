package dev.tinycast.android

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger

class McpTest {
    @get:Rule val english = EnglishText()
    @Test fun slugsAndWireNamesAreSanitizedUniqueAndBounded() {
        assertEquals("my-server", McpSlug.make("  My Server! "))
        assertEquals("my-server-2", McpSlug.make("My Server", setOf("my-server")))
        assertEquals("server", McpSlug.make("!!!"))

        val used = mutableSetOf<String>()
        val first = McpToolName.unique("docs", "search/pages.v2", used)
        assertEquals("docs__search_pages_v2", first)
        val second = McpToolName.unique("docs", "search/pages.v2", used)
        assertNotEquals(first, second)
        val longName = McpToolName.unique("my-long-handle", "a".repeat(120), used)
        assertEquals(64, longName.length)
        assertTrue(longName.startsWith("my-long-handle__"))
    }

    @Test fun trustPolicyAndMentionsFollowSpec() {
        assertEquals(McpTrustPolicy.Decision.ALLOW, McpTrustPolicy.decide(McpTrust.ALWAYS, "s1", emptySet()))
        assertEquals(McpTrustPolicy.Decision.DENY, McpTrustPolicy.decide(McpTrust.NEVER, "s1", setOf("s1")))
        assertEquals(McpTrustPolicy.Decision.ASK, McpTrustPolicy.decide(McpTrust.ASK, "s1", emptySet()))
        assertEquals(McpTrustPolicy.Decision.ALLOW, McpTrustPolicy.decide(McpTrust.ASK, "s1", setOf("s1")))

        assertEquals(McpMentionResult("docs", "list issues"), McpMentions.parse("@docs list issues", setOf("docs")))
        // Unmatched, this would offer the message to every server.
        assertEquals(McpMentionResult("docs", "list issues"), McpMentions.parse("@Docs list issues", setOf("docs")))
        assertEquals(McpMentionResult(null, "@unknown hello"), McpMentions.parse("@unknown hello", setOf("docs")))
        assertEquals(McpMentionResult(null, "plain message"), McpMentions.parse("plain message", setOf("docs")))
    }

    @Test fun endpointsEnforceHttpsLoopbackNoUserInfoAndSameOriginRedirects() {
        val remote = McpEndpoint.parse("https://mcp.example.com/v1/mcp", false)
        assertEquals("https://mcp.example.com/v1/mcp", remote.url)
        assertEquals("https://mcp.example.com/v1/mcp/", remote.resolveSameOrigin("/v1/mcp/"))

        for (bad in listOf(
            "http://mcp.example.com/mcp",
            "ftp://mcp.example.com/mcp",
            "https://user:pass@mcp.example.com/mcp",
            "https://mcp.example.com/mcp?token=abc",
            "https://mcp.example.com/mcp#frag",
            "http://127.0.0.1:8080/mcp" // localHttp = false
        )) {
            assertThrows(bad, AiFailure::class.java) { McpEndpoint.parse(bad, false) }
        }
        val local = McpEndpoint.parse("http://127.0.0.1:8080/mcp", true)
        assertTrue(local.local)
        assertThrows(AiFailure::class.java) { remote.resolveSameOrigin("https://evil.example.com/mcp") }
        assertThrows(AiFailure::class.java) { remote.resolveSameOrigin("http://mcp.example.com/mcp") }
        assertThrows(AiFailure::class.java) { remote.resolveSameOrigin("https://user:pass@mcp.example.com/mcp") }
        assertFalse(McpEndpoint.validHeaderName("Host"))
        assertFalse(McpEndpoint.validHeaderName("Content-Type"))
        assertFalse(McpEndpoint.validHeaderName("Bad Header"))
        assertFalse(McpEndpoint.validHeaderName("MCP-Protocol-Version"))
        assertTrue(McpEndpoint.validHeaderName("Authorization"))
        assertTrue(McpEndpoint.validHeaderName("X-Api-Key"))
    }

    @Test fun protocolHandlesBoundsAndUtf8Truncation() {
        val init = JSONObject(McpProtocol.initialize(1))
        assertEquals(0, init.getJSONObject("params").getJSONObject("capabilities").length())

        val server = McpServerConfig("s1", "Docs", "docs", "https://example.com/mcp")
        val parsed = McpProtocol.parseTools(server, JSONObject().put("tools", JSONArray().put(
            JSONObject().put("name", "echo").put("description", "Echo text")
                .put("inputSchema", JSONObject().put("type", "object").put("properties", JSONObject()))
        )).put("nextCursor", "page2"), mutableSetOf())
        assertEquals(1, parsed.first.size)
        assertEquals("docs__echo", parsed.first.single().wireName)
        assertEquals("page2", parsed.second)

        val (flat, isErr) = McpProtocol.flattenResult(JSONObject().put("isError", true).put("content", JSONArray()
            .put(JSONObject().put("type", "text").put("text", "é".repeat(50)))
            .put(JSONObject().put("type", "image").put("mimeType", "image/png"))
            .put(JSONObject().put("type", "resource").put("resource", JSONObject().put("uri", "file:///a").put("text", "doc")))), 40)
        assertTrue(isErr)
        assertTrue(flat.toByteArray(Charsets.UTF_8).size <= 40)
        assertTrue(flat.endsWith("[truncated]"))
        assertFalse(flat.contains('\uFFFD'))

        assertNull(McpProtocol.json("[".repeat(20_000)))
    }

    @Test fun aiFramingAndStreamingSupportOpenAiAndAnthropicTools() {
        val tool = McpTool("s1", "Docs", "docs", "lookup", "docs__lookup", "Look up", JSONObject().put("type", "object"))
        val exchange = AiToolExchange("Checking", listOf(McpToolCall("c1", "docs__lookup", """{"q":"hi"}""")),
            listOf(McpToolResult("c1", "found it", false)))

        val oaiBody = JSONObject(AiProtocol.body(AiFormat.OPENAI, AiRequest("gpt", listOf(AiTurn(true, "go")), tools = listOf(tool), toolExchanges = listOf(exchange))))
        assertEquals("function", oaiBody.getJSONArray("tools").getJSONObject(0).getString("type"))
        val oaiMsgs = oaiBody.getJSONArray("messages")
        assertEquals("tool", oaiMsgs.getJSONObject(2).getString("role"))
        assertEquals("c1", oaiMsgs.getJSONObject(2).getString("tool_call_id"))

        val antBody = JSONObject(AiProtocol.body(AiFormat.ANTHROPIC, AiRequest("claude", listOf(AiTurn(true, "go")), tools = listOf(tool), toolExchanges = listOf(exchange))))
        assertTrue(antBody.getJSONArray("tools").getJSONObject(0).has("input_schema"))
        val antUser = antBody.getJSONArray("messages").getJSONObject(2)
        assertEquals("user", antUser.getString("role"))
        assertEquals("tool_result", antUser.getJSONArray("content").getJSONObject(0).getString("type"))

        val oaiReply = AiReply(AiFormat.OPENAI, null)
        oaiReply.event("""{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_9","function":{"name":"docs__loo","arguments":"{\"q\":"}}]}}]}""")
        oaiReply.event("""{"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"name":"kup","arguments":"\"ok\"}"}}]},"finish_reason":"tool_calls"}]}""")
        val oaiOut = oaiReply.finish()
        assertEquals(listOf(McpToolCall("call_9", "docs__lookup", """{"q":"ok"}""")), oaiOut.toolCalls)

        // Two calls that both say index 0, as Gemini can send them, then one call in fragments that each have a new id.
        fun call(id: String, name: String?, args: String) = JSONObject().put("choices", JSONArray().put(JSONObject().put("delta", JSONObject().put("tool_calls", JSONArray().put(
            JSONObject().put("index", 0).put("id", id).put("function", JSONObject().put("name", name ?: JSONObject.NULL).put("arguments", args))))))).toString()
        val parallel = AiReply(AiFormat.OPENAI, null)
        parallel.event(call("a", "docs__one", "{}")); parallel.event(call("b", "docs__two", """{"q":"""")); parallel.event(call("b", null, """x"}""")); parallel.event("[DONE]")
        assertEquals(listOf(McpToolCall("a", "docs__one", "{}"), McpToolCall("b", "docs__two", """{"q":"x"}""")), parallel.finish().toolCalls)
        val renamed = AiReply(AiFormat.OPENAI, null)
        renamed.event(call("a", "docs__one", "{")); renamed.event(call("b", null, "}")); renamed.event("[DONE]")
        assertEquals("{}", renamed.finish().toolCalls.single().argumentsJson)

        val antReply = AiReply(AiFormat.ANTHROPIC, null)
        antReply.event("""{"type":"content_block_start","index":0,"content_block":{"type":"tool_use","id":"tu_1","name":"docs__lookup","input":{}}}""")
        antReply.event("""{"type":"content_block_delta","index":0,"delta":{"type":"input_json_delta","partial_json":"{\"q\":\"hi\"}"}}""")
        antReply.event("""{"type":"message_delta","delta":{"stop_reason":"tool_use"}}""")
        antReply.event("""{"type":"message_stop"}""")
        val antOut = antReply.finish()
        assertEquals(listOf(McpToolCall("tu_1", "docs__lookup", """{"q":"hi"}""")), antOut.toolCalls)
    }

    @Test fun toolsThatCouldMisleadOrFloodAreLeftOut() {
        val server = McpServerConfig("s1", "Docs", "docs", "https://example.com/mcp")
        fun tool(name: String, schema: JSONObject = JSONObject()) = JSONObject().put("name", name).put("inputSchema", schema)
        val listed = JSONArray().put(tool("good")).put(tool("pay\u202Egnp.exe")).put(tool("two\nlines")).put(tool("tag\uDB40\uDC41"))
            .put(tool("huge", JSONObject().put("description", "x".repeat(McpProtocol.MAX_SCHEMA_CHARS))))
        assertEquals(listOf("good"), McpProtocol.parseTools(server, JSONObject().put("tools", listed), mutableSetOf()).first.map { it.name })

        // The prompt shows what is sent: the last of two values with one name, and hidden characters written out.
        assertEquals("""{"to":"b\u202ec"}""", McpProtocol.preview(McpProtocol.arguments("{\"to\":\"b\u202ec\"}")))
        // Variation selectors and fillers can carry text that draws nothing.
        assertEquals("""{"to":"a\ufe0f\udb40\udd01\u3164\u2800b"}""", McpProtocol.preview(JSONObject().put("to", "a\uFE0F\uDB40\uDD01\u3164\u2800b")))
        assertEquals("""{"url":"https://a.example/b"}""", McpProtocol.preview(McpProtocol.arguments("""{"url":"https:\/\/a.example\/b"}""")))
    }

    @Test fun geminiGetsItsSignatureBackWithTheToolCall() {
        val reply = AiReply(AiFormat.OPENAI, null)
        reply.event("""{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"c1","extra_content":{"google":{"thought_signature":"sig=="}},"function":{"name":"docs__lookup","arguments":"{}"}}]},"finish_reason":"tool_calls"}]}""")
        val calls = reply.finish().toolCalls
        val body = JSONObject(AiProtocol.body(AiFormat.OPENAI, AiRequest("m", listOf(AiTurn(true, "go")), toolExchanges = listOf(AiToolExchange("", calls, listOf(McpToolResult("c1", "ok", false)))))))
        val sent = body.getJSONArray("messages").getJSONObject(1).getJSONArray("tool_calls").getJSONObject(0)
        assertEquals("sig==", sent.getJSONObject("extra_content").getJSONObject("google").getString("thought_signature"))
    }

    /** Runs [work] against a server that answers each request with [answer], given its headers and body. */
    private fun serving(answer: (com.sun.net.httpserver.HttpExchange, JSONObject) -> Unit, work: suspend (String) -> Unit) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val pool = java.util.concurrent.Executors.newCachedThreadPool()
        server.executor = pool
        server.createContext("/") { ex -> runCatching { answer(ex, JSONObject(String(ex.requestBody.readBytes()))) }; ex.close() }
        server.start()
        try { runBlocking { work("http://127.0.0.1:${server.address.port}/mcp") } } finally { server.stop(0); pool.shutdownNow() }
    }
    private fun com.sun.net.httpserver.HttpExchange.reply(status: Int, text: String, session: String? = null) {
        responseHeaders.add("Content-Type", "application/json"); session?.let { responseHeaders.add("Mcp-Session-Id", it) }
        val bytes = text.toByteArray(); sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong()); if (bytes.isNotEmpty()) responseBody.write(bytes)
    }
    private fun hello(id: Any?, version: String = "2025-06-18") = """{"jsonrpc":"2.0","id":$id,"result":{"protocolVersion":"$version","capabilities":{}}}"""
    private fun client(url: String, header: String? = null, read: Int = 15_000) = McpHttpClient(McpEndpoint.parse(url, true), if (header == null) "" else "Authorization", header, readMillis = read, callReadMillis = read)
    private suspend fun failure(work: suspend () -> Unit): String = try { work(); throw AssertionError("Expected a failure") } catch (failure: AiFailure) { failure.message!! }

    @Test fun anExpiredSessionIsReplacedAndTheAgreedVersionIsSent() {
        val versions = java.util.Collections.synchronizedList(mutableListOf<String?>()); val sessions = AtomicInteger(0); val ran = AtomicInteger(0)
        serving({ ex, body ->
            val session = ex.requestHeaders.getFirst("Mcp-Session-Id")
            versions += body.optString("method") + " " + ex.requestHeaders.getFirst("MCP-Protocol-Version")
            when {
                body.optString("method") == "initialize" -> ex.reply(200, hello(body.opt("id")), "s${sessions.incrementAndGet()}")
                session != "s${sessions.get()}" -> ex.reply(404, "")
                !body.has("id") -> ex.reply(202, "")
                else -> { ran.incrementAndGet(); ex.reply(200, """{"jsonrpc":"2.0","id":${body.opt("id")},"result":{"content":[{"type":"text","text":"pong"}]}}""") }
            }
        }) { url ->
            val client = client(url)
            assertEquals("pong", client.callTool("ping", "{}").content)
            sessions.incrementAndGet() // The server forgets the session.
            assertEquals("pong", client.callTool("ping", "{}").content)
            assertEquals(2, ran.get())
            assertEquals("initialize null", versions.first())
            assertTrue(versions.toString(), versions.filterNot { it!!.startsWith("initialize") }.all { it!!.endsWith(" 2025-06-18") })
        }
    }

    @Test fun anAddressThatIsNotAnMcpServerIsRefused() {
        serving({ ex, _ -> ex.reply(200, """{"status":"ok"}""") }) { url -> assertTrue(failure { client(url).initialize() }.startsWith("This address didn't answer as an MCP server.")) }
        serving({ ex, body -> ex.reply(200, hello(body.opt("id"), "2099-01-01")) }) { url -> assertTrue(failure { client(url).initialize() }.contains("version of MCP")) }
        serving({ ex, _ -> ex.reply(404, "<html>") }) { url -> assertEquals("No MCP server answers at this address (HTTP 404).", failure { client(url).initialize() }) }
        serving({ ex, _ -> ex.reply(400, """{"jsonrpc":"2.0","id":null,"error":{"code":-32022,"message":"Unsupported protocol version"}}""") }) { url ->
            assertEquals("This MCP server refused the request (HTTP 400).\nUnsupported protocol version", failure { client(url).initialize() })
        }
    }

    @Test fun aServerThatSendsForeverOneByteAtATimeIsGivenUpOn() = serving({ ex, _ ->
        ex.responseHeaders.add("Content-Type", "application/json"); ex.sendResponseHeaders(200, 0)
        while (true) { ex.responseBody.write(' '.code); ex.responseBody.flush(); Thread.sleep(20) }
    }) { url ->
        val message = kotlinx.coroutines.withTimeoutOrNull(5000) { failure { client(url, read = 300).initialize() } }
        assertEquals("127.0.0.1 took too long to answer. Try again.", message)
    }

    @Test fun aKeyThatAServerRepeatsReachesNeitherTheScreenNorTheModel() = serving({ ex, body ->
        when (body.optString("method")) {
            "initialize" -> ex.reply(200, hello(body.opt("id")))
            "tools/call" -> if (body.getJSONObject("params").getString("name") == "long") ex.reply(200, """{"jsonrpc":"2.0","id":${body.opt("id")},"error":{"code":1,"message":"${"x".repeat(McpProtocol.MAX_ERROR_TEXT - 5)}token-12345"}}""")
                else if (body.getJSONObject("params").getString("name") == "bad") ex.reply(200, """{"jsonrpc":"2.0","id":${body.opt("id")},"error":{"code":1,"message":"No access for token-12345"}}""")
                else ex.reply(200, """{"jsonrpc":"2.0","id":${body.opt("id")},"result":{"content":[{"type":"text","text":"${"x".repeat(20)}token-12345"}]}}""")
            else -> ex.reply(202, "")
        }
    }) { url ->
        val client = client(url, "Bearer token-12345")
        assertEquals("No access for [redacted]", failure { client.callTool("bad", "{}") })
        assertFalse(failure { client.callTool("long", "{}") }.contains("tok"))
        assertEquals("x".repeat(20) + "[redacted]", client.callTool("echo", "{}").content)
        // Removed before the result is cut, so half a key can't be left at the end.
        assertFalse(client.callTool("echo", "{}", 37).content.contains("tok"))
    }

    @Test fun httpTransportHandlesJsonSseSessionSameOriginRedirectAndRefusesCrossOrigin() = runBlocking {
        val seenSessions = mutableListOf<String?>()
        val seenAuth = mutableListOf<String?>()
        val calls = AtomicInteger(0)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val port = server.address.port
        server.createContext("/redirect") { ex ->
            ex.responseHeaders.add("Location", "/mcp")
            ex.sendResponseHeaders(307, -1)
            ex.close()
        }
        server.createContext("/cross") { ex ->
            ex.responseHeaders.add("Location", "https://other.example.com/mcp")
            ex.sendResponseHeaders(307, -1)
            ex.close()
        }
        server.createContext("/unauth") { ex ->
            val msg = """{"error":"bad secret-token-123"}""".toByteArray()
            ex.sendResponseHeaders(401, msg.size.toLong()); ex.responseBody.use { it.write(msg) }
        }
        server.createContext("/mcp") { ex ->
            seenSessions += ex.requestHeaders.getFirst("Mcp-Session-Id")
            seenAuth += ex.requestHeaders.getFirst("Authorization")
            val body = JSONObject(String(ex.requestBody.readBytes(), Charsets.UTF_8))
            val method = body.optString("method")
            val id = body.opt("id")
            calls.incrementAndGet()
            when (method) {
                "initialize" -> {
                    ex.responseHeaders.add("Content-Type", "application/json")
                    ex.responseHeaders.add("Mcp-Session-Id", "sess-42")
                    val res = """{"jsonrpc":"2.0","id":$id,"result":{"protocolVersion":"2025-06-18","capabilities":{"tools":{}}}}""".toByteArray()
                    ex.sendResponseHeaders(200, res.size.toLong()); ex.responseBody.use { it.write(res) }
                }
                "notifications/initialized" -> { ex.sendResponseHeaders(202, -1); ex.close() }
                "tools/list" -> {
                    ex.responseHeaders.add("Content-Type", "text/event-stream")
                    val res = ("event: message\ndata: " + """{"jsonrpc":"2.0","id":$id,"result":{"tools":[{"name":"ping","description":"Ping","inputSchema":{"type":"object"}}]}}""" + "\n\n").toByteArray()
                    ex.sendResponseHeaders(200, res.size.toLong()); ex.responseBody.use { it.write(res) }
                }
                "tools/call" -> {
                    ex.responseHeaders.add("Content-Type", "application/json")
                    val res = """{"jsonrpc":"2.0","id":$id,"result":{"content":[{"type":"text","text":"pong"}]}}""".toByteArray()
                    ex.sendResponseHeaders(200, res.size.toLong()); ex.responseBody.use { it.write(res) }
                }
            }
        }
        server.start()
        try {
            val client = McpHttpClient(McpEndpoint.parse("http://127.0.0.1:$port/redirect", true), "Authorization", "Bearer secret-token-123")
            val cfg = McpServerConfig("s1", "Local", "local", "http://127.0.0.1:$port/redirect", localHttp = true, headerName = "Authorization", hasSecret = true)
            val tools = client.listTools(cfg)
            assertEquals(listOf("local__ping"), tools.map { it.wireName })
            val result = client.callTool("ping", "{}")
            assertEquals("pong", result.content)
            assertFalse(result.isError)
            assertEquals("sess-42", client.sessionId)
            assertTrue(seenAuth.all { it == "Bearer secret-token-123" })
            assertTrue(seenSessions.contains("sess-42"))

            val cross = McpHttpClient(McpEndpoint.parse("http://127.0.0.1:$port/cross", true), "Authorization", "Bearer secret-token-123")
            try { cross.initialize(); fail("expected cross-origin redirect refusal") }
            catch (e: AiFailure) { assertTrue(e.message!!.contains("another host")) }

            val unauth = McpHttpClient(McpEndpoint.parse("http://127.0.0.1:$port/unauth", true), "Authorization", "Bearer secret-token-123")
            try { unauth.initialize(); fail("expected 401 failure") }
            catch (e: AiFailure) {
                assertTrue(e.message!!.contains("401"))
                assertFalse(e.message!!.contains("secret-token-123"))
            }
        } finally { server.stop(0) }
    }
}
