package dev.tinycast.android

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.net.InetSocketAddress
import java.net.URI
import java.net.URLDecoder
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/** Browser sign-in for MCP servers against mock servers on this computer. Nothing outside it is contacted. */
class McpOAuthTest {
    @get:Rule val english = EnglishText()
    private val remote = McpEndpoint.parse("https://mcp.example.com/team/mcp", false)
    private val metadata = """{"issuer":"https://auth.example.com","authorization_endpoint":"https://auth.example.com/authorize","token_endpoint":"https://token.example.net/token","code_challenge_methods_supported":["S256"]}"""
    private fun auth(text: String = metadata, issuer: String = "https://auth.example.com") = McpOAuth.parseServer(JSONObject(text), issuer, remote)
    private fun refused(work: () -> Unit): String = assertThrows(AiFailure::class.java) { work() }.message!!
    private suspend fun failure(work: suspend () -> Unit): String = try { work(); throw AssertionError("Expected a failure") } catch (failure: AiFailure) { failure.message!! }

    // Rules

    @Test fun metadataCannotNameAnAddressThatIsNotAPublicHttpsHost() {
        assertEquals("auth.example.com", McpOAuth.address("https://auth.example.com/x", remote).host)
        for (bad in listOf(null, "", "nonsense", "https://", "https://user:pass@auth.example.com", "https://auth.example.com/#x", "https://auth.example.com:0/", "https://a.example/" + "x".repeat(3000),
            "http://auth.example.com/", "http://127.0.0.1/", "file:///data/data/x", "intent://auth.example.com", "javascript:alert(1)",
            "https://127.0.0.1/", "https://localhost/", "https://localhost./", "https://x.localhost/", "https://192.168.1.1/", "https://169.254.169.254/latest", "https://2130706433/", "https://127.1/", "https://10.0.0.0x7f/",
            "https://[::1]/", "https://[::ffff:10.0.0.1]/", "https://router/", "https://printer.local/", "https://nas.home.arpa/", "https://db.internal/"))
            assertThrows("$bad", AiFailure::class.java) { McpOAuth.address(bad, remote) }
        // A server that is itself on a private network may sign in there, but still not without encryption.
        val office = McpEndpoint.parse("https://mcp.corp.internal/mcp", false)
        assertEquals("sso.corp.internal", McpOAuth.address("https://sso.corp.internal/", office).host)
        assertThrows(AiFailure::class.java) { McpOAuth.address("http://127.0.0.1:9/", office) }
        assertEquals("127.0.0.1", McpOAuth.address("http://127.0.0.1:9/", McpEndpoint.parse("http://127.0.0.1:8/mcp", true)).host)
        assertThrows(AiFailure::class.java) { McpOAuth.address("http://auth.example.com/", McpEndpoint.parse("http://127.0.0.1:8/mcp", true)) }
    }

    @Test fun metadataIsLookedForOnlyWhereTheSpecificationsPutIt() {
        val base = "https://mcp.example.com/.well-known/oauth-protected-resource"
        assertEquals(listOf("$base/team/mcp", base), McpOAuth.resourceMetadataUrls(remote, emptyMap()))
        assertEquals(listOf("$base/x"), McpOAuth.resourceMetadataUrls(remote, mapOf("resource_metadata" to "$base/x")))
        for (other in listOf("https://evil.example.net/x", "https://mcp.example.com:8443/x", "https://sub.mcp.example.com/x"))
            assertTrue(refused { McpOAuth.resourceMetadataUrls(remote, mapOf("resource_metadata" to other)) }.contains("another host"))
        for (issuer in listOf("https://a.example.com/tenant", "https://a.example.com/tenant/")) assertEquals(listOf("https://a.example.com/.well-known/oauth-authorization-server/tenant",
            "https://a.example.com/.well-known/openid-configuration/tenant", "https://a.example.com/tenant/.well-known/openid-configuration"), McpOAuth.serverMetadataUrls(issuer, remote))
        assertEquals(2, McpOAuth.serverMetadataUrls("https://a.example.com", remote).size)
        assertThrows(AiFailure::class.java) { McpOAuth.serverMetadataUrls("https://a.example.com/?x=1", remote) }
        assertEquals("https://mcp.example.com", McpOAuth.resource(McpEndpoint.parse("https://MCP.example.com/", false)))
        assertEquals("https://mcp.example.com/team/mcp", McpOAuth.resource(remote))
    }

