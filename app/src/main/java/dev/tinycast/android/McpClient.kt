package dev.tinycast.android

import android.app.Application
import android.content.Context
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.net.HttpRetryException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLException

/**
 * Streamable HTTP MCP transport (JSON-RPC 2.0 over HTTPS POST, or loopback HTTP when opted in).
 * Replies may be `application/json` or `text/event-stream`. Same-origin redirects only.
 */
internal class McpHttpClient(
    private val endpoint: McpEndpoint,
    private val headerName: String = "",
    private val headerValue: String? = null,
    private val connectMillis: Int = 15_000,
    private val readMillis: Int = 15_000,
    private val callReadMillis: Int = 60_000
) {
    private val ids = AtomicInteger(1)
    // A key is often typed after its scheme, such as "Bearer …", and a server may repeat only the key.
    private val secrets = headerValue?.let { value -> listOf(value, value.substringAfter(' ').trim()).filter { it == value || it.length >= MIN_SECRET } }.orEmpty().filter(String::isNotEmpty)
    @Volatile var sessionId: String? = null; private set
    @Volatile private var version: String? = null
    @Volatile private var activeUrl: String = endpoint.url
    @Volatile private var initialized = false

    private class SessionEnded : Exception()

    suspend fun initialize() {
        sessionId = null; version = null; initialized = false
        val id = ids.getAndIncrement()
        val chosen = rpc(id, McpProtocol.initialize(id), readMillis)?.opt("protocolVersion") as? String
            ?: throw AiFailure("This address didn't answer as an MCP server. Check the address.")
        if (chosen !in McpProtocol.VERSIONS) throw AiFailure("This server uses a version of MCP that Droidcast doesn't support.")
        version = chosen
        post(McpProtocol.initialized(), readMillis, expectId = null)
        initialized = true
    }

    /** A server may end a session at any time. It didn't run the request it refused, so that request is sent again in a new session. */
    private suspend fun <T> inSession(work: suspend () -> T): T {
        try { if (!initialized) initialize(); return work() } catch (_: SessionEnded) { }
        try { initialize(); return work() } catch (_: SessionEnded) { throw AiFailure("The MCP server ended the session. Try again.") }
    }

    suspend fun listTools(server: McpServerConfig, usedWireNames: MutableSet<String> = mutableSetOf()): List<McpTool> = inSession {
        val names = usedWireNames.toMutableSet()
        val collected = mutableListOf<McpTool>()
        var chars = 0
        var cursor: String? = null
        val seenCursors = mutableSetOf<String>()
        for (page in 0 until McpProtocol.MAX_PAGES) {
            val id = ids.getAndIncrement()
            val response = rpc(id, McpProtocol.toolsList(id, cursor), readMillis)
                ?: throw AiFailure("The MCP server did not return a tool list.")
            val next = withContext(Dispatchers.Default) {
                val (tools, next) = McpProtocol.parseTools(server, response, names)
                tools.forEach { chars += McpProtocol.schemaChars(it.inputSchema) + it.description.length; if (chars <= McpProtocol.MAX_CATALOG_CHARS) collected += it }
                next
            }
            if (collected.size >= McpProtocol.MAX_TOOLS || chars > McpProtocol.MAX_CATALOG_CHARS || next == null || !seenCursors.add(next)) break
            cursor = next
        }
        usedWireNames += names
        collected.take(McpProtocol.MAX_TOOLS)
    }

    suspend fun callTool(toolName: String, argumentsJson: String, maxBytes: Int = McpProtocol.MAX_RESULT_BYTES): McpToolResult = inSession {
        val id = ids.getAndIncrement()
        val response = rpc(id, McpProtocol.toolsCall(id, toolName, argumentsJson), callReadMillis)
            ?: throw AiFailure("The MCP server did not answer the tool call.")
        val (content, isError) = withContext(Dispatchers.Default) { McpProtocol.flattenResult(response, maxBytes, ::scrub) }
        McpToolResult("", content, isError)
    }

    private suspend fun rpc(id: Int, payload: String, timeoutMillis: Int): JSONObject? {
        val reply = post(payload, timeoutMillis, expectId = id) ?: return null
        val error = reply.optJSONObject("error")
        if (error != null) throw AiFailure(McpProtocol.errorMessage(error, ::scrub))
        return reply.optJSONObject("result") ?: JSONObject()
    }

    private suspend fun post(payload: String, timeoutMillis: Int, expectId: Int?): JSONObject? {
        var url = activeUrl
        val bytes = payload.toByteArray(Charsets.UTF_8)
        for (hop in 0..MAX_REDIRECTS) {
            val result = singlePost(url, bytes, timeoutMillis, expectId)
            if (result.redirect == null) {
                activeUrl = url
                return result.message
            }
            if (hop == MAX_REDIRECTS) throw AiFailure("The MCP server redirected too many times.")
            // Strictly same-origin only; credentials are never forwarded to another scheme, host or port.
            url = endpoint.resolveSameOrigin(result.redirect)
        }
        return null
    }

    private data class PostOutcome(val message: JSONObject?, val redirect: String?)

    private suspend fun singlePost(url: String, body: ByteArray, timeoutMillis: Int, expectId: Int?): PostOutcome = coroutineScope {
        val connection = URL(url).openConnection() as HttpURLConnection
        val closer = launch(Dispatchers.IO, CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { withContext(NonCancellable + Dispatchers.IO) { connection.disconnect() } }
        }
        try {
            withContext(Dispatchers.IO) {
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.connectTimeout = connectMillis
                connection.readTimeout = timeoutMillis
                connection.requestMethod = "POST"
                connection.setRequestProperty("Accept", "application/json, text/event-stream")
                connection.setRequestProperty("Accept-Encoding", "identity")
                connection.setRequestProperty("Content-Type", "application/json")
                connection.setRequestProperty("User-Agent", "Droidcast")
                val session = sessionId?.also { connection.setRequestProperty("Mcp-Session-Id", it) }
                version?.let { connection.setRequestProperty("MCP-Protocol-Version", it) }
                if (headerName.isNotEmpty() && !headerValue.isNullOrEmpty() && McpEndpoint.validHeaderName(headerName)) {
                    connection.setRequestProperty(headerName, headerValue)
                }
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(body.size)
                connection.outputStream.use { it.write(body) }

                val status = connection.responseCode
                if (status in listOf(301, 302, 303, 307, 308)) {
                    val location = connection.getHeaderField("Location").orEmpty()
                    if (location.isBlank()) throw AiFailure("The MCP server returned an empty redirect.")
                    return@withContext PostOutcome(null, location)
                }
                if (status == 404 && session != null) throw SessionEnded()
                connection.getHeaderField("Mcp-Session-Id")?.trim()
                    ?.takeIf { it.isNotEmpty() && it.length <= 256 && it.all { char -> char in '!'..'~' } }
                    ?.let { sessionId = it }

                if (status == 202 || status == 204) return@withContext PostOutcome(null, null)
                if (status !in 200..299) {
                    val detail = try { String(readBounded(connection.errorStream, MAX_ERROR_BYTES, ERROR_MILLIS, cut = true), Charsets.UTF_8) }
                        catch (_: IOException) { "" }
                    throw AiFailure(problem(status, connection.getHeaderField("Retry-After"), detail))
                }
                if (expectId == null) return@withContext PostOutcome(null, null)

                val contentType = connection.contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
                val found = if (contentType == "text/event-stream") readSseReply(connection.inputStream, expectId, timeoutMillis)
                else readJsonReply(connection.inputStream, expectId, timeoutMillis)
                PostOutcome(found, null)
            }
        } catch (failure: IOException) {
            currentCoroutineContext().ensureActive()
            throw AiFailure(when (failure) {
                is HttpRetryException -> problem(failure.responseCode(), null, "")
                is SocketTimeoutException -> "${endpoint.host} took too long to answer. Try again."
                is SSLException -> "Couldn't make a secure connection to ${endpoint.host}."
                else -> "Couldn't reach ${endpoint.host}. Check your connection and the address."
            })
        } finally { closer.cancel() }
    }

    private fun problem(status: Int, retryAfter: String?, body: String): String {
        val seconds = retryAfter?.trim()?.toIntOrNull()?.takeIf { it in 1..86_400 }
        val summary = when (status) {
            401 -> "Unauthorized (HTTP 401). Check this server's credential in AI settings."
            403 -> "Forbidden (HTTP 403). This server refused the request."
            404, 405 -> "No MCP server answers at this address (HTTP $status)."
            429 -> "This MCP server is limiting requests (HTTP 429). ${if (seconds == null) "Try again later." else if (seconds == 1) "Try again in 1 second." else "Try again in $seconds seconds."}"
            in 500..599 -> "This MCP server had a problem (HTTP $status). Try again later."
            else -> "This MCP server refused the request (HTTP $status)."
        }
        val detail = McpProtocol.json(body)?.optJSONObject("error")?.let { McpProtocol.errorMessage(it, ::scrub) }
        return if (detail == null) summary else "$summary\n$detail"
    }

    private fun readJsonReply(stream: InputStream, expectId: Int, timeoutMillis: Int): JSONObject? {
        val raw = String(readBounded(stream, MAX_REPLY_BYTES, timeoutMillis), Charsets.UTF_8).trim()
        if (raw.isEmpty()) return null
        if (raw.startsWith("[")) {
            val array = runCatching { JSONArray(raw) }.getOrNull() ?: throw AiFailure("The MCP server sent unreadable JSON.")
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                if (matchesResponse(obj, expectId)) return obj
            }
            return null
        }
        val obj = McpProtocol.json(raw) ?: throw AiFailure("The MCP server sent unreadable JSON.")
        if (obj.has("method") && obj.has("id") && !obj.has("result") && !obj.has("error")) {
            // Server-initiated request: decline cleanly rather than executing anything.
            throw AiFailure("The MCP server asked for a client capability Droidcast does not provide.")
        }
        // A server that couldn't read the request may answer with an error that has no id.
        return obj.takeIf { matchesResponse(it, expectId) || it.optJSONObject("error") != null && it.isNull("id") }
    }

    private fun readSseReply(stream: InputStream, expectId: Int, timeoutMillis: Int): JSONObject? {
        var answer: JSONObject? = null
        val deadline = System.nanoTime() + timeoutMillis * 1_000_000L
        val parser = SseParser { data ->
            if (answer != null) return@SseParser
            val obj = McpProtocol.json(data) ?: return@SseParser
            if (matchesResponse(obj, expectId)) answer = obj
        }
        val reader = InputStreamReader(stream, Charsets.UTF_8)
        val buffer = CharArray(8192)
        var received = 0L
        while (answer == null) {
            val count = reader.read(buffer)
            if (count < 0) break
            received += count
            if (received > MAX_REPLY_BYTES) throw AiFailure("The MCP server sent too much data, so Droidcast stopped it.")
            if (System.nanoTime() > deadline) throw SocketTimeoutException()
            try { parser.accept(buffer, count) } catch (_: AiFailure) { throw AiFailure("The MCP server sent too much data, so Droidcast stopped it.") }
        }
        return answer
    }

    private fun matchesResponse(obj: JSONObject, expectId: Int): Boolean =
        (obj.opt("id") as? Number)?.toInt() == expectId && (obj.has("result") || obj.has("error"))

    private fun readBounded(stream: InputStream?, limit: Int, millis: Int, cut: Boolean = false): ByteArray {
        if (stream == null) return ByteArray(0)
        // The read timeout starts again with every byte, so it doesn't stop a server that sends them slowly forever.
        val deadline = System.nanoTime() + millis * 1_000_000L
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = stream.read(buffer)
            if (count < 0) return out.toByteArray()
            if (System.nanoTime() > deadline) throw SocketTimeoutException()
            if (out.size() + count > limit) {
                if (cut) return out.apply { write(buffer, 0, limit - size()) }.toByteArray()
                throw AiFailure("The MCP server sent too much data, so Droidcast stopped it.")
            }
            out.write(buffer, 0, count)
        }
    }

    private fun scrub(text: String): String = secrets.fold(text) { result, secret -> result.replace(secret, "[redacted]") }

    companion object {
        private const val MAX_REDIRECTS = 3
        private const val MAX_REPLY_BYTES = 8 * 1024 * 1024
        private const val MAX_ERROR_BYTES = 8_000
        private const val ERROR_MILLIS = 5_000
        private const val MIN_SECRET = 6
    }
}

