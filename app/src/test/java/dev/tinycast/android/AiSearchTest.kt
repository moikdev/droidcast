package dev.tinycast.android

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Event and body shapes follow the providers' own documentation. No provider is contacted. */
class AiSearchTest {
    @get:Rule val english = EnglishText()
    private val ask = AiRequest("m", listOf(AiTurn(true, "news?")), "Be brief", search = true)
    private val tool = McpTool("s", "s", "Server", "look", "mcp__s__look", "Looks", JSONObject().put("type", "object"))

    @Test fun searchIsOfferedOnlyAtTheProvidersOwnAddress() {
        fun offered(provider: AiProvider, address: String = provider.address, local: Boolean = false) = AiSearch.offered(provider, AiEndpoint.parse(provider.format, address, local))
        assertTrue(offered(AiProvider.OPENAI)); assertTrue(offered(AiProvider.ANTHROPIC)); assertTrue(offered(AiProvider.OPENROUTER)); assertTrue(offered(AiProvider.OPENROUTER, "https://eu.openrouter.ai/api/v1"))
        assertFalse(offered(AiProvider.GEMINI)); assertFalse(offered(AiProvider.CUSTOM, "https://api.openai.com/v1"))
        listOf("https://gateway.example/v1", "https://api.openai.com.example/v1", "https://notopenrouter.ai/v1").forEach { address ->
            listOf(AiProvider.OPENAI, AiProvider.OPENROUTER, AiProvider.ANTHROPIC).forEach { assertFalse("$it $address", offered(it, address)) }
        }
        assertTrue(offered(AiProvider.OPENAI, "http://127.0.0.1:8080/v1", local = true)); assertFalse(offered(AiProvider.CUSTOM, "http://127.0.0.1:8080/v1", local = true))
    }

    @Test fun nothingAboutSearchIsSentWhileItIsOff() {
        for (provider in AiProvider.entries) {
            val request = ask.copy(provider = provider, search = false)
            assertFalse(AiResponses.uses(request)); assertFalse(AiProtocol.body(provider.format, request).contains("web_search"))
        }
    }

    @Test fun eachProviderGetsItsOwnSearchTool() {
        val claude = JSONObject(AiProtocol.body(AiFormat.ANTHROPIC, ask.copy(provider = AiProvider.ANTHROPIC, tools = listOf(tool)))).getJSONArray("tools")
        assertEquals("mcp__s__look", claude.getJSONObject(0).get("name"))
        claude.getJSONObject(1).let { assertEquals("web_search_20250305", it.get("type")); assertEquals("web_search", it.get("name")); assertEquals(5, it.get("max_uses")) }

        val open = JSONObject(AiResponses.body(ask.copy(provider = AiProvider.OPENAI, effort = "low", tools = listOf(tool))))
        assertFalse(open.getBoolean("store")); assertTrue(open.getBoolean("stream")); assertEquals("Be brief", open.get("instructions")); assertEquals("low", open.getJSONObject("reasoning").get("effort"))
        assertEquals("news?", open.getJSONArray("input").getJSONObject(0).get("content")); assertFalse(open.has("messages"))
        open.getJSONArray("tools").let {
            assertEquals("function", it.getJSONObject(0).get("type")); assertEquals("mcp__s__look", it.getJSONObject(0).get("name"))
            assertEquals("web_search", it.getJSONObject(1).get("type"))
            assertEquals("No place is claimed", setOf("type"), it.getJSONObject(1).getJSONObject("user_location").keys().asSequence().toSet())
        }
        val router = JSONObject(AiResponses.body(ask.copy(provider = AiProvider.OPENROUTER))).getJSONArray("tools").getJSONObject(0)
        assertEquals("openrouter:web_search", router.get("type")); assertEquals(5, router.getJSONObject("parameters").get("max_uses"))
    }

    @Test fun filesAndToolResultsFollowTheResponsesFormat() {
        val files = listOf(AiFile("a.pdf", pdf = byteArrayOf(1), pages = 1), AiFile("b.png", jpeg = byteArrayOf(2)))
        val output = """[{"type":"reasoning","encrypted_content":"x"},{"type":"function_call","call_id":"c1","name":"mcp__s__look","arguments":"{}"}]"""
        val body = JSONObject(AiResponses.body(ask.copy(provider = AiProvider.OPENROUTER, turns = listOf(AiTurn(true, "read", files)),
            toolExchanges = listOf(AiToolExchange("", listOf(McpToolCall("c1", "mcp__s__look", "{}")), listOf(McpToolResult("c1", "found", false)), output)))))
        val input = body.getJSONArray("input")
        val parts = input.getJSONObject(0).getJSONArray("content")
        assertEquals(listOf("input_text", "input_file", "input_image"), (0..2).map { parts.getJSONObject(it).get("type") })
        assertEquals("data:application/pdf;base64,AQ==", parts.getJSONObject(1).get("file_data")); assertEquals("data:image/jpeg;base64,Ag==", parts.getJSONObject(2).get("image_url"))
        assertEquals(listOf("reasoning", "function_call", "function_call_output"), (1..3).map { input.getJSONObject(it).get("type") })
        assertEquals("c1", input.getJSONObject(3).get("call_id")); assertEquals("found", input.getJSONObject(3).get("output"))
        assertEquals("file-parser", body.getJSONArray("plugins").getJSONObject(0).get("id"))
    }

