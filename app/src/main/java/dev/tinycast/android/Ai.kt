package dev.tinycast.android

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.database.sqlite.SQLiteException
import android.net.Uri
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import org.json.JSONObject
import java.util.UUID

internal data class AiConfig(val provider: AiProvider, val endpoint: AiEndpoint, val use: AiModelUse, val hasKey: Boolean) {
    val model get() = use.model.id
    /** The model picked for an action or preset, unless it belongs to a provider that is no longer set up. */
    fun use(choice: AiModelChoice?): AiModelUse = choice?.takeIf { it.provider == provider.id }?.use ?: use
}

internal class AiMessage(val user: Boolean, text: String, state: AiMessageState = AiMessageState.COMPLETE, note: KeptText? = null,
                         var files: List<AiFile> = emptyList(), val fileNames: List<String> = files.map { it.name }, tools: List<AiSavedTool> = emptyList(),
                         searches: List<AiSearchUse>? = null) {
    var text by mutableStateOf(text)
    var state by mutableStateOf(state)
    var note by mutableStateOf(note)
    /** Rows that show which MCP tools ran. They never go back to a provider, and what a tool returned is not saved. */
    val toolUses = mutableStateListOf<McpToolUse>().apply { addAll(tools.map(McpToolUse::of)) }
    /** The web searches a provider ran for this reply. Null when web search was off. */
    var searches by mutableStateOf(searches)
    fun saved() = AiSavedMessage(user, text, state, note, fileNames, toolUses.take(MAX_SAVED_TOOLS).map(McpToolUse::saved), searches)
    private companion object { const val MAX_SAVED_TOOLS = 500 }
}
internal class AiChat(val id: String = UUID.randomUUID().toString(), title: String? = null, messages: List<AiMessage> = emptyList(), val settings: AiChatSettings? = null, search: Boolean = false, /** When it was last saved. */ var updated: Long = 0) {
    var title by mutableStateOf(title)
    /** The user turned web search on for this chat. */
    var search by mutableStateOf(search)
    val messages = mutableStateListOf<AiMessage>().apply { addAll(messages) }
    val replying get() = this.messages.lastOrNull()?.state == AiMessageState.REPLYING
    /** Where the first message that a failed save left out or out of date is. Only used by saves. */
    var unsaved = Int.MAX_VALUE
}

