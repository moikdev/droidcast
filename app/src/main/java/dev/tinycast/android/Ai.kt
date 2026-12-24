package dev.tinycast.android

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.database.sqlite.SQLiteException
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import java.util.UUID

internal data class AiConfig(val provider: AiProvider, val endpoint: AiEndpoint, val model: String, val maxOutput: Int?, val hasKey: Boolean)

internal class AiMessage(val user: Boolean, text: String, state: AiMessageState = AiMessageState.COMPLETE, note: String? = null) {
    var text by mutableStateOf(text)
    var state by mutableStateOf(state)
    var note by mutableStateOf(note)
    fun saved() = AiSavedMessage(user, text, state, note)
}
internal class AiChat(val id: String = UUID.randomUUID().toString(), val title: String? = null, messages: List<AiMessage> = emptyList()) {
    val messages = mutableStateListOf<AiMessage>().apply { addAll(messages) }
    val replying get() = this.messages.lastOrNull()?.state == AiMessageState.REPLYING
    /** Where the first message that a failed save left out or out of date is. Only used by saves. */
    var unsaved = Int.MAX_VALUE
}

internal fun aiProblem(failure: Throwable): String = when (failure) {
    is CancellationException -> throw failure
    is AiFailure -> failure.message!!
    // Nothing from an unexpected exception is shown or logged: it could quote the request.
    else -> "Something went wrong before the reply finished. Try again."
}

/**
 * The one AI provider and the open chat. Shared by every window in the process, so a reply
 * continues through rotation and while the palette is closed. State is only touched on the main thread.
 */
