package dev.tinycast.android

import androidx.annotation.StringRes
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.net.URI
import java.util.Locale

internal enum class McpTrust(val id: String, @StringRes private val title: Int) {
    ASK("ask", R.string.mcp_ask_each_chat),
    ALWAYS("always", R.string.always_allow),
    NEVER("never", R.string.mcp_never_allow);

    val label get() = tr(title)
    companion object { fun fromId(id: String?) = entries.firstOrNull { it.id == id } ?: ASK }
}

internal enum class McpRounds(val id: String, val limit: Int?) {
    R10("10", 10),
    R25("25", 25),
    R50("50", 50),
    R100("100", 100),
    UNLIMITED("unlimited", null);

    val label get() = limit?.toString() ?: tr(R.string.mcp_unlimited)
    companion object { fun fromId(id: String?) = entries.firstOrNull { it.id == id } ?: R25 }
}

internal data class McpServerConfig(
    val id: String,
    val name: String,
    val slug: String,
    val url: String,
    val localHttp: Boolean = false,
    /** Header name only (e.g. Authorization). Secret value lives strictly in Keystore storage. */
    val headerName: String = "",
    val hasSecret: Boolean = false,
    val enabled: Boolean = true,
    val trust: McpTrust = McpTrust.ASK,
    /** Signs in with the browser instead of a header. [hasSecret] then means signed in. */
    val oauth: Boolean = false,
    /** Typed by the user for a service that doesn't let Droidcast register itself. Not a secret. */
    val clientId: String = ""
)

internal data class McpTool(
    val serverId: String,
    val serverName: String,
    val serverSlug: String,
    val name: String,
    val wireName: String,
    val description: String,
    val inputSchema: JSONObject
)

/** [extra] is the provider's own data about the call. Gemini 3 refuses the next round unless it gets this back unchanged. */
internal data class McpToolCall(val id: String, val wireName: String, val argumentsJson: String, val extra: String? = null)
/** [content] goes to the model. [problem] says the same to people when Droidcast itself wrote it. */
internal data class McpToolResult(val callId: String, val content: String, val isError: Boolean, val problem: KeptText? = null) {
    companion object { fun failed(callId: String, problem: KeptText) = McpToolResult(callId, problem.english, true, problem) }
}
internal data class McpToolUse(
    val id: String,
    val serverName: String,
    val toolName: String,
    val state: State,
    /** Why it failed, if that is known. */
    val problem: KeptText? = null
) {
    enum class State { RUNNING, DONE, FAILED, STOPPED }
    val running get() = state == State.RUNNING
    val failed get() = state == State.FAILED
    val status: String get() = when (state) {
        State.RUNNING -> tr(R.string.mcp_running); State.DONE -> tr(R.string.mcp_tool_done); State.STOPPED -> tr(R.string.mcp_stopped); State.FAILED -> problem?.text ?: tr(R.string.mcp_failed)
    }
    /** For a saved chat: which tool ran and how it ended, never what was sent to it or came back. */
    fun saved() = AiSavedTool(serverName.take(128), toolName.take(128), state.name.lowercase(Locale.ROOT))
    companion object {
        /** A tool still marked as running belongs to a process that ended. */
        fun of(tool: AiSavedTool) = McpToolUse("", tool.server, tool.tool, when (tool.state) { "done" -> State.DONE; "failed" -> State.FAILED; else -> State.STOPPED })
    }
}

internal data class McpMentionResult(val slug: String?, val prompt: String)

internal object McpSlug {
    fun make(name: String, taken: Set<String> = emptySet()): String {
        val base = name.trim().lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
            .take(24)
            .trimEnd('-')
            .ifEmpty { "server" }
        if (base !in taken) return base
        var n = 2
        while (true) {
            val suffix = "-$n"
            val candidate = base.take(24 - suffix.length).trimEnd('-') + suffix
            if (candidate !in taken) return candidate
            n++
        }
    }
}

internal object McpToolName {
    const val MAX_LENGTH = 64
    private val bad = Regex("[^A-Za-z0-9_-]")