internal fun aiProblem(failure: Throwable): KeptText = when (failure) {
    is CancellationException -> throw failure
    is AiFailure -> failure.said
    // Nothing from an unexpected exception is shown or logged: it could quote the request.
    else -> KeptText(R.string.ai_something_went_wrong_before_the_reply)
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
    val mcp = McpManager.get(app)
    val library = AiLibrary(app)
    val rules = AiChatRules(prefs)
    private var reply: Job? = null
    private var search: Job? = null
    /** A saved chat on its way to the screen. Anything that changes the open chat first drops it. */
    private var opening: Job? = null
    /** Requests for a title that are under way, by chat. */
    private val naming = mutableMapOf<String, Job>()

    var config by mutableStateOf(load()); private set
    var chat by mutableStateOf(AiChat()); private set
    /** The message being written. [keepDraft] lets it outlive this process. */
    var draft by mutableStateOf(prefs.getString("draft", null).orEmpty())
    /** The preset the next new chat starts with. Kept like [draft], which was written for a chat with it. */
    private var presetId by mutableStateOf(prefs.getString("preset", null))
    val preset get() = library.content.presets.firstOrNull { it.id == presetId }
    /** What the user chose for the next new chat, instead of what its preset says. Kept with the preset, so a search that was turned off stays off. */
    private var searchChoice by mutableStateOf(if (prefs.contains("presetSearch")) prefs.getBoolean("presetSearch", false) else null)
    val searching get() = if (chat.messages.isNotEmpty()) chat.search else searchChoice ?: (preset?.search == true)
    /** Attached to the message being written. */
    val files = mutableStateListOf<AiFile>()
    var attaching by mutableStateOf(false); private set
    var chats by mutableStateOf<List<AiSavedChat>?>(null); private set
    var hasChats by mutableStateOf(false); private set
    var problem by mutableStateOf<KeptText?>(null)
    var language: String
        get() = prefs.getString("language", null) ?: Languages.device.first().getDisplayLanguage(java.util.Locale.ENGLISH)
        set(value) { prefs.edit().putString("language", value).apply() }

    init {
        mcp.syncAiActive(config != null)
        store {
            saved.repair()
            val recent = saved.recent() ?: return@store null
            val age = System.currentTimeMillis() - recent.updated
            // Come back to a chat that was cut off, not to one from another day, unless the user wants that.
            recent to if (age in 0 until RESUME_MILLIS || !rules.startsNew(recent.updated)) saved.messages(recent.id) to saved.settings(recent.id) else null
        }.let { found ->
            scope.launch { if (found.await() != null) hasChats = true }
            opening = scope.launch {
                val (recent, content) = found.await() ?: return@launch
                // A chosen preset or web search means a new chat was being started. Its draft must not land in the last one.
                if (content != null && preset == null && searchChoice == null) show(recent, content.first, content.second)
                prune()
            }
        }
    }

    private fun load(): AiConfig? {
        val provider = AiProvider.entries.firstOrNull { it.id == prefs.getString("provider", null) } ?: return null
        val endpoint = try { AiEndpoint.parse(provider.format, prefs.getString("address", "")!!, prefs.getBoolean("localHttp", false)) } catch (_: AiFailure) { return null }
        val model = prefs.getString("model", "")!!.takeIf(AiProtocol::validModel) ?: return null
        // "maxOutput" is from before the model's other details were kept.
        val use = runCatching { AiLibraryCodec.use(JSONObject(prefs.getString("use", null)!!)) }.getOrNull()?.takeIf { it.model.id == model }
            ?: AiModelUse(AiModel(model, model, prefs.getInt("maxOutput", 0).takeIf { it > 0 }))
        return AiConfig(provider, endpoint, use, prefs.contains(AiKeyStore.PREFERENCE))
    }

    /** The key to use for [endpoint]: the one just typed, or the saved one if it belongs to this address. */
    private suspend fun key(endpoint: AiEndpoint, typed: String): String? {
        if (!AiProtocol.validKey(typed)) throw AiFailure(R.string.ai_this_api_key_has_spaces_or_characters_that_a)
        if (typed.isNotEmpty()) return typed
        if (config?.let { it.endpoint == endpoint && it.hasKey } == true) return withContext(Dispatchers.IO) { keys.read(endpoint) }
        if (!endpoint.local) throw if (config?.hasKey == true) AiFailure(R.string.ai_enter_an_api_key_for_this_address_the_saved) else AiFailure(R.string.ai_enter_your_api_key)
        return null
    }

    suspend fun models(endpoint: AiEndpoint, typed: String): List<AiModel> = AiClient(endpoint, key(endpoint, typed)).models()

    suspend fun configure(provider: AiProvider, endpoint: AiEndpoint, typed: String, model: AiModel, effort: String? = null) {
        if (!AiProtocol.validModel(model.id)) throw AiFailure(R.string.ai_enter_a_model_name)
        val key = key(endpoint, typed)
        // Finishes even if the screen closes: a saved address with the old one still in memory couldn't use its key.
        withContext(NonCancellable) { save(provider, endpoint, key, model, effort) }
    }
    private suspend fun save(provider: AiProvider, endpoint: AiEndpoint, key: String?, model: AiModel, effort: String?) {
        val stored = withContext(Dispatchers.IO) {
            val encrypted = key?.let {
                // A damaged Keystore entry can be replaced, because the key it protected is being replaced too.
                runCatching { keys.encrypt(endpoint, it) }.recoverCatching { _ -> keys.destroy(); keys.encrypt(endpoint, it) }
                    .getOrElse { throw AiFailure(R.string.ai_this_device_couldnt_store_the_api_key_safely) }
            }
            val edit = prefs.edit().putString("provider", provider.id).putString("address", endpoint.base).putBoolean("localHttp", endpoint.local)
                .putString("model", model.id).putString("use", AiLibraryCodec.encode(AiModelUse(model, effort)).toString())
            if (encrypted != null) edit.putString(AiKeyStore.PREFERENCE, encrypted) else edit.remove(AiKeyStore.PREFERENCE)
            edit.commit().also { if (it) offerIntents(true) }
        }
        if (!stored) throw AiFailure(R.string.ai_couldnt_save_check_available_storage_and_try)
        if (config?.endpoint != endpoint) { stop(); stopNaming() }
        config = load()
        mcp.syncAiActive(config != null)
    }

    /** Forgets the provider and its key. Saved chats stay until they are deleted. */
    suspend fun remove() {
        stop(); stopNaming()
        config = null
        rules.reset()
        files.clear()
        mcp.syncAiActive(false)
        withContext(NonCancellable + Dispatchers.IO) {
            prefs.edit().clear().commit()
            keys.destroy()
            offerIntents(false)
        }
    }

    /** Android's text selection menu and share sheet list Droidcast's AI only while a provider is set up. */
    private fun offerIntents(on: Boolean) = listOf(TextActionActivity::class.java.name, AiFiles.SHARE_ALIAS).forEach {
        app.packageManager.setComponentEnabledSetting(ComponentName(app, it),
            if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, PackageManager.DONT_KILL_APP)
    }

    suspend fun ask(turns: List<AiTurn>, instructions: String?, choice: AiModelChoice?, temperature: Double? = null, update: (String) -> Unit): AiOutcome {
        val config = config ?: throw AiFailure(R.string.ai_add_a_provider_in_ai_settings_first)
        val key = if (config.hasKey) withContext(Dispatchers.IO) { keys.read(config.endpoint) } else null
        return AiClient(config.endpoint, key).reply(request(config.use(choice), turns, instructions).copy(temperature = temperature)) { withContext(Dispatchers.Main) { update(it) } }
    }

    private fun request(use: AiModelUse, turns: List<AiTurn>, instructions: String?) = AiRequest(use.model.id, turns, instructions, use.model.maxOutput, effort = use.effort, provider = config?.provider)

    private suspend fun askWithTools(turns: List<AiTurn>, chatId: String, settings: AiChatSettings?, message: AiMessage, save: () -> Unit, update: (String) -> Unit): AiOutcome {
        val config = config ?: throw AiFailure(R.string.ai_add_a_provider_in_ai_settings_first)
        val key = if (config.hasKey) withContext(Dispatchers.IO) { keys.read(config.endpoint) } else null
        val client = AiClient(config.endpoint, key)
        val use = use(settings, config)
        // The user's own instructions come last, as in Tinycast, so they can qualify the first.
        val instructions = listOfNotNull(AiChoices.INSTRUCTIONS.takeIf { rules.suggests }, settings?.instructions).joinToString("\n\n").ifEmpty { null }
        val search = message.searches != null
        // Each round of tools starts another request, so its searches are added to the earlier ones.
        suspend fun reply(request: AiRequest, update: suspend (String) -> Unit): AiOutcome {
            val earlier = message.searches.orEmpty()
            return client.reply(request.copy(search = search), { withContext(Dispatchers.Main) { message.searches = earlier + it; save() } }, update)
        }
        if (!mcp.enabled) {
            return reply(request(use, turns, instructions)) { withContext(Dispatchers.Main) { update(it) } }
        }
        val last = turns.lastOrNull() ?: return AiOutcome(false, KeptText(R.string.ai_enter_a_message))
        val mention = McpMentions.parse(last.text, mcp.activeSlugs())
        val scopedTurns = if (mention.slug != null) turns.dropLast(1) + last.copy(text = mention.prompt.ifEmpty { last.text }) else turns
        val (tools, connectNotes) = mcp.toolsForTurn(mention.slug)
        val byWireName = tools.associateBy { it.wireName }
        val connectNote = connectNotes.reduceOrNull(KeptText::plus)
        if (tools.isEmpty()) {
            val outcome = reply(request(use, scopedTurns, instructions)) { withContext(Dispatchers.Main) { update(it) } }
            return if (connectNote != null && outcome.note == null) outcome.copy(note = KeptText(R.string.ai_mcp_unavailable, connectNote)) else outcome
        }

        val exchanges = mutableListOf<AiToolExchange>()
        val roundLimit = mcp.rounds.limit
        var resultBytes = 0
        var historyBytes = scopedTurns.sumOf { it.text.toByteArray(Charsets.UTF_8).size }
        var round = 0
        var earlier = "" // What the model wrote before its tool calls is part of the reply.
        while (true) {
            round++
            var roundText = ""
            val outcome = reply(request(use, scopedTurns, instructions).copy(tools = tools, toolExchanges = exchanges)) {
                roundText = it
                withContext(Dispatchers.Main) { update(earlier + it) }
            }
            if (outcome.toolCalls.isEmpty()) {
                return if (connectNote != null && outcome.note == null) outcome.copy(note = KeptText(R.string.ai_some_mcp_servers_were_unavailable, connectNote)) else outcome
            }
            if (roundLimit != null && round > roundLimit) {
                throw AiFailure(KeptText.count(R.plurals.ai_stopped_after_tool_call_rounds_before_the, roundLimit))
            }
            val results = mutableListOf<McpToolResult>()
            for (call in outcome.toolCalls) {
                val tool = byWireName[call.wireName]
                val useIndex = message.toolUses.size
                val serverLabel = tool?.serverName ?: "MCP"
                val toolLabel = tool?.name ?: call.wireName
                message.toolUses += McpToolUse(call.id, serverLabel, toolLabel, McpToolUse.State.RUNNING)
                save() // A tool can change something, so its row must outlive this process.
                val res = if (tool == null) {
                    McpToolResult.failed(call.id, KeptText(R.string.ai_unknown_tool, call.wireName))
                } else if (resultBytes >= McpProtocol.MAX_TURN_RESULT_BYTES) {
                    McpToolResult.failed(call.id, KeptText(R.string.ai_turn_tool_output_limit_reached_no_more_tool))
                } else {
                    val remaining = (McpProtocol.MAX_TURN_RESULT_BYTES - resultBytes).coerceAtMost(McpProtocol.MAX_RESULT_BYTES)
                    try { mcp.invoke(chatId, tool, call.argumentsJson, remaining).copy(callId = call.id) }
                    finally { message.toolUses[useIndex] = message.toolUses[useIndex].copy(state = McpToolUse.State.STOPPED) }
                }
                val contentSize = res.content.toByteArray(Charsets.UTF_8).size
                resultBytes += contentSize
                historyBytes += roundText.toByteArray(Charsets.UTF_8).size + call.argumentsJson.toByteArray(Charsets.UTF_8).size + (call.extra?.length ?: 0) + contentSize
                message.toolUses[useIndex] = McpToolUse(
                    call.id, serverLabel, toolLabel,
                    if (res.isError) McpToolUse.State.FAILED else McpToolUse.State.DONE,
                    if (res.isError) res.problem ?: KeptText.raw(res.content.take(120)) else null
                )
                save()
                results += res
            }
            if (roundText.isNotBlank()) earlier += roundText.trimEnd() + "\n\n"
            exchanges += AiToolExchange(roundText, outcome.toolCalls, results, outcome.output)
            if (historyBytes > McpProtocol.MAX_TURN_HISTORY_BYTES || exchanges.sumOf { it.output?.length ?: 0 } > MAX_OUTPUT) {
                throw AiFailure(R.string.ai_stopped_because_tool_output_filled_this)
            }
        }
    }

    // Chat

    /** What the open chat uses, or what it would start with. Null for a chat saved before chats kept their settings. */
    fun settings(): AiChatSettings? {
        if (chat.messages.isNotEmpty()) return chat.settings
        val config = config ?: return null
        val preset = preset
        return AiChatSettings(preset?.name, preset?.text ?: library.content.instructions.ifBlank { null }, config.endpoint.base, config.use(preset?.choice))
    }
    /** A chat keeps its model only at the address it started with, because another provider has other models. */
    fun use(settings: AiChatSettings?, config: AiConfig): AiModelUse = settings?.takeIf { it.address == config.endpoint.base }?.use ?: config.use
    /** Only a chat without messages can change its preset. */
    fun choosePreset(id: String?) { if (chat.messages.isEmpty()) { opening?.cancel(); keepStart(id); problem = null } }
    private fun keepStart(id: String?, search: Boolean? = null) {
        if (id == presetId && search == searchChoice) return
        presetId = id; searchChoice = search
        prefs.edit().putString("preset", id).apply { if (search == null) remove("presetSearch") else putBoolean("presetSearch", search) }.apply()
    }
    /** Applies from the next message on. A reply that is already streaming is not changed. */
    fun searchWeb(on: Boolean) {
        if (chat.messages.isEmpty()) { opening?.cancel(); keepStart(presetId, on); return }
        chat.search = on
        val id = chat.id
        store { saved.setSearch(id, on) }
    }

    /** Reads files into the message box. Sending them is a separate step. */
    fun attach(uris: List<Uri>) {
        if (config == null) return
        if (attaching) { problem = KeptText(R.string.ai_still_reading_the_last_files_add_these_again); return }
        attaching = true; problem = null
        scope.launch {
            val problems = mutableListOf<KeptText>()
            for (uri in uris) {
                if (files.size >= AiFiles.MAX_FILES) { problems += KeptText.count(R.plurals.ai_you_can_attach_up_to_files_to_a_message, AiFiles.MAX_FILES); break }
                try {
                    // A storage app can hang. The read is left behind rather than waited for.
                    val reading = scope.async(Dispatchers.IO) { runCatching { AiFiles.read(app, uri) } }
                    val file = (withTimeoutOrNull(ATTACH_MILLIS) { reading.await() } ?: throw AiFailure(R.string.ai_a_file_took_too_long_to_read_choose_it_again)).getOrThrow()
                    if (config == null) break // AI was turned off while this file was read.
                    fileProblem(listOf(file))?.let { throw AiFailure(it) }
                    if (file.pdf != null) AiDocuments.admit(file, files)
                    files += file
                } catch (failure: Exception) { problems += aiProblem(failure) }
            }
            attaching = false
            if (problems.isNotEmpty()) problem = problems.distinctBy { it.text }.reduce(KeptText::plus)
        }
    }
    /** Why the open chat's model can't take [files], if that is known before asking it. */
    private fun fileProblem(files: List<AiFile>): KeptText? {
        val config = config ?: return null
        val model = use(settings(), config).model
        return when {
            model.images == false && files.any { it.jpeg != null } ->
                KeptText(if (keepsModel(chat)) R.string.ai_doesnt_accept_images_in_this_chat else R.string.ai_doesnt_accept_images_choose_another_model_in, model.id)
            files.any { it.pdf != null } -> AiDocuments.problem(config.provider, model, keepsModel(chat))
            else -> null
        }
    }
    /** Another choice in AI settings or a preset doesn't reach this chat. */
    private fun keepsModel(chat: AiChat) = chat.messages.isNotEmpty() && chat.settings != null && chat.settings.address == config?.endpoint?.base

    fun send() { if (!attaching) send(draft.trim(), files.toList()) { draft = ""; files.clear() } }
    /** Sends one of the short answers under the last reply, and nothing else. What is being written or attached stays. */
    fun choose(answer: String) = send(answer, emptyList()) {}
    private fun send(text: String, files: List<AiFile>, sent: () -> Unit) {
        if (text.isEmpty() || chat.replying) return
        problem = when {
            text.length > MAX_MESSAGE -> KeptText(R.string.ai_this_message_is_too_long_use_up_to, "%,d".format(Languages.locale, MAX_MESSAGE))
            chat.messages.size + 2 > MAX_MESSAGES -> KeptText(R.string.ai_this_chat_is_full_start_a_new_chat)
            else -> fileProblem(files)
        }
        if (problem != null) return
        if (chat.messages.isEmpty()) chat = AiChat(chat.id, AiTitle.cut(text), settings = settings(), search = searching && config?.let(AiSearch::offered) == true).also { keepStart(null) }
        // Only the newest message can be tried again, so older files can go.
        chat.messages.forEach { it.files = emptyList() }
        chat.messages += AiMessage(true, text, files = files)
        sent()
        answer(1)
    }

    fun retry() {
        if (chat.replying || chat.messages.lastOrNull()?.user != false) return
        val question = chat.messages.lastOrNull { it.user }
        if (question != null && question.files.size < question.fileNames.size) {
            problem = KeptText(R.string.ai_attached_files_arent_kept_once_a_chat_closes)
            return
        }
        // The provider may have been changed since these files were sent.
        problem = fileProblem(question?.files.orEmpty())
        if (problem != null) return
        chat.messages.removeAt(chat.messages.lastIndex)
        answer(0)
    }

    /** [unsaved] messages before the new reply are written along with it. */
    private fun answer(unsaved: Int) {
        opening?.cancel()
        val current = chat
        val files = current.messages.last { it.user }.files
        val turns = AiProtocol.history(current.messages.filter { it.user || it.state == AiMessageState.COMPLETE }.map { AiTurn(it.user, it.text) })
            .let { it.dropLast(1) + it.last().copy(files = files) }
        val message = AiMessage(false, "", AiMessageState.REPLYING, searches = if (current.search && config?.let(AiSearch::offered) == true) emptyList() else null)
        current.messages += message
        val position = current.messages.lastIndex
        save(current, position - unsaved)
        reply = scope.launch {
            var checkpoint = System.nanoTime()
            try {
                val outcome = askWithTools(turns, current.id, current.settings, message, { save(current, position) }) {
                    message.text = it
                    if (System.nanoTime() - checkpoint > CHECKPOINT_NANOS) { checkpoint = System.nanoTime(); save(current, position) }
                }
                message.state = if (outcome.complete) AiMessageState.COMPLETE else AiMessageState.FAILED
                message.note = outcome.note
            } catch (failure: Exception) {
                ensureActive() // A failure that arrives after Stop or Delete must not be shown or saved.
                val problem = aiProblem(failure)
                message.note = if ((failure as? AiFailure)?.refused == true) refusal(files, message.searches != null, keepsModel(current))?.plus(problem) ?: problem else problem
                message.state = AiMessageState.FAILED
            }
            message.searches = message.searches?.map(AiSearchUse::ended)
            save(current, position)
            if (message.state == AiMessageState.COMPLETE) name(current)
        }
    }

    /** Asks once, after a chat's first finished reply, for a short title. If that fails, the first message stays the title. */
    private fun name(chat: AiChat) {
        val answer = chat.messages.singleOrNull { !it.user && it.state == AiMessageState.COMPLETE } ?: return
        val question = chat.messages.last { it.user }
        val config = config ?: return
        if (chat.id in naming) return
        naming[chat.id] = scope.launch {
            try {
                if (store { saved.unnamed(chat.id) }.await() != true) return@launch
                var text = ""
                val turn = AiTurn(true, AiTitle.ask(question.text, answer.text))
                val outcome = withTimeoutOrNull(TITLE_MILLIS) { ask(listOf(turn), AiTitle.INSTRUCTIONS, AiModelChoice(config.provider.id, use(chat.settings, config))) { text = it } }
                val title = if (outcome?.complete == true) AiTitle.clean(text) ?: return@launch else return@launch
                if (store { saved.name(chat.id, title) }.await() == true) retitle(chat.id, title)
            } catch (_: Exception) {
                ensureActive() // The chat works without a title, so nothing is said about this.
            } finally { naming.remove(chat.id, coroutineContext.job) }
        }
    }
    private fun stopNaming() { naming.values.toList().forEach(Job::cancel); naming.clear() }
    private fun retitle(id: String, title: String) {
        if (chat.id == id) chat.title = title
        chats = chats?.map { if (it.id == id) it.copy(title = title) else it }
    }
    /** An empty name goes back to the automatic title. */
    fun rename(id: String, name: String) {
        naming.remove(id)?.cancel()
        val title = AiTitle.cut(AiChoices.visible(name)).ifEmpty { null }
        val shown = store { saved.rename(id, title) }
        scope.launch { shown.await()?.let { retitle(id, it) } }
    }

    /** What this message has that a model or account may not take. A chat that has [started] keeps its model. */
    private fun refusal(files: List<AiFile>, searching: Boolean, started: Boolean): KeptText? {
        val images = files.any { it.jpeg != null }; val documents = files.any { it.pdf != null }
        val kinds = when {
            images && documents -> KeptText(if (started) R.string.ai_the_provider_refused_this_message_this_model_new_chat else R.string.ai_the_provider_refused_this_message_this_model)
            images -> KeptText(if (started) R.string.ai_the_provider_refused_this_message_this_model_2_new_chat else R.string.ai_the_provider_refused_this_message_this_model_2)
            documents -> KeptText(if (started) R.string.ai_the_provider_refused_this_message_this_model_3_new_chat else R.string.ai_the_provider_refused_this_message_this_model_3)
            else -> null
        }
        return when {
            !searching -> kinds
            kinds == null -> KeptText(R.string.ai_the_provider_refused_this_message_this_model_4)
            else -> kinds + KeptText(R.string.ai_this_model_or_account_may_not_allow_web)
        }
    }

    fun stop() {
        reply?.cancel()
        val message = chat.messages.lastOrNull()?.takeIf { it.state == AiMessageState.REPLYING } ?: return
        message.state = AiMessageState.STOPPED
        message.note = KeptText(R.string.ai_stopped)
        message.searches = message.searches?.map(AiSearchUse::ended)
        save(chat, chat.messages.lastIndex)
    }

    fun newChat() { opening?.cancel(); startOver() }
    private fun startOver() { stop(); mcp.clearChatGrants(chat.id); chat = AiChat(); keepStart(null); problem = null }

    /**
     * The user ran AI chat: goes back to the last chat or starts a new one, as the settings say. A reply that is still
     * arriving and anything unsent stay as they are.
     */
    fun arrive() {
        val before = opening
        opening = scope.launch {
            // Whatever drops this one must drop a chat that was already on its way, too.
            try { before?.join() } finally { before?.cancel() }
            if (config == null) return@launch
            fun unsent() = draft.isNotBlank() || files.isNotEmpty() || attaching
            if (chat.replying || unsent()) Unit
            else if (chat.messages.isNotEmpty()) { if (rules.startsNew(chat.updated)) startOver() }
            else if (preset == null && searchChoice == null) {
                val found = store { saved.recent()?.takeIf { !rules.startsNew(it.updated) }?.let { Triple(it, saved.messages(it.id), saved.settings(it.id)) } }.await()
                if (found != null && found.second.isNotEmpty() && !unsent()) show(found.first, found.second, found.third)
            }
            prune()
        }
    }

    /** Deletes chats that are older than the user keeps them. Never a pinned one or the open one. */
    fun prune(cutoff: Long? = rules.keep.cutoff(System.currentTimeMillis())) {
        if (cutoff == null || config == null) return
        val open = chat.id
        val done = store { saved.prune(cutoff, open) }
        // Saved chats can still be on screen behind the settings.
        scope.launch { if (done.await() != null) chats = chats?.filter { it.pinned || it.updated >= cutoff || it.id == open } }
    }
    /** How many chats [prune] would delete now. Null when they can't be counted. */
    suspend fun expired(cutoff: Long): Int? { opening?.join(); val open = chat.id; return store { saved.expired(cutoff, open) }.await() }

    fun open(id: String) {
        opening?.cancel()
        if (id == chat.id) return
        stop()
        val found = store { saved.chat(id)?.let { Triple(it, saved.messages(id), saved.settings(id)) } }
        opening = scope.launch {
            val (summary, messages, settings) = found.await()?.takeIf { it.second.isNotEmpty() } ?: run { problem = KeptText(R.string.ai_this_chat_couldnt_be_opened); return@launch }
            show(summary, messages, settings)
        }
    }
    private fun show(summary: AiSavedChat, messages: List<AiSavedMessage>, settings: AiChatSettings?) {
        chat = AiChat(summary.id, summary.title, messages.map { AiMessage(it.user, it.text, it.state, it.note, fileNames = it.files, tools = it.tools, searches = it.searches) }, settings, summary.search, summary.updated)
        keepStart(null)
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
        naming.remove(id)?.cancel()
        if (id == chat.id) newChat()
        store { saved.delete(id) }
        find(query)
    }
    fun setPinned(id: String, on: Boolean, query: String) {
        store { saved.setPinned(id, on) }
        find(query)
    }
    /** Pinned chats stay, and an open one stays open. */
    fun deleteAll() {
        if (chats?.any { it.id == chat.id && it.pinned } != true) newChat()
        stopNaming()
        store { saved.deleteAll() }
        find("")
    }

    private fun save(chat: AiChat, from: Int) {
        chat.updated = System.currentTimeMillis()
        val row = AiSavedChat(chat.id, chat.title.orEmpty(), chat.updated, search = chat.search)
        val messages = chat.messages.map(AiMessage::saved)
        hasChats = true
        keepDraft()
        store {
            chat.unsaved = minOf(chat.unsaved, from)
            saved.put(row, chat.unsaved, messages, chat.settings)
            chat.unsaved = Int.MAX_VALUE
        }
    }

    fun keepDraft() {
        if (draft != prefs.getString("draft", null).orEmpty()) prefs.edit().apply { if (draft.isEmpty()) remove("draft") else putString("draft", draft) }.apply()
    }

    private fun <T> store(work: () -> T): Deferred<T?> = scope.async(disk) {
        try { work() } catch (_: SQLiteException) {
            withContext(Dispatchers.Main) { problem = KeptText(R.string.ai_droidcast_couldnt_use_its_saved_chats_check) }
            null
        }
    }

    companion object {
        /** Upstream's limit for one selection, used for one message too. */
        const val MAX_MESSAGE = 32_768
        const val MAX_MESSAGES = 400
        /** Characters of a provider's own items sent back within one reply. */
        private const val MAX_OUTPUT = 4_000_000
        private const val ATTACH_MILLIS = 30_000L
        private const val RESUME_MILLIS = 10 * 60_000L
        private const val TITLE_MILLIS = 60_000L
        private const val CHECKPOINT_NANOS = 2_000_000_000L
        private const val SEARCH_DELAY_MILLIS = 150L
        private var instance: Ai? = null
        @Synchronized fun get(app: Application): Ai = instance ?: Ai(app).also { instance = it }
    }
}
