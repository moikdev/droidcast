package dev.tinycast.android

import androidx.annotation.StringRes
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.net.URI

/** A failure whose message is written for the user and never holds a key. [refused] means the provider turned down the request itself. */
internal class AiFailure(val said: KeptText, val refused: Boolean = false) : Exception() {
    constructor(@StringRes id: Int, vararg values: Any?) : this(KeptText(id, *values))
    override val message get() = said.text
}

internal enum class AiFormat { OPENAI, ANTHROPIC }

internal enum class AiProvider(val id: String, private val title: String, val format: AiFormat, val address: String) {
    OPENAI("openai", "OpenAI", AiFormat.OPENAI, "https://api.openai.com/v1"),
    ANTHROPIC("anthropic", "Anthropic", AiFormat.ANTHROPIC, "https://api.anthropic.com"),
    GEMINI("gemini", "Gemini", AiFormat.OPENAI, "https://generativelanguage.googleapis.com/v1beta/openai"),
    OPENROUTER("openrouter", "OpenRouter", AiFormat.OPENAI, "https://openrouter.ai/api/v1"),
    CUSTOM("custom", "", AiFormat.OPENAI, "");

    val label get() = if (this == CUSTOM) tr(R.string.ai_other_openai_format) else title
}

/** A checked address. A key is only ever sent to the [AiEndpoint] it was entered for. */
internal data class AiEndpoint(val format: AiFormat, val base: String) {
    val host: String get() = URI(base).host.orEmpty()
    val local: Boolean get() = base.startsWith("http://")
    val chatUrl: String get() = if (format == AiFormat.ANTHROPIC) "$base/v1/messages" else "$base/chat/completions"
    val responsesUrl: String get() = "$base/responses"
    val modelsUrl: String get() = if (format == AiFormat.ANTHROPIC) "$base/v1/models?limit=1000" else "$base/models"

    companion object {
        /** Also the only hosts res/xml/network_security.xml lets through without encryption. */
        private val loopback = setOf("localhost", "127.0.0.1")
        fun isLocalHttp(value: String) = runCatching { URI(value.trim()) }.getOrNull()
            ?.let { it.scheme.equals("http", true) && it.host?.lowercase() in loopback } == true

        fun parse(format: AiFormat, value: String, allowLocalHttp: Boolean): AiEndpoint {
            val text = value.trim()
            if (text.isEmpty()) throw AiFailure(R.string.ai_enter_the_providers_address)
            val uri = if (text.length <= 2048) runCatching { URI(text) }.getOrNull() else null
            val scheme = uri?.scheme?.lowercase()
            val host = uri?.host?.lowercase()
            if (uri == null || host.isNullOrEmpty() || uri.port == 0 || uri.port > 65535 || scheme !in setOf("https", "http"))
                throw AiFailure(R.string.ai_enter_a_complete_address_that_starts_with)
            if (uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null)
                throw AiFailure(R.string.ai_leave_out_sign_in_details_and_from_the)
            if (scheme == "http" && host !in loopback)
                throw AiFailure(R.string.ai_use_an_https_address_only_a_server_on_this)
            if (scheme == "http" && !allowLocalHttp)
                throw AiFailure(R.string.ai_allow_the_unencrypted_connection_to_this)
            var path = uri.rawPath.orEmpty().trimEnd('/')
            // People paste either the base address or the full endpoint from a provider's docs.
            val endings = if (format == AiFormat.ANTHROPIC) listOf("/v1/messages", "/messages", "/v1") else listOf("/chat/completions", "/responses")
            endings.firstOrNull { path.endsWith(it, true) }?.let { path = path.dropLast(it.length).trimEnd('/') }
            return AiEndpoint(format, "$scheme://$host${if (uri.port > 0) ":${uri.port}" else ""}$path")
        }
    }
}