    private fun anthropic(vararg data: String) = AiReply(AiFormat.ANTHROPIC, "secret-key").apply { data.forEach(::event) }
    private fun text(text: String, index: Int = 0) = """{"type":"content_block_delta","index":$index,"delta":{"type":"text_delta","text":${JSONObject.quote(text)}}}"""
    private fun stop(index: Int) = """{"type":"content_block_stop","index":$index}"""
    private fun end(reason: String) = arrayOf("""{"type":"message_delta","delta":{"stop_reason":"$reason"}}""", """{"type":"message_stop"}""")
    private fun searching(id: String, index: Int) = """{"type":"content_block_start","index":$index,"content_block":{"type":"server_tool_use","id":"$id","name":"web_search","input":{}}}"""
    private fun input(part: String, index: Int) = JSONObject().put("type", "content_block_delta").put("index", index).put("delta", JSONObject().put("type", "input_json_delta").put("partial_json", part)).toString()
    private fun found(id: String, index: Int, content: String = "[]") = """{"type":"content_block_start","index":$index,"content_block":{"type":"web_search_tool_result","tool_use_id":"$id","content":$content}}"""
    private fun cite(url: String, index: Int) = """{"type":"content_block_delta","index":$index,"delta":{"type":"citations_delta","citation":{"type":"web_search_result_location","url":"$url","title":"T","cited_text":"c"}}}"""

    @Test fun anthropicSearchesAndCitationsAreReadFromTheStream() {
        val reply = anthropic(text("Looking."), stop(0), searching("a", 1))
        assertEquals(listOf(AiSearchUse()), reply.searches)
        reply.event(input("{\"query\":\"rain ", 1)); reply.event(input("today\"}", 1)); assertEquals("", reply.searches[0].query)
        reply.event(stop(1)); assertEquals(AiSearchUse("rain today"), reply.searches[0])
        reply.event(found("a", 2)); assertEquals(AiSearchUse.State.DONE, reply.searches[0].state)
        listOf(text("It ", 3), cite("https://www.weather.example/a_(b)", 3), text("rains.", 3), stop(3), text(" Bring a coat.", 4), cite("https://www.weather.example/a_(b)", 4), stop(4),
            searching("b", 5), stop(5), found("b", 6, """{"type":"web_search_tool_result_error","error_code":"max_uses_exceeded"}"""), *end("end_turn")).forEach(reply::event)
        assertEquals("Looking.\n\nIt rains. ([weather.example](https://www.weather.example/a_%28b%29)) Bring a coat.", reply.text())
        assertEquals(AiOutcome(true), reply.finish())
        assertEquals(listOf(AiSearchUse.State.DONE, AiSearchUse.State.FAILED), reply.searches.map { it.state })
        assertEquals(listOf(AiSource("weather.example", "https://www.weather.example/a_(b)")), AiSearch.sources(reply.text()))
    }

    @Test fun toolCallsAfterManySearchBlocksKeepTheirArguments() {
        fun call(id: String, index: Int) = listOf("""{"type":"content_block_start","index":$index,"content_block":{"type":"tool_use","id":"$id","name":"mcp__s__look","input":{}}}""", input("{\"n\":$index}", index), stop(index))
        val reply = anthropic(searching("a", 0), stop(0), found("a", 1), *(2..39).map { text("Part $it. ", it) }.toTypedArray(), *(call("t", 40) + call("u", 41)).toTypedArray(), *end("tool_use"))
        assertEquals(listOf(McpToolCall("t", "mcp__s__look", "{\"n\":40}"), McpToolCall("u", "mcp__s__look", "{\"n\":41}")), reply.finish().toolCalls)
        assertThrows(AiFailure::class.java) { anthropic(*(0..32).flatMap { call("c$it", it) }.toTypedArray()) }
    }

