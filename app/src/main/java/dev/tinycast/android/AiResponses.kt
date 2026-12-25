package dev.tinycast.android

import org.json.JSONArray
import org.json.JSONObject

/**
 * OpenAI's Responses format. OpenAI offers its search tool only here, and OpenRouter's documentation uses it for its own.
 * Chats that don't search stay on Chat Completions.
 */
internal object AiResponses {
    fun uses(request: AiRequest) = request.search && request.provider in setOf(AiProvider.OPENAI, AiProvider.OPENROUTER)

    fun body(request: AiRequest): String {
        val input = JSONArray()
        request.turns.forEach { input.put(JSONObject().put("role", if (it.user) "user" else "assistant").put("content", content(it))) }
        request.toolExchanges.forEach { exchange ->
            // A reasoning model needs its own items back with the results. They are encrypted, because nothing is stored.
            JSONArray(exchange.output ?: "[]").let { items -> (0 until items.length()).forEach { input.put(items.get(it)) } }
            exchange.results.forEach { input.put(JSONObject().put("type", "function_call_output").put("call_id", it.callId).put("output", it.content)) }
        }
        val tools = JSONArray()
        request.tools.forEach { tools.put(JSONObject().put("type", "function").put("name", it.wireName).put("description", it.description).put("parameters", it.inputSchema).put("strict", false)) }
        tools.put(if (request.provider == AiProvider.OPENROUTER) JSONObject().put("type", "openrouter:web_search").put("parameters", JSONObject().put("max_uses", AiSearch.MAX_USES))
            // Without a location OpenAI searches as if from the United States. An empty one sends none and claims none.
            else JSONObject().put("type", "web_search").put("user_location", JSONObject().put("type", "approximate")))
        return JSONObject().put("model", request.model).put("stream", true).put("store", false).put("input", input).put("tools", tools).apply {
            request.instructions?.let { put("instructions", it) }
            request.effort?.let { put("reasoning", JSONObject().put("effort", it)) }
            AiProtocol.plugins(request)?.let { put("plugins", it) }
        }.toString()
    }

    private fun content(turn: AiTurn): Any {
        val text = turn.text + AiFiles.inline(turn.files)
        val files = turn.files.filter { it.text == null }
        if (files.isEmpty()) return text
        return JSONArray().put(JSONObject().put("type", "input_text").put("text", text)).apply {
            files.forEach { put(if (it.pdf != null) JSONObject().put("type", "input_file").put("filename", it.name).put("file_data", "data:${AiDocuments.TYPE};base64,${AiProtocol.base64(it.pdf)}")
                else JSONObject().put("type", "input_image").put("image_url", "data:image/jpeg;base64,${AiProtocol.base64(it.jpeg!!)}")) }
        }
    }

    /** Tool calls in a finished response. */
    fun calls(output: JSONArray): List<McpToolCall> = (0 until output.length()).mapNotNull { output.optJSONObject(it) }.filter { it.opt("type") == "function_call" }.map {
        val id = it.opt("call_id") as? String; val name = it.opt("name") as? String; val arguments = it.opt("arguments") as? String
        if (id.isNullOrBlank() || name.isNullOrBlank() || arguments == null) throw AiFailure(R.string.ai_the_provider_sent_a_reply_that_could_not_be)
        McpToolCall(id, name, arguments.ifBlank { "{}" })
    }

    fun isSearch(item: JSONObject?) = item?.opt("type").let { it == "web_search_call" || it == "openrouter:web_search" }
    /** A reasoning model can also open a page it found. That is reported like a search, but has no query. */
    fun opensPage(item: JSONObject) = item.optJSONObject("action")?.opt("type").let { it == "open_page" || it == "find_in_page" }
    fun query(item: JSONObject): Any? = item.optJSONObject("action")?.let { action -> action.opt("query") as? String ?: action.optJSONArray("queries")?.opt(0) }
}