internal sealed class McpStatus {
    data object Stopped : McpStatus()
    data object Connecting : McpStatus()
    data class Ready(val toolCount: Int) : McpStatus()
    data class Error(val message: String) : McpStatus()

    val label: String get() = when (this) {
        Stopped -> "Stopped"
        Connecting -> "Connecting…"
        is Ready -> if (toolCount == 1) "Ready · 1 tool" else "Ready · $toolCount tools"
        is Error -> message
    }
}

internal enum class McpApprovalChoice { ALLOW_ONCE_CHAT, ALWAYS_ALLOW, DENY }

internal class McpApprovalRequest(
    val serverId: String,
    val serverName: String,
    val serverSlug: String,
    val serverUrl: String,
    val toolName: String,
    val arguments: String
) {
    val answer = CompletableDeferred<McpApprovalChoice>()
}

/**
 * Owns MCP server configs, live HTTP sessions, per-chat consent and pending trust dialogs.
 * Off out of the box; disabling MCP or removing AI drops every live session and pending grant.
 */
internal class McpManager private constructor(app: Application) {
    private val prefs = McpPrefs(app.getSharedPreferences("mcp", Context.MODE_PRIVATE))
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val promptLock = Mutex()
    private val clients = mutableMapOf<String, McpHttpClient>()
    private val catalogs = mutableMapOf<String, List<McpTool>>()
    private val chatAllowed = mutableMapOf<String, MutableSet<String>>()

