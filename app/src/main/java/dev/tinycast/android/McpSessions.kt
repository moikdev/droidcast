package dev.tinycast.android

import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.net.HttpRetryException
import java.net.URI
import java.security.SecureRandom

/** Where secrets are kept. What is written for one address can't be read for another. */
internal interface McpSecrets {
    fun write(serverId: String, url: String, secret: String)
    fun read(serverId: String, url: String): String?
    fun remove(serverId: String)
}

/** The page to open, and the hosts that get something from this sign-in. */
internal class McpSignInPage(val url: String, val tokenHost: String)

/** Gives a connection its token, and hears when the server refused one. */
internal interface McpBearer {
    /** A token that isn't [rejected], renewed if needed. */
    suspend fun token(rejected: String?): String
    /** The server refused even a new token. Returns what to tell the user. */
    fun refused(token: String): AiFailure
}

/**
 * Browser sign-in for MCP servers: finds the sign-in page, registers, exchanges the code, renews and forgets tokens.
 * Call it from one thread. Only network and decryption leave that thread, so each check and the write after it can't be split.
 */
internal class McpSessions(private val secrets: McpSecrets, private val now: () -> Long = System::currentTimeMillis, private val millis: Int = 15_000,
                           /** Whether a server is still saved with this address and browser sign-in. */
                           private val current: (McpServerConfig) -> Boolean = { true }, private val changed: () -> Unit = {}) {
    private val renewing = mutableMapOf<String, Mutex>()

    private fun storedToken(server: McpServerConfig) = secret(tokenKey(server.id), server)?.let(McpToken::decode)
    private fun storedRegistration(server: McpServerConfig) = secret(registrationKey(server.id), server)?.let(McpRegistration::decode)
    // A key this device lost, or a value for another address, means signing in again.
    private fun secret(key: String, server: McpServerConfig): String? = try { secrets.read(key, server.url) } catch (_: AiFailure) { null }
    private fun session(server: McpServerConfig): Pair<McpToken, McpRegistration>? {
        val registration = storedRegistration(server)?.takeIf { it.resource == McpOAuth.resource(McpEndpoint.parse(server.url, server.localHttp)) } ?: return null
        return storedToken(server)?.let { it to registration }
    }

    /** [browser] asks the user, opens the page and returns the address the browser was sent back to. Nothing is kept unless every step works. */
    suspend fun signIn(server: McpServerConfig, browser: suspend (McpSignInPage) -> String) {
        val endpoint = McpEndpoint.parse(server.url, server.localHttp)
        val challenge = McpOAuth.challenge(send(server.url, McpProtocol.initialize(1), readBody = false).challenge)
        val resource = McpOAuth.parseResource(document(McpOAuth.resourceMetadataUrls(endpoint, challenge))
            ?: throw AiFailure("This server doesn't offer browser sign-in. Use a header instead."), endpoint)
        val auth = McpOAuth.parseServer(document(McpOAuth.serverMetadataUrls(resource.issuer, endpoint))
            ?: throw AiFailure("The sign-in service ${URI(resource.issuer).host} didn't describe itself, so Droidcast can't sign in."), resource.issuer, endpoint)
        val registration = register(server, McpOAuth.resource(endpoint), auth)
        val verifier = random(); val state = random()
        val page = McpOAuth.authorizeUrl(auth, registration, McpOAuth.codeChallenge(verifier), state, McpOAuth.scope(challenge, resource, auth))
        val code = McpOAuth.callback(browser(McpSignInPage(page, URI(auth.tokenUrl).host)), state, auth)
        val token = try { exchange(registration, McpOAuth.codeGrant(code, verifier), null) }
            catch (_: Rejected) { throw AiFailure("The sign-in service refused to finish the sign-in. Try again.") }
        secrets.write(registrationKey(server.id), server.url, registration.encode())
        secrets.write(tokenKey(server.id), server.url, token.encode())
    }

    private suspend fun register(server: McpServerConfig, resource: String, auth: McpAuthServer): McpRegistration {
        val stored = storedRegistration(server)
        // Without its secret, a typed client would be sent as one that never had any.
        val secret = if (server.clientId.isEmpty()) null else try { secrets.read(clientKey(server.id), server.url) }
            catch (_: AiFailure) { throw AiFailure("The saved client secret can't be read on this device any more. Edit this server and enter it again.") }
        if (stored != null && stored.resource == resource && stored.issuer == auth.issuer && stored.tokenUrl == auth.tokenUrl &&
            (server.clientId.isEmpty() || stored.clientId == server.clientId && stored.clientSecret == secret)) return stored
        if (server.clientId.isNotEmpty()) {
            // The secret was meant for the service it was first used with.
            if (secret != null && stored != null && stored.issuer != auth.issuer) throw AiFailure("This server now signs in at ${URI(auth.issuer).host}. Edit it and enter the client secret for that service.")
            return McpOAuth.typedClient(server.clientId, secret, resource, auth)
        }
        val url = auth.registerUrl ?: throw McpOAuth.notRegistered()
        val reply = send(url, McpOAuth.registrationRequest())
        return McpOAuth.parseRegistration(reply.json.takeIf { reply.ok }, resource, auth)
    }

    /** The sign-in [server] uses now. Requests for the same server wait for one renewal instead of each starting their own. */
    fun bearer(server: McpServerConfig) = object : McpBearer {
        override suspend fun token(rejected: String?): String = renewing.getOrPut(server.id, ::Mutex).withLock {
            val (token, registration) = withContext(Dispatchers.IO) { session(server) } ?: run {
                // Unless a new sign-in has just finished, what is stored can't be used any more, so it must not look signed in.
                if (current(server) && session(server) == null) signOut(server.id)
                throw required(server)
            }
            // Only the server knows whether a token that can't be renewed has ended. This device's clock may be wrong.
            if (token.access != rejected && (token.refresh == null || !token.due(now()))) return@withLock token.access
            val refresh = token.refresh ?: throw refused(token.access)
            // A service that replaces refresh tokens has already spent this one, so stopping a reply must not lose the new one.
            withContext(NonCancellable) {
                val fresh = try { exchange(registration, McpOAuth.refreshGrant(refresh), token) } catch (_: Rejected) { throw refused(token.access) }
                if (storedToken(server) != token) throw required(server) // Signed out, or changed, in the meantime.
                secrets.write(tokenKey(server.id), server.url, fresh.encode())
                fresh.access
            }
        }
        override fun refused(token: String): AiFailure {
            if (storedToken(server)?.access == token) signOut(server.id)
            return required(server)
        }
    }
    private fun required(server: McpServerConfig) = AiFailure("Sign in to ${server.name} in AI settings first.")

    fun signOut(id: String) { secrets.remove(tokenKey(id)); changed() }
    fun forget(id: String) = listOf(tokenKey(id), registrationKey(id), clientKey(id)).forEach(secrets::remove)
    /** After another client ID or secret, the old registration and its tokens don't fit any more. */
    fun forgetClient(id: String) = listOf(tokenKey(id), registrationKey(id)).forEach(secrets::remove)

    private fun random() = McpOAuth.base64(ByteArray(32).also(SecureRandom()::nextBytes))

    // Network

    /** Only a 400 or 401 rejects a grant (RFC 6749). Anything else may work later, so it doesn't end the sign-in. */
    private class Rejected : Exception()
    private suspend fun exchange(registration: McpRegistration, grant: Map<String, String>, previous: McpToken?): McpToken {
        val (body, authorization) = McpOAuth.tokenRequest(registration, grant)
        val reply = send(registration.tokenUrl, body, "application/x-www-form-urlencoded", authorization)
        if (reply.status == 400 || reply.status == 401) throw Rejected()
        if (!reply.ok) throw AiFailure("The sign-in service ${URI(registration.tokenUrl).host} had a problem (HTTP ${reply.status}). Try again later.")
        return McpOAuth.parseToken(reply.json, previous, now())
    }

    private suspend fun document(urls: List<String>): JSONObject? {
        for (url in urls) send(url).let { reply -> if (reply.ok) reply.json?.let { return it } }
        return null
    }

    private class Reply(val status: Int, val challenge: String?, val json: JSONObject?) { val ok get() = status in 200..299 }

    /** One request without redirects, cookies or stored credentials, limited in size and in total time. */
    private suspend fun send(url: String, body: String? = null, type: String = "application/json", authorization: String? = null, readBody: Boolean = true): Reply {
        val host = URI(url).host
        return withTimeoutOrNull(2L * millis) {
            mcpExchange(url, host, millis, millis) { connection ->
                connection.setRequestProperty("Accept", if (readBody) "application/json" else "application/json, text/event-stream")
                authorization?.let { connection.setRequestProperty("Authorization", it) }
                if (body != null) {
                    connection.requestMethod = "POST"
                    connection.setRequestProperty("Content-Type", type)
                    connection.doOutput = true
                    val bytes = body.toByteArray()
                    // Streamed requests are never repeated by the platform, and a code or refresh token works only once.
                    if (readBody) connection.setFixedLengthStreamingMode(bytes.size)
                    connection.outputStream.use { it.write(bytes) }
                }
                // Some platforms report a 401 this way when the request body was streamed.
                val status = try { connection.responseCode } catch (failure: HttpRetryException) { return@mcpExchange Reply(failure.responseCode(), null, null) }
                val challenge = connection.headerFields.entries.filter { it.key.equals("WWW-Authenticate", true) }.flatMap { it.value }.joinToString(", ")
                Reply(status, challenge, if (readBody && status in 200..299) McpProtocol.json(String(readBounded(connection.inputStream, MAX_BYTES, millis, "The sign-in service"), Charsets.UTF_8)) else null)
            }
        } ?: throw AiFailure("$host took too long to answer. Try again.")
    }

    companion object {
        private const val MAX_BYTES = 256 * 1024
        fun tokenKey(id: String) = "token:$id"
        fun registrationKey(id: String) = "registration:$id"
        fun clientKey(id: String) = "client:$id"
    }
}