/** [efforts], [images] and [documents] (PDF files) are what the provider's model list says; null means it doesn't say. */
data class AiModel(val id: String, val name: String, val maxOutput: Int? = null, val efforts: List<String> = emptyList(), val images: Boolean? = null, val documents: Boolean? = null)
internal data class AiTurn(val user: Boolean, val text: String, val files: List<AiFile> = emptyList())
/** Ephemeral round-trip exchange kept only inside one live turn; never saved to chat history. [output] is what the Responses format needs back. */
internal data class AiToolExchange(val assistantText: String, val calls: List<McpToolCall>, val results: List<McpToolResult>, val output: String? = null)
internal data class AiRequest(
    val model: String,
    val turns: List<AiTurn>,
    val instructions: String? = null,
    val maxOutput: Int? = null,
    val tools: List<McpTool> = emptyList(),
    val toolExchanges: List<AiToolExchange> = emptyList(),
    val effort: String? = null,
    val provider: AiProvider? = null,
    val search: Boolean = false,
    val temperature: Double? = null
)

/** Android's parser recurses, so deeply nested input overflows the stack instead of failing to parse. */
private fun json(text: String): JSONObject? = try { JSONObject(text) } catch (_: JSONException) { null } catch (_: StackOverflowError) { null }

internal object AiProtocol {
    const val ANTHROPIC_VERSION = "2026-10-21"
    const val MAX_KEY = 4096
    const val MAX_MODEL = 200
    private const val MAX_MODELS = 2000
    private const val HISTORY_BYTES = 100_000
    private const val DEFAULT_MAX_OUTPUT = 32_000

    /** Headers for either format. Anthropic takes the key as a bearer token too. */
    fun headers(format: AiFormat, key: String?): Map<String, String> = buildMap {
        put("Accept-Encoding", "identity")
        // Android's default names the device model and OS build.
        put("User-Agent", "Droidcast")
        if (!key.isNullOrEmpty()) put("Authorization", "Bearer $key")
        if (format == AiFormat.ANTHROPIC) put("anthropic-version", ANTHROPIC_VERSION)
    }

    fun body(format: AiFormat, request: AiRequest): String {
        val messages = JSONArray()
        if (format == AiFormat.OPENAI) request.instructions?.let { messages.put(JSONObject().put("role", "system").put("content", it)) }
        request.turns.forEach { messages.put(JSONObject().put("role", if (it.user) "user" else "assistant").put("content", content(format, it))) }
        request.toolExchanges.forEach { exchange ->
            if (format == AiFormat.OPENAI) {
                val calls = JSONArray()
                exchange.calls.forEach { call ->
                    calls.put(JSONObject().put("id", call.id).put("type", "function").apply { call.extra?.let { put("extra_content", json(it)) } }
                        .put("function", JSONObject().put("name", call.wireName).put("arguments", call.argumentsJson.ifBlank { "{}" })))
                }
                messages.put(JSONObject().put("role", "assistant")
                    .put("content", exchange.assistantText.ifEmpty { JSONObject.NULL })
                    .put("tool_calls", calls))
                exchange.results.forEach { res ->
                    messages.put(JSONObject().put("role", "tool").put("tool_call_id", res.callId).put("content", res.content))
                }
            } else {
                val assistantBlocks = JSONArray()
                if (exchange.assistantText.isNotEmpty()) assistantBlocks.put(JSONObject().put("type", "text").put("text", exchange.assistantText))
                exchange.calls.forEach { call ->
                    val input = json(call.argumentsJson) ?: JSONObject()
                    assistantBlocks.put(JSONObject().put("type", "tool_use").put("id", call.id).put("name", call.wireName).put("input", input))
                }
                messages.put(JSONObject().put("role", "assistant").put("content", assistantBlocks))
                // Anthropic requires all tool_result blocks from one round in a single user turn.
                val resultBlocks = JSONArray()
                exchange.results.forEach { res ->
                    resultBlocks.put(JSONObject().put("type", "tool_result").put("tool_use_id", res.callId)
                        .put("content", res.content).put("is_error", res.isError))
                }
                messages.put(JSONObject().put("role", "user").put("content", resultBlocks))
            }
        }
        val body = JSONObject().put("model", request.model).put("stream", true).put("messages", messages)
        request.temperature?.let { body.put("temperature", it) }
        val tools = JSONArray()
        request.tools.forEach { tool ->
            if (format == AiFormat.OPENAI) {
                tools.put(JSONObject().put("type", "function").put("function", JSONObject()
                    .put("name", tool.wireName).put("description", tool.description).put("parameters", tool.inputSchema)))
            } else {
                tools.put(JSONObject().put("name", tool.wireName).put("description", tool.description).put("input_schema", tool.inputSchema))
            }
        }
        if (request.search && format == AiFormat.ANTHROPIC) tools.put(AiSearch.anthropicTool())
        if (tools.length() > 0) body.put("tools", tools)
        if (format == AiFormat.OPENAI) request.effort?.let { body.put("reasoning_effort", it) }
        plugins(request)?.let { body.put("plugins", it) }
        if (format == AiFormat.ANTHROPIC) {
            request.effort?.let { body.put("output_config", JSONObject().put("effort", it)) }
            // Thinking counts toward this limit, so the two highest levels need more room before the answer.
            val limit = if (request.maxOutput != null && request.effort in setOf("xhigh", "max")) DEFAULT_MAX_OUTPUT * 2 else DEFAULT_MAX_OUTPUT
            body.put("max_tokens", minOf(request.maxOutput?.takeIf { it > 0 } ?: limit, limit))
            request.instructions?.let { body.put("system", it) }
        }
        return body.toString()
    }

