package dev.tinycast.android

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject

/** The model a request uses and how hard it should think. Without an [effort], none is sent. */
data class AiModelUse(val model: AiModel, val effort: String? = null)
/** A model picked for one action or preset. It applies only while [provider] is the one that is set up. */
data class AiModelChoice(val provider: String, val use: AiModelUse)
/** Text the user wrote: a text action's prompt or a chat preset's instructions. Blank text on a built-in action means its own prompt. */
data class AiPrompt(val id: String, val name: String, val text: String, val choice: AiModelChoice? = null, /** A chat preset that starts with web search on. */ val search: Boolean = false) {
    /** As a backup holds it. The rest stays on this device. */
    fun portable() = copy(choice = choice?.run { copy(use = use.copy(model = use.model.copy(documents = null))) }, search = false)
}
data class AiContent(val actions: List<AiPrompt> = emptyList(), val presets: List<AiPrompt> = emptyList(), val instructions: String = "") {
    val size get() = actions.size + presets.size + if (instructions.isEmpty()) 0 else 1
}

/** A text action as it runs now: a built-in one with the user's changes, or one the user made. */
internal data class AiAction(val id: String, val name: String, val edited: String?, val choice: AiModelChoice?, val builtIn: TextAction?)

/** One closed format for storage and backups, so a restored library passes the same checks as a saved one. Only [encode] and [decode] with device set keep what [AiPrompt.portable] leaves out. */
internal object AiLibraryCodec {
    const val ACTION = "ai-action:"
    const val PRESET = "ai-preset:"
    const val MAX_ITEMS = 100
    const val MAX_NAME = 60
    const val MAX_TEXT = 8_000
    private val suffix = Regex("[A-Za-z0-9_-]{1,80}")

    fun validate(item: AiPrompt) {
        require(item.name.isNotBlank()) { tr(R.string.ai_give_it_a_name_first) }
        require(item.name.length <= MAX_NAME && item.name.none(Char::isISOControl)) { trCount(R.plurals.ai_use_a_name_of_up_to_characters, MAX_NAME) }
        require(item.text.isNotBlank() || TextAction.entries.any { it.id == item.id }) { tr(R.string.ai_write_the_instructions_first) }
        text(item.text)
    }
    fun text(value: String) = require(value.length <= MAX_TEXT) { tr(R.string.ai_use_up_to_characters, "%,d".format(Languages.locale, MAX_TEXT)) }

    fun encode(content: AiContent, device: Boolean = false): JSONObject = JSONObject().put("actions", items(content.actions, device)).put("presets", items(content.presets, device)).put("instructions", content.instructions)
    private fun items(values: List<AiPrompt>, device: Boolean) = JSONArray().apply {
        values.map { if (device) it else it.portable() }.forEach { put(JSONObject().put("id", it.id).put("name", it.name).put("text", it.text).put("model", it.choice?.let { choice -> encode(choice.use).put("provider", choice.provider) } ?: JSONObject()).apply { if (it.search) put("search", true) }) }
    }
    fun encode(use: AiModelUse): JSONObject = JSONObject().put("id", use.model.id).put("maxOutput", use.model.maxOutput ?: 0).put("efforts", JSONArray(use.model.efforts))
        .put("images", when (use.model.images) { true -> "yes"; false -> "no"; null -> "unknown" }).put("effort", use.effort.orEmpty())
        .apply { use.model.documents?.let { put("documents", it) } }

