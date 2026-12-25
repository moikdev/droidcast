package dev.tinycast.android

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.util.Base64
import android.view.KeyEvent
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Custom actions, presets, instructions, attachments and effort against a mock server inside this test. No provider is contacted. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class AiLibraryDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val store get() = compose.activity.store
    private val ai get() = store.ai
    private val library get() = ai.library
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val requests = LinkedBlockingQueue<JSONObject>()
    /** A status and body, or the text of a normal reply. */
    private val replies = LinkedBlockingQueue<Pair<String, String>>()
    @Volatile private var beforeModels: () -> Unit = {}

    @Before fun start() {
        clean()
        thread(isDaemon = true) { while (!server.isClosed) runCatching { server.accept().use {
            val input = it.getInputStream().bufferedReader(Charsets.ISO_8859_1)
            val head = generateSequence(input::readLine).takeWhile(String::isNotEmpty).toList()
            val length = head.firstOrNull { line -> line.startsWith("Content-Length", true) }?.substringAfter(':')?.trim()?.toInt() ?: 0
            val body = CharArray(length); var read = 0
            while (read < length) read += input.read(body, read, length - read)
            if (asksForATitle(String(body))) return@use
            val (status, reply) = if (head[0].startsWith("GET")) "200 OK".also { beforeModels() } to """{"data":[{"id":"mock-chat"},{"id":"mock-other"},{"id":"gpt-5.6"}]}""" else {
                requests += JSONObject(String(String(body).toByteArray(Charsets.ISO_8859_1)))
                replies.take()
            }
            val stream = status.isEmpty()
            val content = if (!stream) reply else "data: ${JSONObject().put("choices", JSONArray().put(JSONObject().put("delta", JSONObject().put("content", reply)).put("finish_reason", "stop")))}\n\ndata: [DONE]\n\n"
            it.getOutputStream().write("HTTP/1.1 ${status.ifEmpty { "200 OK" }}\r\nContent-Type: ${if (stream) "text/event-stream" else "application/json"}\r\nConnection: close\r\n\r\n$content".toByteArray())
            it.getOutputStream().flush()
        } } }
    }
    @After fun stop() { clean(); server.close() }
    private fun clean() {
        compose.runOnUiThread {
            store.reset(); ai.draft = ""; ai.deleteAll(); runBlocking { ai.remove() }
            library.content.run { actions + presets }.forEach { store.delete(it.id) }
            library.saveInstructions("")
        }
        compose.waitForIdle()
    }
    private fun answer(text: String) { replies += "" to text }
    private fun setUp(provider: AiProvider = AiProvider.CUSTOM, model: AiModel = AiModel("mock-chat", "mock-chat")) {
        compose.runOnUiThread { runBlocking { ai.configure(provider, AiEndpoint.parse(provider.format, "http://127.0.0.1:${server.localPort}/v1", true), "mock-key-51", model) }; ai.rules.suggests = false }
        compose.waitForIdle()
    }
    private fun run(id: String) { compose.runOnUiThread { compose.activity.execute(requireNotNull(store.command(id)) { "$id is not offered" }) }; compose.waitForIdle() }
    private fun shows(tag: String, text: String) = compose.waitUntil("\"$text\" in $tag", 10_000) { compose.onAllNodes(hasText(text, substring = true) and (hasTestTag(tag) or hasAnyAncestor(hasTestTag(tag)))).fetchSemanticsNodes().isNotEmpty() }
    private fun sent(): JSONObject = requireNotNull(requests.poll(10, TimeUnit.SECONDS)) { "Nothing was sent" }
    private fun JSONObject.message(index: Int): JSONObject = getJSONArray("messages").getJSONObject(index)
    private fun field(tag: String) = compose.onNodeWithTag(tag).performScrollTo()
    private fun tap(tag: String) { field(tag).performClick(); compose.waitForIdle() }
    private fun send(text: String) {
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("ai-input").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("ai-input").performTextReplacement(text); compose.onNodeWithTag("ai-send").performScrollTo().performClick()
    }
    private fun pickModel(id: String) {
        tap("ai-edit-models")
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("inline-menu-choices").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("inline-menu-choices").performScrollToNode(hasTestTag("ai-model-$id"))
        compose.onNodeWithTag("ai-model-$id").performClick(); compose.waitForIdle()
    }

    @Test fun aCustomActionIsMadeRunComparedEditedAndDeleted() {
        assertNull(store.command("ai-new-action")); assertNull(store.command("ai-library"))
        setUp(); run("ai-new-action")
        tap("ai-edit-save"); shows("ai-edit-error", "Give it a name first")
        field("ai-edit-name").performTextReplacement("Friendlier")
        tap("ai-edit-save"); shows("ai-edit-error", "Write the instructions first")
        field("ai-edit-text").performTextReplacement("Make it friendlier.")
        compose.activityRule.scenario.recreate()
        field("ai-edit-text").assertTextContains("Make it friendlier.")
        pickModel("mock-other")
        tap("ai-edit-save")
        val id = library.actions.last().id
        compose.runOnUiThread {
            store.setAlias(id, "nice"); store.setShortcut(id, KeyChord(KeyEvent.KEYCODE_J, ShortcutRules.CTRL or ShortcutRules.ALT))
            store.reset(); store.search("nice"); assertEquals(id, store.results().first().id)
        }
        run(id)
        assertTrue("Opening an action must not send anything", requests.isEmpty())
        compose.onNodeWithTag("text-action-input").performTextReplacement("send it now")
        answer("please send it soon")
        compose.onNodeWithTag("text-action-run").performClick()
        shows("text-action-result", "please send it soon")
        sent().let {
            assertEquals("mock-other", it.get("model")); assertFalse(it.has("reasoning_effort"))
            val system = it.message(0).getString("content")
            assertTrue(system, system.startsWith("You transform text.") && system.endsWith("Make it friendlier."))
            assertEquals("Text:\nsend it now", it.message(1).get("content"))
        }
        // Copying is all that is offered here, so the comparison is one tap away instead of first.
        compose.onNodeWithTag("text-action-before").assertDoesNotExist()
        tap("text-action-compare")
        shows("text-action-before", "send it now"); shows("text-action-compare-note", "Removed words are crossed out.")

        compose.runOnUiThread { store.actionCommand = store.command(id); store.dialog = "actions" }
        compose.onNodeWithTag("inline-menu-choices").performScrollToNode(hasTestTag("action-Edit text action"))
        compose.onNodeWithTag("action-Edit text action").performClick()
        field("ai-edit-model").assertTextContains("mock-other")
        tap("ai-edit-delete"); compose.onNodeWithTag("ai-confirm-delete-item").performClick(); compose.waitForIdle()
        assertNull(store.command(id)); assertFalse(id in store.aliases); assertFalse(id in store.shortcutConfiguration.bindings)
    }

    @Test fun aBuiltInPromptCanBeChangedAndPutBack() {
        setUp(); run("ai-library")
        tap("ai-library-ai-translate")
        field("ai-edit-text").assertTextContains("{language}", substring = true).performTextReplacement("Say it in {language}, politely.")
        tap("ai-edit-save")
        run("ai-translate")
        compose.onNodeWithTag("text-action-language").performTextReplacement("French")
        compose.onNodeWithTag("text-action-input").performTextReplacement("hello")
        answer("bonjour"); compose.onNodeWithTag("text-action-run").performClick()
        shows("text-action-result", "bonjour")
        assertTrue(sent().message(0).getString("content").endsWith("Say it in French, politely."))
        run("ai-library"); tap("ai-library-ai-translate"); tap("ai-edit-default"); tap("ai-edit-save")
        assertTrue("An unchanged action must not be stored", library.content.actions.isEmpty())
    }

    @Test fun aChangedSummarizePromptIsSentWithoutTheOriginalRequest() {
        setUp()
        fun message(): String {
            run("ai-summarize")
            compose.onNodeWithTag("text-action-input").performTextReplacement("hello")
            answer("Done"); compose.onNodeWithTag("text-action-run").performClick(); shows("text-action-result", "Done")
            return sent().message(1).getString("content")
        }
        assertEquals("Summarize the text below.\nText:\nhello", message())
        compose.runOnUiThread { library.save(AiPrompt("ai-summarize", "Summarize", "List the names in the text.")); store.reset() }
        assertEquals("Text:\nhello", message())
    }

    /** The end of the form is below the screen on a phone with a large font. Run it at that size too. */
    @Test fun aSaveErrorIsOnTheScreenBesideTheButton() {
        setUp(); run("ai-new-action")
        compose.onNodeWithTag("ai-edit-save").performClick(); compose.waitForIdle()
        compose.onNodeWithTag("ai-edit-error").assertIsDisplayed().assertTextEquals("Give it a name first")
        compose.onNodeWithTag("ai-edit-save").assertIsDisplayed()
    }

    @Test fun aModelTypedForOneProviderIsNotSavedForAnother() {
        setUp(); run("ai-new-action")
        field("ai-edit-name").performTextReplacement("Friendlier"); field("ai-edit-text").performTextReplacement("Make it friendlier.")
        field("ai-edit-model").performTextReplacement("mock-other")
        setUp(AiProvider.OPENAI, AiModel("gpt-4o", "gpt-4o"))
        compose.onNodeWithTag("ai-edit-model").assert(hasText("mock-other").not())
        field("ai-edit-name").assertTextContains("Friendlier")
        tap("ai-edit-save")
        assertNull(library.actions.last { it.name == "Friendlier" }.choice)
    }

    @Test fun aChosenPresetSurvivesTheProcessTogetherWithTheDraft() {
        setUp()
        compose.runOnUiThread { library.save(AiPrompt("ai-preset:trip", "Travel", "Plan trips.")) }
        run("ai-chat"); answer("Hi"); send("An older chat"); shows("ai-answer", "Hi"); sent()
        compose.onNodeWithTag("ai-new").performClick()
        tap("ai-preset"); compose.onNodeWithTag("ai-preset:trip").performClick()
        compose.onNodeWithTag("ai-input").performTextReplacement("Not sent yet")
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        // What the next process starts with, once it has read its saved chats.
        fun next(): Ai = compose.runOnUiThread { Ai::class.java.getDeclaredConstructor(android.app.Application::class.java).apply { isAccessible = true }.newInstance(context.applicationContext) as Ai }
            .also { compose.waitUntil(10_000) { it.hasChats }; Thread.sleep(300); compose.waitForIdle() }
        next().let {
            assertEquals("Not sent yet", it.draft); assertEquals("Travel", it.preset?.name)
            assertTrue("The draft must not land in the older chat", it.chat.messages.isEmpty())
        }
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        answer("Where to?"); compose.onNodeWithTag("ai-send").performScrollTo().performClick(); shows("ai-answer", "Where to?")
        assertEquals("Plan trips.", sent().message(0).get("content"))
        next().let { assertNull("A started chat must not leave its preset behind", it.preset); assertEquals("Travel", it.chat.settings?.preset) }
    }

    @Test fun anEditableSelectionIsComparedBeforeItIsReplaced() {
        setUp()
        compose.runOnUiThread { library.save(AiPrompt("ai-action:shout", "Shout", "Use capitals.")) }
        val result = LinkedBlockingQueue<ActivityResult>()
        compose.runOnUiThread {
            compose.activity.activityResultRegistry.register("ai-library-test", ActivityResultContracts.StartActivityForResult(), result::add)
                .launch(Intent(context, TextActionActivity::class.java).setAction(Intent.ACTION_PROCESS_TEXT).setType("text/plain")
                    .putExtra(Intent.EXTRA_PROCESS_TEXT, " good day ").putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, false))
        }
        compose.waitUntil(10_000) {
            var ready = false
            compose.runOnUiThread { ready = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).any { it is TextActionActivity && it.hasWindowFocus() } }
            ready
        }
        tap("text-action-ai-action:shout")
        answer("GOOD day"); compose.onNodeWithTag("text-action-run").performClick()
        shows("text-action-before", "good day"); shows("text-action-result", "GOOD day")
        compose.onNodeWithTag("text-action-replace").performClick()
        val replaced = requireNotNull(result.poll(10, TimeUnit.SECONDS))
        assertEquals(Activity.RESULT_OK, replaced.resultCode)
        assertEquals(" GOOD day ", replaced.data!!.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT).toString())
    }

    @Test fun aChatKeepsThePresetInstructionsAndModelItStartedWith() {
        setUp(); run("ai-chat")
        tap("ai-preset") // Without presets this opens the list where they are made.
        tap("ai-library-instructions"); field("ai-edit-text").performTextReplacement("Be brief."); tap("ai-edit-save")
        tap("ai-add-preset")
        field("ai-edit-name").performTextReplacement("Travel"); field("ai-edit-text").performTextReplacement("Plan trips.")
        pickModel("mock-other"); tap("ai-edit-save")
        compose.onNodeWithTag("inline-back").performClick()
        shows("ai-preset-note", "custom instructions")
        shows("ai-disclosure", "(mock-chat)")
        tap("ai-preset")
        val preset = library.content.presets.single()
        compose.onNodeWithTag(preset.id).performClick()
        shows("ai-preset-note", "Plan trips."); shows("ai-disclosure", "(mock-other)")
        answer("Where to?"); send("Help me"); shows("ai-answer", "Where to?")
        fun check(request: JSONObject, instructions: String, model: String) { assertEquals(model, request.get("model")); assertEquals("system", request.message(0).get("role")); assertEquals(instructions, request.message(0).get("content")) }
        check(sent(), "Plan trips.", "mock-other")
        val id = ai.chat.id

        // Neither the preset, the instructions nor the settings model reach a chat that has started.
        compose.runOnUiThread { store.delete(preset.id); library.saveInstructions("Be long.") }
        setUp(model = AiModel("gpt-5.6", "gpt-5.6"))
        compose.onNodeWithTag("ai-new").performClick()
        answer("Hi"); send("New one"); shows("ai-answer", "Hi")
        check(sent(), "Be long.", "gpt-5.6")
        shows("ai-chat-settings", "gpt-5.6 · Custom instructions")
        compose.onNodeWithTag("ai-open-chats").performClick()
        compose.waitUntil(5000) { compose.onAllNodesWithTag("ai-chat-row").fetchSemanticsNodes().size == 2 }
        compose.onNode(hasTestTag("ai-chat-row") and hasText("Help me")).performClick()
        shows("ai-chat-settings", "Travel · mock-other")
        assertEquals(id, ai.chat.id)
        answer("Paris"); send("Anywhere"); shows("ai-answer", "Paris")
        sent().let { check(it, "Plan trips.", "mock-other"); assertEquals(4, it.getJSONArray("messages").length()) }
    }

    @Test fun chatsSavedBeforeSettingsWereKeptStillOpen() {
        val name = "ai-upgrade-test.db"; context.deleteDatabase(name)
        context.openOrCreateDatabase(name, 0, null).use {
            it.execSQL("CREATE TABLE chat (id TEXT PRIMARY KEY, title TEXT NOT NULL, updated INTEGER NOT NULL)")
            it.execSQL("CREATE TABLE message (chat TEXT NOT NULL REFERENCES chat(id) ON DELETE CASCADE, position INTEGER NOT NULL, user INTEGER NOT NULL, text TEXT NOT NULL, state TEXT NOT NULL, note TEXT, PRIMARY KEY (chat, position))")
            it.execSQL("INSERT INTO chat VALUES ('a', 'Old', 5)"); it.execSQL("INSERT INTO message VALUES ('a', 0, 1, 'hi', 'COMPLETE', NULL)")
            it.version = 1
        }
        // SQLiteOpenHelper is AutoCloseable only from API 29.
        val chats = AiChatStore(context, name)
        java.io.Closeable(chats::close).use {
            val old = AiSavedMessage(true, "hi", AiMessageState.COMPLETE, null)
            assertEquals(listOf(old), chats.messages("a")); assertNull(chats.settings("a"))
            val settings = AiChatSettings(null, "Be brief.", "https://a.example", AiModelUse(AiModel("m", "m", 9, listOf("low"), false), "low"))
            val files = old.copy(files = listOf("a \"b\".txt", "c.png"))
            chats.put(AiSavedChat("b", "New", 6), 0, listOf(files), settings)
            assertEquals(settings, chats.settings("b")); assertEquals(listOf(files), chats.messages("b"))
        }
        context.deleteDatabase(name)
    }

    @Test fun chatsSavedBeforeToolRowsWereKeptStillOpen() {
        val name = "ai-upgrade-test.db"; context.deleteDatabase(name)
        context.openOrCreateDatabase(name, 0, null).use {
            it.execSQL("CREATE TABLE chat (id TEXT PRIMARY KEY, title TEXT NOT NULL, updated INTEGER NOT NULL, settings TEXT)")
            it.execSQL("CREATE TABLE message (chat TEXT NOT NULL REFERENCES chat(id) ON DELETE CASCADE, position INTEGER NOT NULL, user INTEGER NOT NULL, text TEXT NOT NULL, state TEXT NOT NULL, note TEXT, files TEXT, PRIMARY KEY (chat, position))")
            it.execSQL("INSERT INTO chat VALUES ('a', 'Old', 5, NULL)"); it.execSQL("INSERT INTO message VALUES ('a', 0, 1, 'hi', 'COMPLETE', NULL, '[\"a.txt\"]')")
            it.version = 2
        }
        val chats = AiChatStore(context, name)
        java.io.Closeable(chats::close).use {
            val old = AiSavedMessage(true, "hi", AiMessageState.COMPLETE, null, listOf("a.txt"))
            assertEquals(listOf(old), chats.messages("a"))
            val tools = AiSavedMessage(false, "Done.", AiMessageState.COMPLETE, null, tools = listOf(AiSavedTool("My \"notes\"", "look, up", "done"), AiSavedTool("Docs", "read", "running")))
            chats.put(AiSavedChat("a", "Old", 6), 1, listOf(old, tools), null)
            assertEquals(tools, chats.messages("a").last())
            assertEquals(listOf("Done", "Stopped"), chats.messages("a").last().tools.map { McpToolUse.of(it).status })
            // A damaged row costs its tool rows, not the chat.
            for (damaged in listOf("", "[", "{}", "[1]", "[[\"Docs\"]]", "[null]")) {
                chats.writableDatabase.execSQL("UPDATE message SET tools = ? WHERE position = 1", arrayOf(damaged))
                assertEquals(damaged, listOf(old, tools.copy(tools = emptyList())), chats.messages("a"))
            }
        }
        context.deleteDatabase(name)
    }

    private fun fixture(name: String) = Uri.parse("content://${context.packageName}.test.aifiles/$name")
    private fun attach(vararg names: String) {
        compose.runOnUiThread { ai.attach(names.map(::fixture)) }
        compose.waitUntil(20_000) { !ai.attaching }; compose.waitForIdle()
    }

    @Test fun filesArePreviewedSentOnceAndNeverKept() {
        setUp(); run("ai-chat")
        attach("cat.png", "shopping.kt", "large.txt", "broken.png", "missing.txt", "tool.apk")
        assertEquals(listOf("cat.png", "shopping.kt"), ai.files.map { it.name })
        listOf("large.txt is too large.", "broken.png isn't an image", "missing.txt couldn't be read", "tool.apk can't be attached").forEach { shows("ai-problem", it) }
        shows("ai-files", "1568 × 784"); shows("ai-files-note", "Sent to 127.0.0.1 with this message only.")
        assertTrue("Attaching must not send anything", requests.isEmpty())
        compose.onNodeWithTag("ai-send").assertIsNotEnabled()
        attach("1.txt", "2.txt", "3.txt", "4.txt", "5.txt")
        assertEquals(AiFiles.MAX_FILES, ai.files.size); shows("ai-problem", "up to 6 files")
        repeat(4) { compose.onAllNodesWithTag("ai-file-remove").onLast().performScrollTo().performClick(); compose.waitForIdle() }

        replies += "400 Bad Request" to """{"error":{"message":"image input is not supported"}}"""
        send("What is this?")
        shows("ai-note", "This model may not accept images."); shows("ai-note", "image input is not supported")
        shows("ai-note", "Start a new chat with another model, or send the message without them.") // This one keeps its model.
        assertTrue(ai.files.isEmpty())
        compose.onNodeWithTag("ai-messages").performScrollToNode(hasTestTag("ai-question-files"))
        shows("ai-question-files", "Attached: cat.png, shopping.kt")
        val first = sent().message(0).getJSONArray("content")
        assertEquals("What is this?\n\nAttached file: shopping.kt\n```\nMilk\nBread\n```", first.getJSONObject(0).get("text"))
        val image = first.getJSONObject(1).getJSONObject("image_url").getString("url").removePrefix("data:image/jpeg;base64,").let { Base64.decode(it, Base64.DEFAULT) }
        BitmapFactory.decodeByteArray(image, 0, image.size).let {
            assertEquals(1568 to 784, it.width to it.height)
            assertTrue("Clear parts must turn white", Color.blue(it.getPixel(100, 100)) > 240)
            assertTrue("Colors must survive", Color.red(it.getPixel(1400, 100)) > 240 && Color.blue(it.getPixel(1400, 100)) < 20)
        }
        answer("A cat"); compose.onNodeWithTag("ai-messages").performScrollToNode(hasTestTag("ai-retry"))
        compose.onNodeWithTag("ai-retry").performClick(); shows("ai-answer", "A cat")
        assertEquals("Trying again must send the same files", 2, sent().message(0).getJSONArray("content").length())
        answer("Yes"); send("Sure?"); shows("ai-answer", "Yes")
        assertEquals("Only the newest message carries its files", "What is this?", sent().message(0).get("content"))

        context.dataDir.walkTopDown().filter { it.isFile && it.name.startsWith("ai-chats") }.forEach { assertFalse(String(it.readBytes(), Charsets.ISO_8859_1).contains("Milk\nBread")) }
        // A closed chat has only the names, so trying again says so instead of leaving the files out.
        attach("cat.png"); answer("Another"); send("And this?"); shows("ai-answer", "Another"); sent()
        val id = ai.chat.id
        compose.onNodeWithTag("ai-new").performClick(); compose.onNodeWithTag("ai-open-chats").performClick()
        compose.waitUntil(5000) { compose.onAllNodesWithTag("ai-chat-row").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("ai-chat-row").performClick()
        shows("ai-question-files", "cat.png"); assertEquals(id, ai.chat.id)
        compose.onNodeWithTag("ai-retry").performClick()
        shows("ai-problem", "Attach them again"); assertTrue(requests.isEmpty())
    }

    @Test fun imagesAreRefusedEarlyWhenTheProviderSaysTheModelTakesNone() {
        setUp(model = AiModel("text-only", "text-only", images = false)); run("ai-chat")
        attach("cat.png", "notes.txt")
        shows("ai-problem", "text-only doesn't accept images."); assertEquals(listOf("notes.txt"), ai.files.map { it.name })
        // One of Droidcast's own files must never be attachable, whoever names it.
        compose.runOnUiThread { ai.attach(listOf(Uri.fromFile(context.getDatabasePath("ai-chats.db")))) }
        shows("ai-problem", "This file can't be attached."); assertEquals(1, ai.files.size)
        // Android opens "0@authority" as "authority", so the check must see through it.
        val own = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PROVIDERS).providers!!.first().authority
        assertThrows(AiFailure::class.java) { runBlocking { AiFiles.read(context, Uri.parse("content://$own/a.txt")) } }
        val hidden = assertThrows(AiFailure::class.java) { runBlocking { AiFiles.read(context, Uri.parse("content://0@$own/a.txt")) } }
        assertEquals("This file can't be attached.", hidden.message)
        // Another model in AI settings doesn't reach a chat that has started, so the advice must differ.
        answer("Hi"); send("Hello"); shows("ai-answer", "Hi")
        setUp(model = AiModel("mock-chat", "mock-chat"))
        attach("cat.png")
        shows("ai-problem", "text-only doesn't accept images, and this chat keeps its model. Start a new chat with another one.")
        compose.onNodeWithTag("ai-new").performClick(); attach("cat.png")
        assertEquals(listOf("cat.png"), ai.files.map { it.name })
    }

    @Test fun aFileStillBeingReadIsDroppedWhenAiIsTurnedOff() {
        setUp()
        compose.runOnUiThread { ai.attach(listOf(fixture("notes.txt"))); runBlocking { ai.remove() } }
        compose.waitUntil(20_000) { !ai.attaching }
        assertTrue(ai.files.isEmpty())
    }

    @Test fun aModelListThatArrivesLateStaysOutOfTheNextEditor() {
        setUp()
        val asked = CountDownLatch(1); val release = CountDownLatch(1); val sent = CountDownLatch(1)
        beforeModels = { asked.countDown(); release.await(20, TimeUnit.SECONDS); sent.countDown() }
        val editor = compose.runOnIdle { ViewModelProvider(compose.activity)[AiEditor::class.java] }
        compose.runOnUiThread { editor.open(AiLibraryCodec.ACTION); editor.loadModels() }
        assertTrue(asked.await(10, TimeUnit.SECONDS))
        compose.runOnUiThread { editor.open(AiLibraryCodec.PRESET) }
        release.countDown(); assertTrue(sent.await(10, TimeUnit.SECONDS))
        compose.waitUntil(10_000) { !editor.loading }
        assertFalse(editor.choosing); assertTrue(editor.models.isEmpty()); assertNull(editor.error)
    }

    @Test fun sharingFillsTheMessageBoxOnlyWhileAiIsSetUp() {
        val alias = ComponentName(context, AiFiles.SHARE_ALIAS)
        fun offered(type: String) = context.packageManager.queryIntentActivities(Intent(Intent.ACTION_SEND).setType(type), 0).any { it.activityInfo.name == AiFiles.SHARE_ALIAS }
        assertFalse(offered("image/png"))
        setUp()
        assertTrue(offered("image/png") && offered("text/markdown") && !offered("application/pdf"))
        val files = arrayListOf(fixture("cat.png"), fixture("shopping.kt"))
        compose.runOnUiThread { compose.activity.onNewIntent(Intent(Intent.ACTION_SEND_MULTIPLE).setComponent(alias).setType("*/*").putParcelableArrayListExtra(Intent.EXTRA_STREAM, files)) }
        compose.waitUntil(20_000) { ai.files.size == 2 }
        shows("ai-files", "shopping.kt")
        assertFalse(compose.activity.intent.hasExtra(Intent.EXTRA_STREAM))
        compose.runOnUiThread { compose.activity.onNewIntent(Intent(Intent.ACTION_SEND).setComponent(alias).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "Shared words")) }
        compose.onNodeWithTag("ai-input").assertTextContains("Shared words")
        compose.runOnUiThread { compose.activity.onNewIntent(Intent(Intent.ACTION_SEND).setComponent(alias).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "More")); assertEquals("Shared words\n\nMore", ai.draft) }
        assertTrue("Sharing must not send anything", requests.isEmpty())
        compose.runOnUiThread { runBlocking { ai.remove() } }
        assertFalse(offered("image/png")); assertTrue(ai.files.isEmpty())
    }

    @Test fun effortIsChosenOnlyForModelsThatTakeIt() {
        setUp(AiProvider.OPENAI, AiModel("gpt-4o", "gpt-4o")); run("ai-setup")
        compose.onNodeWithTag("ai-effort-high").assertDoesNotExist()
        field("ai-model").performTextReplacement("gpt-5.6")
        tap("ai-effort-high"); tap("ai-save")
        answer("Deep"); send("Think"); shows("ai-answer", "Deep")
        assertEquals("high", sent().get("reasoning_effort")); shows("ai-chat-settings", "gpt-5.6, high effort")
        run("ai-setup"); field("ai-model").performTextReplacement("gpt-4o")
        compose.onNodeWithTag("ai-effort-high").assertDoesNotExist()
        tap("ai-save")
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("ai-new").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("ai-new").performClick()
        answer("Plain"); send("Go"); shows("ai-answer", "Plain")
        assertFalse(sent().has("reasoning_effort"))
    }

    @Test fun theLibraryIsBackedUpWithoutKeysAddressesOrChats() {
        setUp()
        val action = AiPrompt("ai-action:kept", "Kept", "Keep it.", AiModelChoice("custom", AiModelUse(AiModel("mock-other", "mock-other"))))
        compose.runOnUiThread { library.save(action); library.save(AiPrompt("ai-preset:kept", "Trip", "Plan.")); library.saveInstructions("Be brief.") }
        val saved = library.content
        val text = BackupCodec.encode(store.backupSnapshot(), setOf(BackupCategory.AI))
        assertEquals(6, JSONObject(text).get("version")); assertEquals(saved, BackupCodec.decode(text).data.ai)
        assertFalse(text.contains("mock-key") || text.contains("127.0.0.1"))
        assertThrows(IllegalArgumentException::class.java) { BackupCodec.decode(text.replace("\"version\": 6", "\"version\": 3")) }
        assertThrows(IllegalArgumentException::class.java) { BackupCodec.decode(text.replace("\"provider\": \"custom\"", "\"provider\": \"custom\", \"address\": \"x\"")) }
        compose.runOnUiThread { store.delete(action.id); store.delete("ai-preset:kept"); library.saveInstructions("") }
        assertEquals(AiContent(), library.content)
        val file = java.io.File(context.cacheDir, "ai-backup.json").apply { writeText(text) }
        compose.runOnUiThread { store.readBackup(Uri.fromFile(file)) }
        compose.waitUntil(10_000) { store.dialog == "backup-preview" }
        compose.runOnUiThread { store.applyBackup() }
        compose.waitUntil(10_000) { !store.backupBusy && library.content == saved }
        assertNotNull(store.command(action.id))
        file.delete()
    }
}