    /** The model reads a PDF itself. Without this OpenRouter may hand it to a paid text reader first. */
    fun plugins(request: AiRequest): JSONArray? = if (request.provider != AiProvider.OPENROUTER || request.turns.none { turn -> turn.files.any { it.pdf != null } }) null
        else JSONArray().put(JSONObject().put("id", "file-parser").put("pdf", JSONObject().put("engine", "native")))

    fun base64(bytes: ByteArray): String = java.util.Base64.getEncoder().encodeToString(bytes)
    private fun content(format: AiFormat, turn: AiTurn): Any {
        val text = turn.text + AiFiles.inline(turn.files)
        val images = turn.files.mapNotNull { it.jpeg }.map(::base64)
        val documents = turn.files.filter { it.pdf != null }
        if (images.isEmpty() && documents.isEmpty()) return text
        val words = JSONObject().put("type", "text").put("text", text)
        return JSONArray().apply {
            // Anthropic asks for images and documents before the text about them. OpenAI's examples put them after it.
            if (format == AiFormat.OPENAI) put(words)
            images.forEach { put(if (format == AiFormat.OPENAI) JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$it"))
                else JSONObject().put("type", "image").put("source", JSONObject().put("type", "base64").put("media_type", "image/jpeg").put("data", it))) }
            documents.forEach { put(if (format == AiFormat.OPENAI) JSONObject().put("type", "file").put("file", JSONObject().put("filename", it.name).put("file_data", "data:${AiDocuments.TYPE};base64,${base64(it.pdf!!)}"))
                else JSONObject().put("type", "document").put("title", it.name).put("source", JSONObject().put("type", "base64").put("media_type", AiDocuments.TYPE).put("data", base64(it.pdf!!)))) }
            if (format == AiFormat.ANTHROPIC) put(words)
        }
    }

    /** The newest turns that fit the budget. The latest message is always kept, and an answer never comes first. */
    fun history(turns: List<AiTurn>): List<AiTurn> {
        var used = 0
        var start = turns.size
        while (start > 0) {
            val size = turns[start - 1].text.toByteArray().size
            if (start < turns.size && used + size > HISTORY_BYTES) break
            used += size; start--
        }
        return turns.drop(start).dropWhile { !it.user }
    }