    @Test fun aPausedReplyKeepsItsTextAndDropsTheSearchThatNeverRan() {
        val reply = anthropic(text("So far."), searching("a", 1), stop(1), *end("pause_turn"))
        assertEquals("The provider paused this reply. Ask it to continue.", reply.finish().run { assertTrue(complete); note!!.text }); assertTrue(reply.searches.isEmpty())
        val both = anthropic(searching("a", 0), found("a", 1), """{"type":"content_block_start","index":2,"content_block":{"type":"tool_use","id":"t","name":"mcp__s__look","input":{}}}""", input("{\"a\":1}", 2), *end("tool_use"))
        assertEquals(listOf(McpToolCall("t", "mcp__s__look", "{\"a\":1}")), both.finish().toolCalls); assertEquals(1, both.searches.size)
    }

    private fun responses(vararg data: String) = AiReply(AiFormat.OPENAI, "secret-key", responses = true).apply { data.forEach(::event) }
    private fun words(text: String) = JSONObject().put("type", "response.output_text.delta").put("delta", text).toString()
    private fun item(event: String, item: String) = """{"type":"response.output_item.$event","output_index":0,"item":$item}"""
    private fun completed(output: String = "[]") = """{"type":"response.completed","response":{"status":"completed","output":$output}}"""
    private fun annotation(url: String) = """{"type":"response.output_text.annotation.added","annotation":{"type":"url_citation","url":"$url","title":"T","start_index":0,"end_index":1}}"""

    @Test fun responsesSearchesAndCitationsAreReadFromTheStream() {
        for (kind in listOf("web_search_call", "openrouter:web_search")) {
            val reply = responses("""{"type":"response.created","response":{"error":null}}""", item("added", """{"id":"a","type":"$kind","status":"in_progress"}"""))
            assertEquals(listOf(AiSearchUse()), reply.searches)
            reply.event(item("done", """{"id":"a","type":"$kind","status":"completed","action":{"type":"search","queries":["rain","sun"]}}"""))
            listOf(item("added", """{"id":"b","type":"$kind"}"""), item("done", """{"id":"b","type":"$kind","status":"completed","action":{"type":"open_page","url":"https://x.example"}}"""),
                item("added", """{"id":"c","type":"$kind"}"""), item("done", """{"id":"c","type":"$kind","status":"failed","action":{"type":"search","query":"snow"}}"""),
                words("Rain ([a.example](https://a.example/1))."), annotation("https://a.example/1"), annotation("https://b.example/2"), annotation("javascript:alert(1)"), completed()).forEach(reply::event)
            assertEquals("Rain ([a.example](https://a.example/1)). ([b.example](https://b.example/2))", reply.text())
            assertEquals(AiOutcome(true), reply.finish()); assertTrue(reply.done)
            assertEquals(listOf(AiSearchUse("rain", AiSearchUse.State.DONE), AiSearchUse("snow", AiSearchUse.State.FAILED)), reply.searches)
        }
    }

    @Test fun everyWayAResponseEndsIsHandled() {
        fun incomplete(reason: String) = """{"type":"response.incomplete","response":{"incomplete_details":{"reason":"$reason"}}}"""
        assertTrue(responses(words("a"), incomplete("max_output_tokens")).finish().run { complete && note != null })
        assertFalse(responses(words("a"), incomplete("content_filter")).finish().complete)
        assertFalse(responses("""{"type":"response.refusal.delta","delta":"No."}""", completed()).finish().complete)
        assertThrows(AiFailure::class.java) { responses(words("a")).finish() }
        assertThrows(AiFailure::class.java) { responses(completed()).finish() }
        fun error(event: String) = assertThrows(AiFailure::class.java) { responses(event) }.message
        assertEquals("Rate limit reached. Try again later.\nSlow [redacted]", error("""{"type":"response.failed","response":{"error":{"code":"rate_limit_exceeded","message":"Slow secret-key"}}}"""))
        assertEquals("The provider stopped the reply with an error.\nBroken", error("""{"type":"error","code":"server_error","message":"Broken"}"""))
        assertEquals("The provider stopped the reply with an error.", error("""{"type":"response.failed","response":{"error":null}}"""))

        val output = """[{"type":"reasoning","encrypted_content":"x"},{"type":"function_call","call_id":"c1","name":"mcp__s__look","arguments":""}]"""
        responses(completed(output)).finish().let { assertEquals(listOf(McpToolCall("c1", "mcp__s__look", "{}")), it.toolCalls); assertEquals(JSONArray(output).toString(), it.output) }
        assertThrows(AiFailure::class.java) { responses(completed("""[{"type":"function_call","name":"x","arguments":"{}"}]""")).finish() }
        assertThrows(AiFailure::class.java) { responses(completed("""[{"type":"function_call","call_id":"c","name":"x","arguments":"${"x".repeat(40_000)}"}]""")).finish() }
    }