    /** Namespaces as `slug__tool`, sanitized to `[A-Za-z0-9_-]` and capped at 64 chars keeping `slug`. */
    fun wire(slug: String, tool: String): String {
        val cleanSlug = slug.replace(bad, "_").trim('_').ifEmpty { "server" }.take(MAX_LENGTH - 3)
        val cleanTool = tool.replace(bad, "_").trim('_').ifEmpty { "tool" }
        val prefix = "${cleanSlug}__"
        return (prefix + cleanTool).take(MAX_LENGTH)
    }

    /** Ensures every tool exposed in one catalog has a unique wire name within 64 chars. */
    fun unique(slug: String, tool: String, used: MutableSet<String>): String {
        val base = wire(slug, tool)
        if (used.add(base)) return base
        var n = 2
        while (true) {
            val suffix = "_$n"
            val candidate = base.take(MAX_LENGTH - suffix.length) + suffix
            if (used.add(candidate)) return candidate
            n++
        }
    }
}

internal object McpTrustPolicy {
    enum class Decision { ALLOW, DENY, ASK }

    fun decide(trust: McpTrust, serverId: String, chatAllowed: Set<String>): Decision = when (trust) {
        McpTrust.ALWAYS -> Decision.ALLOW
        McpTrust.NEVER -> Decision.DENY
        McpTrust.ASK -> if (serverId in chatAllowed) Decision.ALLOW else Decision.ASK
    }
}

internal object McpMentions {
    // Keyboards often capitalize a first word.
    private val leading = Regex("""^@([a-z0-9][a-z0-9-]{0,23})(?:\s+([\s\S]*))?$""", RegexOption.IGNORE_CASE)

    /** Strips a leading `@slug` only when it matches a configured enabled server handle. */
    fun parse(text: String, knownSlugs: Set<String>): McpMentionResult {
        val match = leading.matchEntire(text.trim()) ?: return McpMentionResult(null, text)
        val slug = match.groupValues[1].lowercase(Locale.ROOT)
        if (slug !in knownSlugs) return McpMentionResult(null, text)
        return McpMentionResult(slug, match.groupValues[2].trim())
    }
}

/** Reuses [AiEndpoint.parse] HTTPS/loopback policy while preserving the exact MCP endpoint path. */
internal data class McpEndpoint(val url: String) {
    private val uri = URI(url)
    val scheme: String get() = uri.scheme.lowercase(Locale.ROOT)
    val host: String get() = uri.host.lowercase(Locale.ROOT)
    val port: Int get() = if (uri.port > 0) uri.port else if (scheme == "https") 443 else 80
    val local: Boolean get() = scheme == "http"

    fun sameOrigin(other: URI): Boolean {
        val otherScheme = other.scheme?.lowercase(Locale.ROOT) ?: return false
        val otherHost = other.host?.lowercase(Locale.ROOT) ?: return false
        val otherPort = if (other.port > 0) other.port else if (otherScheme == "https") 443 else 80
        return otherScheme == scheme && otherHost == host && otherPort == port
    }

    fun resolveSameOrigin(location: String): String {
        val target = runCatching { uri.resolve(location.trim()) }.getOrNull()
            ?: throw AiFailure(R.string.mcp_the_mcp_server_returned_an_invalid_redirect)
        if (target.rawUserInfo != null) throw AiFailure(R.string.mcp_the_mcp_server_redirect_included_sign_in)
        if (!sameOrigin(target)) throw AiFailure(R.string.mcp_the_mcp_server_tried_to_redirect_to_another)
        return target.toString()
    }