    fun models(text: String): List<AiModel> {
        val data = json(text)?.optJSONArray("data") ?: throw AiFailure(R.string.ai_the_model_list_could_not_be_read_type_the)
        return (0 until minOf(data.length(), MAX_MODELS)).mapNotNull { index ->
            val item = data.optJSONObject(index) ?: return@mapNotNull null
            val id = (item.opt("id") as? String)?.takeIf(::validModel) ?: return@mapNotNull null
            val name = (item.opt("display_name") as? String)?.take(MAX_MODEL)?.takeIf { it.isNotBlank() } ?: id
            AiModel(id, name, (item.opt("max_tokens") as? Number)?.toInt()?.takeIf { it > 0 }, AiEffort.parse(item), accepts(item, "image_input", "image"), accepts(item, "pdf_input", "file"))
        }.distinctBy { it.id }
    }
    /** Anthropic's and OpenRouter's lists say whether a model takes images and PDF files. The others don't. */
    private fun accepts(model: JSONObject, capability: String, modality: String): Boolean? = (model.optJSONObject("capabilities")?.optJSONObject(capability)?.opt("supported") as? Boolean)
        ?: model.optJSONObject("architecture")?.optJSONArray("input_modalities")?.let { list -> (0 until list.length()).any { list.opt(it) == modality } }
    fun validModel(value: String) = value.isNotBlank() && value.length <= MAX_MODEL && value.none { it.isISOControl() || it.isWhitespace() }
    fun validKey(value: String) = value.length <= MAX_KEY && value.all { it in '!'..'~' }
}

/** Reads one server-sent event at a time from text that may be split anywhere. */
internal class SseParser(private val event: (String) -> Unit) {
    private val line = StringBuilder()
    private val data = StringBuilder()
    private var hasData = false
    private var afterReturn = false
    private var first = true

    fun accept(chars: CharArray, count: Int) {
        for (index in 0 until count) {
            val char = chars[index]
            if (first) { first = false; if (char == '\uFEFF') continue }
            if (char == '\n' && afterReturn) { afterReturn = false; continue }
            afterReturn = char == '\r'
            if (char == '\r' || char == '\n') { finishLine(); continue }
            if (line.length + data.length >= MAX_EVENT) throw AiFailure(R.string.ai_the_provider_sent_a_reply_that_could_not_be)
            line.append(char)
        }
    }
    private fun finishLine() {
        val text = line.toString(); line.setLength(0)
        if (text.isEmpty()) {
            if (hasData) { val value = data.toString(); data.setLength(0); hasData = false; event(value) }
            return
        }
        // Lines that start with a colon are keep-alive comments. Both formats repeat the event name inside the data.
        if (text.substringBefore(':') != "data") return
        if (hasData) data.append('\n')
        data.append(text.substringAfter(':', "").removePrefix(" ")); hasData = true
    }
    companion object { const val MAX_EVENT = 1_000_000 }
}

/** What a finished reply means. [complete] replies are the only ones sent back as history. */
internal data class AiOutcome(val complete: Boolean, val note: KeptText? = null, val toolCalls: List<McpToolCall> = emptyList(), val output: String? = null)

/** Turns provider events into reply text. Unknown events are ignored, as every format requires. [responses] is the format of [AiResponses]. */
internal class AiReply(private val format: AiFormat, private val key: String?, private val responses: Boolean = false) {
    private class PendingCall(var id: String = "", var name: String = "", val args: StringBuilder = StringBuilder(), var extra: String? = null)
    private val raw = StringBuilder()
    private val pendingCalls = sortedMapOf<Int, PendingCall>()
    /** Where the call that a provider last gave each index is kept. */
    private val callSlots = mutableMapOf<Int, Int>()
    private var reason: String? = null
    private var ended = false
    val done get() = ended
    private val log = AiSearchLog()
    val searches get() = log.uses
    /** Set when a search starts, so the text after it doesn't run into the text before it. */
    private var gap = false
    private val cited = mutableListOf<String>()
    private var output: JSONArray? = null