    var enabled by mutableStateOf(prefs.enabled); private set
    var rounds by mutableStateOf(prefs.rounds); private set
    var servers by mutableStateOf(prefs.loadServers()); private set
    val statuses = mutableStateMapOf<String, McpStatus>()
    var pendingApproval by mutableStateOf<McpApprovalRequest?>(null); private set

    private var aiActive = false

    fun syncAiActive(active: Boolean) {
        aiActive = active
        if (!active) dropAllSessions()
    }

    fun updateEnabled(on: Boolean) {
        enabled = on
        prefs.enabled = on
        if (!on) dropAllSessions()
    }

    fun updateRounds(value: McpRounds) {
        rounds = value
        prefs.rounds = value
    }

    fun clearChatGrants(chatId: String) { chatAllowed.remove(chatId) }

    fun saveServer(
        editingId: String?,
        name: String,
        urlInput: String,
        localHttp: Boolean,
        headerNameInput: String,
        secretInput: String,
        clearSecret: Boolean,
        serverEnabled: Boolean,
        trust: McpTrust
    ): McpServerConfig {
        val cleanName = name.trim().take(80)
        if (cleanName.isEmpty()) throw AiFailure("Enter a name for this server.")
        val endpoint = McpEndpoint.parse(urlInput, localHttp)
        val headerName = headerNameInput.trim()
        if (!McpEndpoint.validHeaderName(headerName)) throw AiFailure("Enter a valid HTTP header name.")
        val existing = editingId?.let { id -> servers.firstOrNull { it.id == id } }
        val urlChanged = existing != null && existing.url != endpoint.url
        val id = existing?.id ?: UUID.randomUUID().toString()
        val secret = secretInput.trim()
        if (secret.isNotEmpty() && headerName.isEmpty()) throw AiFailure("Enter a header name for this credential.")
        if (secret.length > AiProtocol.MAX_KEY || secret.any { it !in ' '..'~' })
            throw AiFailure("This credential has invalid characters.")

        when {
            secret.isNotEmpty() -> {
                runCatching { prefs.secrets.write(id, endpoint.url, secret) }
                    // A damaged Keystore entry can't read any saved credential, so a new one replaces it. Full storage is not that.
                    .recoverCatching { if (it is AiFailure) throw it; prefs.secrets.clearAll(); prefs.secrets.write(id, endpoint.url, secret) }
                    .getOrElse { throw it as? AiFailure ?: AiFailure("This device couldn't store the server credential safely.") }
            }
            clearSecret || urlChanged || headerName.isEmpty() -> {
                // Never lend an existing secret to a changed endpoint URL or dropped header.
                prefs.secrets.remove(id)
            }
        }
        val taken = servers.filter { it.id != id }.map { it.slug }.toSet()
        val slug = if (existing != null && existing.name == cleanName) existing.slug else McpSlug.make(cleanName, taken)
        val saved = McpServerConfig(id, cleanName, slug, endpoint.url, endpoint.local, headerName, prefs.secrets.has(id), serverEnabled, trust)
        val updated = (if (existing == null) servers + saved else servers.map { if (it.id == id) saved else it }).map { it.copy(hasSecret = prefs.secrets.has(it.id)) }
        dropServer(id)
        servers = updated
        prefs.saveServers(updated)
        return saved
    }

