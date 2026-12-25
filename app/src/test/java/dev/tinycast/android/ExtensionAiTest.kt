package dev.tinycast.android

import dev.tinycast.android.extensions.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.IOException
import java.util.Locale

class ExtensionAiTest {
    @get:Rule val english = EnglishText()
    private fun parse(vararg values: Any?) = ExtensionAiRequest.parse(JSONArray(values.map { it ?: JSONObject.NULL }))
    private fun config(provider: AiProvider, address: String = provider.address) =
        AiConfig(provider, AiEndpoint.parse(provider.format, address, true), AiModelUse(AiModel("m", "m")), true)

    @Test fun promptsAreBoundedText() {
        assertEquals("é".repeat(ExtensionAiRequest.MAX_PROMPT), parse("1", "é".repeat(ExtensionAiRequest.MAX_PROMPT)).prompt)
        assertTrue(assertThrows(IllegalArgumentException::class.java) { parse("1", "x".repeat(ExtensionAiRequest.MAX_PROMPT + 1)) }.message!!.startsWith("This prompt is too long"))
        for (bad in listOf<Any?>("", " \n\t", null, 7, JSONObject(), JSONArray())) assertThrows(IllegalArgumentException::class.java) { parse("1", bad) }
        assertThrows(IllegalArgumentException::class.java) { parse("1") }
    }

    @Test fun theLimitIsWrittenAsTheLanguageOfTheAppWritesNumbers() {
        val device = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            val said = assertThrows(IllegalArgumentException::class.java) { parse("1", "x".repeat(ExtensionAiRequest.MAX_PROMPT + 1)) }.said()!!
            assertTrue(said.text, "100,000" in said.text)
        } finally { Locale.setDefault(device) }
    }

    @Test fun creativityBecomesATemperatureTheProviderTakes() {
        fun temperatures(value: Any?) = parse("1", "p", value).let { it.temperature(AiFormat.OPENAI) to it.temperature(AiFormat.ANTHROPIC) }
        assertEquals(listOf(0.0 to 0.0, 0.5 to 0.25, 1.0 to 0.5, 1.5 to 0.75, 2.0 to 1.0), listOf("none", "low", "medium", "high", "maximum").map(::temperatures))
        assertEquals(1.2 to 0.6, temperatures(1.2)); assertEquals(2.0 to 1.0, temperatures(1e300)); assertEquals(0.0 to 0.0, temperatures(-5))
        for (other in listOf<Any?>(null, "wild", true, JSONObject())) assertEquals(null to null, temperatures(other))
        assertEquals(null to null, ExtensionAiRequest.parse(JSONArray("""["1","p",1e999]""")).let { it.temperature(AiFormat.OPENAI) to it.temperature(AiFormat.ANTHROPIC) })
        val request = AiRequest("m", listOf(AiTurn(true, "p")))
        assertFalse(JSONObject(AiProtocol.body(AiFormat.OPENAI, request)).has("temperature"))
        assertEquals(0.5, JSONObject(AiProtocol.body(AiFormat.ANTHROPIC, request.copy(temperature = 0.5))).getDouble("temperature"), 0.0)
    }

    @Test fun piecesAddUpToTheReplyAndNeverSplitACharacter() {
        val pieces = mutableListOf<String>(); val chunks = ExtensionAiChunks { pieces += it }
        listOf("", "\n", "", "Hi", "Hi", "Hi \uD83D", "Hi \uD83C\uDF31", "Hi \uD83C\uDF31 you").forEach(chunks::accept)
        assertEquals(listOf("Hi", " ", "\uD83C\uDF31", " you"), pieces); assertEquals("Hi \uD83C\uDF31 you".length, chunks.sent)
        // As when a server sends white space before a think block that is then hidden.
        val reply = AiReply(AiFormat.OPENAI, null); val seen = StringBuilder(); val hidden = ExtensionAiChunks { seen.append(it) }
        for (part in listOf("\n", "<thi", "nk>secret", "</think>", "\n Ans", "wer")) {
            reply.event(JSONObject().put("choices", JSONArray().put(JSONObject().put("delta", JSONObject().put("content", part)))).toString()); hidden.accept(reply.text())
        }
        assertEquals("Answer", seen.toString())
    }

    @Test fun failuresKeepTheProviderToThemselves() {
        val host = "llm.private.example"
        assertEquals("Couldn't reach the AI provider. Check your connection and the address.", extensionAiProblem(AiFailure(R.string.ai_couldnt_reach_check_your_connection_and_the, host), host))
        assertEquals("The provider rejected this API key. Check it in AI settings.",
            extensionAiProblem(AiFailure(AiErrors.http(401, null, """{"error":{"message":"Bad key for org-42 at $host"}}""", "k")), host))
        val unexpected = extensionAiProblem(IOException("POST https://$host/v1 prompt"), host)
        assertFalse(unexpected, host in unexpected || "prompt" in unexpected)
        assertThrows(kotlinx.coroutines.CancellationException::class.java) { extensionAiProblem(kotlinx.coroutines.CancellationException(), host) }
    }

    @Test fun aNameCannotHideOrTurnAroundWhoReceivesTheText() {
        val question = extensionAiQuestion("Notes\u202E\nhelper" + "x".repeat(200), "proxy.example")
        val name = "Notes[U+202E][U+000A]helper" + "x".repeat(87)
        assertEquals("Let $name use your AI?", question.title)
        assertTrue(question.message, question.message.startsWith("$name wants to send text to proxy.example, "))
        assertTrue(question.cautious); assertEquals("Cancel", question.dismiss)
    }

    @Test fun consentBelongsToOneProviderAndAddress() {
        val openAi = config(AiProvider.OPENAI)
        assertEquals("OpenAI", openAi.receiver)
        assertEquals("proxy.example", config(AiProvider.OPENAI, "https://proxy.example/v1").receiver)
        assertEquals("127.0.0.1", config(AiProvider.CUSTOM, "http://127.0.0.1:8080/v1").receiver)
        assertEquals(openAi.consentId, openAi.copy(use = AiModelUse(AiModel("other", "other"))).consentId)
        val ids = listOf(openAi, config(AiProvider.ANTHROPIC), config(AiProvider.OPENAI, "https://proxy.example/v1"), config(AiProvider.CUSTOM, "https://proxy.example/v1"), config(AiProvider.CUSTOM, "https://proxy.example/v2")).map { it.consentId }
        assertEquals(ids, ids.distinct())
    }
}