    fun event(data: String) {
        if (ended) return
        if (format == AiFormat.OPENAI && data.trim() == "[DONE]") { ended = true; return }
        val json = json(data) ?: throw AiFailure(R.string.ai_the_provider_sent_a_reply_that_could_not_be)
        val error = json.opt("error")
        if (error is JSONObject || error is String) throw AiFailure(AiErrors.stream(error, key))
        if (responses) { response(json); return }
        if (format == AiFormat.OPENAI) {
            val choice = json.optJSONArray("choices")?.optJSONObject(0) ?: return
            val delta = choice.optJSONObject("delta")
            append(delta?.opt("content") as? String)
            delta?.optJSONArray("tool_calls")?.let { calls ->
                for (i in 0 until calls.length()) {
                    val item = calls.optJSONObject(i) ?: continue
                    val given = item.optInt("index", i).coerceIn(0, MAX_TOOL_CALLS)
                    val id = (item.opt("id") as? String)?.takeIf(String::isNotBlank)
                    var idx = callSlots[given] ?: given
                    // Gemini can number every call of a round 0. A new id with a name is then another call, not more of the same one.
                    pendingCalls[idx]?.let { if (id != null && it.id.isNotEmpty() && it.id != id && !(item.optJSONObject("function")?.opt("name") as? String).isNullOrBlank()) idx = (pendingCalls.lastKey() + 1).coerceAtMost(MAX_TOOL_CALLS) }
                    callSlots[given] = idx
                    val entry = pendingCalls.getOrPut(idx) { PendingCall() }
                    id?.let { entry.id = it }
                    item.optJSONObject("extra_content")?.let { entry.extra = it.toString() }
                    item.optJSONObject("function")?.let { fn ->
                        (fn.opt("name") as? String)?.let { entry.name += it }
                        (fn.opt("arguments") as? String)?.let { appendArgs(entry.args, it) }
                    }
                }
            }
            (choice.opt("finish_reason") as? String)?.let { reason = it }
        } else when (json.optString("type")) {
            "content_block_start" -> {
                val block = json.optJSONObject("content_block") ?: return
                when (block.optString("type")) {
                    "server_tool_use" -> if (block.opt("name") == "web_search") { log.start(block.optString("id"), json.optInt("index", -1), block.optJSONObject("input")?.opt("query")); gap = true }
                    "web_search_tool_result" -> log.finish(block.optString("tool_use_id"), failed = block.opt("content") !is JSONArray)
                }
                if (block.optString("type") == "tool_use") {
                    // Counts every block, so after a few searches and their citations it can be far above the number of calls.
                    val idx = json.optInt("index", pendingCalls.size)
                    if (idx !in pendingCalls && pendingCalls.size >= MAX_TOOL_CALLS) throw AiFailure(R.string.ai_the_model_asked_for_too_many_tools_at_once)
                    val entry = PendingCall(
                        id = (block.opt("id") as? String).orEmpty(),
                        name = (block.opt("name") as? String).orEmpty()
                    )
                    block.optJSONObject("input")?.takeIf { it.length() > 0 }?.let { appendArgs(entry.args, it.toString()) }
                    pendingCalls[idx] = entry
                }
            }
            "content_block_delta" -> {
                val delta = json.optJSONObject("delta") ?: return
                when (delta.optString("type")) {
                    "text_delta" -> append(delta.opt("text") as? String)
                    "citations_delta" -> (delta.optJSONObject("citation")?.opt("url") as? String)?.let { if (cited.size < MAX_CITED) cited += it }
                    "input_json_delta" -> {
                        if (log.input(json.optInt("index", -1), delta.optString("partial_json"))) return
                        val entry = pendingCalls[json.optInt("index", -1)] ?: return
                        (delta.opt("partial_json") as? String)?.let { appendArgs(entry.args, it) }
                    }
                }
            }
            "content_block_stop" -> { log.asked(json.optInt("index", -1)); cited.forEach(::cite); cited.clear() }
            "message_delta" -> (json.optJSONObject("delta")?.opt("stop_reason") as? String)?.let { reason = it }
            "message_stop" -> ended = true
        }
    }
    private fun response(json: JSONObject) {
        val item = json.optJSONObject("item")
        when (json.optString("type")) {
            "response.output_text.delta" -> append(json.opt("delta") as? String)
            "response.refusal.delta" -> { append(json.opt("delta") as? String); reason = "refusal" }
            "response.output_item.added" -> if (AiResponses.isSearch(item)) { log.start(item!!.optString("id"), -1, AiResponses.query(item)); gap = true }
            "response.output_item.done" -> if (AiResponses.isSearch(item)) item!!.optString("id").let { id ->
                if (AiResponses.opensPage(item)) log.drop(id) else log.finish(id, item.opt("status") == "failed", AiResponses.query(item))
            }
            "response.output_text.annotation.added" -> json.optJSONObject("annotation")?.let { if (it.opt("type") == "url_citation") (it.opt("url") as? String)?.let(::cite) }
            "response.completed" -> { output = json.optJSONObject("response")?.optJSONArray("output"); ended = true }
            "response.incomplete" -> { reason = json.optJSONObject("response")?.optJSONObject("incomplete_details")?.opt("reason").let { if (it == "max_output_tokens") "length" else it as? String ?: "incomplete" }; ended = true }
            "response.failed" -> throw AiFailure(AiErrors.stream(json.optJSONObject("response")?.opt("error") ?: "", key))
            "error" -> throw AiFailure(AiErrors.stream(json, key))
        }
    }
    private fun cite(url: String) = append(log.link(raw, url))
    private fun appendArgs(target: StringBuilder, chunk: String) {
        if (target.length + chunk.length > MAX_TOOL_ARGS) throw AiFailure(R.string.ai_the_model_sent_tool_arguments_that_were_too)
        target.append(chunk)
    }
    private fun append(text: String?) {
        if (text.isNullOrEmpty()) return
        if (gap) { gap = false; if (raw.isNotBlank()) { raw.append(if (raw.endsWith("\n")) "\n" else "\n\n"); append(text.trimStart()); return } }
        if (raw.length + text.length > MAX_REPLY) {
            raw.append(text, 0, MAX_REPLY - raw.length)
            throw AiFailure(R.string.ai_this_reply_was_too_long_so_droidcast_stopped)
        }
        raw.append(text)
    }

