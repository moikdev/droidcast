package dev.tinycast.android

import android.app.Activity
import android.app.Application
import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.*
import dev.tinycast.android.extensions.ExtensionPrompts
import dev.tinycast.android.extensions.ExtensionSignIn
import dev.tinycast.android.extensions.ExtensionSignInRequest
import dev.tinycast.android.extensions.SignInFailure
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

/** Runs [work] on a connection that follows no redirect by itself and closes as soon as the caller is cancelled. */
internal suspend fun <T> mcpExchange(url: String, host: String, connectMillis: Int, readMillis: Int, work: suspend (HttpURLConnection) -> T): T = coroutineScope {
    val connection = URL(url).openConnection() as HttpURLConnection
    val closer = launch(Dispatchers.IO, CoroutineStart.UNDISPATCHED) {
        try { awaitCancellation() } finally { withContext(NonCancellable + Dispatchers.IO) { connection.disconnect() } }
    }
    try {
        withContext(Dispatchers.IO) {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = connectMillis
            connection.readTimeout = readMillis
            connection.setRequestProperty("Accept-Encoding", "identity")
            connection.setRequestProperty("User-Agent", "Droidcast")
            work(connection)
        }
    } catch (failure: IOException) {
        currentCoroutineContext().ensureActive()
        throw when (failure) {
            is HttpRetryException -> failure
            is SocketTimeoutException -> AiFailure(R.string.mcp_took_too_long_to_answer_try_again, host)
            is SSLException -> AiFailure(R.string.mcp_couldnt_make_a_secure_connection_to, host)
            else -> AiFailure(R.string.mcp_couldnt_reach_check_your_connection_and_the, host)
        }
    } finally { closer.cancel() }
}