    /** Throws [IllegalArgumentException] or a JSON error for anything [encode] would not write. */
    fun decode(value: JSONObject, device: Boolean = false): AiContent {
        keys(value, setOf("actions", "presets", "instructions"))
        val instructions = string(value, "instructions").also(::text)
        return AiContent(items(value.getJSONArray("actions"), ACTION, device), items(value.getJSONArray("presets"), PRESET, device), instructions)
    }
    private fun items(array: JSONArray, prefix: String, device: Boolean): List<AiPrompt> {
        require(array.length() <= MAX_ITEMS) { tr(R.string.ai_too_many_ai_actions_or_presets) }
        return (0 until array.length()).map { index ->
            val item = array.getJSONObject(index)
            keys(item, setOf("id", "name", "text", "model"), if (device) "search" else null)
            val model = item.getJSONObject("model")
            val choice = if (model.length() == 0) null else {
                keys(model, setOf("provider", "id", "maxOutput", "efforts", "images", "effort"), if (device) "documents" else null)
                val provider = string(model, "provider")
                require(AiProvider.entries.any { it.id == provider }) { tr(R.string.ai_unknown_ai_provider) }
                AiModelChoice(provider, use(model))
            }
            AiPrompt(string(item, "id"), string(item, "name"), string(item, "text"), choice, item.opt("search") == true).also {
                require(it.id.startsWith(prefix) && suffix.matches(it.id.removePrefix(prefix)) || prefix == ACTION && TextAction.entries.any { action -> action.id == it.id }) { tr(R.string.ai_invalid_ai_action_or_preset) }
                validate(it)
            }
        }.also { require(it.map(AiPrompt::id).distinct().size == it.size) { tr(R.string.ai_duplicate_ai_action_or_preset) } }
    }
    fun use(value: JSONObject): AiModelUse {
        val id = string(value, "id")
        require(AiProtocol.validModel(id)) { tr(R.string.ai_invalid_ai_model) }
        val maxOutput = value.get("maxOutput")
        require(maxOutput is Int && maxOutput >= 0) { tr(R.string.ai_invalid_ai_model) }
        val list = value.getJSONArray("efforts")
        val efforts = (0 until list.length()).map { list.get(it) }.filterIsInstance<String>()
        require(efforts.size == list.length() && efforts.distinct().size == efforts.size && efforts.all { it in AiEffort.labels }) { tr(R.string.ai_invalid_ai_model) }
        val images = when (string(value, "images")) { "yes" -> true; "no" -> false; "unknown" -> null; else -> throw IllegalArgumentException(tr(R.string.ai_invalid_ai_model)) }
        val effort = string(value, "effort").ifEmpty { null }
        require(effort == null || effort in AiEffort.labels) { tr(R.string.ai_invalid_ai_model) }
        return AiModelUse(AiModel(id, id, maxOutput.takeIf { it > 0 }, efforts, images, value.opt("documents") as? Boolean), effort)
    }
    private fun keys(value: JSONObject, allowed: Set<String>, optional: String? = null) = require(value.keys().asSequence().toSet().let { if (optional == null) it else it - optional } == allowed) { tr(R.string.ai_unexpected_or_missing_ai_fields) }
    private fun string(value: JSONObject, key: String): String = value.get(key) as? String ?: throw IllegalArgumentException(tr(R.string.ai_unexpected_or_missing_ai_fields))
}

internal object AiEffort {
    /** Every level either API format names, lowest first. */
    val labels = linkedMapOf("none" to R.string.ai_effort_none, "minimal" to R.string.ai_minimal, "low" to R.string.ai_low, "medium" to R.string.ai_medium, "high" to R.string.ai_high, "xhigh" to R.string.ai_extra_high, "max" to R.string.ai_maximum)
    fun label(level: String) = tr(labels.getValue(level))
    /** One text for each level, because the words around it change with it in other languages. */
    fun describe(model: String, level: String?): String = when (level) {
        "none" -> tr(R.string.ai_no_effort, model); "minimal" -> tr(R.string.ai_minimal_effort, model); "low" -> tr(R.string.ai_low_effort, model); "medium" -> tr(R.string.ai_medium_effort, model)
        "high" -> tr(R.string.ai_high_effort, model); "xhigh" -> tr(R.string.ai_extra_high_effort, model); "max" -> tr(R.string.ai_maximum_effort, model); else -> model
    }
    private val openAi = Regex("(o[1-9]|gpt-([5-9]|[1-9][0-9])).*")
    private val gemini = Regex("(models/)?gemini-(2\\.5|[3-9]).*")
    private val common = listOf("low", "medium", "high")