    @Test fun challengesAreReadWholeOrNotAtAll() {
        val parsed = McpOAuth.challenge("""Basic realm="a, Bearer scope=x", Bearer resource_metadata="https://e.example/m?a=1,b=2", scope="read \"write\"", error=invalid_token""")
        assertEquals(mapOf("resource_metadata" to "https://e.example/m?a=1,b=2", "scope" to "read \"write\"", "error" to "invalid_token"), parsed)
        assertEquals(mapOf("scope" to "a"), McpOAuth.challenge("bearer SCOPE=a, Basic realm=b, scope=c"))
        for (bad in listOf(null, "", "Basic realm=x", "Bearer", """Bearer scope="a", scope="b"""", """Bearer scope="open""", "Bearer scope=" + "a".repeat(20_000))) assertEquals("$bad", emptyMap<String, String>(), McpOAuth.challenge(bad))
        McpOAuth.challenge("Bearer scope=\"" + "\\a".repeat(8000) + "\"") // Must not overflow the stack.
    }

    @Test fun aResourceDescribesOnlyItsOwnServer() {
        fun parse(resource: String) = McpOAuth.parseResource(JSONObject().put("resource", resource).put("authorization_servers", JSONArray().put("https://auth.example.com")), remote)
        for (good in listOf("https://mcp.example.com", "https://mcp.example.com/", "https://mcp.example.com/team", "https://mcp.example.com/team/mcp")) assertEquals("https://auth.example.com", parse(good).issuer)
        for (bad in listOf("https://other.example.com/team/mcp", "https://mcp.example.com/tea", "https://mcp.example.com/team/mcp/x", "https://mcp.example.com/other", "https://mcp.example.com:444/team/mcp", "https://mcp.example.com/team?x=1"))
            assertTrue(bad, refused { parse(bad) }.contains("another server"))
        for (bad in listOf("""{"resource":"https://mcp.example.com"}""", """{"resource":"https://mcp.example.com","authorization_servers":[]}""", """{"resource":7,"authorization_servers":["https://a.example.com"]}""", "{}"))
            assertThrows(bad, AiFailure::class.java) { McpOAuth.parseResource(JSONObject(bad), remote) }
    }

    @Test fun anAuthorizationServerMustBeTheOneNamedAndShowItsOwnPage() {
        assertEquals("https://auth.example.com", auth(issuer = "https://auth.example.com/").issuer)
        assertTrue(refused { auth(issuer = "https://auth.example.com/tenant") }.contains("another service"))
        assertTrue(refused { auth(issuer = "https://evil.example.com") }.contains("another service"))
        for (methods in listOf("[\"plain\"]", "[]", "null")) assertTrue(refused { auth(metadata.replace("[\"S256\"]", methods)) }.contains("PKCE"))
        // The page of a trusted site, with the code going to the attacker.
        assertTrue(refused { auth(metadata.replace("https://auth.example.com/authorize", "https://accounts.bank.example/authorize")) }.contains("accounts.bank.example, which doesn't belong to it"))
        assertThrows(AiFailure::class.java) { auth(metadata.replace("https://auth.example.com/authorize", "https://notauth.example.com/authorize")) }
        auth(metadata.replace("https://auth.example.com/authorize", "https://login.auth.example.com/authorize"))
        assertThrows(AiFailure::class.java) { auth(metadata.replace("https://token.example.net", "https://192.168.0.1")) }
        assertThrows(AiFailure::class.java) { auth(metadata.replace("https://token.example.net", "http://token.example.net")) }
        assertThrows(AiFailure::class.java) { auth(metadata.dropLast(1) + ""","registration_endpoint":"https://localhost/register"}""") }
    }

