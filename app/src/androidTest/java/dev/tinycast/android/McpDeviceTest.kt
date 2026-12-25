package dev.tinycast.android

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.graphics.Rect
import android.view.WindowManager
import android.view.accessibility.AccessibilityWindowInfo
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** Drives real AI chat + Streamable HTTP MCP client against local mock servers. No external host is contacted. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class McpDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val store get() = compose.activity.store
    private val ai get() = store.ai
    private val mcp get() = ai.mcp
    private val mcpSecret = "Bearer mcp-mock-secret-99"
    private val aiServer = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val mcpServer = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val aiRequests = LinkedBlockingQueue<String>()
    private val mcpRequests = LinkedBlockingQueue<String>()
    private val aiReplies = LinkedBlockingQueue<(OutputStream) -> Unit>()
    private val mcpCalls = AtomicInteger(0)
    @Volatile private var beforeList: () -> Unit = {}
    @Volatile private var beforeResult: () -> Unit = {}

    @Before fun start() {
        clean()
        serve(aiServer, aiRequests) { _, _, out -> aiReplies.take()(out) }
        serve(mcpServer, mcpRequests) { _, body, out -> handleMcp(body, out) }
    }

    @After fun stop() {
        clean()
        aiServer.close()
        mcpServer.close()
    }

    private fun clean() {
        compose.runOnUiThread {
            store.reset()
            ai.draft = ""
            ai.deleteAll()
            mcp.updateEnabled(false)
            mcp.updateRounds(McpRounds.R25)
            mcp.servers.toList().forEach { mcp.removeServer(it.id) }
            runBlocking { ai.remove() }
        }
        compose.waitForIdle()
    }

    private fun serve(socketServer: ServerSocket, log: LinkedBlockingQueue<String>, handle: (List<String>, String, OutputStream) -> Unit) {
        thread(isDaemon = true) {
            while (!socketServer.isClosed) runCatching {
                val socket = socketServer.accept()
                thread(isDaemon = true) {
                    runCatching {
                        socket.use {
                            val input = it.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                            val head = generateSequence(input::readLine).takeWhile(String::isNotEmpty).toList()
                            val length = head.firstOrNull { l -> l.startsWith("Content-Length", true) }?.substringAfter(':')?.trim()?.toInt() ?: 0
                            val buf = CharArray(length); var read = 0
                            while (read < length) read += input.read(buf, read, length - read)
                            val body = String(String(buf).toByteArray(Charsets.ISO_8859_1))
                            if (asksForATitle(body)) return@use
                            log += head.joinToString("\n") + "\n\n" + body
                            handle(head, body, it.getOutputStream())
                        }
                    }
                }
            }
        }
    }

    private fun handleMcp(body: String, out: OutputStream) {
        val rpc = JSONObject(body)
        val id = rpc.opt("id")
        when (rpc.optString("method")) {
            "initialize" -> out.replyJson("""{"jsonrpc":"2.0","id":$id,"result":{"protocolVersion":"2025-11-25","capabilities":{"tools":{}}}}""", "Mcp-Session-Id: mock-sess-1\r\n")
            "notifications/initialized" -> { out.write("HTTP/1.1 202 Accepted\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); out.flush() }
            "tools/list" -> { beforeList(); out.replyJson("""{"jsonrpc":"2.0","id":$id,"result":{"tools":[{"name":"lookup","description":"Look up a note","inputSchema":{"type":"object","properties":{"topic":{"type":"string"}}}}]}}""") }
            "tools/call" -> {
                val count = mcpCalls.incrementAndGet(); beforeResult()
                val topic = rpc.optJSONObject("params")?.optJSONObject("arguments")?.optString("topic").orEmpty()
                out.replyJson("""{"jsonrpc":"2.0","id":$id,"result":{"content":[{"type":"text","text":"Result #$count for $topic"}]}}""")
            }
            else -> out.replyJson("""{"jsonrpc":"2.0","id":$id,"error":{"code":-32601,"message":"Unknown method"}}""")
        }
    }

    private fun OutputStream.replyJson(json: String, extraHeaders: String = "") {
        val bytes = json.toByteArray(Charsets.UTF_8)
        write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\n${extraHeaders}Connection: close\r\n\r\n".toByteArray(Charsets.UTF_8))
        write(bytes); flush()
    }

    private fun OutputStream.sseStart() {
        write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n".toByteArray(Charsets.UTF_8)); flush()
    }

    private fun queueToolCall(callId: String = "call_1", topic: String = "launch", args: String = JSONObject().put("topic", topic).toString(), text: String? = null) {
        val delta = JSONObject().put("choices", JSONArray().put(JSONObject().put("delta", JSONObject().put("content", text ?: JSONObject.NULL).put("tool_calls",
            JSONArray().put(JSONObject().put("index", 0).put("id", callId).put("function", JSONObject().put("name", "docs__lookup").put("arguments", args)))))))
        aiReplies += { out ->
            out.sseStart()
            out.write("data: $delta\n\ndata: {\"choices\":[{\"delta\":{},\"finish_reason\":\"tool_calls\"}]}\n\ndata: [DONE]\n\n".toByteArray(Charsets.UTF_8))
            out.flush()
        }
    }

    private fun queueAnswer(text: String) {
        val delta = JSONObject().put("choices", JSONArray().put(JSONObject().put("delta", JSONObject().put("content", text))))
        aiReplies += { out ->
            out.sseStart()
            out.write("data: $delta\n\ndata: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n".toByteArray(Charsets.UTF_8))
            out.flush()
        }
    }

    private fun configureAi() {
        compose.runOnUiThread {
            runBlocking {
                ai.configure(AiProvider.CUSTOM, AiEndpoint.parse(AiFormat.OPENAI, "http://127.0.0.1:${aiServer.localPort}/v1", true), "ai-key-1", AiModel("mock", "mock"))
            }
        }
        compose.waitForIdle()
    }

    /** Lets the keyboard finish moving. The test drives layout, so sleeping alone would leave the screen half updated. */
    private fun settle() = repeat(15) { Thread.sleep(100); compose.waitForIdle() }

    private fun capture(name: String) {
        val prefix = InstrumentationRegistry.getArguments().getString("mcpCapture") ?: return
        settle()
        val dir = context.getExternalFilesDir("mcp")!!.apply { mkdirs() }
        UiDevice.getInstance(instrumentation).takeScreenshot(File(dir, "$prefix-$name.png"))
    }

    private fun openCmd(id: String) {
        compose.runOnUiThread { compose.activity.execute(requireNotNull(store.command(id)) { "$id missing" }) }
        compose.waitForIdle()
    }
    private fun shows(tag: String, text: String) = compose.waitUntil(10_000) {
        compose.onAllNodes(hasText(text, substring = true) and (hasTestTag(tag) or hasAnyAncestor(hasTestTag(tag)))).fetchSemanticsNodes().isNotEmpty()
    }

    @Test fun theKeyboardDoesNotCoverTheButtons() {
        configureAi()
        val automation = instrumentation.uiAutomation
        automation.serviceInfo = automation.serviceInfo.apply { flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS }
        fun keyboardTop() = automation.windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }?.let { Rect().also(it::getBoundsInScreen).top }
        fun assertAboveKeyboard(tag: String) {
            settle()
            val top = keyboardTop()
            assumeTrue("No keyboard appeared", top != null)
            val button = compose.onNodeWithTag(tag).fetchSemanticsNode()
            assertTrue("$tag is behind the keyboard", button.positionOnScreen.y + button.size.height <= top!!)
        }
        openCmd("ai-setup")
        compose.onNodeWithTag("mcp-enabled-toggle").performScrollTo().performClick()
        compose.onNodeWithTag("mcp-add-server").performScrollTo().performClick()
        // The name becomes the server's handle.
        compose.onNodeWithTag("mcp-field-name").assertAutoCorrect("Server name", false)
        assertAboveKeyboard("mcp-editor-save")
        // A password keyboard can have another row, so it grows while it is open.
        compose.onNodeWithTag("mcp-field-secret").performScrollTo().performClick()
        assertAboveKeyboard("mcp-editor-save")
        compose.onNodeWithTag("mcp-auth-browser").performScrollTo().performClick()
        compose.onNodeWithTag("mcp-field-client-id").performScrollTo().performClick()
        assertAboveKeyboard("mcp-editor-signin")
        compose.onNodeWithTag("mcp-auth-header").performScrollTo().performClick()
        // The result must not stay behind the keyboard.
        compose.onNodeWithTag("mcp-editor-test").performClick()
        settle()
        assertNull("The keyboard stayed open", keyboardTop())
        compose.onNodeWithTag("mcp-editor-cancel").performClick()
        openCmd("ai-chat")
        compose.onNodeWithTag("ai-input").performClick()
        assertAboveKeyboard("ai-send")
    }

    @Test fun webSearchWorksBesideTools() {
        configureAi()
        compose.runOnUiThread {
            runBlocking { ai.configure(AiProvider.OPENAI, AiEndpoint.parse(AiFormat.OPENAI, "http://127.0.0.1:${aiServer.localPort}/v1", true), "ai-key-1", AiModel("mock", "mock")) }
            mcp.saveServer(null, "Docs", "http://127.0.0.1:${mcpServer.localPort}/mcp", true, "Authorization", mcpSecret, false, true, McpTrust.ALWAYS)
            mcp.updateEnabled(true)
        }
        openCmd("ai-chat"); compose.onNodeWithTag("ai-search-toggle").performClick()
        val own = """{"type":"reasoning","id":"r","encrypted_content":"kept"},{"type":"function_call","id":"f","call_id":"c1","name":"docs__lookup","arguments":"{\"topic\":\"rain\"}"}"""
        fun search(id: String, query: String) = """{"type":"response.output_item.added","item":{"id":"$id","type":"web_search_call"}}""" to """{"type":"response.output_item.done","item":{"id":"$id","type":"web_search_call","status":"completed","action":{"type":"search","query":"$query"}}}"""
        fun queue(vararg events: String) { aiReplies += { out -> out.sseStart(); events.forEach { out.write("data: $it\n\n".toByteArray()) }; out.flush() } }
        search("a", "first").let { queue(it.first, it.second, """{"type":"response.completed","response":{"output":[$own]}}""") }
        search("b", "second").let { queue(it.first, it.second, """{"type":"response.output_text.delta","delta":"Both https://a.example/1"}""", """{"type":"response.completed","response":{"output":[]}}""") }
        compose.onNodeWithTag("ai-input").performTextReplacement("look"); compose.onNodeWithTag("ai-send").performClick()
        shows("ai-answer", "Both"); compose.waitUntil(10_000) { !ai.chat.replying }
        assertEquals(listOf("first", "second"), ai.chat.messages.last().searches!!.map { it.query }); assertEquals(1, mcpCalls.get()); assertEquals(1, ai.chat.messages.last().toolUses.size)
        aiRequests.take()
        val second = aiRequests.take().also { assertTrue(it.startsWith("POST /v1/responses ")) }.substringAfter("\n\n").let(::JSONObject).getJSONArray("input")
        assertEquals(listOf("reasoning", "function_call", "function_call_output"), (1..3).map { second.getJSONObject(it).get("type") }); assertEquals("Result #1 for rain", second.getJSONObject(3).get("output"))
    }

    @Test fun offByDefaultAndExcludedFromBackups() {
        configureAi()
        openCmd("ai-setup")
        compose.onNodeWithTag("mcp-scope-note").performScrollTo().assertTextContains("stdio", substring = true)
        compose.onNodeWithTag("mcp-enabled-toggle").performScrollTo().assertTextContains("Off.", substring = true)
        capture("settings-off")

        compose.runOnUiThread {
            mcp.saveServer(null, "Docs", "http://127.0.0.1:${mcpServer.localPort}/mcp", true, "Authorization", mcpSecret, false, true, McpTrust.ASK)
            mcp.updateEnabled(true)
        }
        val backup = BackupCodec.encode(store.backupSnapshot(), BackupCategory.entries.toSet())
        assertFalse(backup.contains("mcp-mock-secret"))
        assertFalse(backup.contains("127.0.0.1:${mcpServer.localPort}"))
        assertFalse(context.getSharedPreferences("palette", Context.MODE_PRIVATE).all.toString().contains("mcp-mock-secret"))
    }

    @Test fun setupTestConnectionTrustDialogAndToolRoundTrip() {
        configureAi()
        openCmd("ai-setup")
        compose.onNodeWithTag("mcp-enabled-toggle").performScrollTo().performClick()
        compose.onNodeWithTag("mcp-add-server").performScrollTo().performClick()
        compose.onNodeWithTag("mcp-field-name").performScrollTo().performTextReplacement("Docs")
        compose.onNodeWithTag("mcp-field-url").performScrollTo().performTextReplacement("http://127.0.0.1:${mcpServer.localPort}/mcp")
        compose.onNodeWithTag("mcp-local-http").performScrollTo().performClick()
        compose.onNodeWithTag("mcp-field-secret").performScrollTo().performTextReplacement(mcpSecret)
        compose.onNodeWithTag("mcp-editor-test").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("mcp-editor-note").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("mcp-editor-note").performScrollTo().assertTextContains("Connected · 1 tool", substring = true)
        compose.onNodeWithTag("mcp-editor-save").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("mcp-toggle-docs").performScrollTo().assertContentDescriptionEquals("Use Docs")
        if (InstrumentationRegistry.getArguments().getString("mcpCapture") != null) {
            // A window with a typed credential can't be captured, so this shows the saved server.
            compose.onNodeWithTag("mcp-edit-docs").performScrollTo().performClick()
            compose.onNodeWithTag("mcp-editor-test").performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithTag("mcp-editor-note").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("mcp-editor-note").performScrollTo()
            capture("editor-tested")
            compose.onNodeWithTag("mcp-editor-cancel").performClick()
        }
        compose.onNodeWithTag("mcp-test-docs").performScrollTo().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("mcp-status-docs").fetchSemanticsNodes().isNotEmpty() && mcp.servers.singleOrNull()?.let { mcp.statuses[it.id] is McpStatus.Ready } == true }
        compose.onNodeWithTag("mcp-status-docs").performScrollTo().assertTextContains("Ready · 1 tool", substring = true)
        capture("settings-ready")

        // 1. First tool call prompts: deny refuses only this call and returns content so the model finishes.
        openCmd("ai-chat")
        compose.onNodeWithTag("mcp-disclosure").performScrollTo().assertTextContains("(@docs)", substring = true).assertTextContains("its result is sent to 127.0.0.1", substring = true)
        capture("chat-disclosure")
        queueToolCall("call_1", "deny-check")
        queueAnswer("I could not run that tool because you declined it.")
        compose.onNodeWithTag("ai-input").performTextReplacement("@docs check deny")
        compose.onNodeWithTag("ai-send").performClick()
        compose.waitUntil(10_000) { mcp.pendingApproval != null }
        capture("trust-dialog")
        compose.onNodeWithTag("mcp-trust-deny").performClick()
        compose.waitUntil(10_000) { !ai.chat.replying }
        assertEquals(0, mcpCalls.get())
        shows("ai-answer", "declined")
        compose.onNodeWithTag("mcp-tool-use").assertExists()

        // 2. Second tool call asks again; "Allow this chat" runs the tool with the Keystore-encrypted header.
        queueToolCall("call_2", "launch")
        queueAnswer("Found result for launch.")
        compose.onNodeWithTag("ai-input").performTextReplacement("@docs check launch")
        compose.onNodeWithTag("ai-send").performClick()
        compose.waitUntil(10_000) { mcp.pendingApproval != null }
        allow()
        compose.waitUntil(10_000) { !ai.chat.replying }
        assertEquals(1, mcpCalls.get())
        shows("ai-answer", "Found result for launch.")
        capture("chat-tool-result")

        // Verify the header actually reached the MCP server and raw tool output stayed out of SQLite.
        val seen = generateSequence { mcpRequests.poll() }.toList()
        assertTrue(seen.any { it.contains("Authorization: $mcpSecret") })
        val dbText = AiChatStore(context).messages(ai.chat.id).joinToString("\n") { it.text }
        assertFalse(dbText.contains("Result #1 for launch"))
        assertFalse(dbText.contains(mcpSecret))

        // 3. Disabling MCP stops contacting the server completely.
        compose.runOnUiThread { mcp.updateEnabled(false) }
        val before = mcpCalls.get()
        val prevRequests = mcpRequests.size
        queueAnswer("Answering without tools.")
        compose.onNodeWithTag("ai-input").performTextReplacement("plain question")
        compose.onNodeWithTag("ai-send").performClick()
        compose.waitUntil(10_000) { !ai.chat.replying }
        assertEquals(before, mcpCalls.get())
        assertEquals(prevRequests, mcpRequests.size)
        val lastAiReq = generateSequence { aiRequests.poll() }.last()
        assertFalse(lastAiReq.contains("docs__lookup"))
    }

    private fun addDocs() = compose.runOnUiThread {
        mcp.saveServer(null, "Docs", "http://127.0.0.1:${mcpServer.localPort}/mcp", true, "", "", false, true, McpTrust.ASK); mcp.updateEnabled(true)
    }
    private fun send(text: String) { compose.onNodeWithTag("ai-input").performTextReplacement(text); compose.onNodeWithTag("ai-send").performClick() }

    /** Allowing is possible only once the question has been on screen for a moment. */
    private fun allow() {
        compose.waitUntil(5000) { compose.onAllNodes(hasTestTag("mcp-trust-chat") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("mcp-trust-chat").performClick()
    }

    @Test fun aTapMadeAsTheQuestionAppearsAllowsNothing() {
        configureAi(); addDocs(); openCmd("ai-chat")
        queueToolCall(); queueAnswer("Found it.")
        send("Look it up")
        compose.waitUntil(10_000) { mcp.pendingApproval != null }
        compose.mainClock.autoAdvance = false
        compose.mainClock.advanceTimeByFrame(); compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithTag("mcp-trust-always").assertIsNotEnabled().performClick()
        compose.onNodeWithTag("mcp-trust-chat").assertIsNotEnabled()
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertNotNull(mcp.pendingApproval); assertEquals(McpTrust.ASK, mcp.servers.single().trust)
        allow()
        shows("ai-answer", "Found it.")
        assertEquals(1, mcpCalls.get())
    }

    @Test fun textWrittenBeforeAToolCallStaysInTheReply() {
        configureAi(); addDocs(); openCmd("ai-chat")
        queueToolCall(text = "Paris is sunny."); queueAnswer("London is wet.")
        send("Compare the weather")
        compose.waitUntil(10_000) { mcp.pendingApproval != null }
        allow()
        compose.waitUntil(10_000) { !ai.chat.replying }
        assertEquals("Paris is sunny.\n\nLondon is wet.", ai.chat.messages.last().text)
    }

    @Test fun aResultFromAServerTurnedOffDuringTheCallIsNotPassedOn() {
        configureAi(); addDocs(); openCmd("ai-chat")
        val called = CountDownLatch(1); val release = CountDownLatch(1)
        beforeResult = { called.countDown(); release.await(10, TimeUnit.SECONDS) }
        queueToolCall(); queueAnswer("Done.")
        send("Look it up")
        compose.waitUntil(10_000) { mcp.pendingApproval != null }
        allow()
        assertTrue(called.await(10, TimeUnit.SECONDS))
        compose.runOnUiThread { mcp.setServerEnabled(mcp.servers.single().id, false) }
        release.countDown()
        compose.waitUntil(10_000) { !ai.chat.replying }
        val last = generateSequence { aiRequests.poll() }.last()
        assertFalse(last, last.contains("Result #1")); assertTrue(last, last.contains("turned off while lookup ran"))
        assertEquals(McpStatus.Stopped, mcp.statuses[mcp.servers.single().id])
    }

    @Test fun thePromptShowsEverythingAndCanStopTheReply() {
        configureAi(); addDocs(); openCmd("ai-chat")
        val topic = "a".repeat(5000) + " THE END"
        queueToolCall(topic = topic)
        send("Look it up")
        compose.waitUntil(10_000) { mcp.pendingApproval != null }
        compose.onNodeWithTag("mcp-trust-args").assertTextContains("THE END", substring = true)
        compose.onNodeWithText("cover every tool on @docs", substring = true).assertExists()
        compose.onNodeWithTag("mcp-trust-stop").performClick()
        shows("ai-note", "Stopped.")
        shows("mcp-tool-use", "Stopped")
        compose.runOnUiThread { assertNull(mcp.pendingApproval); assertFalse(ai.chat.messages.last().toolUses.single().running) }
        assertEquals(0, mcpCalls.get())
    }

    @Test fun anApprovalNeverAppliesToAServerChangedMeanwhile() {
        configureAi(); addDocs(); openCmd("ai-chat")
        queueToolCall(); queueAnswer("Not run.")
        send("Look it up")
        compose.waitUntil(10_000) { mcp.pendingApproval != null }
        compose.runOnUiThread { mcp.saveServer(mcp.servers.single().id, "Other", "http://127.0.0.1:${mcpServer.localPort}/other", true, "", "", false, true, McpTrust.ASK) }
        compose.waitUntil(10_000) { !ai.chat.replying }
        shows("ai-answer", "Not run.")
        assertEquals(0, mcpCalls.get())
    }

    @Test fun argumentsThatCannotBeSentAreNotAskedAbout() {
        configureAi(); addDocs(); openCmd("ai-chat")
        queueToolCall(args = "{broken"); queueAnswer("Sorry.")
        send("Look it up")
        compose.waitUntil(10_000) { mcp.pendingApproval != null || !ai.chat.replying }
        compose.runOnUiThread { assertNull(mcp.pendingApproval); assertTrue(mcp.statuses[mcp.servers.single().id] is McpStatus.Ready) }
        shows("ai-answer", "Sorry.")
    }

    @Test fun turningAServerOffWhileItListsToolsKeepsItOff() {
        configureAi()
        val listing = CountDownLatch(1); val release = CountDownLatch(1)
        beforeList = { listing.countDown(); release.await(10, TimeUnit.SECONDS) }
        addDocs(); openCmd("ai-chat"); queueAnswer("Plain answer.")
        send("Hello")
        assertTrue(listing.await(10, TimeUnit.SECONDS))
        compose.runOnUiThread { mcp.setServerEnabled(mcp.servers.single().id, false) }
        release.countDown()
        shows("ai-answer", "Plain answer.")
        compose.runOnUiThread { assertEquals(McpStatus.Stopped, mcp.statuses[mcp.servers.single().id]) }
        assertFalse(generateSequence { aiRequests.poll() }.last().contains("docs__lookup"))
    }

    @Test fun theServerFormSurvivesRotationAndHidesATypedCredentialFromScreenshots() {
        configureAi(); openCmd("ai-setup")
        compose.onNodeWithTag("mcp-add-server").performScrollTo().performClick()
        compose.onNodeWithTag("mcp-field-name").performScrollTo().performTextReplacement("Notes")
        fun secure(): Boolean {
            val root = compose.onNodeWithTag("mcp-editor").fetchSemanticsNode().root as ViewRootForTest
            return (root.view.rootView.layoutParams as WindowManager.LayoutParams).flags and WindowManager.LayoutParams.FLAG_SECURE != 0
        }
        assertFalse(secure())
        compose.onNodeWithTag("mcp-field-secret").performScrollTo().performTextReplacement(mcpSecret)
        compose.waitForIdle()
        assertTrue("The form can be captured with a credential in it", secure())
        compose.activityRule.scenario.recreate()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("mcp-editor").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("mcp-field-name").assertTextContains("Notes")
        compose.waitForIdle()
        assertTrue(secure())
        compose.onNodeWithTag("mcp-editor-cancel").performClick()
        compose.onNodeWithTag("mcp-add-server").performScrollTo().performClick()
        compose.onNodeWithTag("mcp-field-name").assert(hasText("Notes").not())
    }
}