    companion object {
        fun parse(value: String, allowLocalHttp: Boolean): McpEndpoint {
            val trimmed = value.trim()
            if (trimmed.isEmpty()) throw AiFailure(R.string.mcp_enter_the_mcp_servers_address)
            val uri = if (trimmed.length <= 2048) runCatching { URI(trimmed) }.getOrNull() else null
            val scheme = uri?.scheme?.lowercase(Locale.ROOT)
            val host = uri?.host?.lowercase(Locale.ROOT)
            if (uri == null || host.isNullOrEmpty() || uri.port > 65535 || scheme !in setOf("https", "http"))
                throw AiFailure(R.string.mcp_enter_a_complete_address_that_starts_with)
            if (uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null)
                throw AiFailure(R.string.mcp_leave_out_sign_in_details_and_from_the)
            // Delegate scheme/loopback/consent rules to AiEndpoint.
            AiEndpoint.parse(AiFormat.OPENAI, "$scheme://$host${if (uri.port > 0) ":${uri.port}" else ""}", allowLocalHttp)
            val path = uri.rawPath.orEmpty()
            return McpEndpoint("$scheme://$host${if (uri.port > 0) ":${uri.port}" else ""}$path")
        }

        fun validHeaderName(name: String): Boolean =
            name.isEmpty() || (name.length <= 64 && Regex("^[A-Za-z0-9-]+$").matches(name) &&
                name.lowercase(Locale.ROOT) !in setOf("host", "content-length", "content-type", "accept", "accept-encoding", "connection", "transfer-encoding", "mcp-session-id", "mcp-protocol-version"))
    }
}

internal object McpProtocol {
    /** The newest version with an initialize handshake. Version 2026-07-28 replaced the handshake and sessions with per-request metadata. */
    const val PROTOCOL_VERSION = "2025-11-25"
    /** Versions a server may choose instead. All of them use this transport. */
    val VERSIONS = setOf(PROTOCOL_VERSION, "2025-06-18", "2025-03-26")
    const val MAX_TOOLS = 200
    const val MAX_PAGES = 10
    const val MAX_RESULT_BYTES = 16_384
    const val MAX_TURN_RESULT_BYTES = 65_536
    const val MAX_TURN_HISTORY_BYTES = 131_072
    const val MAX_ERROR_TEXT = 400
    /** Tells the model that a tool failed without saying why. */
    const val NO_DETAIL = "Tool returned an error."
    /** Every tool's schema is sent to the AI provider again in each round. */
    const val MAX_SCHEMA_CHARS = 32_000
    const val MAX_CATALOG_CHARS = 256_000

    fun json(text: String): JSONObject? = try { JSONObject(text) } catch (_: JSONException) { null } catch (_: StackOverflowError) { null }

    fun initialize(id: Int): String = JSONObject()
        .put("jsonrpc", "2.0").put("id", id).put("method", "initialize")
        .put("params", JSONObject()
            .put("protocolVersion", PROTOCOL_VERSION)
            // Advertise no capabilities: Droidcast never exposes sampling, elicitation or roots back.
            .put("capabilities", JSONObject())
            .put("clientInfo", JSONObject().put("name", "Droidcast").put("version", "1.0"))).toString()

    fun initialized(): String = JSONObject().put("jsonrpc", "2.0").put("method", "notifications/initialized").toString()

    fun toolsList(id: Int, cursor: String? = null): String = JSONObject()
        .put("jsonrpc", "2.0").put("id", id).put("method", "tools/list")
        .put("params", JSONObject().apply { if (!cursor.isNullOrEmpty()) put("cursor", cursor) }).toString()

    fun arguments(argumentsJson: String): JSONObject = if (argumentsJson.isBlank()) JSONObject()
        else json(argumentsJson) ?: throw AiFailure(R.string.mcp_the_model_sent_invalid_tool_arguments)

    fun toolsCall(id: Int, toolName: String, argumentsJson: String): String =
        JSONObject().put("jsonrpc", "2.0").put("id", id).put("method", "tools/call")
            .put("params", JSONObject().put("name", toolName).put("arguments", arguments(argumentsJson))).toString()

    /** Variation selectors, fillers and joiners that Unicode counts as letters or marks but that draw nothing. */
    private val blank = listOf(0x34F..0x34F, 0x115F..0x1160, 0x17B4..0x17B5, 0x180B..0x180F, 0x2800..0x2800, 0x3164..0x3164, 0xFE00..0xFE0F, 0xFFA0..0xFFA0, 0xE0000..0xE0FFF)

    /** Characters that show nothing or reorder the text around them, so they could make a call look like a different one. */
    private fun hidden(char: Int) = Character.isISOControl(char) || blank.any { char in it } ||
        Character.getType(char).toByte() in setOf(Character.FORMAT, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR)