    @Test fun theAuthorizationAddressCarriesOurValuesOnly() {
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", McpOAuth.codeChallenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"))
        val hostile = auth(metadata.replace("/authorize", "/authorize?tenant=a%2Bb&client_id=spoofed&st%61te=known&redirect_uri=https://evil.example&scope=admin"))
        val url = McpOAuth.authorizeUrl(hostile, McpOAuth.typedClient("my+client", null, "https://mcp.example.com/team/mcp", hostile), "challenge", "state-1", "read write")
        assertEquals("https://auth.example.com/authorize?tenant=a%2Bb&response_type=code&client_id=my%2Bclient&redirect_uri=dev.tinycast.android%3A%2Foauth&code_challenge=challenge&code_challenge_method=S256&state=state-1&resource=https%3A%2F%2Fmcp.example.com%2Fteam%2Fmcp&scope=read%20write", url)
    }

    @Test fun onlyAnExactAnswerFromTheRightServiceGivesACode() {
        val strict = auth().copy(sendsIssuer = true); val iss = "&iss=https%3A%2F%2Fauth.example.com"
        assertEquals("a+b", McpOAuth.callback("${McpOAuth.REDIRECT}?code=a%2Bb&state=s$iss", "s", strict))
        assertEquals("a", McpOAuth.callback("${McpOAuth.REDIRECT}?code=a&state=s#", "s", auth()))
        for (bad in listOf("${McpOAuth.REDIRECT}?code=a&state=s", "${McpOAuth.REDIRECT}?code=a&state=wrong$iss", "${McpOAuth.REDIRECT}?code=a$iss", "${McpOAuth.REDIRECT}?code=a&state=s&state=s$iss",
            "${McpOAuth.REDIRECT}?code=a&state=s&iss=https%3A%2F%2Fevil.example.com", "${McpOAuth.REDIRECT}?code=a&state=s&iss=https%3A%2F%2Fauth.example.com%2F", "${McpOAuth.REDIRECT}?state=s$iss", "${McpOAuth.REDIRECT}?code=&state=s$iss",
            "${McpOAuth.REDIRECT}?code=%zz&state=s$iss", "${McpOAuth.REDIRECT}/x?code=a&state=s$iss", "raycast://oauth?code=a&state=s$iss", "https://auth.example.com/oauth?code=a&state=s$iss"))
            assertTrue(bad, refused { McpOAuth.callback(bad, "s", strict) }.contains("couldn't be verified"))
        assertTrue("An issuer is checked even if none was promised", refused { McpOAuth.callback("${McpOAuth.REDIRECT}?code=a&state=s&iss=https%3A%2F%2Fevil.example.com", "s", auth()) }.contains("verified"))
        assertEquals("Sign-in was declined.", refused { McpOAuth.callback("${McpOAuth.REDIRECT}?error=access_denied&error_description=Call+0800&state=s", "s", auth()) })
        assertEquals("The sign-in page reported a problem (invalid_scope). Try again.", refused { McpOAuth.callback("${McpOAuth.REDIRECT}?error=invalid_scope&state=s", "s", auth()) })
        assertEquals("The sign-in page reported a problem. Try again.", refused { McpOAuth.callback("${McpOAuth.REDIRECT}?error=Call+0800+now&state=s", "s", auth()) })
    }

    @Test fun clientsScopesAndTokensFollowTheMetadata() {
        assertEquals("client_secret_basic", McpOAuth.typedClient("a", "s", "r", auth()).method)
        val post = McpOAuth.typedClient("a", "s&", "r", auth().copy(methods = listOf("none", "client_secret_post")))
        assertEquals("code=c&client_id=a&resource=r&client_secret=s%26" to null, McpOAuth.tokenRequest(post, mapOf("code" to "c")))
        assertEquals("Basic " + Base64.getEncoder().encodeToString("a%3Ab:s%2F".toByteArray()), McpOAuth.tokenRequest(McpOAuth.typedClient("a:b", "s/", "r", auth()), emptyMap()).second)
        assertThrows(AiFailure::class.java) { McpOAuth.typedClient("a", "s", "r", auth().copy(methods = listOf("none"))) }
        for (bad in listOf("{}", """{"client_id":""}""", """{"client_id":"a\nb"}""", """{"client_id":"a","token_endpoint_auth_method":"private_key_jwt"}""", """{"client_id":"a","redirect_uris":["https://evil.example"]}"""))
            assertThrows(bad, AiFailure::class.java) { McpOAuth.parseRegistration(JSONObject(bad), "r", auth()) }

        val info = McpResourceInfo("i", listOf("read", "write"))
        assertEquals("a b", McpOAuth.scope(mapOf("scope" to "a b"), info, auth()))
        assertEquals("read write offline_access", McpOAuth.scope(emptyMap(), info, auth().copy(offline = true)))
        assertNull(McpOAuth.scope(emptyMap(), McpResourceInfo("i", null), auth()))

        fun token(text: String, previous: McpToken? = null) = McpOAuth.parseToken(JSONObject(text), previous, 1000)
        val hour = token("""{"access_token":"a","token_type":"bearer","refresh_token":"r","expires_in":3600}""")
        assertEquals(McpToken("a", "r", 3_601_000), hour); assertEquals(hour, McpToken.decode(hour.encode()))
        assertFalse(hour.due(3_540_999)); assertTrue(hour.due(3_541_000))
        assertEquals(McpToken("b", "r", null), token("""{"access_token":"b","token_type":"Bearer"}""", hour))
        assertEquals("r2", token("""{"access_token":"b","token_type":"Bearer","refresh_token":"r2"}""", hour).refresh)
        for (bad in listOf("""{"access_token":"a"}""", """{"access_token":"a","token_type":"MAC"}""", """{"access_token":"a\r\nX: y","token_type":"Bearer"}""", """{"access_token":"","token_type":"Bearer"}""",
            """{"access_token":"a","token_type":"Bearer","expires_in":-1}""", """{"access_token":"${"a".repeat(20_000)}","token_type":"Bearer"}"""))
            assertThrows(bad, AiFailure::class.java) { token(bad) }
    }

    // Whole sign-ins

    private class Memory : McpSecrets {
        val values = mutableMapOf<String, Pair<String, String>>()
        override fun write(serverId: String, url: String, secret: String) { values[serverId] = url to secret }
        // As with the Keystore, a value for another address can't be read.
        override fun read(serverId: String, url: String) = values[serverId]?.let { if (it.first == url) it.second else throw AiFailure(KeptText.raw("unreadable")) }
        override fun remove(serverId: String) { values.remove(serverId) }
    }

    private class Seen(val path: String, val headers: Map<String, String>, val body: String) {
        val form get() = body.split('&').associate { URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
    }
    /** An MCP server and its authorization server at one address. [answers] replaces the reply for a path. */
    private inner class Mock : AutoCloseable {
        private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        private val pool = Executors.newCachedThreadPool()
        val base = "http://127.0.0.1:${server.address.port}"
        val seen = CopyOnWriteArrayList<Seen>()
        val answers = mutableMapOf<String, (HttpExchange) -> Unit>()
        @Volatile var valid = "none"; @Volatile var refresh = ""; @Volatile var issued = 0; @Volatile var lifetime = 3600
        init {
            server.executor = pool
            server.createContext("/") { ex ->
                val path = ex.requestURI.path
                seen += Seen(path, ex.requestHeaders.entries.associate { it.key.lowercase() to it.value.first() }, String(ex.requestBody.readBytes()))
                runCatching { (answers[path] ?: ::answer)(ex) }; ex.close()
            }
            server.start()
        }
        private fun answer(ex: HttpExchange) = when (ex.requestURI.path) {
            "/mcp" -> if (ex.requestHeaders.getFirst("Authorization") != "Bearer $valid") { ex.responseHeaders.add("WWW-Authenticate", "Bearer scope=\"read\""); ex.reply(401, "{}") } else mcp(ex, JSONObject(seen.last { it.path == "/mcp" }.body))
            "/.well-known/oauth-protected-resource/mcp" -> ex.reply(200, """{"resource":"$base/mcp","authorization_servers":["$base/as"],"scopes_supported":["all"]}""")
            "/.well-known/oauth-authorization-server/as" -> ex.reply(200, details())
            "/register" -> ex.reply(201, """{"client_id":"registered-${seen.count { it.path == "/register" }}"}""")
            "/token" -> { valid = "access-${++issued}"; refresh = "refresh-$issued"; ex.reply(200, """{"access_token":"$valid","refresh_token":"$refresh","token_type":"Bearer","expires_in":$lifetime}""") }
            else -> ex.reply(404, "")
        }
        fun details(issuer: String = "$base/as", register: Boolean = true) = JSONObject().put("issuer", issuer).put("authorization_endpoint", "$base/authorize").put("token_endpoint", "$base/token")
            .put("code_challenge_methods_supported", JSONArray().put("S256")).apply { if (register) put("registration_endpoint", "$base/register") }.toString()
        private fun mcp(ex: HttpExchange, rpc: JSONObject) = when (rpc.getString("method")) {
            "initialize" -> ex.reply(200, """{"jsonrpc":"2.0","id":${rpc.get("id")},"result":{"protocolVersion":"2025-11-25"}}""")
            "tools/list" -> ex.reply(200, """{"jsonrpc":"2.0","id":${rpc.get("id")},"result":{"tools":[{"name":"lookup"}]}}""")
            else -> ex.reply(202, "")
        }
        val config get() = McpServerConfig("s1", "Docs", "docs", "$base/mcp", localHttp = true, oauth = true)
        override fun close() { server.stop(0); pool.shutdownNow() }
    }
    private fun HttpExchange.reply(status: Int, text: String) { val bytes = text.toByteArray(); sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong()); if (bytes.isNotEmpty()) responseBody.write(bytes) }
    private val mocks = mutableListOf<Mock>()
    private fun mock() = Mock().also { mocks += it }
    @After fun closeMocks() = mocks.forEach(Mock::close)

    private fun query(url: String) = URI(url).rawQuery.split('&').associate { URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
    private val approve: suspend (McpSignInPage) -> String = { "${McpOAuth.REDIRECT}?code=one-time&state=${query(it.url)["state"]}" }
    private fun client(mock: Mock, sessions: McpSessions, config: McpServerConfig = mock.config) = McpHttpClient(McpEndpoint.parse(config.url, true), bearer = sessions.bearer(config))

    @Test fun aSignInRegistersBindsTheResourceAndReachesTheServer() = runBlocking {
        val mock = mock(); val secrets = Memory(); val sessions = McpSessions(secrets); var page: McpSignInPage? = null
        sessions.signIn(mock.config) { page = it; approve(it) }
        val asked = query(page!!.url)
        assertTrue(page!!.url.startsWith("${mock.base}/authorize?")); assertEquals("127.0.0.1", page!!.tokenHost)
        assertEquals(listOf("registered-1", McpOAuth.REDIRECT, "S256", "${mock.base}/mcp", "read"), listOf("client_id", "redirect_uri", "code_challenge_method", "resource", "scope").map(asked::get))
        val sent = mock.seen.single { it.path == "/token" }.form
        assertEquals(listOf("authorization_code", "one-time", "registered-1", McpOAuth.REDIRECT, "${mock.base}/mcp"), listOf("grant_type", "code", "client_id", "redirect_uri", "resource").map(sent::get))
        assertEquals(asked["code_challenge"], McpOAuth.codeChallenge(sent["code_verifier"]!!)); assertTrue(sent["code_verifier"]!!.length >= 43)
        assertEquals(McpOAuth.REDIRECT, JSONObject(mock.seen.single { it.path == "/register" }.body).getJSONArray("redirect_uris").getString(0))
        assertTrue("Only the MCP server gets the token", mock.seen.none { "authorization" in it.headers })

        assertEquals(listOf("lookup"), client(mock, sessions).listTools(mock.config).map { it.name })
        // Signing out keeps the registration, so the next sign-in doesn't add another client at the service.
        sessions.signOut("s1")
        val before = mock.seen.size
        assertEquals("Sign in to Docs in AI settings first.", failure { client(mock, sessions).listTools(mock.config) })
        assertEquals("Nothing is contacted without a sign-in", before, mock.seen.size)
        sessions.signIn(mock.config, approve)
        assertEquals(1, mock.seen.count { it.path == "/register" })
    }

    @Test fun hostileAnswersEndTheSignInBeforeAnythingIsKept() = runBlocking {
        val elsewhere = mock()
        suspend fun attempt(expected: String, browser: suspend (McpSignInPage) -> String = approve, prepare: Mock.() -> Unit = {}) {
            val mock = mock().apply(prepare); val secrets = Memory()
            val message = failure { McpSessions(secrets, millis = 600).signIn(mock.config, browser) }
            assertTrue("$message / $expected", message.contains(expected)); assertTrue(secrets.values.isEmpty())
        }
        val never: suspend (McpSignInPage) -> String = { throw AssertionError("The browser must not open") }
        attempt("couldn't be verified", { "${McpOAuth.REDIRECT}?code=one-time&state=wrong" })
        attempt("couldn't be verified", { approve(it) + "&iss=https%3A%2F%2Fevil.example" })
        attempt("Sign-in was declined.", { "${McpOAuth.REDIRECT}?error=access_denied&state=${query(it.url)["state"]}" })
        attempt("on another host", never) { answers["/mcp"] = { it.responseHeaders.add("WWW-Authenticate", "Bearer resource_metadata=\"${elsewhere.base}/x\""); it.reply(401, "") } }
        attempt("for another server", never) { answers["/.well-known/oauth-protected-resource/mcp"] = { it.reply(200, """{"resource":"${elsewhere.base}/mcp","authorization_servers":["$base/as"]}""") } }
        attempt("for another service", never) { answers["/.well-known/oauth-authorization-server/as"] = { it.reply(200, details("${elsewhere.base}/as")) } }
        attempt("without HTTPS", never) { answers["/.well-known/oauth-protected-resource/mcp"] = { it.reply(200, """{"resource":"$base/mcp","authorization_servers":["http://169.254.169.254/latest"]}""") } }
        attempt("too much data", never) { answers["/.well-known/oauth-authorization-server/as"] = { it.reply(200, " ".repeat(300_000) + details()) } }
        attempt("took too long", never) { answers["/.well-known/oauth-authorization-server/as"] = { ex -> ex.sendResponseHeaders(200, 0); repeat(200) { ex.responseBody.write(' '.code); ex.responseBody.flush(); Thread.sleep(20) } } }
        attempt("doesn't offer browser sign-in", never) { answers["/.well-known/oauth-protected-resource/mcp"] = { it.responseHeaders.add("Location", "${elsewhere.base}/x"); it.reply(302, "") } }
        attempt("didn't let Droidcast register", never) { answers["/register"] = { it.reply(400, """{"error":"invalid_redirect_uri"}""") } }
        attempt("enter a client ID", never) { answers["/.well-known/oauth-authorization-server/as"] = { it.reply(200, details(register = false)) } }
        attempt("refused to finish") { answers["/token"] = { it.reply(400, """{"error":"invalid_grant"}""") } }
        attempt("HTTP 307") { answers["/token"] = { it.responseHeaders.add("Location", "${elsewhere.base}/token"); it.reply(307, "") } }
        attempt("didn't return a token") { answers["/token"] = { it.reply(200, """{"access_token":"a","token_type":"DPoP"}""") } }
        assertTrue("No request may follow metadata or a redirect to another host", elsewhere.seen.isEmpty())
    }

    @Test fun aTypedClientIsUsedAndItsSecretStaysWithItsService() = runBlocking {
        val mock = mock(); val secrets = Memory(); val sessions = McpSessions(secrets); val config = mock.config.copy(clientId = "typed")
        secrets.write(McpSessions.clientKey("s1"), config.url, "client-secret")
        sessions.signIn(config, approve)
        assertTrue(mock.seen.none { it.path == "/register" })
        assertEquals("Basic " + Base64.getEncoder().encodeToString("typed:client-secret".toByteArray()), mock.seen.single { it.path == "/token" }.headers["authorization"])
        // The server now names another service.
        mock.answers["/.well-known/oauth-protected-resource/mcp"] = { it.reply(200, """{"resource":"${mock.base}/mcp","authorization_servers":["${mock.base}/other"]}""") }
        mock.answers["/.well-known/oauth-authorization-server/other"] = { it.reply(200, mock.details("${mock.base}/other")) }
        assertTrue(failure { sessions.signIn(config) { throw AssertionError() } }.contains("enter the client secret for that service"))
        assertEquals(1, mock.seen.count { it.path == "/token" })
    }

    @Test fun tokensAreRenewedOnceForEveryoneAndARefusedOneIsRetriedOnce() = runBlocking {
        val mock = mock().apply { lifetime = 30 }; val secrets = Memory(); val sessions = McpSessions(secrets)
        sessions.signIn(mock.config, approve)
        mock.lifetime = 3600
        // The first token is already due.
        List(5) { async { sessions.bearer(mock.config).token(null) } }.awaitAll().forEach { assertEquals("access-2", it) }
        val renewal = mock.seen.filter { it.path == "/token" }.also { assertEquals(2, it.size) }.last().form
        assertEquals(listOf("refresh_token", "refresh-1", "${mock.base}/mcp"), listOf("grant_type", "refresh_token", "resource").map(renewal::get))

        mock.valid = "revoked"
        assertEquals(1, client(mock, sessions).listTools(mock.config).size)
        assertEquals("access-3", McpToken.decode(secrets.values["token:s1"]!!.second)!!.access)

        // A service that is down doesn't end the sign-in. One that refuses the refresh token does.
        mock.valid = "revoked"; mock.answers["/token"] = { it.reply(503, "") }
        assertTrue(failure { client(mock, sessions).listTools(mock.config) }.contains("HTTP 503")); assertTrue("token:s1" in secrets.values)
        mock.answers["/token"] = { it.reply(400, """{"error":"invalid_grant"}""") }
        assertEquals("Sign in to Docs in AI settings first.", failure { client(mock, sessions).listTools(mock.config) }); assertFalse("token:s1" in secrets.values)
    }

    @Test fun aServerThatRefusesEveryTokenIsNotAskedForever() = runBlocking {
        val mock = mock(); val secrets = Memory(); val sessions = McpSessions(secrets)
        sessions.signIn(mock.config, approve)
        mock.answers["/mcp"] = { it.reply(401, "") }
        val before = mock.seen.count { it.path == "/mcp" }
        assertEquals("Sign in to Docs in AI settings first.", failure { client(mock, sessions).listTools(mock.config) })
        assertEquals(before + 2, mock.seen.count { it.path == "/mcp" }); assertEquals(2, mock.issued)
        assertFalse("token:s1" in secrets.values)
    }

    @Test fun aTokenNeverReachesAnotherServer() = runBlocking {
        val mock = mock(); val other = mock(); val secrets = Memory(); val sessions = McpSessions(secrets, current = { it.url == mock.config.url })
        sessions.signIn(mock.config, approve)
        // The same saved server with another address, and a registration made for another server.
        assertTrue(failure { client(other, sessions).listTools(other.config) }.contains("Sign in"))
        assertTrue("A request from before an edit ended the sign-in", "token:s1" in secrets.values)
        secrets.write("registration:s1", mock.config.url, McpRegistration.decode(secrets.values["registration:s1"]!!.second)!!.copy(resource = "${other.base}/mcp").encode())
        assertTrue(failure { client(mock, sessions).listTools(mock.config) }.contains("Sign in"))
        assertTrue(other.seen.isEmpty())
        sessions.signIn(mock.config, approve)
        mock.answers["/mcp"] = { it.responseHeaders.add("Location", "${other.base}/mcp"); it.reply(307, "") }
        assertTrue(failure { client(mock, sessions).listTools(mock.config) }.contains("another host"))
        assertTrue(other.seen.isEmpty())
    }

    @Test fun aSignInThatCantBeReadAnyMoreCountsAsSignedOut() = runBlocking {
        for (lost in listOf("token:s1", "registration:s1")) {
            val mock = mock(); val secrets = Memory(); var told = 0; val sessions = McpSessions(secrets) { told++ }
            sessions.signIn(mock.config, approve)
            secrets.values[lost] = "another key" to ""
            assertEquals("Sign in to Docs in AI settings first.", failure { client(mock, sessions).listTools(mock.config) })
            assertFalse("$lost: Settings would still offer only Sign out", "token:s1" in secrets.values); assertEquals(1, told)
            sessions.signIn(mock.config, approve)
            assertEquals(1, client(mock, sessions).listTools(mock.config).size)
        }
    }

    @Test fun aLostClientSecretIsAskedForInsteadOfLeftOut() = runBlocking {
        val mock = mock(); val secrets = Memory(); val config = mock.config.copy(clientId = "typed")
        secrets.write(McpSessions.clientKey("s1"), "another key", "client-secret")
        assertTrue(failure { McpSessions(secrets).signIn(config) { throw AssertionError("The browser must not open") } }.contains("client secret can't be read"))
        assertTrue(mock.seen.none { it.path == "/token" })
    }

    @Test fun aTokenThatCantBeRenewedLastsUntilTheServerRefusesIt() = runBlocking {
        val mock = mock(); val secrets = Memory(); var clock = 1_000_000L; val sessions = McpSessions(secrets, now = { clock })
        mock.answers["/token"] = { mock.valid = "only"; it.reply(200, """{"access_token":"only","token_type":"Bearer","expires_in":60}""") }
        sessions.signIn(mock.config, approve)
        assertEquals(1, client(mock, sessions).listTools(mock.config).size)
        clock += 86_400_000 // The clock of this device was wrong.
        assertEquals(1, client(mock, sessions).listTools(mock.config).size)
        mock.valid = "revoked"
        assertEquals("Sign in to Docs in AI settings first.", failure { client(mock, sessions).listTools(mock.config) }); assertFalse("token:s1" in secrets.values)
        assertEquals("There was nothing to renew it with", 1, mock.seen.count { it.path == "/token" })
    }

    @Test fun signingOutDuringARenewalWins() = runBlocking {
        val mock = mock().apply { lifetime = 30 }; val secrets = Memory(); val sessions = McpSessions(secrets)
        sessions.signIn(mock.config, approve)
        val release = java.util.concurrent.CountDownLatch(1); val started = CompletableDeferred<Unit>()
        mock.answers["/token"] = { started.complete(Unit); release.await(); it.reply(200, """{"access_token":"late","token_type":"Bearer"}""") }
        val waiting = async { failure { sessions.bearer(mock.config).token(null) } }
        started.await(); sessions.signOut("s1"); release.countDown()
        assertEquals("Sign in to Docs in AI settings first.", waiting.await()); assertFalse("token:s1" in secrets.values)

        // Stopping a reply must not lose a refresh token that the service has already replaced.
        mock.answers.remove("/token"); sessions.signIn(mock.config, approve)
        val slow = java.util.concurrent.CountDownLatch(1); val again = CompletableDeferred<Unit>()
        mock.answers["/token"] = { again.complete(Unit); slow.await(); it.reply(200, """{"access_token":"kept","refresh_token":"next","token_type":"Bearer"}""") }
        val stopped = launch { sessions.bearer(mock.config).token(null) }
        again.await(); stopped.cancel(); slow.countDown(); stopped.join()
        assertEquals(McpToken("kept", "next", null), McpToken.decode(secrets.values["token:s1"]!!.second))
    }

    @Test fun aHeaderServerThatWantsASignInSaysSo() = runBlocking {
        val mock = mock()
        val message = failure { McpHttpClient(McpEndpoint.parse(mock.config.url, true)).listTools(mock.config) }
        assertTrue(message, message.startsWith("Unauthorized (HTTP 401).") || message.contains("choose Browser sign-in"))
    }
}