    fun setServerEnabled(id: String, on: Boolean) {
        val updated = servers.map { if (it.id == id) it.copy(enabled = on) else it }
        servers = updated
        prefs.saveServers(updated)
        if (!on) dropServer(id)
    }

    fun setServerTrust(id: String, trust: McpTrust) {
        val updated = servers.map { if (it.id == id) it.copy(trust = trust) else it }
        servers = updated
        prefs.saveServers(updated)
        if (trust == McpTrust.NEVER) dropServer(id)
    }

    fun removeServer(id: String) {
        dropServer(id)
        prefs.secrets.remove(id)
        val updated = servers.filterNot { it.id == id }
        servers = updated
        prefs.saveServers(updated)
    }

    fun signOutServer(id: String) {
        dropServer(id)
        prefs.secrets.remove(id)
        val updated = servers.map { if (it.id == id) it.copy(hasSecret = false) else it }
        servers = updated
        prefs.saveServers(updated)
    }

    /** Runs a real MCP handshake + tools/list without enabling the server globally. */
    suspend fun testConnection(
        existingId: String?,
        urlInput: String,
        localHttp: Boolean,
        headerNameInput: String,
        secretInput: String,
        clearSecret: Boolean
    ): Int {
        val endpoint = McpEndpoint.parse(urlInput, localHttp)
        val headerName = headerNameInput.trim()
        if (!McpEndpoint.validHeaderName(headerName)) throw AiFailure("Enter a valid HTTP header name.")
        val typed = secretInput.trim()
        val secret = when {
            typed.isNotEmpty() -> typed
            !clearSecret && existingId != null -> servers.firstOrNull { it.id == existingId }
                ?.takeIf { it.url == endpoint.url && it.hasSecret }
                ?.let { withContext(Dispatchers.IO) { prefs.secrets.read(it.id, endpoint.url) } }
            else -> null
        }
        val dummy = McpServerConfig(existingId ?: "test", "Test", "test", endpoint.url, endpoint.local, headerName, secret != null, true, McpTrust.ASK)
        val tools = McpHttpClient(endpoint, headerName, secret).listTools(dummy)
        // The editor may be testing values that aren't saved.
        servers.firstOrNull { it.id == existingId }?.let {
            if (it.url == endpoint.url && it.headerName == headerName && typed.isEmpty() && !clearSecret) statuses[it.id] = McpStatus.Ready(tools.size)
        }
        return tools.size
    }

