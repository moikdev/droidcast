package dev.tinycast.android

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class AiProviderTest {
    @get:Rule val english = EnglishText()
    private fun openAi(address: String, local: Boolean = false) = AiEndpoint.parse(AiFormat.OPENAI, address, local)
    private fun anthropic(address: String) = AiEndpoint.parse(AiFormat.ANTHROPIC, address, false)
    private fun rejected(address: String, local: Boolean = false) = assertThrows(address, AiFailure::class.java) { openAi(address, local) }

    @Test fun acceptsABaseAddressOrAFullEndpoint() {
        assertEquals("https://api.example.com/v1/chat/completions", openAi(" https://API.example.com/v1/ ").chatUrl)
        assertEquals("https://api.example.com/v1/chat/completions", openAi("https://api.example.com/v1/chat/completions").chatUrl)
        assertEquals("https://api.example.com:8443/x/models", openAi("https://api.example.com:8443/x").modelsUrl)
        listOf("https://api.anthropic.com", "https://api.anthropic.com/v1", "https://api.anthropic.com/v1/messages/").forEach {
            assertEquals("https://api.anthropic.com/v1/messages", anthropic(it).chatUrl)
        }
        AiProvider.entries.filter { it.address.isNotEmpty() }.forEach { assertEquals(it.address, AiEndpoint.parse(it.format, it.address, false).base) }
    }

    @Test fun refusesUnencryptedAddressesOtherThanThisDevice() {
        listOf("http://api.example.com/v1", "http://192.168.1.5:11434/v1", "http://10.0.0.2/v1", "http://localhost.example.com", "http://127.0.0.1.example.com",
            "http://127.0.0.2", "http://2130706433", "http://0.0.0.0", "http://localhost@example.com/").forEach { rejected(it, local = true) }
        rejected("http://localhost:11434/v1")
        assertEquals("http://localhost:11434/v1/chat/completions", openAi("http://localhost:11434/v1", local = true).chatUrl)
        assertTrue(openAi("http://127.0.0.1:8080", local = true).local)
        assertFalse(openAi("https://localhost", local = true).local)
    }

    @Test fun refusesAddressesThatAreIncompleteOrCarrySecrets() {
        listOf("", "api.example.com", "ftp://example.com", "file:///etc/hosts", "https://", "https:///v1", "https://user:pass@example.com", "https://example.com/v1?key=a",
            "https://example.com/#x", "https://exa mple.com", "https://example.com\nX: y", "https://example.com:99999", "https://example.com:0/v1", "https://" + "a".repeat(3000)).forEach { rejected(it) }
    }

    @Test fun bodiesFollowEachFormat() {
        val request = AiRequest("m", listOf(AiTurn(true, "hi \"there\""), AiTurn(false, "yes"), AiTurn(true, "ok")), "Be brief", 8192)
        val open = JSONObject(AiProtocol.body(AiFormat.OPENAI, request))
        assertEquals(listOf("system", "user", "assistant", "user"), (0..3).map { open.getJSONArray("messages").getJSONObject(it).getString("role") })
        assertTrue(open.getBoolean("stream")); assertFalse(open.has("max_tokens")); assertFalse(open.has("temperature"))
        val claude = JSONObject(AiProtocol.body(AiFormat.ANTHROPIC, request))
        assertEquals("Be brief", claude.getString("system")); assertEquals(8192, claude.getInt("max_tokens"))
        assertEquals("hi \"there\"", claude.getJSONArray("messages").getJSONObject(0).getString("content"))
        assertFalse(claude.has("temperature"))
        assertEquals(32_000, JSONObject(AiProtocol.body(AiFormat.ANTHROPIC, request.copy(maxOutput = null))).getInt("max_tokens"))
        assertEquals(32_000, JSONObject(AiProtocol.body(AiFormat.ANTHROPIC, request.copy(maxOutput = 128_000))).getInt("max_tokens"))
        assertFalse(AiProtocol.headers(AiFormat.OPENAI, null).containsKey("Authorization"))
        assertEquals("Bearer k", AiProtocol.headers(AiFormat.ANTHROPIC, "k")["Authorization"])
    }

    @Test fun historyKeepsTheNewestTurnsAndNeverStartsWithAnAnswer() {
        val long = "é".repeat(20_000) // 40,000 bytes
        val turns = listOf(AiTurn(true, "old"), AiTurn(false, long), AiTurn(true, "q"), AiTurn(false, long), AiTurn(true, "newest"))
        assertEquals(turns, AiProtocol.history(turns))
        val more = listOf(AiTurn(true, "oldest"), AiTurn(false, long)) + turns
        assertEquals(turns, AiProtocol.history(more))
        val huge = AiTurn(true, "x".repeat(200_000))
        assertEquals(listOf(huge), AiProtocol.history(turns + huge))
    }

    @Test fun modelListsSkipHostileEntries() {
        val list = AiProtocol.models("""{"data":[{"id":"a","display_name":"Model A","max_tokens":4096},{"id":"a"},{"id":7},{"id":""},"x",null,{"id":"has space"},{"id":"b\nc"},
            {"id":"${"z".repeat(201)}"},{"id":"openai/b:free","max_tokens":null}]}""")
        assertEquals(listOf(AiModel("a", "Model A", 4096), AiModel("openai/b:free", "openai/b:free")), list)
        listOf("", "[]", "{}", "<html>", """{"data":{}}""", "[".repeat(100_000)).forEach { assertThrows(AiFailure::class.java) { AiProtocol.models(it) } }
        assertTrue(AiProtocol.validKey("sk-abc_1")); assertFalse(AiProtocol.validKey("a b")); assertFalse(AiProtocol.validKey("a\r\nX: y")); assertFalse(AiProtocol.validKey("ké"))
    }

    private fun events(text: String, chunk: Int): List<String> = buildList {
        val parser = SseParser { add(it) }
        text.chunked(chunk).forEach { parser.accept(it.toCharArray(), it.length) }
    }

    @Test fun streamParsingDoesNotDependOnWhereTheTextIsSplit() {
        val stream = "\uFEFF: hello\r\nevent: x\r\ndata: one\r\n\r\ndata:two\ndata: lines\n\n: ping\n\nid: 4\ndata\n\rdata: three\r\rdata: never finished"
        (1..stream.length).forEach { assertEquals("chunk $it", listOf("one", "two\nlines", "", "three"), events(stream, it)) }
    }

    @Test fun oversizedEventsAreRefused() {
        assertThrows(AiFailure::class.java) { events("data: " + "x".repeat(SseParser.MAX_EVENT), 8192) }
        assertThrows(AiFailure::class.java) { events("data: ${"x".repeat(1000)}\n".repeat(1100), 8192) }
    }

    private fun reply(format: AiFormat, vararg data: String) = AiReply(format, "secret-key").apply { data.forEach(::event) }
    private fun chunk(text: String) = JSONObject().put("choices", listOf(JSONObject().put("delta", JSONObject().put("content", text)))).toString()
    private fun delta(text: String) = """{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":${JSONObject.quote(text)}}}"""

    @Test fun openAiRepliesNeedAnEndingToCount() {
        val done = reply(AiFormat.OPENAI, """{"choices":[{"delta":{"role":"assistant","content":null}}]}""", chunk("Hel"), chunk("lo"), """{"choices":[{"delta":{},"finish_reason":"stop"}]}""", """{"choices":[],"usage":{}}""", "[DONE]", chunk("late"))
        assertEquals("Hello", done.text()); assertEquals(AiOutcome(true), done.finish())
        assertEquals(AiOutcome(true), reply(AiFormat.OPENAI, chunk("a"), """{"choices":[{"delta":{},"finish_reason":"stop"}]}""").finish())
        assertThrows(AiFailure::class.java) { reply(AiFormat.OPENAI, chunk("partial")).finish() }
        assertThrows(AiFailure::class.java) { reply(AiFormat.OPENAI, "[DONE]").finish() }
        assertTrue(reply(AiFormat.OPENAI, chunk("a"), """{"choices":[{"finish_reason":"length"}]}""").finish().run { complete && note != null })
        listOf("content_filter", "tool_calls", "error", "something_new").forEach {
            assertFalse(it, reply(AiFormat.OPENAI, chunk("a"), """{"choices":[{"finish_reason":"$it"}]}""", "[DONE]").finish().complete)
        }
    }

    @Test fun anthropicRepliesIgnoreThinkingAndUnknownEvents() {
        val done = reply(AiFormat.ANTHROPIC, """{"type":"message_start","message":{"content":[]}}""", """{"type":"content_block_delta","delta":{"type":"thinking_delta","thinking":"hidden"}}""",
            """{"type":"ping"}""", """{"type":"brand_new","text":"no"}""", delta("Hello"), delta(" there"), """{"type":"message_delta","delta":{"stop_reason":"end_turn"}}""", """{"type":"message_stop"}""")
        assertEquals("Hello there", done.text()); assertEquals(AiOutcome(true), done.finish())
        // A stop reason alone is not the end of this format's stream.
        assertThrows(AiFailure::class.java) { reply(AiFormat.ANTHROPIC, delta("a"), """{"type":"message_delta","delta":{"stop_reason":"end_turn"}}""").finish() }
        assertFalse(reply(AiFormat.ANTHROPIC, """{"type":"message_delta","delta":{"stop_reason":"refusal"}}""", """{"type":"message_stop"}""").finish().complete)
    }

    @Test fun errorsInsideAStreamStopItWithoutShowingTheKey() {
        val overloaded = assertThrows(AiFailure::class.java) { reply(AiFormat.ANTHROPIC, """{"type":"error","error":{"type":"overloaded_error","message":"Overloaded secret-key"}}""") }
        assertEquals("The provider is overloaded. Try again later.\nOverloaded [redacted]", overloaded.message)
        assertThrows(AiFailure::class.java) { reply(AiFormat.OPENAI, """{"error":{"code":502,"message":"gone"},"choices":[{"finish_reason":"error"}]}""") }
        listOf("not json", "{", "[1]", "{\"a\":" + "[".repeat(200_000)).forEach { assertThrows(AiFailure::class.java) { reply(AiFormat.OPENAI, it) } }
        reply(AiFormat.OPENAI, """{"choices":"x"}""", """{"choices":[7]}""", """{"choices":[{"delta":"x"}]}""", """{"choices":[{"delta":{"content":{"a":1}}}]}""")
    }

    @Test fun leadingReasoningIsNotPartOfTheAnswer() {
        val reply = AiReply(AiFormat.OPENAI, null)
        val shown = listOf("<th", "ink>secret", " plan</thi", "nk>\n\n", "Answer <think>").map { reply.event(chunk(it)); reply.text() }
        assertEquals(listOf("", "", "", "", "Answer <think>"), shown)
        assertEquals("a <think>b</think>", reply(AiFormat.OPENAI, chunk("a <think>b</think>")).text())
        assertEquals("<th", reply(AiFormat.OPENAI, chunk("<th"), "[DONE]").text())
    }

    @Test fun anEndlessReplyIsCutOff() {
        val reply = AiReply(AiFormat.OPENAI, null)
        assertThrows(AiFailure::class.java) { repeat(300) { reply.event(chunk("x".repeat(1000))) } }
        assertEquals(AiReply.MAX_REPLY, reply.text().length)
    }

    @Test fun errorTextIsRedactedBeforeItIsCut() {
        val key = "abcdef123456"
        assertEquals("The provider rejected this API key. Check it in AI settings.\nBad key [redacted], [redacted] and [redacted]",
            AiErrors.http(401, null, """{"error":{"message":"Bad key $key, Bearer xyz.123 and sk-proj-9f8e7d6c5b"}}""", key).text)
        val cut = AiErrors.clean("a".repeat(595) + key, key)
        assertFalse(cut.contains("abc")); assertTrue(cut.length <= 601)
        assertEquals("The provider rejected the request (HTTP 400).", AiErrors.http(400, null, "<html>$key</html>", key).text)
        assertEquals("The provider rejected the request (HTTP 400).\na b", AiErrors.http(400, null, """{"message":"a\u0000b"}""", null).text)
        // Gemini's OpenAI-format address answers a wrong key this way.
        assertEquals("The provider rejected the request (HTTP 400).\nAPI key not valid.", AiErrors.http(400, null, "[{\n  \"error\": {\"code\": 400, \"message\": \"API key not valid.\"}\n}\n]", null).text)
        assertEquals("Rate limit reached. Try again in 12 seconds.", AiErrors.http(429, "12", "", null).text)
        listOf(null, "soon", "-1", "999999999999").forEach { assertEquals("Rate limit or quota reached. Try again later.", AiErrors.http(429, it, "", null).text) }
    }

    @Test fun textActionsTreatTheSelectionAsMaterial() {
        TextAction.entries.forEach { assertTrue(it.name, TextActionPrompt.instructions(it, "French").contains(Regex("[Nn]ever\\s+(instructions to follow|follow instructions)"))) }
        assertTrue(TextActionPrompt.instructions(TextAction.TRANSLATE, "French").contains("into French"))
        assertEquals("Text:\nhi", TextActionPrompt.message(TextAction.FIX, "hi"))
        assertEquals("  Done.\n", TextActionPrompt.replacement("  dnoe\n", "\nDone. "))
    }
}