    /**
     * The levels to offer, or none where effort doesn't apply or can't be known. Anthropic and OpenRouter list them for each model.
     * OpenAI and Gemini don't, so their reasoning models get the levels that nearly all of them take.
     */
    fun levels(provider: AiProvider, model: AiModel): List<String> = when (provider) {
        AiProvider.OPENAI -> if (openAi.matches(model.id) && "chat" !in model.id) common else emptyList()
        AiProvider.GEMINI -> if (gemini.matches(model.id) && listOf("image", "tts", "audio", "live").none { it in model.id }) common else emptyList()
        AiProvider.ANTHROPIC, AiProvider.OPENROUTER -> model.efforts
        AiProvider.CUSTOM -> emptyList()
    }

    /** From one entry of a model list. */
    fun parse(model: JSONObject): List<String> {
        model.optJSONObject("capabilities")?.optJSONObject("effort")?.let { effort ->
            return if (effort.opt("supported") != true) emptyList() else labels.keys.filter { effort.optJSONObject(it)?.opt("supported") == true }
        }
        val parameters = model.optJSONArray("supported_parameters") ?: return emptyList()
        if ((0 until parameters.length()).none { parameters.opt(it) == "reasoning_effort" }) return emptyList()
        val named = model.optJSONObject("reasoning")?.optJSONArray("supported_efforts") ?: return common
        return labels.keys.filter { level -> (0 until named.length()).any { named.opt(it) == level } }
    }
}

/** Text actions, chat presets and custom instructions. They are the user's content, kept with notes and snippets and apart from the provider and its key. */
internal class AiLibrary(context: Context) {
    private val prefs = context.getSharedPreferences("palette", Context.MODE_PRIVATE)
    var content by mutableStateOf(load()); private set
    // SharedPreferences holds listeners weakly, so this one needs a field.
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key -> if (key == null || key == KEY) content = load() }
    init { prefs.registerOnSharedPreferenceChangeListener(listener) }

    val actions: List<AiAction> get() {
        val saved = content.actions.associateBy { it.id }
        return TextAction.entries.map { action -> saved[action.id].let { AiAction(action.id, action.label, it?.text?.ifBlank { null }, it?.choice, action) } } +
            content.actions.filter { it.id.startsWith(AiLibraryCodec.ACTION) }.map { AiAction(it.id, it.name, it.text, it.choice, null) }
    }
    fun action(id: String): AiAction? = actions.firstOrNull { it.id == id }

    fun save(item: AiPrompt) {
        AiLibraryCodec.validate(item)
        fun put(list: List<AiPrompt>): List<AiPrompt> {
            val next = if (list.any { it.id == item.id }) list.map { if (it.id == item.id) item else it } else list + item
            require(next.size <= AiLibraryCodec.MAX_ITEMS) { trCount(R.plurals.ai_delete_one_first_droidcast_keeps_up_to, AiLibraryCodec.MAX_ITEMS) }
            return next
        }
        write(if (item.id.startsWith(AiLibraryCodec.PRESET)) content.copy(presets = put(content.presets)) else content.copy(actions = put(content.actions)))
    }
    fun saveInstructions(text: String) { AiLibraryCodec.text(text); write(content.copy(instructions = text.trim())) }
    /** Deletes an action or preset. A built-in action goes back to its own prompt and model. */
    fun delete(id: String) {
        val next = content.copy(actions = content.actions.filter { it.id != id }, presets = content.presets.filter { it.id != id })
        if (next != content) write(next)
    }
    private fun write(next: AiContent) {
        PalettePreferences.write(prefs, KEY, encode(next))
        content = next
    }
    private fun load() = runCatching { AiLibraryCodec.decode(JSONObject(prefs.getString(KEY, null)!!), device = true) }.getOrDefault(AiContent())

    companion object {
        const val KEY = "aiLibrary"
        fun encode(content: AiContent) = AiLibraryCodec.encode(content, device = true).toString()
    }
}
