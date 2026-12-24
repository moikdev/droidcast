package dev.tinycast.android

import android.content.Context
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.tinycast.android.extensions.*
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** `AI.ask` through the shipping runtime, consent screens and network client, against a mock provider inside this test. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class ExtensionAiDeviceTest {
    companion object {
        private const val ID = "ai-fixture"; private const val OTHER = "ai-other"
        private val target get() = InstrumentationRegistry.getInstrumentation().targetContext
        private fun directory(id: String) = File(target.filesDir, "extensions/$id")
        private fun prefs(id: String) = target.getSharedPreferences("extension-$id", Context.MODE_PRIVATE)
        // The catalog scans once at startup, so the fixtures must exist before the activity does.
        @BeforeClass @JvmStatic fun install() {
            remove()
            for ((id, title) in listOf(ID to "Writer", OTHER to "Neighbor")) {
                assertTrue(directory(id).mkdirs())
                File(directory(id), "probe.js").writeText("""
                    const React=require('react'),api=require('@raycast/api');
                    const Script=Object.getPrototypeOf(async function(){}).constructor;
                    module.exports.default=props=>{
                      const [out,setOut]=React.useState('running');
                      React.useEffect(()=>{new Script('api',props.arguments.script)(api).then(v=>setOut('done:'+JSON.stringify(v===undefined?null:v)),e=>setOut('failed:'+e.name+': '+e.message))},[]);
                      return React.createElement(api.List,{filtering:false},React.createElement(api.List.Item,{title:out}));
                    };""")
                File(directory(id), "quiet.js").writeText("const api=require('@raycast/api');module.exports.default=async()=>{await api.showHUD('Got '+await api.AI.ask('quiet'))}")
                File(directory(id), "package.json").writeText("""{"name":"$id","commands":[{"name":"probe","title":"Probe","mode":"view","arguments":[{"name":"script","type":"text"}]},{"name":"quiet","title":"Quiet","mode":"no-view"}]}""")
                File(directory(id), ".tinycast-store.json").writeText(StoreExtension(id, id, title, "", "Test", "test", "https://example.com", "", "", 2).json().toString())
            }
        }
        @AfterClass @JvmStatic fun remove() = listOf(ID, OTHER).forEach { id ->
            directory(id).deleteRecursively(); File(target.filesDir, "extension-data/$id").deleteRecursively(); prefs(id).edit().clear().commit()
        }
    }
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val store get() = compose.activity.store
    private val catalog get() = store.extensions
    private val ai get() = store.ai
    private val key = "mock-key-5d1e"
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val requests = CopyOnWriteArrayList<String>()
    @Volatile private var respond: (JSONObject, OutputStream) -> Unit = { _, out -> out.reply("Hel", "lo 🌱") }

    @Before fun ready() {
        thread(isDaemon = true) { while (!server.isClosed) runCatching { val socket = server.accept(); thread(isDaemon = true) { runCatching { socket.use {
            val input = it.getInputStream().bufferedReader(Charsets.ISO_8859_1) // one character per byte
            val head = generateSequence(input::readLine).takeWhile(String::isNotEmpty).toList()
            val length = head.first { line -> line.startsWith("Content-Length", true) }.substringAfter(':').trim().toInt()
            val body = CharArray(length); var read = 0
            while (read < length) read += input.read(body, read, length - read)
            val text = String(String(body).toByteArray(Charsets.ISO_8859_1))
            requests += head.joinToString("\n") + "\n\n" + text
            respond(JSONObject(text), it.getOutputStream())
        } } } } }
        compose.waitUntil(20000) { !store.loading }
        compose.runOnUiThread { store.reset(); listOf(ID, OTHER).forEach { catalog.access.setAi(it, null) }; runBlocking { ai.remove() } }
    }
    @After fun leave() { compose.runOnUiThread { store.reset(); runBlocking { ai.remove() } }; server.close() }

    private fun OutputStream.head(type: String = "text/event-stream", status: String = "200 OK", body: String = "") { write("HTTP/1.1 $status\r\nContent-Type: $type\r\nConnection: close\r\n\r\n$body".toByteArray()); flush() }
    private fun OutputStream.say(text: String) { write("data: ${JSONObject().put("choices", JSONArray().put(JSONObject().put("delta", JSONObject().put("content", text))))}\n\n".toByteArray()); flush() }
    private fun OutputStream.end() { write("data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n".toByteArray()); flush() }
    // The client shows a reply at most every 60 ms, so pieces need time between them to arrive apart.
    private fun OutputStream.reply(vararg pieces: String) { head(); pieces.forEach { say(it); Thread.sleep(200) }; end() }
    private fun OutputStream.hang(closed: CountDownLatch) { head(); say("Partial"); try { while (true) { Thread.sleep(50); write(":\n".toByteArray()); flush() } } finally { closed.countDown() } }

    private fun setUp(path: String = "v1") {
        compose.runOnUiThread { runBlocking { ai.configure(AiProvider.CUSTOM, AiEndpoint.parse(AiFormat.OPENAI, "http://127.0.0.1:${server.localPort}/$path", true), key, AiModel("mock-chat", "mock-chat")) } }
        compose.waitForIdle()
    }
    private fun allow() = compose.runOnUiThread { catalog.access.setAi(ID, ai.config!!.consentId) }
    private fun run(code: String, command: String = "probe", id: String = ID) {
        compose.runOnUiThread { store.reset(); val extension = catalog.installed.single { it.listing.id == id }
            catalog.launch(extension, extension.commands.single { it.name == command }, mapOf("script" to code)); store.dialog = "extension-run" }
        compose.waitForIdle()
    }
    private fun output(): String? = activeRoot(catalog.runtimeTree)?.nodes("List.Item")?.firstOrNull()?.props()?.optString("title")
    private fun result(): String {
        compose.waitUntil(30000) { catalog.runtimeError != null || output().let { it != null && it != "running" } }
        assertNull(catalog.runtimeError, catalog.runtimeError); return output()!!
    }
    private fun values(): JSONArray = result().let { assertTrue(it, it.startsWith("done:")); JSONArray(it.removePrefix("done:")) }
    private fun failure(): String = result().let { assertTrue(it, it.startsWith("failed:")); it.removePrefix("failed:Error: ") }
    private fun awaitPrompt() = compose.waitUntil(30000) { compose.onAllNodesWithTag("extension-prompt").fetchSemanticsNodes().isNotEmpty() }
    private fun prompt(button: String) {
        awaitPrompt(); val asked = catalog.prompts.current
        // A cautious question ignores an early yes.
        compose.waitUntil(5000) { compose.onNodeWithTag("extension-prompt-$button").performClick(); compose.waitForIdle(); catalog.prompts.current !== asked }
    }
    private fun body(index: Int) = JSONObject(requests[index].substringAfter("\n\n"))
    private val errors = "const errors=[];const attempt=async f=>{try{await f();errors.push('no error')}catch(e){errors.push(e.message)}};"

    @Test fun withoutAProviderTheCommandSaysSoAndLeadsToAiSettings() {
        run("$errors const can=api.environment.canAccess(api.AI);await attempt(()=>api.AI.ask('hi'));return [can,...errors]")
        assertEquals("""[false,"No AI provider is set up. Choose Set up AI in Droidcast."]""", values().toString())
        compose.waitForIdle()
        compose.onNodeWithText("Droidcast has no AI provider yet.", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag("extension-ai-open-setup").assertHeightIsAtLeast(48.dp)
        compose.onNodeWithTag("extension-ai-dismiss").performClick(); compose.onNodeWithTag("extension-ai-setup").assertDoesNotExist()
        // A command that does not handle the failure stops, and still shows the way.
        run("", "quiet"); compose.waitUntil(30000) { catalog.runtimeError != null }; compose.waitForIdle()
        assertTrue(catalog.runtimeError!!.contains("No AI provider is set up"))
        compose.onNodeWithTag("extension-ai-open-setup").performClick(); compose.waitForIdle()
        assertEquals("ai-setup", store.dialog); assertNull(catalog.running); compose.onNodeWithTag("ai-save").assertExists()
        run("return [api.environment.commandName]"); values(); compose.onNodeWithTag("extension-ai-setup").assertDoesNotExist()
    }

    @Test fun nothingIsSentBeforeAYesWhichCanBeTakenBack() {
        setUp()
        run("$errors const can=()=>api.environment.canAccess(api.AI),out=[can()];await attempt(()=>api.AI.ask('one'));await attempt(()=>api.AI.ask('two'));return [...out,...errors,can()]")
        awaitPrompt()
        compose.onNodeWithText("Let Writer use your AI?").assertIsDisplayed()
        compose.onNodeWithText("Writer wants to send text to 127.0.0.1,", substring = true).assertTextContains("can cost money", substring = true)
        prompt("dismiss")
        assertEquals("""[true,"You chose not to let this extension use AI","You chose not to let this extension use AI",false]""", values().toString())
        assertEquals(0, requests.size); compose.onNodeWithTag("extension-ai-setup").assertDoesNotExist()

        val ask = "const pieces=[],answer=api.AI.ask('Say héllo',{model:api.AI.Model['OpenAI_GPT4o'],creativity:'low'});answer.on('data',p=>pieces.push(p));return [await answer,pieces]"
        run(ask); prompt("confirm")
        assertEquals("""["Hello 🌱",["Hel","lo 🌱"]]""", values().toString())
        assertTrue(requests[0].contains("Authorization: Bearer $key"))
        assertEquals("""{"model":"mock-chat","stream":true,"messages":[{"role":"user","content":"Say héllo"}],"temperature":0.5}""".let(::JSONObject).toString(), body(0).toString())
        // The answer is remembered, also after a restart, and only for this extension.
        runBlocking { catalog.access.load(listOf(ID, OTHER)) }
        run(ask); values(); assertNull(catalog.prompts.current); assertEquals(2, requests.size)
        run(ask, id = OTHER); awaitPrompt(); compose.onNodeWithText("Let Neighbor use your AI?").assertIsDisplayed()

        compose.runOnUiThread { store.reset(); store.dialog = "extensions" }
        compose.onNodeWithTag("store-installed").performClick()
        compose.onNodeWithTag("store-results").performScrollToNode(hasTestTag("reset-ai-$ID"))
        compose.onNodeWithTag("reset-ai-$ID").assertTextEquals("Stop AI access").performClick()
        compose.waitUntil(5000) { catalog.access[ID].ai == null }
        run(ask); prompt("dismiss"); assertTrue(failure().contains("not to let this extension")); assertEquals(2, requests.size)
        // Another address is another recipient.
        allow(); setUp("v2")
        run(ask); awaitPrompt(); assertEquals(2, requests.size)
    }

    @Test fun anEnterMeantForSomethingElseAllowsNothing() {
        setUp(); instrumentation.setInTouchMode(false)
        run("return [await api.AI.ask('x')]"); awaitPrompt()
        // A slow emulator can lose the first key while the question's window takes over.
        compose.waitUntil(30000) { catalog.prompts.current == null || run { instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_ENTER); catalog.prompts.current == null } }
        assertTrue(failure().contains("not to let this extension")); assertEquals(0, requests.size); assertNull(catalog.access[ID].ai)
    }

    /** A person who fills in a form types Tab and Enter. The question can appear between any two keys. */
    @Test fun typingOverTheQuestionPutsOffAYes() {
        setUp(); instrumentation.setInTouchMode(false)
        run("return [await api.AI.ask('x')]"); awaitPrompt(); compose.waitForIdle()
        val asked = catalog.prompts.current!!
        fun focused(button: String) = compose.onNodeWithTag("extension-prompt-$button").fetchSemanticsNode().config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.Focused) { false }
        compose.waitUntil(10000) { focused("dismiss") }
        compose.runOnUiThread { asked.shownAt = 0 }
        val typed = android.os.SystemClock.uptimeMillis()
        compose.waitUntil(30000) { focused("confirm") || run { instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_TAB); compose.waitForIdle(); focused("confirm") } }
        assertTrue("${asked.shownAt}", asked.shownAt!! >= typed)
        // Enter half a second later is a choice.
        Thread.sleep(600); instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_ENTER)
        assertEquals("""["Hello 🌱"]""", values().toString())
    }

    @Test fun aNoAlsoHoldsWhenTheCommandStartsItselfAgain() {
        setUp()
        val again = "return [api.environment.canAccess(api.AI),await api.AI.ask('two').catch(e=>e.message)]"
        run("await api.AI.ask('one').catch(()=>{});await new Promise(r=>setTimeout(r,1500));await api.launchCommand({name:'probe',type:api.LaunchType.UserInitiated,arguments:{script:${JSONObject.quote(again)}}})")
        val launched = catalog.launchEpoch; prompt("dismiss")
        compose.waitUntil(30000) { catalog.launchEpoch > launched || catalog.runtimeError != null }
        assertEquals("""[false,"You chose not to let this extension use AI"]""", values().toString())
        assertNull(catalog.prompts.current); assertEquals(0, requests.size)
        // Started by the person, it may ask again.
        run(again); prompt("confirm"); assertEquals("""[true,"Hello 🌱"]""", values().toString())
    }

    @Test fun oneQuestionServesManyRequestsAndOutlivesACancelledOne() {
        setUp()
        run("""const stop=new AbortController(),names=[];const first=api.AI.ask('first',{signal:stop.signal}).catch(e=>names.push(e.name));
            await new Promise(r=>setTimeout(r,1500));stop.abort();await first;return [...names,...await Promise.all(['a','b'].map(p=>api.AI.ask(p)))]""")
        awaitPrompt(); val asked = catalog.prompts.current
        Thread.sleep(3000); assertSame(asked, catalog.prompts.current)
        prompt("confirm")
        assertEquals("""["AbortError","Hello 🌱","Hello 🌱"]""", values().toString())
        assertNull(catalog.prompts.current); assertEquals(2, requests.size)
    }

    @Test fun signalBackAndClosingEndTheConnection() {
        setUp(); allow()
        var closed = CountDownLatch(1); respond = { _, out -> out.hang(closed) }
        run("const stop=new AbortController();const answer=api.AI.ask('x',{signal:stop.signal});answer.on('data',()=>stop.abort());try{await answer;return ['answered']}catch(e){return [e.name]}")
        assertEquals("""["AbortError"]""", values().toString()); assertTrue(closed.await(5, TimeUnit.SECONDS))
        for (leave in listOf({ compose.onNodeWithTag("extension-search").performKeyInput { pressKey(androidx.compose.ui.input.key.Key.Escape) }; Unit }, { compose.runOnUiThread { store.reset() } })) {
            closed = CountDownLatch(1); val before = requests.size
            run("return [await api.AI.ask('x')]"); compose.waitUntil(30000) { requests.size > before }
            leave(); compose.waitForIdle()
            assertTrue(closed.await(5, TimeUnit.SECONDS)); assertNull(catalog.running)
        }
    }

    @Test fun promptsAndParallelRequestsAreLimited() {
        setUp(); allow()
        val now = AtomicInteger(); val most = AtomicInteger()
        respond = { request, out -> most.accumulateAndGet(now.incrementAndGet(), ::maxOf); Thread.sleep(400); now.decrementAndGet(); out.reply(request.getJSONArray("messages").getJSONObject(0).getString("content")) }
        run("return await Promise.all([1,2,3,4,5,6,7].map(n=>api.AI.ask('n'+n)))")
        assertEquals("""["n1","n2","n3","n4","n5","n6","n7"]""", values().toString()); assertEquals(3, most.get())
        requests.clear()
        run("$errors await attempt(()=>api.AI.ask('x'.repeat(100001)));await attempt(()=>api.AI.ask(''));await attempt(()=>api.AI.ask());AndroidHost.invoke('raw','ai','ask','{');AndroidHost.invoke('raw','ai','ask','[]');AndroidHost.invoke('raw','ai','other','[]');return errors")
        assertEquals("""["This prompt is too long. AI.ask takes up to 100,000 characters on Android.","AI.ask needs a prompt","AI.ask needs a prompt"]""", values().toString())
        assertEquals(0, requests.size)
        val closed = CountDownLatch(3); respond = { _, out -> out.hang(closed) }
        run("const all=Array.from({length:33},()=>api.AI.ask('x').catch(e=>e.message));return [await Promise.race(all)]")
        assertEquals("""["Too many AI requests at once. Wait for one to finish."]""", values().toString())
        compose.waitUntil(10000) { requests.size == 3 }; compose.runOnUiThread { store.reset() }
        assertTrue(closed.await(5, TimeUnit.SECONDS)); assertEquals(3, requests.size)
    }

    @Test fun providerFailuresAreReadableAndGiveNothingAway() {
        setUp(); allow()
        val replies = ArrayDeque<(OutputStream) -> Unit>(listOf(
            { it.head("application/json", "401 Unauthorized", """{"error":{"message":"Bad key $key for org-42 at 127.0.0.1"}}""") },
            { it.head("application/json", "429 Too Many Requests", "{}") },
            { it.head(); it.say("Cut o") },
            { it.head(); it.end() },
            { it.head("text/html", body = "<p>hello</p>") },
            { it.head(); it.write("data: {\"choices\":[{\"delta\":{\"content\":\"No\"},\"finish_reason\":\"content_filter\"}]}\n\ndata: [DONE]\n\n".toByteArray()) }))
        respond = { _, out -> replies.removeFirst()(out) }
        run("$errors for(let i=0;i<6;i++)await attempt(()=>api.AI.ask('x'));return errors")
        assertEquals(listOf("The provider rejected this API key. Check it in AI settings.", "Rate limit or quota reached. Try again later.", "The connection closed before the reply finished.",
            "The provider sent an empty reply.", "This address didn't answer with an AI reply. Check it in AI settings.", "The provider declined to answer this."), values().let { all -> List(all.length(), all::getString) })
        // A model that refuses a temperature is asked again without one, once per run.
        requests.clear()
        respond = { request, out -> if (request.has("temperature")) out.head("application/json", "400 Bad Request", """{"error":{"message":"Unsupported value: 'temperature'"}}""") else out.reply("ok") }
        run("return [await api.AI.ask('x',{creativity:'none'}),await api.AI.ask('y',{creativity:2})]")
        assertEquals("""["ok","ok"]""", values().toString()); assertEquals(listOf(true, false, false), requests.indices.map { body(it).has("temperature") })
        server.close()
        run("await api.AI.ask('x')"); assertEquals("Couldn't reach the AI provider. Check your connection and the address.", failure())
    }

    @Test fun aCommandWithoutAViewMayWaitLongForItsAnswer() {
        setUp(); allow()
        // Longer than the 20 seconds after which a silent command counts as stuck.
        respond = { _, out -> Thread.sleep(23_000); out.reply("late") }
        run("", "quiet")
        compose.waitUntil(60000) { catalog.runtimeReady || catalog.runtimeError != null }
        assertNull(catalog.runtimeError, catalog.runtimeError); assertEquals("Got late", catalog.runtimeStatus)
    }

    @Test fun uninstallingForgetsTheAnswer() {
        setUp(); run("return [await api.AI.ask('x')]", id = OTHER); prompt("confirm"); values()
        assertNotNull(prefs(OTHER).getString("ai-allowed", null))
        val moved = File(target.cacheDir, "ai-other-copy").apply { deleteRecursively() }; directory(OTHER).copyRecursively(moved)
        try {
            compose.runOnUiThread { store.reset() }; runBlocking { catalog.uninstall(catalog.installed.single { it.listing.id == OTHER }) }
            assertTrue(prefs(OTHER).all.isEmpty()); assertNull(catalog.access[OTHER].ai)
        } finally { moved.copyRecursively(directory(OTHER), overwrite = true); moved.deleteRecursively() }
    }
}