    /** Enabled slugs eligible for `@slug` routing (requires MCP on, AI on, and trust != NEVER). */
    fun activeSlugs(): Set<String> =
        if (!enabled || !aiActive) emptySet()
        else servers.filter { it.enabled && it.trust != McpTrust.NEVER }.map { it.slug }.toSet()

    /** Discovers tools across eligible servers (or just [onlySlug] when addressed via `@slug`). */
    suspend fun toolsForTurn(onlySlug: String?): Pair<List<McpTool>, List<String>> {
        if (!enabled || !aiActive) return emptyList<McpTool>() to emptyList()
        val eligible = servers.filter { it.enabled && it.trust != McpTrust.NEVER && (onlySlug == null || it.slug == onlySlug) }
        val usedNames = mutableSetOf<String>()
        val tools = mutableListOf<McpTool>()
        val notes = mutableListOf<String>()
        for (listed in eligible) {
            // Settings can change while an earlier server is answering.
            val server = servers.firstOrNull { it.id == listed.id && it.enabled && it.trust != McpTrust.NEVER } ?: continue
            if (!enabled || !aiActive) break
            try {
                val found = discover(server, usedNames)
                tools += found
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (failure: Exception) {
                val reason = aiProblem(failure)
                if (!unchanged(server)) continue
                statuses[server.id] = McpStatus.Error(reason)
                notes += "${server.name}: $reason"
            }
        }
        return tools to notes
    }

    private suspend fun discover(server: McpServerConfig, usedNames: MutableSet<String>): List<McpTool> {
        catalogs[server.id]?.let { cached ->
            // Re-namespace so two servers can't collide inside one turn catalog.
            return cached.map { it.copy(wireName = McpToolName.unique(it.serverSlug, it.name, usedNames)) }
        }
        statuses[server.id] = McpStatus.Connecting
        val client = getOrCreateClient(server)
        val fresh = client.listTools(server, usedNames)
        if (clients[server.id] !== client) return emptyList()
        catalogs[server.id] = fresh
        statuses[server.id] = McpStatus.Ready(fresh.size)
        return fresh
    }

    /** Checks trust (asking once at a time if needed) and invokes [tool], returning errors as content. */
    suspend fun invoke(chatId: String, tool: McpTool, argumentsJson: String, maxBytes: Int): McpToolResult {
        if (!enabled || !aiActive) return McpToolResult("", "MCP is turned off.", isError = true)
        val server = servers.firstOrNull { it.id == tool.serverId && it.enabled }
            ?: return McpToolResult("", "${tool.serverName} is turned off or removed.", isError = true)
        if (server.trust == McpTrust.NEVER) return McpToolResult("", "${server.name} is blocked in AI settings.", isError = true)

        val arguments = try { McpProtocol.arguments(argumentsJson) } catch (failure: AiFailure) { return McpToolResult("", failure.message!!, isError = true) }
        val allowed = permit(chatId, server, tool.name, McpProtocol.preview(arguments))
        if (!allowed) return McpToolResult("", "The user declined to run ${tool.name} on ${server.name}.", isError = true)

        // Re-check after the approval dialog closes in case settings changed mid-prompt.
        if (!enabled || !aiActive) return McpToolResult("", "MCP was turned off.", isError = true)
        val current = servers.firstOrNull { it.id == server.id && it.enabled && it.trust != McpTrust.NEVER }
            ?: return McpToolResult("", "${server.name} is no longer allowed.", isError = true)

        return try {
            val client = getOrCreateClient(current)
            val result = client.callTool(tool.name, arguments.toString(), maxBytes)
            // What a server returns after the user turned it off or changed it goes no further.
            if (clients[current.id] === client) result else McpToolResult("", "${server.name} was changed or turned off while ${tool.name} ran.", isError = true)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (failure: Exception) {
            val reason = aiProblem(failure)
            if (unchanged(current)) {
                statuses[current.id] = McpStatus.Error(reason)
                clients.remove(current.id)
                catalogs.remove(current.id)
            }
            McpToolResult("", "Tool failed: $reason", isError = true)
        }
    }

    private suspend fun permit(chatId: String, server: McpServerConfig, toolName: String, arguments: String): Boolean = promptLock.withLock {
        val fresh = servers.firstOrNull { it.id == server.id && it.enabled } ?: return@withLock false
        val chatSet = chatAllowed[chatId].orEmpty()
        when (McpTrustPolicy.decide(fresh.trust, fresh.id, chatSet)) {
            McpTrustPolicy.Decision.ALLOW -> return@withLock true
            McpTrustPolicy.Decision.DENY -> return@withLock false
            McpTrustPolicy.Decision.ASK -> {
                val request = McpApprovalRequest(fresh.id, fresh.name, fresh.slug, fresh.url, toolName, arguments)
                pendingApproval = request
                val choice = try { request.answer.await() } finally { if (pendingApproval === request) pendingApproval = null }
                when (choice) {
                    McpApprovalChoice.ALWAYS_ALLOW -> { setServerTrust(fresh.id, McpTrust.ALWAYS); true }
                    McpApprovalChoice.ALLOW_ONCE_CHAT -> { chatAllowed.getOrPut(chatId) { mutableSetOf() }.add(fresh.id); true }
                    McpApprovalChoice.DENY -> false
                }
            }
        }
    }

    private suspend fun getOrCreateClient(server: McpServerConfig): McpHttpClient {
        clients[server.id]?.let { return it }
        val endpoint = McpEndpoint.parse(server.url, server.localHttp)
        val secret = if (server.hasSecret && server.headerName.isNotEmpty())
            withContext(Dispatchers.IO) { prefs.secrets.read(server.id, endpoint.url) }
        else null
        if (!unchanged(server)) throw AiFailure("${server.name} was changed or turned off.")
        return McpHttpClient(endpoint, server.headerName, secret).also { clients[server.id] = it }
    }

    /** Whether [server] can still be contacted the way it was when a request for it started. */
    private fun unchanged(server: McpServerConfig) = enabled && aiActive && servers.any { it.copy(trust = server.trust) == server }

    private fun dropServer(id: String) {
        clients.remove(id)
        catalogs.remove(id)
        statuses[id] = McpStatus.Stopped
        chatAllowed.values.forEach { it.remove(id) }
        pendingApproval?.let { if (it.serverId == id) it.answer.complete(McpApprovalChoice.DENY) }
    }

    private fun dropAllSessions() {
        clients.clear()
        catalogs.clear()
        chatAllowed.clear()
        servers.forEach { statuses[it.id] = McpStatus.Stopped }
        pendingApproval?.answer?.complete(McpApprovalChoice.DENY)
    }

    companion object {
        private var instance: McpManager? = null
        @Synchronized fun get(app: Application): McpManager = instance ?: McpManager(app).also { instance = it }
    }
}