internal class Ai private constructor(private val app: Application) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    // One writer keeps saves, repairs and deletes in the order they were asked for.
    private val disk = Dispatchers.IO.limitedParallelism(1)
    private val prefs = app.getSharedPreferences("ai", Context.MODE_PRIVATE)
    private val keys = AiKeyStore(prefs)
    private val saved = AiChatStore(app)
    private var reply: Job? = null
    private var search: Job? = null
    /** A saved chat on its way to the screen. Anything that changes the open chat first drops it. */
    private var opening: Job? = null

    var config by mutableStateOf(load()); private set
    var chat by mutableStateOf(AiChat()); private set
    /** The message being written. [keepDraft] lets it outlive this process. */
    var draft by mutableStateOf(prefs.getString("draft", null).orEmpty())
    var chats by mutableStateOf<List<AiSavedChat>?>(null); private set
    var hasChats by mutableStateOf(false); private set
    var problem by mutableStateOf<String?>(null)
    var language: String
        get() = prefs.getString("language", null) ?: java.util.Locale.getDefault().getDisplayLanguage(java.util.Locale.ENGLISH)
        set(value) { prefs.edit().putString("language", value).apply() }

    init {
        store {
            saved.repair()
            val recent = saved.chats("").firstOrNull() ?: return@store null
            val age = System.currentTimeMillis() - recent.updated
            // Come back to a chat that was cut off, not to one from another day.
            recent to if (age in 0 until RESUME_MILLIS) saved.messages(recent.id) else null
        }.let { found ->
            scope.launch { if (found.await() != null) hasChats = true }
            opening = scope.launch {
                val (recent, messages) = found.await() ?: return@launch
                if (messages != null) show(recent, messages)
            }
        }
    }

    private fun load(): AiConfig? {
        val provider = AiProvider.entries.firstOrNull { it.id == prefs.getString("provider", null) } ?: return null
        val endpoint = try { AiEndpoint.parse(provider.format, prefs.getString("address", "")!!, prefs.getBoolean("localHttp", false)) } catch (_: AiFailure) { return null }
        val model = prefs.getString("model", "")!!.takeIf(AiProtocol::validModel) ?: return null
        return AiConfig(provider, endpoint, model, prefs.getInt("maxOutput", 0).takeIf { it > 0 }, prefs.contains(AiKeyStore.PREFERENCE))
    }

    /** The key to use for [endpoint]: the one just typed, or the saved one if it belongs to this address. */
    private suspend fun key(endpoint: AiEndpoint, typed: String): String? {
        if (!AiProtocol.validKey(typed)) throw AiFailure("This API key has spaces or characters that a key can't have.")
        if (typed.isNotEmpty()) return typed
        if (config?.let { it.endpoint == endpoint && it.hasKey } == true) return withContext(Dispatchers.IO) { keys.read(endpoint) }
        if (!endpoint.local) throw AiFailure(if (config?.hasKey == true) "Enter an API key for this address. The saved key is only used where you first entered it." else "Enter your API key.")
        return null
    }

    suspend fun models(endpoint: AiEndpoint, typed: String): List<AiModel> = AiClient(endpoint, key(endpoint, typed)).models()

    suspend fun configure(provider: AiProvider, endpoint: AiEndpoint, typed: String, model: AiModel) {
        if (!AiProtocol.validModel(model.id)) throw AiFailure("Enter a model name.")
        val key = key(endpoint, typed)
        // Finishes even if the screen closes: a saved address with the old one still in memory couldn't use its key.
        withContext(NonCancellable) { save(provider, endpoint, key, model) }
    }
    private suspend fun save(provider: AiProvider, endpoint: AiEndpoint, key: String?, model: AiModel) {
        val stored = withContext(Dispatchers.IO) {
            val encrypted = key?.let {
                // A damaged Keystore entry can be replaced, because the key it protected is being replaced too.
                runCatching { keys.encrypt(endpoint, it) }.recoverCatching { _ -> keys.destroy(); keys.encrypt(endpoint, it) }
                    .getOrElse { throw AiFailure("This device couldn't store the API key safely, so it wasn't saved.") }
            }
            val edit = prefs.edit().putString("provider", provider.id).putString("address", endpoint.base).putBoolean("localHttp", endpoint.local)
                .putString("model", model.id).putInt("maxOutput", model.maxOutput ?: 0)
            if (encrypted != null) edit.putString(AiKeyStore.PREFERENCE, encrypted) else edit.remove(AiKeyStore.PREFERENCE)
            edit.commit().also { if (it) offerTextActions(true) }
        }
        if (!stored) throw AiFailure("Couldn't save. Check available storage and try again.")
        if (config?.endpoint != endpoint) stop()
        config = load()
    }

    /** Forgets the provider and its key. Saved chats stay until they are deleted. */
    suspend fun remove() {
        stop()
        config = null
        withContext(NonCancellable + Dispatchers.IO) {
            prefs.edit().clear().commit()
            keys.destroy()
            offerTextActions(false)
        }
    }

    /** Android's text selection menu lists the action only while a provider is set up. */
    private fun offerTextActions(on: Boolean) = app.packageManager.setComponentEnabledSetting(ComponentName(app, TextActionActivity::class.java),
        if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, PackageManager.DONT_KILL_APP)

    suspend fun ask(turns: List<AiTurn>, instructions: String?, update: (String) -> Unit): AiOutcome {
        val config = config ?: throw AiFailure("Add a provider in AI settings first.")
        val key = if (config.hasKey) withContext(Dispatchers.IO) { keys.read(config.endpoint) } else null
        return AiClient(config.endpoint, key).reply(AiRequest(config.model, turns, instructions, config.maxOutput)) { withContext(Dispatchers.Main) { update(it) } }
    }

    // Chat

    fun send() {
        val text = draft.trim()
        if (text.isEmpty() || chat.replying) return
        problem = when {
            text.length > MAX_MESSAGE -> "This message is too long. Use up to ${"%,d".format(MAX_MESSAGE)} characters."
            chat.messages.size + 2 > MAX_MESSAGES -> "This chat is full. Start a new chat."
            else -> null
        }
        if (problem != null) return
        if (chat.messages.isEmpty()) chat = AiChat(chat.id, text.split(Regex("\\s+")).joinToString(" ").let { if (it.length > 60) it.take(59).trimEnd() + "…" else it })
        chat.messages += AiMessage(true, text)
        draft = ""
        answer(1)
    }

    fun retry() {
        if (chat.replying || chat.messages.lastOrNull()?.user != false) return
        chat.messages.removeAt(chat.messages.lastIndex)
        answer(0)
    }

    /** [unsaved] messages before the new reply are written along with it. */
    private fun answer(unsaved: Int) {
        opening?.cancel()
        val current = chat
        val turns = AiProtocol.history(current.messages.filter { it.user || it.state == AiMessageState.COMPLETE }.map { AiTurn(it.user, it.text) })
        val message = AiMessage(false, "", AiMessageState.REPLYING)
        current.messages += message
        val position = current.messages.lastIndex
        save(current, position - unsaved)
        reply = scope.launch {
            var checkpoint = System.nanoTime()
            try {
                val outcome = ask(turns, null) {
                    message.text = it
                    if (System.nanoTime() - checkpoint > CHECKPOINT_NANOS) { checkpoint = System.nanoTime(); save(current, position) }
                }
                message.state = if (outcome.complete) AiMessageState.COMPLETE else AiMessageState.FAILED
                message.note = outcome.note
            } catch (failure: Exception) {
                ensureActive() // A failure that arrives after Stop or Delete must not be shown or saved.
                message.note = aiProblem(failure)
                message.state = AiMessageState.FAILED
            }
            save(current, position)
        }
    }

    fun stop() {
        reply?.cancel()
        val message = chat.messages.lastOrNull()?.takeIf { it.state == AiMessageState.REPLYING } ?: return
        message.state = AiMessageState.STOPPED
        message.note = "Stopped."
        save(chat, chat.messages.lastIndex)
    }

    fun newChat() { opening?.cancel(); stop(); chat = AiChat(); problem = null }

    fun open(id: String) {
        opening?.cancel()
        if (id == chat.id) return
        stop()
        val summary = chats?.firstOrNull { it.id == id }
        val found = store { saved.messages(id) }
        opening = scope.launch {
            val messages = found.await()
            if (messages.isNullOrEmpty() || summary == null) problem = "This chat couldn't be opened."
            else show(summary, messages)
        }
    }
    private fun show(summary: AiSavedChat, messages: List<AiSavedMessage>) {
        chat = AiChat(summary.id, summary.title, messages.map { AiMessage(it.user, it.text, it.state, it.note) })
        problem = null
    }

    fun find(query: String) {
        search?.cancel()
        search = scope.launch {
            // Each search reads every saved message, so typing waits for a pause and drops searches that haven't started.
            if (query.isNotBlank()) delay(SEARCH_DELAY_MILLIS)
            val found = store { saved.chats(query) to saved.any() }
            try { found.await()?.let { (matches, any) -> chats = matches; hasChats = any } } finally { found.cancel() }
        }
    }

    fun delete(id: String, query: String) {
        opening?.cancel()
        if (id == chat.id) newChat()
        store { saved.delete(id) }
        find(query)
    }
    fun deleteAll() {
        newChat()
        store { saved.deleteAll() }
        find("")
    }

    private fun save(chat: AiChat, from: Int) {
        val row = AiSavedChat(chat.id, chat.title.orEmpty(), System.currentTimeMillis())
        val messages = chat.messages.map(AiMessage::saved)
        hasChats = true
        keepDraft()
        store {
            chat.unsaved = minOf(chat.unsaved, from)
            saved.put(row, chat.unsaved, messages)
            chat.unsaved = Int.MAX_VALUE
        }
    }

    fun keepDraft() {
        if (draft != prefs.getString("draft", null).orEmpty()) prefs.edit().apply { if (draft.isEmpty()) remove("draft") else putString("draft", draft) }.apply()
    }

    private fun <T> store(work: () -> T): Deferred<T?> = scope.async(disk) {
        try { work() } catch (_: SQLiteException) {
            withContext(Dispatchers.Main) { problem = "Droidcast couldn't use its saved chats. Check available storage." }
            null
        }
    }

    companion object {
        /** Upstream's limit for one selection, used for one message too. */
        const val MAX_MESSAGE = 32_768
        const val MAX_MESSAGES = 400
        private const val RESUME_MILLIS = 10 * 60_000L
        private const val CHECKPOINT_NANOS = 2_000_000_000L
        private const val SEARCH_DELAY_MILLIS = 150L
        private var instance: Ai? = null
        @Synchronized fun get(app: Application): Ai = instance ?: Ai(app).also { instance = it }
    }
}