internal fun readBounded(stream: InputStream?, limit: Int, millis: Int, @StringRes tooMuch: Int = R.string.mcp_the_mcp_server_sent_too_much_data_so, cut: Boolean = false): ByteArray {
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
            throw AiFailure(tooMuch)
        }
        out.write(buffer, 0, count)
    }
}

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
    private val callReadMillis: Int = 60_000,
    /** Set for a server with browser sign-in. It then replaces the header. */
    private val bearer: McpBearer? = null
) {
    private val ids = AtomicInteger(1)
    // A key is often typed after its scheme, such as "Bearer …", and a server may repeat only the key.
    private var secrets = headerValue?.let { value -> listOf(value, value.substringAfter(' ').trim()).filter { it == value || it.length >= MIN_SECRET } }.orEmpty().filter(String::isNotEmpty)
    @Volatile var sessionId: String? = null; private set
    @Volatile private var version: String? = null
    @Volatile private var activeUrl: String = endpoint.url
    @Volatile private var initialized = false

    private class SessionEnded : Exception()
    private class Unauthorized : Exception()

    suspend fun initialize() {
        sessionId = null; version = null; initialized = false
        val id = ids.getAndIncrement()
        val chosen = rpc(id, McpProtocol.initialize(id), readMillis)?.opt("protocolVersion") as? String
            ?: throw AiFailure(R.string.mcp_this_address_didnt_answer_as_an_mcp_server)
        if (chosen !in McpProtocol.VERSIONS) throw AiFailure(R.string.mcp_this_server_uses_a_version_of_mcp_that)
        version = chosen
        post(McpProtocol.initialized(), readMillis, expectId = null)
        initialized = true
    }

    /** A server may end a session at any time. It didn't run the request it refused, so that request is sent again in a new session. */
    private suspend fun <T> inSession(work: suspend () -> T): T {
        try { if (!initialized) initialize(); return work() } catch (_: SessionEnded) { }
        try { initialize(); return work() } catch (_: SessionEnded) { throw AiFailure(R.string.mcp_the_mcp_server_ended_the_session_try_again) }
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
                ?: throw AiFailure(R.string.mcp_the_mcp_server_did_not_return_a_tool_list)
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
            ?: throw AiFailure(R.string.mcp_the_mcp_server_did_not_answer_the_tool_call)
        val (content, isError) = withContext(Dispatchers.Default) { McpProtocol.flattenResult(response, maxBytes, ::scrub) }
        McpToolResult("", content, isError, if (isError && content == McpProtocol.NO_DETAIL) KeptText(R.string.mcp_tool_returned_an_error) else null)
    }

    private suspend fun rpc(id: Int, payload: String, timeoutMillis: Int): JSONObject? {
        val reply = post(payload, timeoutMillis, expectId = id) ?: return null
        val error = reply.optJSONObject("error")
        if (error != null) throw AiFailure(McpProtocol.errorMessage(error, ::scrub))
        return reply.optJSONObject("result") ?: JSONObject()
    }

    /** A server refuses an expired token before it runs anything, so the request is sent once more with a new one. */
    private suspend fun post(payload: String, timeoutMillis: Int, expectId: Int?): JSONObject? {
        if (bearer == null) return post(payload, timeoutMillis, expectId, headerValue)
        val token = bearer.token(null)
        try { return post(payload, timeoutMillis, expectId, token) } catch (_: Unauthorized) { }
        val fresh = bearer.token(token)
        try { return post(payload, timeoutMillis, expectId, fresh) } catch (_: Unauthorized) { throw bearer.refused(fresh) }
    }

    private suspend fun post(payload: String, timeoutMillis: Int, expectId: Int?, credential: String?): JSONObject? {
        if (bearer != null && credential != null && credential !in secrets) secrets = secrets + credential
        var url = activeUrl
        val bytes = payload.toByteArray(Charsets.UTF_8)
        for (hop in 0..MAX_REDIRECTS) {
            val result = singlePost(url, bytes, timeoutMillis, expectId, credential)
            if (result.redirect == null) {
                activeUrl = url
                return result.message
            }
            if (hop == MAX_REDIRECTS) throw AiFailure(R.string.mcp_the_mcp_server_redirected_too_many_times)
            // Strictly same-origin only; credentials are never forwarded to another scheme, host or port.
            url = endpoint.resolveSameOrigin(result.redirect)
        }
        return null
    }

    private data class PostOutcome(val message: JSONObject?, val redirect: String?)

    private suspend fun singlePost(url: String, body: ByteArray, timeoutMillis: Int, expectId: Int?, credential: String?): PostOutcome = try {
        mcpExchange(url, endpoint.host, connectMillis, timeoutMillis) { connection ->
            connection.requestMethod = "POST"
            connection.setRequestProperty("Accept", "application/json, text/event-stream")
            connection.setRequestProperty("Content-Type", "application/json")
            val session = sessionId?.also { connection.setRequestProperty("Mcp-Session-Id", it) }
            version?.let { connection.setRequestProperty("MCP-Protocol-Version", it) }
            if (bearer != null) connection.setRequestProperty("Authorization", "Bearer $credential")
            else if (headerName.isNotEmpty() && !credential.isNullOrEmpty() && McpEndpoint.validHeaderName(headerName)) connection.setRequestProperty(headerName, credential)
            connection.doOutput = true
            connection.setFixedLengthStreamingMode(body.size)
            connection.outputStream.use { it.write(body) }

            val status = connection.responseCode
            if (status in listOf(301, 302, 303, 307, 308)) {
                val location = connection.getHeaderField("Location").orEmpty()
                if (location.isBlank()) throw AiFailure(R.string.mcp_the_mcp_server_returned_an_empty_redirect)
                return@mcpExchange PostOutcome(null, location)
            }
            if (status == 401 && bearer != null) throw Unauthorized()
            if (status == 404 && session != null) throw SessionEnded()
            connection.getHeaderField("Mcp-Session-Id")?.trim()
                ?.takeIf { it.isNotEmpty() && it.length <= 256 && it.all { char -> char in '!'..'~' } }
                ?.let { sessionId = it }

            if (status == 202 || status == 204) return@mcpExchange PostOutcome(null, null)
            if (status !in 200..299) {
                if (status == 401 && McpOAuth.challenge(connection.getHeaderField("WWW-Authenticate")).containsKey("resource_metadata"))
                    throw AiFailure(R.string.mcp_this_server_wants_you_to_sign_in_edit_it_in)
                val detail = try { String(readBounded(connection.errorStream, MAX_ERROR_BYTES, ERROR_MILLIS, cut = true), Charsets.UTF_8) }
                    catch (_: IOException) { "" }
                throw AiFailure(problem(status, connection.getHeaderField("Retry-After"), detail))
            }
            if (expectId == null) return@mcpExchange PostOutcome(null, null)

            val contentType = connection.contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
            val found = if (contentType == "text/event-stream") readSseReply(connection.inputStream, expectId, timeoutMillis)
            else readJsonReply(connection.inputStream, expectId, timeoutMillis)
            PostOutcome(found, null)
        }
    } catch (failure: HttpRetryException) {
        // Some platforms report a 401 this way when the request body was streamed.
        if (failure.responseCode() == 401 && bearer != null) throw Unauthorized()
        throw AiFailure(problem(failure.responseCode(), null, ""))
    }

    private fun problem(status: Int, retryAfter: String?, body: String): KeptText {
        val seconds = retryAfter?.trim()?.toIntOrNull()?.takeIf { it in 1..86_400 }
        val summary = when (status) {
            401 -> KeptText(R.string.mcp_unauthorized_http_401_check_this_servers)
            403 -> KeptText(R.string.mcp_forbidden_http_403_this_server_refused_the)
            404, 405 -> KeptText(R.string.mcp_no_mcp_server_answers_at_this_address_http, status)
            429 -> if (seconds == null) KeptText(R.string.mcp_this_mcp_server_is_limiting_requests_http)
                else KeptText.count(R.plurals.mcp_this_mcp_server_is_limiting_requests_http_2, seconds)
            in 500..599 -> KeptText(R.string.mcp_this_mcp_server_had_a_problem_http_try_again, status)
            else -> KeptText(R.string.mcp_this_mcp_server_refused_the_request_http, status)
        }
        return summary + McpProtocol.json(body)?.optJSONObject("error")?.let { McpProtocol.errorMessage(it, ::scrub) }
    }

    private fun readJsonReply(stream: InputStream, expectId: Int, timeoutMillis: Int): JSONObject? {
        val raw = String(readBounded(stream, MAX_REPLY_BYTES, timeoutMillis), Charsets.UTF_8).trim()
        if (raw.isEmpty()) return null
        if (raw.startsWith("[")) {
            val array = runCatching { JSONArray(raw) }.getOrNull() ?: throw AiFailure(R.string.mcp_the_mcp_server_sent_unreadable_json)
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                if (matchesResponse(obj, expectId)) return obj
            }
            return null
        }
        val obj = McpProtocol.json(raw) ?: throw AiFailure(R.string.mcp_the_mcp_server_sent_unreadable_json)
        if (obj.has("method") && obj.has("id") && !obj.has("result") && !obj.has("error")) {
            // Server-initiated request: decline cleanly rather than executing anything.
            throw AiFailure(R.string.mcp_the_mcp_server_asked_for_a_client_capability)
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
            if (received > MAX_REPLY_BYTES) throw AiFailure(R.string.mcp_the_mcp_server_sent_too_much_data_so)
            if (System.nanoTime() > deadline) throw SocketTimeoutException()
            try { parser.accept(buffer, count) } catch (_: AiFailure) { throw AiFailure(R.string.mcp_the_mcp_server_sent_too_much_data_so) }
        }
        return answer
    }

    private fun matchesResponse(obj: JSONObject, expectId: Int): Boolean =
        (obj.opt("id") as? Number)?.toInt() == expectId && (obj.has("result") || obj.has("error"))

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
    data class Error(val message: KeptText) : McpStatus()

    val label: String get() = when (this) {
        Stopped -> tr(R.string.mcp_stopped)
        Connecting -> tr(R.string.mcp_connecting)
        is Ready -> trCount(R.plurals.mcp_ready_tools, toolCount)
        is Error -> message.text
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
internal class McpManager private constructor(private val app: Application) {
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

    private val sessions = McpSessions(prefs.secrets, current = { server -> servers.any { it.id == server.id && it.url == server.url && it.oauth } }) {
        servers = servers.map { server ->
            server.copy(hasSecret = prefs.hasSecret(server.id, server.oauth)).also { if (server.hasSecret && !it.hasSecret) signInNotes.remove(server.id) } // "Signed in."
        }
    }
    /** The question before the browser opens, and the one while it is open. */
    val prompts = ExtensionPrompts()
    /** The server being signed in to. Only one at a time. */
    var signingIn by mutableStateOf<String?>(null); private set
    /** How the last sign-in of each server ended, and whether that was a failure. */
    val signInNotes = mutableStateMapOf<String, Pair<KeptText, Boolean>>()
    private var signIn: Job? = null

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
        trust: McpTrust,
        oauth: Boolean = false,
        clientIdInput: String = "",
        clientSecretInput: String = "",
        clearClientSecret: Boolean = false
    ): McpServerConfig {
        val cleanName = name.trim().take(80)
        if (cleanName.isEmpty()) throw AiFailure(R.string.mcp_enter_a_name_for_this_server)
        val endpoint = McpEndpoint.parse(urlInput, localHttp)
        val headerName = if (oauth) "" else headerNameInput.trim()
        if (!McpEndpoint.validHeaderName(headerName)) throw AiFailure(R.string.mcp_enter_a_valid_http_header_name)
        val existing = editingId?.let { id -> servers.firstOrNull { it.id == id } }
        val urlChanged = existing != null && existing.url != endpoint.url
        val id = existing?.id ?: UUID.randomUUID().toString()
        val secret = if (oauth) "" else secretInput.trim()
        if (secret.isNotEmpty() && headerName.isEmpty()) throw AiFailure(R.string.mcp_enter_a_header_name_for_this_credential)
        if (secret.length > AiProtocol.MAX_KEY || secret.any { it !in ' '..'~' })
            throw AiFailure(R.string.mcp_this_credential_has_invalid_characters)
        val clientId = if (oauth) clientIdInput.trim() else ""
        val clientSecret = if (oauth) clientSecretInput.trim() else ""
        if (!McpOAuth.validClient(clientId)) throw AiFailure(R.string.mcp_this_client_id_has_invalid_characters)
        if (clientSecret.isNotEmpty() && clientId.isEmpty()) throw AiFailure(R.string.mcp_enter_the_client_id_that_belongs_to_this)
        if (clientSecret.length > AiProtocol.MAX_KEY || clientSecret.any { it !in ' '..'~' }) throw AiFailure(R.string.mcp_this_client_secret_has_invalid_characters)

        cancelSignIn(id)
        signInNotes.remove(id)
        // A sign-in belongs to one address and one client.
        if (!oauth || urlChanged) sessions.forget(id)
        else if (clientSecret.isNotEmpty() || clearClientSecret || existing?.clientId != clientId) {
            sessions.forgetClient(id)
            if (clearClientSecret || clientId.isEmpty()) prefs.secrets.remove(McpSessions.clientKey(id))
        }
        if (clientSecret.isNotEmpty()) prefs.secrets.write(McpSessions.clientKey(id), endpoint.url, clientSecret)
        when {
            secret.isNotEmpty() -> prefs.secrets.write(id, endpoint.url, secret)
            clearSecret || urlChanged || headerName.isEmpty() -> {
                // Never lend an existing secret to a changed endpoint URL or dropped header.
                prefs.secrets.remove(id)
            }
        }
        val taken = servers.filter { it.id != id }.map { it.slug }.toSet()
        val slug = if (existing != null && existing.name == cleanName) existing.slug else McpSlug.make(cleanName, taken)
        val saved = McpServerConfig(id, cleanName, slug, endpoint.url, endpoint.local, headerName, prefs.hasSecret(id, oauth), serverEnabled, trust, oauth, clientId)
        val updated = (if (existing == null) servers + saved else servers.map { if (it.id == id) saved else it }).map { it.copy(hasSecret = prefs.hasSecret(it.id, it.oauth)) }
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
        cancelSignIn(id)
        signInNotes.remove(id)
        dropServer(id)
        prefs.secrets.remove(id)
        sessions.forget(id)
        val updated = servers.filterNot { it.id == id }
        servers = updated
        prefs.saveServers(updated)
    }

    fun signOutServer(id: String) {
        dropServer(id)
        prefs.secrets.remove(id)
        sessions.signOut(id)
    }

    fun hasClientSecret(id: String) = prefs.secrets.has(McpSessions.clientKey(id))

    /** Signs in to a saved server in the browser. It goes on while the screen rotates, and [returnTo] shows again afterwards. */
    fun signIn(id: String, returnTo: Class<out Activity>) {
        val server = servers.firstOrNull { it.id == id && it.oauth } ?: return
        if (signingIn != null) { signInNotes[id] = KeptText(R.string.mcp_another_sign_in_is_still_open_finish_or) to true; return }
        signingIn = id
        signInNotes.remove(id)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                sessions.signIn(server) { page -> openSignIn(server, page, returnTo) }
                dropServer(id)
                servers = servers.map { it.copy(hasSecret = prefs.hasSecret(it.id, it.oauth)) }
                signInNotes[id] = KeptText(R.string.mcp_signed_in_2) to false
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (failure: Exception) {
                signInNotes[id] = aiProblem(failure) to true
            } finally { if (signIn === coroutineContext[Job]) signingIn = null }
        }
        signIn = job
        job.start()
    }

    private suspend fun openSignIn(server: McpServerConfig, page: McpSignInPage, returnTo: Class<out Activity>): String = try {
        val host = McpEndpoint(server.url).host
        val request = ExtensionSignInRequest.parse(page.url, McpOAuth.SCHEME, server.localHttp)
        ExtensionSignIn.authorize(prompts, server.name, request, SIGN_IN_MILLIS, returnTo,
            if (page.tokenHost == request.host) KeptText(R.string.mcp_asks_you_to_sign_in_there_it_then_gets_the, host)
            else KeptText(R.string.mcp_asks_you_to_sign_in_there_it_then_gets_the_2, host, page.tokenHost)) { ExtensionSignIn.openBrowser(app, it) }
    } catch (cancel: CancellationException) { throw cancel }
    catch (failure: SignInFailure) { throw AiFailure(when (failure.reason) {
        SignInFailure.Reason.CANCELLED -> KeptText(R.string.mcp_sign_in_was_cancelled); SignInFailure.Reason.TIMED_OUT -> KeptText(R.string.mcp_sign_in_timed_out_try_again)
        SignInFailure.Reason.ALREADY_OPEN -> KeptText(R.string.mcp_another_sign_in_is_already_open); SignInFailure.Reason.NO_BROWSER -> KeptText(R.string.mcp_install_a_web_browser_to_sign_in)
    }) }
    // The other rules that a page has to meet were checked while it was put together.
    catch (_: IllegalArgumentException) { throw AiFailure(R.string.mcp_this_sign_in_address_is_too_long) }

    /** Ends the sign-in for server [id], or any. */
    fun cancelSignIn(id: String? = signingIn) {
        if (id == null || signingIn != id) return
        signIn?.cancel()
        signIn = null
        signingIn = null
    }

    /** Runs a real MCP handshake + tools/list without enabling the server globally. */
    suspend fun testConnection(
        existingId: String?,
        urlInput: String,
        localHttp: Boolean,
        headerNameInput: String,
        secretInput: String,
        clearSecret: Boolean,
        oauth: Boolean = false
    ): Int {
        if (oauth) servers.first { it.id == existingId }.let { server ->
            return client(server, null).listTools(server).size.also { count -> if (servers.any { it.id == server.id && it.url == server.url }) statuses[server.id] = McpStatus.Ready(count) }
        }
        val endpoint = McpEndpoint.parse(urlInput, localHttp)
        val headerName = headerNameInput.trim()
        if (!McpEndpoint.validHeaderName(headerName)) throw AiFailure(R.string.mcp_enter_a_valid_http_header_name)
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
    suspend fun toolsForTurn(onlySlug: String?): Pair<List<McpTool>, List<KeptText>> {
        if (!enabled || !aiActive) return emptyList<McpTool>() to emptyList()
        val eligible = servers.filter { it.enabled && it.trust != McpTrust.NEVER && (onlySlug == null || it.slug == onlySlug) }
        val usedNames = mutableSetOf<String>()
        val tools = mutableListOf<McpTool>()
        val notes = mutableListOf<KeptText>()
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
                notes += KeptText(R.string.mcp_server_problem, server.name, reason)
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
        if (!enabled || !aiActive) return McpToolResult.failed("", KeptText(R.string.mcp_mcp_is_turned_off))
        val server = servers.firstOrNull { it.id == tool.serverId && it.enabled }
            ?: return McpToolResult.failed("", KeptText(R.string.mcp_is_turned_off_or_removed, tool.serverName))
        if (server.trust == McpTrust.NEVER) return McpToolResult.failed("", KeptText(R.string.mcp_is_blocked_in_ai_settings, server.name))

        val arguments = try { McpProtocol.arguments(argumentsJson) } catch (failure: AiFailure) { return McpToolResult.failed("", failure.said) }
        val allowed = permit(chatId, server, tool.name, McpProtocol.preview(arguments))
        if (!allowed) return McpToolResult.failed("", KeptText(R.string.mcp_the_user_declined_to_run_on, tool.name, server.name))

        // Re-check after the approval dialog closes in case settings changed mid-prompt.
        if (!enabled || !aiActive) return McpToolResult.failed("", KeptText(R.string.mcp_mcp_was_turned_off))
        val current = servers.firstOrNull { it.id == server.id && it.enabled && it.trust != McpTrust.NEVER }
            ?: return McpToolResult.failed("", KeptText(R.string.mcp_is_no_longer_allowed, server.name))

        return try {
            val client = getOrCreateClient(current)
            val result = client.callTool(tool.name, arguments.toString(), maxBytes)
            // What a server returns after the user turned it off or changed it goes no further.
            if (clients[current.id] === client) result else McpToolResult.failed("", KeptText(R.string.mcp_was_changed_or_turned_off_while_ran, server.name, tool.name))
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (failure: Exception) {
            val reason = aiProblem(failure)
            if (unchanged(current)) {
                statuses[current.id] = McpStatus.Error(reason)
                clients.remove(current.id)
                catalogs.remove(current.id)
            }
            McpToolResult.failed("", KeptText(R.string.mcp_tool_failed, reason))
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
        val secret = if (server.hasSecret && server.headerName.isNotEmpty())
            withContext(Dispatchers.IO) { prefs.secrets.read(server.id, server.url) }
        else null
        if (!unchanged(server)) throw AiFailure(R.string.mcp_was_changed_or_turned_off, server.name)
        return client(server, secret).also { clients[server.id] = it }
    }
    private fun client(server: McpServerConfig, secret: String?) =
        McpHttpClient(McpEndpoint.parse(server.url, server.localHttp), server.headerName, secret, bearer = if (server.oauth) sessions.bearer(server) else null)

    /** Whether [server] can still be contacted the way it was when a request for it started. */
    private fun unchanged(server: McpServerConfig) = enabled && aiActive && servers.any {
        // A sign-in that has just ended is the reason for a failure, not a change that makes it out of date.
        it.copy(trust = server.trust, hasSecret = if (server.oauth) server.hasSecret else it.hasSecret) == server
    }

    private fun dropServer(id: String) {
        clients.remove(id)
        catalogs.remove(id)
        statuses[id] = McpStatus.Stopped
        chatAllowed.values.forEach { it.remove(id) }
        pendingApproval?.let { if (it.serverId == id) it.answer.complete(McpApprovalChoice.DENY) }
    }

    private fun dropAllSessions() {
        cancelSignIn()
        clients.clear()
        catalogs.clear()
        chatAllowed.clear()
        servers.forEach { statuses[it.id] = McpStatus.Stopped }
        pendingApproval?.answer?.complete(McpApprovalChoice.DENY)
    }

    companion object {
        private const val SIGN_IN_MILLIS = 5 * 60_000L
        private var instance: McpManager? = null
        @Synchronized fun get(app: Application): McpManager = instance ?: McpManager(app).also { instance = it }
    }
}