    /** Some OpenAI-format servers put a model's reasoning in a leading think block. It is not part of the answer. */
    fun text(): String {
        val open = "<think>"
        val start = raw.indexOfFirst { !it.isWhitespace() }
        if (format != AiFormat.OPENAI || start < 0) return raw.toString()
        if (raw.startsWith(open, start)) {
            val close = raw.indexOf("</think>", start)
            return if (close < 0) "" else raw.substring(close + "</think>".length).trimStart()
        }
        return if (!ended && raw.length - start < open.length && open.startsWith(raw.substring(start))) "" else raw.rawOrSelf()
    }
    private fun StringBuilder.rawOrSelf() = toString()

    /** Called once the connection has closed. */
    fun finish(): AiOutcome {
        // A server that names its finish reason has finished, even if it skips the closing [DONE].
        if (!ended && !(format == AiFormat.OPENAI && reason != null)) throw AiFailure(R.string.ai_the_connection_closed_before_the_reply)
        ended = true
        log.dropRunning()
        output?.let(AiResponses::calls)?.takeIf { it.isNotEmpty() }?.let { calls ->
            if (calls.size > MAX_TOOL_CALLS) throw AiFailure(R.string.ai_the_model_asked_for_too_many_tools_at_once)
            if (calls.any { it.argumentsJson.length > MAX_TOOL_ARGS }) throw AiFailure(R.string.ai_the_model_sent_tool_arguments_that_were_too)
            return AiOutcome(true, toolCalls = calls, output = output.toString())
        }
        val calls = pendingCalls.values.filter { it.name.isNotBlank() }.mapIndexed { i, entry ->
            McpToolCall(entry.id.ifBlank { "call_$i" }, entry.name, entry.args.toString().ifBlank { "{}" }, entry.extra)
        }
        if (calls.isNotEmpty() && reason in setOf(null, "tool_calls", "tool_use", "stop", "end_turn")) {
            return AiOutcome(true, toolCalls = calls)
        }
        val outcome = when (reason) {
            null, "stop", "end_turn", "stop_sequence" -> AiOutcome(true)
            "length", "max_tokens" -> AiOutcome(true, KeptText(R.string.ai_the_reply_reached_the_models_length_limit))
            "model_context_window_exceeded" -> AiOutcome(true, KeptText(R.string.ai_the_reply_filled_the_models_memory_start_a))
            "pause_turn" -> AiOutcome(true, KeptText(R.string.ai_the_provider_paused_this_reply_ask_it_to))
            "refusal", "content_filter" -> AiOutcome(false, KeptText(R.string.ai_the_provider_declined_to_answer_this))
            else -> AiOutcome(false, KeptText(R.string.ai_the_provider_stopped_this_reply_early))
        }
        if (outcome.complete && text().isBlank()) throw AiFailure(outcome.note ?: KeptText(R.string.ai_the_provider_sent_an_empty_reply))
        return outcome
    }
    companion object {
        const val MAX_REPLY = 200_000
        private const val MAX_TOOL_CALLS = 32
        private const val MAX_CITED = 100
        private const val MAX_TOOL_ARGS = 32_000
    }
}

