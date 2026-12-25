package dev.tinycast.android

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import dev.tinycast.android.extensions.ExtensionSignIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import kotlin.concurrent.thread

/**
 * Signs in to a mock MCP server through the real forms, over real TLS on localhost. The browser page is captured
 * instead of opened, and its answer comes back from outside the app. No external host is contacted.
 */
@RunWith(AndroidJUnit4::class)
class McpSignInDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val store get() = compose.activity.store
    private val ai get() = store.ai
    private val mcp get() = ai.mcp
    private val prefs get() = context.getSharedPreferences("mcp", Context.MODE_PRIVATE)

    private val opened = CopyOnWriteArrayList<Uri>()
    private val browser = object : Instrumentation.ActivityMonitor() {
        override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
            if (intent.action != Intent.ACTION_VIEW || intent.data?.path != "/authorize") return null
            opened += intent.data!!
            return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
        }
    }
    private val tls = LoopbackTls("mcp-sign-in-fixture")
    @Volatile private var base = "https://localhost:${tls.server.localPort}"
    private val aiServer = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val aiReplies = LinkedBlockingQueue<JSONObject>()
    private val seen = CopyOnWriteArrayList<String>()
    private val issued = mutableMapOf<String, String>() // One-time code to its S256 challenge.
    private var grants = 0
    private val plain = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    @Volatile private var issuer = base

    @Before fun start() {
        clean()
        instrumentation.addMonitor(browser)
        serve(tls.server, ::answer); serve(plain, ::answer)
        serve(aiServer) { _, _, body -> if (asksForATitle(body)) 404 to "{}" else 200 to "data: ${aiReplies.take()}\n\ndata: [DONE]\n\n" }
    }
    @After fun stop() {
        clean()
        instrumentation.removeMonitor(browser); tls.close(); plain.close(); aiServer.close()
    }
    private fun clean() {
        compose.runOnUiThread {
            store.reset(); ai.draft = ""; ai.deleteAll(); mcp.updateEnabled(false)
            mcp.servers.toList().forEach { mcp.removeServer(it.id) }
            runBlocking { ai.remove() }
        }
        compose.waitForIdle()
    }

    private fun serve(server: ServerSocket, reply: (String, List<String>, String) -> Pair<Int, String>) = thread(isDaemon = true) {
        while (!server.isClosed) runCatching { server.accept().let { thread(isDaemon = true) { runCatching { it.use { socket -> exchange(socket, reply) } } } } }
    }
    private fun exchange(socket: Socket, reply: (String, List<String>, String) -> Pair<Int, String>) {
        socket.soTimeout = 10_000
        val input = socket.getInputStream().bufferedReader()
        val head = generateSequence(input::readLine).takeWhile(String::isNotEmpty).toList()
        val length = head.firstOrNull { it.startsWith("Content-Length", true) }?.substringAfter(':')?.trim()?.toInt() ?: 0
        val body = CharArray(length).also { var read = 0; while (read < length) read += input.read(it, read, length - read).also { n -> check(n > 0) } }.concatToString()
        val (status, text) = reply(head.first().split(' ')[1], head, body)
        val bytes = text.toByteArray()
        socket.getOutputStream().run {
            write(("HTTP/1.1 $status Status\r\nContent-Type: ${if (text.startsWith("data:")) "text/event-stream" else if (text.startsWith("<")) "text/html" else "application/json"}\r\nContent-Length: ${bytes.size}\r\n" +
                (if (status == 401) "WWW-Authenticate: Bearer resource_metadata=\"$base/.well-known/oauth-protected-resource/mcp\", scope=\"notes.read\"\r\n" else "") + "Connection: close\r\n\r\n").toByteArray())
            write(bytes); flush()
        }
    }

    private fun answer(path: String, head: List<String>, body: String): Pair<Int, String> {
        seen += "$path\n${head.joinToString("\n")}\n\n$body"
        return when (path.substringBefore('?')) {
            "/authorize" -> 200 to "<!doctype html><meta name=viewport content='width=device-width'><title>Test sign-in</title><body style='font:20px sans-serif;padding:24px'><h1>Test sign-in page</h1><p>Droidcast wants to read your notes.</p>" +
                "<a style='display:inline-block;padding:16px 32px;background:#1a56db;color:#fff' href='${approve(Uri.parse(base + path)).replace("&", "&amp;")}'>Allow</a>"
            "/.well-known/oauth-protected-resource/mcp" -> 200 to JSONObject().put("resource", "$base/mcp").put("authorization_servers", JSONArray().put(base)).toString()
            "/.well-known/oauth-authorization-server" -> 200 to JSONObject().put("issuer", issuer).put("authorization_endpoint", "$base/authorize").put("token_endpoint", "$base/token")
                .put("registration_endpoint", "$base/register").put("code_challenge_methods_supported", JSONArray().put("S256")).toString()
            "/register" -> 201 to JSONObject(body).put("client_id", "fixture-client").toString()
            "/token" -> token(body.split('&').associate { URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8") })
            "/mcp" -> if (head.any { it == "Authorization: Bearer fixture-access-$grants" }) rpc(JSONObject(body)) else 401 to "{}"
            else -> 404 to "{}"
        }
    }
    private fun token(form: Map<String, String>): Pair<Int, String> = synchronized(issued) {
        val valid = when (form["grant_type"]) {
            "authorization_code" -> form["resource"] == "$base/mcp" && form["redirect_uri"] == McpOAuth.REDIRECT && issued.remove(form["code"]).let { it != null &&
                it == Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(form["code_verifier"].orEmpty().toByteArray()), Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP) }
            "refresh_token" -> form["refresh_token"] == "fixture-refresh-$grants"
            else -> false
        }
        if (!valid) return 400 to """{"error":"invalid_grant"}"""
        grants++
        200 to JSONObject().put("access_token", "fixture-access-$grants").put("refresh_token", "fixture-refresh-$grants").put("token_type", "Bearer").put("expires_in", 3600).toString()
    }
    private fun rpc(call: JSONObject): Pair<Int, String> = when (call.getString("method")) {
        "initialize" -> 200 to """{"jsonrpc":"2.0","id":${call["id"]},"result":{"protocolVersion":"2025-11-25","capabilities":{"tools":{}}}}"""
        "tools/list" -> 200 to """{"jsonrpc":"2.0","id":${call["id"]},"result":{"tools":[{"name":"lookup","description":"Look up a note","inputSchema":{"type":"object"}}]}}"""
        "tools/call" -> 200 to """{"jsonrpc":"2.0","id":${call["id"]},"result":{"content":[{"type":"text","text":"private tool result"}]}}"""
        else -> 202 to ""
    }

    /** What the sign-in page does after the person approves: it issues a code bound to the challenge. */
    private fun approve(page: Uri): String {
        assertEquals(listOf("code", "S256", "$base/mcp", McpOAuth.REDIRECT, "fixture-client", "notes.read"),
            listOf("response_type", "code_challenge_method", "resource", "redirect_uri", "client_id", "scope").map(page::getQueryParameter))
        synchronized(issued) { issued["code-${opened.size}"] = page.getQueryParameter("code_challenge")!! }
        return "${McpOAuth.REDIRECT}?code=code-${opened.size}&state=${page.getQueryParameter("state")}"
    }
    /** Follows a redirect from outside the app, as a browser does. */
    private fun follow(redirect: String) {
        // Android 8 never answers -W for an activity that closes at once.
        val wait = if (android.os.Build.VERSION.SDK_INT >= 29) "-W " else ""
        instrumentation.uiAutomation.executeShellCommand("am start $wait-a android.intent.action.VIEW -c android.intent.category.BROWSABLE -d $redirect")
            .let { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).use { stream -> stream.readBytes() } }
        if (wait.isEmpty()) Thread.sleep(1500)
    }

    private fun capture(name: String) {
        val prefix = InstrumentationRegistry.getArguments().getString("mcpCapture") ?: return
        repeat(15) { Thread.sleep(100); compose.waitForIdle() }
        UiDevice.getInstance(instrumentation).takeScreenshot(File(context.getExternalFilesDir("mcp")!!.apply { mkdirs() }, "$prefix-$name.png"))
    }
    private fun waitFor(tag: String) = compose.waitUntil(15_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    private fun shows(tag: String, text: String) = compose.waitUntil(15_000) {
        compose.onAllNodes(hasText(text, substring = true) and (hasTestTag(tag) or hasAnyAncestor(hasTestTag(tag)))).fetchSemanticsNodes().isNotEmpty()
    }
    private fun openCmd(id: String) { compose.runOnUiThread { compose.activity.execute(store.command(id)!!) }; compose.waitForIdle() }
    private fun addServer() {
        compose.onNodeWithTag("mcp-add-server").performScrollTo().performClick()
        compose.onNodeWithTag("mcp-field-name").performScrollTo().performTextReplacement("Notes")
        compose.onNodeWithTag("mcp-field-url").performScrollTo().performTextReplacement("$base/mcp")
        compose.onNodeWithTag("mcp-auth-browser").performScrollTo().performClick()
        compose.waitForIdle()
    }
    private fun page(count: Int): Uri { compose.waitUntil(15_000) { opened.size == count }; return opened.last() }
    private fun confirm(count: Int): Uri { waitFor("extension-prompt-confirm"); compose.onNodeWithTag("extension-prompt-confirm").performClick(); return page(count) }
    private fun signInAgain(count: Int): Uri { waitFor("mcp-signin-notes"); compose.onNodeWithTag("mcp-signin-notes").performScrollTo().performClick(); return confirm(count) }
    private fun configureAi() = compose.runOnUiThread {
        runBlocking { ai.configure(AiProvider.CUSTOM, AiEndpoint.parse(AiFormat.OPENAI, "http://127.0.0.1:${aiServer.localPort}/v1", true), "ai-key-1", AiModel("mock", "mock")) }
    }
    private fun choice(delta: JSONObject) = JSONObject().put("choices", JSONArray().put(JSONObject().put("delta", delta)))

    @Test fun signingInReachesTheServerAndTheChatKeepsWhichToolsRan() {
        configureAi(); compose.runOnUiThread { mcp.updateEnabled(true) }
        openCmd("ai-setup"); addServer()
        capture("editor")
        compose.onNodeWithTag("mcp-editor-signin").performClick()
        shows("extension-prompt", "Sign in to localhost?")
        assertTrue("The browser opened before the host was confirmed", opened.isEmpty())
        capture("prompt")
        val page = confirm(1)
        shows("extension-prompt", "Waiting for localhost")
        capture("waiting")
        follow("${McpOAuth.REDIRECT}?code=forged&state=wrong")
        follow("${McpOAuth.REDIRECT}?code=forged")
        assertTrue("A forged answer ended the sign-in", ExtensionSignIn.waiting)
        assertFalse(seen.any { it.startsWith("/token") })
        val redirect = approve(page)
        follow(redirect)
        shows("mcp-signin-note-notes", "Signed in.")
        waitFor("mcp-signout-notes")
        compose.onNodeWithTag("mcp-server-notes").performScrollTo()
        compose.onNodeWithTag("mcp-test-notes").performScrollTo().performClick()
        shows("mcp-test-note-notes", "Connected · 1 tool")
        capture("signed-in")
        follow(redirect) // Replayed.
        assertEquals(1, seen.count { it.startsWith("/token") })

        // Encrypted, tied to the server and its address, and in no backup.
        val id = mcp.servers.single().id; val token = McpSessions.tokenKey(id)
        assertFalse(prefs.all.toString().contains("fixture-"))
        val secrets = McpSecretStore(prefs)
        assertTrue(secrets.read(token, "$base/mcp")!!.contains("fixture-access-1"))
        listOf({ secrets.read(token, "$base/other") }, {
            prefs.edit().putString("secret:${McpSessions.tokenKey("another")}", prefs.all.entries.first { it.key.endsWith(token) }.value as String).commit()
            secrets.read(McpSessions.tokenKey("another"), "$base/mcp")
        }).forEach { assertNull(runCatching { it() }.getOrNull()) }
        secrets.remove(McpSessions.tokenKey("another"))
        assertFalse(BackupCodec.encode(store.backupSnapshot(), BackupCategory.entries.toSet()).let { it.contains("fixture-") || it.contains(base) })

        // The Keystore key is gone: Settings says so and offers a new sign-in, instead of "Signed in" with only Sign out.
        java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry("droidcast-mcp-key")
        compose.onNodeWithTag("mcp-test-notes").performScrollTo().performClick()
        shows("mcp-status-notes", "Not signed in"); waitFor("mcp-signin-notes")
        shows("mcp-test-note-notes", "Sign in to Notes in AI settings first.")
        follow(approve(signInAgain(2)))
        shows("mcp-signin-note-notes", "Signed in.")

        // The server refuses the token and its renewal while Settings is open. "Signed in." must not stay.
        synchronized(issued) { grants += 10 }
        val tools = java.util.concurrent.atomic.AtomicReference<Pair<List<McpTool>, List<KeptText>>>()
        compose.runOnUiThread { kotlinx.coroutines.MainScope().launch { tools.set(mcp.toolsForTurn(null)) } }
        compose.waitUntil(15_000) { tools.get() != null }
        assertEquals(listOf("Notes: Sign in to Notes in AI settings first."), tools.get().second.map { it.english })
        shows("mcp-status-notes", "Not signed in"); compose.onNodeWithTag("mcp-signin-note-notes").assertDoesNotExist()
        follow(approve(signInAgain(3)))
        shows("mcp-signin-note-notes", "Signed in.")

        // A tool runs with that token, and the chat still shows it after it is read again.
        compose.runOnUiThread { mcp.setServerTrust(id, McpTrust.ALWAYS) }
        openCmd("ai-chat")
        aiReplies += choice(JSONObject().put("tool_calls", JSONArray().put(JSONObject().put("index", 0).put("id", "call_1").put("function", JSONObject().put("name", "notes__lookup").put("arguments", """{"topic":"private argument"}""")))))
        aiReplies += choice(JSONObject().put("content", "Your launch note is ready."))
        compose.onNodeWithTag("ai-input").performTextReplacement("Find my launch note")
        compose.onNodeWithTag("ai-send").performClick()
        shows("ai-answer", "launch note is ready")
        compose.waitUntil(10_000) { !ai.chat.replying }
        assertTrue(seen.last { it.contains("private argument") }.contains("Authorization: Bearer fixture-access-$grants"))
        val chat = ai.chat.id
        compose.runOnUiThread { ai.newChat() }
        compose.waitForIdle()
        compose.onNodeWithTag("mcp-tool-use").assertDoesNotExist()
        val saved = AiChatStore(context).let { store -> try { store.messages(chat) } finally { store.close() } }
        assertEquals(listOf(AiSavedTool("Notes", "lookup", "done")), saved.last().tools)
        assertFalse(saved.toString().contains("private "))
        compose.runOnUiThread { ai.find("") }
        compose.waitUntil(10_000) { ai.chats.orEmpty().any { it.id == chat } }
        compose.runOnUiThread { ai.open(chat) }
        shows("mcp-tool-use", "Notes · lookup"); shows("mcp-tool-use", "Done")
        capture("reopened-chat")

        compose.runOnUiThread { mcp.signOutServer(id) }
        assertFalse(prefs.contains("secret:$token")); assertFalse(mcp.servers.single().hasSecret)
        compose.runOnUiThread { mcp.removeServer(id) }
        assertTrue(prefs.all.keys.toString(), prefs.all.keys.none { it.contains(id) })
    }

    @Test fun declinedCancelledDeniedAndMismatchedSignInsKeepNothing() {
        openCmd("ai-setup"); addServer()
        compose.onNodeWithTag("mcp-editor-signin").performClick()
        waitFor("extension-prompt-dismiss"); compose.onNodeWithTag("extension-prompt-dismiss").performClick()
        shows("mcp-signin-note-notes", "Sign-in was cancelled"); assertTrue(opened.isEmpty())

        signInAgain(1)
        shows("extension-prompt", "Waiting for"); compose.onNodeWithTag("extension-prompt-dismiss").performClick()
        shows("mcp-signin-note-notes", "Sign-in was cancelled"); assertFalse(ExtensionSignIn.waiting)

        val denied = signInAgain(2)
        follow("${McpOAuth.REDIRECT}?error=access_denied&error_description=secret-looking-text&state=${denied.getQueryParameter("state")}")
        waitFor("mcp-signin-notes"); waitFor("mcp-signin-note-notes")
        compose.onNodeWithTag("mcp-signin-note-notes").performScrollTo().assert(hasText("secret-looking-text", substring = true).not())
        capture("denied")

        // An answer that names another service, and one after the wait ended.
        val mixed = signInAgain(3)
        follow(approve(mixed) + "&iss=" + Uri.encode("https://evil.example"))
        waitFor("mcp-signin-notes"); waitFor("mcp-signin-note-notes")
        follow(approve(mixed))

        issuer = "https://evil.example"
        compose.onNodeWithTag("mcp-signin-notes").performScrollTo().performClick()
        compose.waitUntil(15_000) { mcp.signingIn == null }
        waitFor("mcp-signin-note-notes")
        assertEquals("The browser opened for a service that names another issuer", 3, opened.size)
        assertFalse(seen.any { it.startsWith("/token") })
        assertFalse(mcp.servers.single().hasSecret)
        assertTrue(prefs.all.keys.none { it.contains("token:") || it.contains("registration:") })
    }

    /** Needs a browser past its first-run screens, so it runs only when asked for with `-e realBrowser true`. */
    @Test fun aRealBrowserComesBackToDroidcast() {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("realBrowser") == "true")
        instrumentation.removeMonitor(browser)
        base = "http://127.0.0.1:${plain.localPort}"; issuer = base
        openCmd("ai-setup")
        compose.onNodeWithTag("mcp-add-server").performScrollTo().performClick()
        compose.onNodeWithTag("mcp-field-name").performScrollTo().performTextReplacement("Notes")
        compose.onNodeWithTag("mcp-field-url").performScrollTo().performTextReplacement("$base/mcp")
        compose.onNodeWithTag("mcp-local-http").performScrollTo().performClick()
        compose.onNodeWithTag("mcp-auth-browser").performScrollTo().performClick()
        compose.onNodeWithTag("mcp-editor-signin").performClick()
        waitFor("extension-prompt-confirm"); compose.onNodeWithTag("extension-prompt-confirm").performClick()
        val device = UiDevice.getInstance(instrumentation)
        val allow = device.wait(androidx.test.uiautomator.Until.findObject(androidx.test.uiautomator.By.text("Allow")), 30_000)
        capture("browser")
        assertNotNull("The sign-in page didn't open in the browser", allow)
        allow.click()
        shows("mcp-signin-note-notes", "Signed in.")
        assertTrue(device.wait(androidx.test.uiautomator.Until.hasObject(androidx.test.uiautomator.By.pkg(context.packageName)), 5_000))
        capture("browser-returned")
        assertTrue(mcp.servers.single().hasSecret)
    }

    @Test fun aNewAddressSignsOutAndASignInFromSettingsReturnsThere() {
        ActivityScenario.launch<SettingsActivity>(Intent(context, SettingsActivity::class.java).putExtra("page", "ai")).use { settings ->
            waitFor("mcp-add-server"); addServer()
            compose.onNodeWithTag("mcp-editor-signin").performClick()
            val page = confirm(1)
            settings.recreate()
            shows("extension-prompt", "Waiting for localhost")
            follow(approve(page))
            shows("mcp-signin-note-notes", "Signed in.")
            // Another kind of authentication gives up the sign-in, and the form says so.
            compose.onNodeWithTag("mcp-edit-notes").performScrollTo().performClick()
            compose.onNodeWithTag("mcp-signs-out").assertDoesNotExist()
            compose.onNodeWithTag("mcp-auth-header").performScrollTo().performClick()
            compose.onNodeWithTag("mcp-signs-out").performScrollTo().assertTextEquals("Saving this change signs you out.")
            compose.onNodeWithTag("mcp-field-secret").performScrollTo().performTextReplacement("Bearer typed-key")
            compose.onNodeWithTag("mcp-editor-save").performClick()
            compose.onNodeWithTag("mcp-edit-notes").performScrollTo().performClick()
            compose.onNodeWithTag("mcp-auth-browser").performScrollTo().performClick()
            compose.onNodeWithTag("mcp-signs-out").performScrollTo().assertTextEquals("Saving this change deletes the saved header value.")
            compose.onNodeWithTag("mcp-editor-signin").performClick()
            follow(approve(confirm(2)))
            shows("mcp-signin-note-notes", "Signed in.")
            settings.onActivity { assertTrue(it.hasWindowFocus() || it.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) }
            waitFor("mcp-add-server")

            compose.onNodeWithTag("mcp-edit-notes").performScrollTo().performClick()
            compose.onNodeWithTag("mcp-field-url").performScrollTo().performTextReplacement("$base/other")
            compose.onNodeWithTag("mcp-signs-out").performScrollTo().assertExists()
            compose.onNodeWithTag("mcp-editor-save").performClick()
            shows("mcp-status-notes", "Not signed in")
            assertTrue(prefs.all.keys.none { it.contains("token:") || it.contains("registration:") })
            assertFalse(seen.any { it.startsWith("/other") })
        }
    }
}