    /** The arguments exactly as they are sent, with hidden characters written out. */
    fun preview(arguments: JSONObject): String = buildString {
        arguments.toString().replace("\\/", "/").codePoints().forEach { char ->
            if (hidden(char)) Character.toChars(char).forEach { append("\\u%04x".format(it.code)) } else appendCodePoint(char)
        }
    }

    fun parseTools(server: McpServerConfig, result: JSONObject, usedWireNames: MutableSet<String>): Pair<List<McpTool>, String?> {
        val array = result.optJSONArray("tools") ?: JSONArray()
        val tools = (0 until minOf(array.length(), MAX_TOOLS)).mapNotNull { i ->
            val obj = array.optJSONObject(i) ?: return@mapNotNull null
            val name = (obj.opt("name") as? String)?.trim()?.takeIf { it.isNotEmpty() && it.length <= 128 && it.codePoints().noneMatch(::hidden) } ?: return@mapNotNull null
            val desc = (obj.opt("description") as? String).orEmpty().take(2000)
            val schema = obj.optJSONObject("inputSchema") ?: JSONObject().put("type", "object").put("properties", JSONObject())
            if (!schema.has("type")) schema.put("type", "object")
            if (schemaChars(schema) > MAX_SCHEMA_CHARS) return@mapNotNull null
            McpTool(server.id, server.name, server.slug, name, McpToolName.unique(server.slug, name, usedWireNames), desc, schema)
        }
        val next = (result.opt("nextCursor") as? String)?.takeIf { it.isNotBlank() && it.length <= 512 }
        return tools to next
    }

    /** A schema nested deeply enough to overflow the stack counts as too long. */
    fun schemaChars(schema: JSONObject): Int = try { schema.toString().length } catch (_: StackOverflowError) { Int.MAX_VALUE }

    /** Flattens MCP `content` blocks into bounded text. Never passes raw binary media to the model. [clean] sees the text before it is cut. */
    fun flattenResult(result: JSONObject, maxBytes: Int = MAX_RESULT_BYTES, clean: (String) -> String = { it }): Pair<String, Boolean> {
        val isError = result.optBoolean("isError", false)
        val content = result.optJSONArray("content")
        val text = if (content != null && content.length() > 0) buildString {
            for (i in 0 until content.length()) {
                if (i > 0) append('\n')
                val item = content.optJSONObject(i) ?: continue
                when (item.optString("type")) {
                    "text" -> append(item.optString("text"))
                    "image" -> append("[Image omitted (${item.optString("mimeType").ifBlank { "image" }})]")
                    "audio" -> append("[Audio omitted (${item.optString("mimeType").ifBlank { "audio" }})]")
                    "resource" -> {
                        val res = item.optJSONObject("resource")
                        val resText = res?.opt("text") as? String
                        append(resText ?: "[Resource: ${res?.optString("uri").orEmpty()}]")
                    }
                    else -> append("[Unsupported content: ${item.optString("type").take(40)}]")
                }
                if (length > maxBytes) break
            }
        } else result.opt("structuredContent")?.toString() ?: ""
        return truncateUtf8(clean(text).ifBlank { if (isError) NO_DETAIL else "(empty result)" }, maxBytes) to isError
    }

    fun truncateUtf8(value: String, maxBytes: Int): String {
        if (maxBytes <= 0) return ""
        val bytes = value.toByteArray(Charsets.UTF_8)
        if (bytes.size <= maxBytes) return value
        val marker = "\n[truncated]"
        val budget = (maxBytes - marker.toByteArray(Charsets.UTF_8).size).coerceAtLeast(0)
        var end = budget
        // Walk back over UTF-8 continuation bytes so we never cut a multi-byte character in half.
        while (end > 0 && (bytes[end].toInt() and 0xC0) == 0x80) end--
        return String(bytes, 0, end, Charsets.UTF_8) + marker
    }

    /** [clean] sees the server's own words before they are cut. */
    fun errorMessage(error: JSONObject, clean: (String) -> String): KeptText =
        (error.opt("message") as? String)?.let(clean)?.trim()?.take(MAX_ERROR_TEXT)?.ifEmpty { null }?.let { KeptText.raw(it) }
            ?: KeptText(R.string.mcp_mcp_error, error.optInt("code", -1))
}