internal object AiErrors {
    private const val MAX_DETAIL = 600
    private val secrets = listOf(Regex("(?i)bearer\\s+[^\\s\"',]+"), Regex("\\bsk-[A-Za-z0-9_*.-]{6,}"), Regex("\\bAIza[A-Za-z0-9_-]{10,}"))

    fun http(status: Int, retryAfter: String?, body: String, key: String?): KeptText {
        val summary = when (status) {
            in 300..399 -> KeptText(R.string.ai_this_address_redirects_somewhere_else_enter)
            401 -> KeptText(R.string.ai_the_provider_rejected_this_api_key_check_it)
            402 -> KeptText(R.string.ai_the_provider_reports_a_billing_problem_on)
            403 -> KeptText(R.string.ai_this_api_key_isnt_allowed_to_do_that)
            404 -> KeptText(R.string.ai_the_provider_couldnt_find_this_model_or)
            413 -> KeptText(R.string.ai_this_text_is_too_long_for_the_provider)
            429 -> retryAfter?.trim()?.toIntOrNull()?.takeIf { it in 1..86_400 }?.let { KeptText.count(R.plurals.ai_rate_limit_reached_try_again_in_seconds, it) }
                ?: KeptText(R.string.ai_rate_limit_or_quota_reached_try_again_later)
            408, 504 -> KeptText(R.string.ai_the_provider_took_too_long_to_answer_try)
            in 500..599 -> KeptText(R.string.ai_the_provider_is_having_problems_try_again)
            else -> KeptText(R.string.ai_the_provider_rejected_the_request_http, status)
        }
        return summary + own(detail(body, key))
    }

    fun stream(error: Any, key: String?): KeptText {
        val kinds = listOf("type", "code").map { (error as? JSONObject)?.opt(it) }
        val summary = when {
            "overloaded_error" in kinds -> KeptText(R.string.ai_the_provider_is_overloaded_try_again_later)
            "rate_limit_error" in kinds || "rate_limit_exceeded" in kinds -> KeptText(R.string.ai_rate_limit_reached_try_again_later)
            else -> KeptText(R.string.ai_the_provider_stopped_the_reply_with_an_error)
        }
        return summary + own(clean((error as? JSONObject)?.opt("message") as? String ?: error as? String ?: "", key))
    }
    /** The provider's own words are shown as they came. */
    private fun own(detail: String) = detail.ifEmpty { null }?.let(KeptText::raw)

    /** The provider's own explanation, or nothing when the body is not one of the two error formats. */
    private fun detail(body: String, key: String?): String {
        // Gemini wraps its error in a list.
        val json = json(body.trim().removePrefix("[")) ?: return ""
        val error = json.opt("error")
        return clean((error as? JSONObject)?.opt("message") as? String ?: error as? String ?: json.opt("message") as? String ?: "", key)
    }

    /** Redacts before cutting, so half a key can never be left at the end. */
    fun clean(text: String, key: String?): String {
        var value = text
        if (!key.isNullOrEmpty()) value = value.replace(key, "[redacted]")
        secrets.forEach { value = value.replace(it, "[redacted]") }
        value = value.map { if (it.isISOControl()) ' ' else it }.joinToString("").trim()
        return if (value.length > MAX_DETAIL) value.take(MAX_DETAIL).trimEnd() + "…" else value
    }
}