    @Test fun hostileSearchEventsAreHarmless() {
        anthropic("""{"type":"content_block_start","content_block":{"type":"server_tool_use"}}""", """{"type":"content_block_delta","index":0,"delta":{"type":"citations_delta","citation":7}}""", found("nobody", 1), stop(9), stop(0))
        responses("""{"type":"response.output_item.added","item":7}""", """{"type":"response.output_item.done","item":{"type":"web_search_call"}}""", annotation(""), """{"type":"response.output_text.annotation.added"}""", "{}")
        val broken = anthropic(searching("a", 0), input("{\"query\":" + "[".repeat(5000), 0), stop(0)); assertEquals("", broken.searches[0].query)
        assertEquals("a b", AiSearch.query(" a\nb ")); assertEquals(300, AiSearch.query("x".repeat(900)).length); assertEquals("", AiSearch.query(JSONObject.NULL))
        assertThrows(AiFailure::class.java) { responses(*Array(300) { item("added", """{"id":"$it","type":"web_search_call"}""") }) }
        assertEquals("evil.example", AiSearch.host("https://bank.example@evil.example/x"))
        listOf("ftp://a.example", "javascript:alert(1)", "https://", "https://a b", "x https://a.example", "https://a.example/" + "x".repeat(3000)).forEach { assertNull(it, AiSearch.host(it)) }
    }

    @Test fun aSourceCannotLookLikeAnotherSite() {
        assertEquals("Cyrillic letters are shown as what is looked up", "xn--80ak6aa92e.com", AiSearch.host("https://\u0430\u0440\u0440\u04cf\u0435.com/login"))
        assertEquals("bank.example.evil.example", AiSearch.host("https://bank.example\u3002evil.example/"))
        listOf("https://bank.example\u202eelpmaxe.live", "https://bank.example%2f.evil.example", "https://a]b.example", "https://[::1]/", "https://" + "a.".repeat(200) + "example").forEach { assertNull(it, AiSearch.host(it)) }
        assertEquals(listOf("Guide", "a.example", "b.example"), AiSearch.sources("[\u202eGuide\u200b](https://g.example/) [\u200b](https://a.example/) [\u2066https://bank.example](https://b.example/)").map { it.title })
        assertEquals("a b", AiSearch.query("a\u202eb"))
    }

    @Test fun sourcesAreTheAddressesInTheAnswerOnceAndInOrder() {
        val text = "One [Guide](https://a.example/x) and https://b.example/y. Again ([a.example](https://A.example/x/)).\n```\nhttps://code.example\n```\n`https://inline.example` [no](javascript:alert)"
        assertEquals(listOf(AiSource("Guide", "https://a.example/x"), AiSource("b.example", "https://b.example/y")), AiSearch.sources(text))
        assertEquals(8, AiSearch.sources((1..20).joinToString(" ") { "https://s$it.example" }).size)
        assertTrue(AiSearch.sources("No links").isEmpty())
        val started = System.nanoTime()
        AiSearch.sources("[".repeat(100_000) + "http" + "](https://".repeat(9_000)); AiSearch.sources("```http".repeat(28_000)); AiSearch.sources("`http".repeat(40_000))
        assertTrue("Took ${(System.nanoTime() - started) / 1_000_000} ms", System.nanoTime() - started < 5_000_000_000)
    }

    @Test fun savedSearchesComeBackAndARunningOneCountsAsStopped() {
        val uses = listOf(AiSearchUse("a \"b\"", AiSearchUse.State.DONE), AiSearchUse("", AiSearchUse.State.FAILED), AiSearchUse("c"))
        assertEquals(uses.dropLast(1) + AiSearchUse("c", AiSearchUse.State.STOPPED), AiSearchUse.decode(AiSearchUse.encode(uses)))
        listOf("[]", "", "[[\"rain\"", "[[\"rain\"]]", "[\"rain\"]", "[[\"rain\",\"LATER\"]]", "{}").forEach { assertEquals(it, emptyList<AiSearchUse>(), AiSearchUse.decode(it)) }
    }

    @Test fun aPresetsSearchSwitchStaysOnThisDevice() {
        val content = AiContent(presets = listOf(AiPrompt("ai-preset:a", "News", "Look it up.", search = true)))
        assertEquals(content, AiLibraryCodec.decode(AiLibraryCodec.encode(content, device = true), device = true))
        val backup = AiLibraryCodec.encode(content)
        assertFalse(backup.toString().contains("search")); assertFalse(AiLibraryCodec.decode(backup).presets[0].search)
        assertThrows(IllegalArgumentException::class.java) { AiLibraryCodec.decode(AiLibraryCodec.encode(content, device = true)) }
    }
}
