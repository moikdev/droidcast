package dev.tinycast.android

import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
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

/** The mock servers of tests about other things leave these requests unanswered, so the first message stays the title. */
internal fun asksForATitle(body: String) = AiTitle.INSTRUCTIONS in body

/** Suggested replies, titles, and how chats open and how long they stay, against a mock server inside this test. No provider is contacted. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class AiChatRulesDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val store get() = compose.activity.store
    private val ai get() = store.ai
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val requests = LinkedBlockingQueue<JSONObject>()
    private val replies = LinkedBlockingQueue<String>()
    private val titleRequests = LinkedBlockingQueue<JSONObject>()
    /** The title to answer with, or null for an error. */
    @Volatile private var title: () -> String? = { null }

    @Before fun start() {
        clean()
        thread(isDaemon = true) { while (!server.isClosed) runCatching { val socket = server.accept(); thread(isDaemon = true) { runCatching { socket.use {
            val input = it.getInputStream().bufferedReader(Charsets.ISO_8859_1)
            val head = generateSequence(input::readLine).takeWhile(String::isNotEmpty).toList()
            val length = head.first { line -> line.startsWith("Content-Length", true) }.substringAfter(':').trim().toInt()
            val body = CharArray(length); var read = 0
            while (read < length) read += input.read(body, read, length - read)
            val text = String(String(body).toByteArray(Charsets.ISO_8859_1))
            val reply = if (asksForATitle(text)) { titleRequests += JSONObject(text); title() } else { requests += JSONObject(text); replies.take() }
            val event = JSONObject().put("choices", JSONArray().put(JSONObject().put("delta", JSONObject().put("content", reply)).put("finish_reason", "stop")))
            it.getOutputStream().run { write((if (reply == null) "HTTP/1.1 500 Error\r\nConnection: close\r\n\r\n" else "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\ndata: $event\n\ndata: [DONE]\n\n").toByteArray()); flush() }
        } } } } }
    }
    @After fun stop() { clean(); server.close() }
    private fun clean() {
        compose.runOnUiThread { store.reset(); ai.draft = ""; ai.files.clear(); ai.find(""); runBlocking { ai.remove() } }
        // Deleting all keeps pinned chats, so each one is deleted here.
        compose.waitUntil(10_000) { ai.chats != null }
        compose.runOnUiThread { ai.chats!!.forEach { ai.delete(it.id, "") }; ai.newChat() }
        compose.waitUntil(10_000) { ai.chats!!.isEmpty() }
    }
    private fun setUp() {
        compose.runOnUiThread { runBlocking { ai.configure(AiProvider.CUSTOM, AiEndpoint.parse(AiFormat.OPENAI, "http://127.0.0.1:${server.localPort}/v1", true), "mock-key-42", AiModel("mock", "mock")) } }
        compose.waitForIdle()
    }
    private fun run(id: String) { compose.runOnUiThread { compose.activity.execute(requireNotNull(store.command(id)) { "$id is not offered" }) }; compose.waitForIdle() }
    private fun shows(tag: String, text: String) = compose.waitUntil("\"$text\" in $tag", 10_000) { compose.onAllNodes(hasText(text, substring = true) and (hasTestTag(tag) or hasAnyAncestor(hasTestTag(tag)))).fetchSemanticsNodes().isNotEmpty() }
    private fun shown(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size
    private fun press(tag: String) { compose.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.OnClick); compose.waitForIdle() }
    private fun tap(tag: String) { compose.onNodeWithTag(tag).performScrollTo().performClick(); compose.waitForIdle() }
    private fun send(text: String, reply: String) { replies += reply; compose.onNodeWithTag("ai-input").performTextReplacement(text); press("ai-send") }
    private fun sent(): JSONArray = requireNotNull(requests.poll(10, TimeUnit.SECONDS)) { "Nothing was sent" }.getJSONArray("messages")
    private fun JSONArray.last() = getJSONObject(length() - 1).getString("content")
    private fun <T> disk(work: (AiChatStore) -> T): T { val chats = AiChatStore(context); return java.io.Closeable(chats::close).use { work(chats) } } // AutoCloseable only from API 29.
    private fun saved(id: String, daysAgo: Double) = disk { it.put(AiSavedChat(id, "Chat $id", System.currentTimeMillis() - (daysAgo * 86_400_000).toLong()), 0,
        listOf(AiSavedMessage(true, "Question $id", AiMessageState.COMPLETE, null), AiSavedMessage(false, "Answer $id", AiMessageState.COMPLETE, null))) }
    private fun ids() = disk { chats -> chats.chats("").map { it.id }.toSet() }
    /** What the next process starts with. */
    private fun next(): Ai = compose.runOnUiThread<Ai> { Ai::class.java.getDeclaredConstructor(Application::class.java).apply { isAccessible = true }.newInstance(context.applicationContext) }

    @Test fun aSuggestedReplySendsExactlyWhatItShowsAndNothingElse() {
        setUp(); run("ai-chat")
        val hidden = "Bus\u200B\u202E" + String(Character.toChars(0xE0041))
        val long = "Tell me about every way to get there, " + "with prices, ".repeat(8) + "and end here"
        send("How do I get there?", "Two ways.\n\n```choices\n- By train\n$hidden\n$long\n```")
        assertEquals("The model is asked for them", AiChoices.INSTRUCTIONS, sent().getJSONObject(0).getString("content"))
        compose.waitUntil(10_000) { shown("ai-choice") == 3 }
        shows("ai-answer", "Two ways."); assertEquals(0, compose.onAllNodesWithText("choices", substring = true).fetchSemanticsNodes().size)
        press("ai-copy")
        compose.runOnUiThread { assertEquals("Two ways.", compose.activity.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString()); store.message = null } // "Copied" covers the replies for a moment.
        val button = compose.onAllNodesWithTag("ai-choice")[2].performScrollTo()
        button.assertTextEquals(long).assertContentDescriptionEquals("Reply: $long").assertHeightIsAtLeast(androidx.compose.ui.unit.Dp(48f))
        // All of it must be readable before it is sent.
        val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        compose.onNode(hasText(long) and hasAnyAncestor(hasTestTag("ai-choice")), useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        layouts.single().run { assertFalse(hasVisualOverflow); assertTrue((0 until lineCount).none(::isLineEllipsized)) }

        // What is being written, and a file waiting with it, are not part of a suggested reply.
        val file = AiFile("notes.txt", text = "my notes")
        compose.runOnUiThread { ai.draft = "Half a thought"; ai.files += file }
        replies += "Buses run daily."
        compose.onAllNodesWithTag("ai-choice")[1].performScrollTo().assertTextEquals("Bus").performClick()
        shows("ai-answer", "Buses run daily.")
        assertEquals("Bus", sent().last())
        compose.runOnUiThread { assertEquals("Half a thought", ai.draft); assertEquals(listOf(file), ai.files.toList()); assertEquals("Bus", ai.chat.messages[2].text) }
        assertEquals("Only the last reply's answers are still open", 0, shown("ai-choice"))
    }

    @Test fun theSwitchTurnsSuggestedRepliesOffAndKeysCanUseThem() {
        setUp(); run("ai-setup")
        compose.onNodeWithTag("ai-suggests").performScrollTo().assertIsOn(); tap("ai-suggests")
        assertFalse(ai.rules.suggests); assertFalse(next().rules.suggests)
        run("ai-chat"); send("Which?", "Pick one.\n```choices\nLeft\nRight\n```")
        shows("ai-answer", "Pick one."); assertEquals(1, sent().length())
        assertEquals(0, shown("ai-choice")); assertEquals(0, compose.onAllNodesWithText("Left", substring = true).fetchSemanticsNodes().size)
        // A reply that is nothing else must not look empty.
        send("Again?", "```choices\nUp\nDown\n```"); shows("ai-answer", "Down"); assertEquals(0, shown("ai-choice")); sent()

        compose.runOnUiThread { ai.rules.suggests = true }
        compose.waitUntil(10_000) { shown("ai-choice") == 2 }
        val keys = InstrumentationRegistry.getInstrumentation()
        fun press(code: Int, meta: Int = 0) {
            val now = SystemClock.uptimeMillis()
            for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) keys.sendKeySync(KeyEvent(now, now, action, code, 0, meta, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD))
            compose.waitForIdle()
        }
        // The buttons are above the message box.
        compose.onNodeWithTag("ai-input").performClick(); compose.waitForIdle()
        for (step in 1..8) { press(KeyEvent.KEYCODE_TAB, KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON); if (compose.onAllNodes(hasTestTag("ai-choice") and isFocused()).fetchSemanticsNodes().isNotEmpty()) break }
        assertEquals("Tab must not write in the message", "", ai.draft)
        val label = compose.onNode(hasTestTag("ai-choice") and isFocused()).fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.Text].single().text
        replies += "Fine."; press(KeyEvent.KEYCODE_ENTER)
        shows("ai-answer", "Fine."); assertEquals(label, sent().last())
        compose.onNodeWithTag("ai-input").assertIsFocused()
    }

    @Test fun aChatIsNamedOnceAfterItsFirstReplyAndANameTheUserGaveStays() {
        setUp(); compose.runOnUiThread { ai.library.saveInstructions("Be brief.") }
        title = { "Title: \"Trains to Rome.\"\nMore" }
        try {
            run("ai-chat"); shows("ai-title-disclosure", "one more request for a short title")
            send("How do I get to Rome?", "By train.\n```choices\nBook it\n```")
            compose.waitUntil(10_000) { compose.onAllNodesWithText("Trains to Rome").fetchSemanticsNodes().isNotEmpty() }
            val asked = titleRequests.poll()!!
            assertEquals("Only the words of the first exchange go along", 2, asked.getJSONArray("messages").length())
            assertEquals("User: How do I get to Rome?\nAssistant: By train.", asked.getJSONArray("messages").last()); assertFalse(asked.toString().contains("Be brief."))
            send("And back?", "The same way."); shows("ai-answer", "The same way.")
            val id = ai.chat.id
            press("ai-open-chats"); shows("ai-chat-row", "Trains to Rome")
            assertTrue("One request for a chat", titleRequests.isEmpty())

            press("ai-chat-rename"); compose.onNodeWithTag("ai-rename-name").assertTextContains("Trains to Rome").performTextReplacement("Holiday\u202E  plans"); press("ai-rename-save")
            shows("ai-chat-row", "Holiday plans"); compose.runOnUiThread { assertEquals("Holiday plans", ai.chat.title) }
            compose.onNodeWithTag("ai-chats-search").performTextReplacement("holiday"); shows("ai-chat-row", "Holiday plans")
            compose.onNodeWithTag("ai-chat-row").performClick(); send("Thanks", "You're welcome."); shows("ai-answer", "You're welcome.")
            disk { compose.waitUntil(10_000) { it.messages(id).size == 6 }; assertEquals("A later message must not undo a name", "Holiday plans", it.chat(id)!!.title) }
            compose.runOnUiThread { ai.newChat(); ai.open(id) }; compose.waitUntil(10_000) { ai.chat.title == "Holiday plans" }
            press("ai-open-chats"); shows("ai-chat-row", "Holiday plans"); press("ai-chat-rename")
            compose.onNodeWithTag("ai-rename-name").performTextReplacement(" "); press("ai-rename-save"); shows("ai-chat-row", "Trains to Rome")
        } finally { compose.runOnUiThread { ai.library.saveInstructions("") } }
    }

    @Test fun aTitleThatFailsOrComesTooLateChangesNothing() {
        setUp(); run("ai-chat")
        send("First question", "First answer"); shows("ai-answer", "First answer")
        assertNotNull(titleRequests.poll(10, TimeUnit.SECONDS)); Thread.sleep(500); compose.waitForIdle()
        compose.runOnUiThread { assertEquals("First question", ai.chat.title); assertNull(ai.problem); assertNull(ai.chat.messages.last().note) }
        title = { "Never asked for" }
        send("Second question", "Second answer"); shows("ai-answer", "Second answer"); Thread.sleep(500)
        assertTrue("A failed title is not asked for again", titleRequests.isEmpty())

        // The user names the chat while its title is on the way.
        val answer = CountDownLatch(1); title = { answer.await(20, TimeUnit.SECONDS); "Too late" }
        press("ai-new"); send("Third question", "Third answer"); shows("ai-answer", "Third answer")
        assertNotNull(titleRequests.poll(10, TimeUnit.SECONDS))
        val id = ai.chat.id
        compose.runOnUiThread { ai.rename(id, "Mine") }; answer.countDown(); Thread.sleep(800); compose.waitForIdle()
        assertEquals("Mine", disk { it.chat(id)!!.title }); compose.runOnUiThread { assertEquals("Mine", ai.chat.title) }
        // A title for a chat that is no longer open still arrives, in the right chat.
        title = { "Fourth topic" }
        press("ai-new"); replies += "Fourth answer"; compose.runOnUiThread { ai.draft = "Fourth question"; ai.send() }
        compose.waitUntil(10_000) { ai.chat.messages.lastOrNull()?.state == AiMessageState.COMPLETE }
        val fourth = ai.chat.id; compose.runOnUiThread { ai.newChat() }
        compose.waitUntil(10_000) { disk { it.chat(fourth)!!.title } == "Fourth topic" }
        compose.runOnUiThread { assertNull(ai.chat.title) }
    }

    @Test fun aShorterTimeSaysHowManyChatsItDeletesAndLeavesPinnedAndOpenOnes() {
        setUp()
        saved("fresh", 1.0); saved("old", 8.0); saved("older", 40.0); saved("ancient", 100.0); saved("kept", 400.0); saved("open", 500.0)
        disk { it.setPinned("kept", true) }
        val all = setOf("fresh", "old", "older", "ancient", "kept", "open")
        run("ai-chats"); assertEquals("Forever is the default", all, ids())
        compose.runOnUiThread { ai.open("open") }; compose.waitUntil(10_000) { ai.chat.id == "open" }
        run("ai-setup"); compose.onNodeWithTag("ai-keep-forever").performScrollTo().assertIsSelected()

        tap("ai-keep-7"); shows("inline-menu", "Delete 3 chats now?")
        compose.onNodeWithTag("ai-keep-longer").performClick(); compose.waitForIdle()
        assertEquals(AiKeep.FOREVER, ai.rules.keep); assertEquals(all, ids())
        tap("ai-keep-90"); shows("inline-menu", "Delete 1 chat now?")
        compose.onNodeWithTag("ai-confirm-shorter").performClick(); compose.waitForIdle()
        compose.waitUntil(10_000) { ids() == all - "ancient" }
        compose.waitUntil("Saved chats that are on screen follow", 10_000) { ai.chats!!.none { it.id == "ancient" } }
        assertEquals(AiKeep.QUARTER, ai.rules.keep)
        // Read as the next process would. A whole second one has another chat open and would delete this one.
        assertEquals(AiKeep.QUARTER, AiChatRules(context.getSharedPreferences("ai", Context.MODE_PRIVATE)).keep)
        tap("ai-keep-30"); shows("inline-menu", "Delete 1 chat now?"); compose.onNodeWithTag("ai-confirm-shorter").performClick()
        compose.waitUntil(10_000) { ids() == setOf("fresh", "old", "kept", "open") }

        // A longer time deletes nothing, so there is nothing to ask.
        tap("ai-keep-90"); compose.waitUntil(10_000) { ai.rules.keep == AiKeep.QUARTER }; assertEquals(0, shown("ai-confirm-shorter"))
        // Time passes: what is too old by then goes when the chats are opened, and only then.
        saved("late", 91.0); assertTrue("late" in ids())
        run("ai-chats"); compose.onNodeWithTag("ai-chats").performScrollToNode(hasTestTag("ai-chats-kept")); shows("ai-chats-kept", "3 months"); compose.waitUntil(10_000) { "late" !in ids() }
        assertEquals(setOf("fresh", "old", "kept", "open"), ids())
        compose.runOnUiThread { ai.newChat() }; run("ai-chats"); compose.waitUntil(10_000) { "open" !in ids() }

        // Without a provider nothing is deleted, and a new one starts with "Forever" again.
        saved("late", 91.0); compose.runOnUiThread { runBlocking { ai.remove() } }
        run("ai-chats"); next(); Thread.sleep(500); assertTrue("late" in ids()); assertEquals(AiKeep.FOREVER, ai.rules.keep)
        setUp(); run("ai-chats"); Thread.sleep(500); assertTrue("late" in ids())
    }

    @Test fun runningAiChatGoesBackToTheLastChatOrStartsANewOne() {
        setUp()
        val minute = 1 / 1440.0
        saved("last", 4 * minute); saved("before", 200 * minute)
        run("ai-chat"); compose.waitUntil(10_000) { ai.chat.id == "last" }; shows("ai-answer", "Answer last")
        // The same chat, once it has been left alone for longer than five minutes.
        compose.runOnUiThread { store.reset(); ai.chat.updated -= 2 * 60_000 }; run("ai-chat")
        shows("ai-disclosure", "are sent to"); assertTrue(ai.chat.messages.isEmpty())
        // Opening one on purpose always shows it, however old it is.
        run("ai-chats"); compose.waitUntil(10_000) { shown("ai-chat-row") == 2 }
        compose.onAllNodesWithTag("ai-chat-row")[1].performClick(); compose.waitUntil(10_000) { ai.chat.id == "before" }; shows("ai-answer", "Answer before")

        // Something unsent stays where it was written.
        compose.runOnUiThread { store.reset(); ai.draft = "Not sent" }; run("ai-chat"); assertEquals("before", ai.chat.id)
        compose.runOnUiThread { store.reset(); ai.draft = ""; ai.rules.newAfter = AiNewAfter.NEVER }; run("ai-chat"); assertEquals("before", ai.chat.id)

        run("ai-setup"); compose.onNodeWithTag("ai-new-after-never").performScrollTo().assertIsSelected()
        tap("ai-opens-new"); assertEquals(0, shown("ai-new-after"))
        compose.runOnUiThread { store.reset() }; run("ai-chat"); compose.waitForIdle(); Thread.sleep(500)
        assertTrue(ai.chat.messages.isEmpty())
        // A chat that Android's end of the app cut off comes back for ten minutes. An older one only if it is wanted.
        next().let { app -> compose.waitUntil(10_000) { app.chat.id == "last" } }
        compose.runOnUiThread { ai.delete("last", "") }; compose.waitUntil(10_000) { ids() == setOf("before") }
        next().let { app -> Thread.sleep(500); assertTrue(app.chat.messages.isEmpty()) }
        compose.runOnUiThread { ai.rules.opensTo = AiOpensTo.RECENT }; Thread.sleep(200)
        next().let { app -> compose.waitUntil(10_000) { app.chat.id == "before" } }
    }

    @Test fun chatsOfEveryOlderVersionOpenAndCanBeNamed() {
        val name = "ai-versions.db"
        val chat = "CREATE TABLE chat (id TEXT PRIMARY KEY, title TEXT NOT NULL, updated INTEGER NOT NULL"
        val message = "CREATE TABLE message (chat TEXT NOT NULL REFERENCES chat(id) ON DELETE CASCADE, position INTEGER NOT NULL, user INTEGER NOT NULL, text TEXT NOT NULL, state TEXT NOT NULL, note TEXT"
        val columns = listOf("" to "", ", settings TEXT" to ", files TEXT", ", settings TEXT" to ", files TEXT, tools TEXT",
            ", settings TEXT, pinned INTEGER NOT NULL DEFAULT 0, search INTEGER NOT NULL DEFAULT 0" to ", files TEXT, tools TEXT, searches TEXT")
        columns.forEachIndexed { index, (chats, messages) ->
            context.deleteDatabase(name)
            SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name).apply { parentFile!!.mkdirs() }, null).use {
                it.execSQL("$chat$chats)"); it.execSQL("$message$messages, PRIMARY KEY (chat, position))")
                it.execSQL("INSERT INTO chat (id, title, updated) VALUES ('a', 'Old title', 5), ('b', 'Other', 20)")
                it.execSQL("INSERT INTO message (chat, position, user, text, state) VALUES ('a', 0, 1, 'hi', 'COMPLETE')")
                if (index == 3) it.execSQL("UPDATE chat SET pinned = 1 WHERE id = 'b'")
                it.version = index + 1
            }
            val opened = AiChatStore(context, name)
            java.io.Closeable(opened::close).use { _ ->
                assertEquals("Version ${index + 1}", "Old title", opened.chat("a")!!.title); assertEquals("hi", opened.messages("a").single().text); assertEquals(index == 3, opened.chat("b")!!.pinned)
                assertTrue(opened.unnamed("a")); assertTrue(opened.name("a", "Topic")); assertFalse(opened.name("a", "Again")); assertEquals("Mine", opened.rename("a", "Mine"))
                opened.put(AiSavedChat("a", "Old title", 6), 1, opened.messages("a") + AiSavedMessage(false, "hello", AiMessageState.COMPLETE, null))
                assertEquals("Mine", opened.chat("a")!!.title); assertEquals("a", opened.chats("mine").single().id); assertEquals("Topic", opened.rename("a", null)); assertNull(opened.rename("gone", "x"))
                // Times are compared as numbers: as text, 6 comes after 10.
                assertEquals(1, opened.expired(10, "")); assertEquals(0, opened.expired(10, "a")); assertEquals(if (index == 3) 1 else 2, opened.expired(100, ""))
                opened.prune(10, ""); assertEquals(listOf("b"), opened.chats("").map(AiSavedChat::id)); assertTrue(opened.messages("a").isEmpty())
            }
        }
        context.deleteDatabase(name)
    }
}
