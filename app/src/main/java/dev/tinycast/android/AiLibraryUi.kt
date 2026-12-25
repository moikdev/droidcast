@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dev.tinycast.android

import android.app.Application
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.util.UUID

/** What the open editor changes. Kept apart from saved instance state, because prompts can be long. */
internal class AiEditor(app: Application) : AndroidViewModel(app) {
    private val ai = Ai.get(app)
    private var listing: Job? = null
    /** An action or preset id, a bare prefix for a new one, [INSTRUCTIONS], or null when closed. */
    var target by mutableStateOf<String?>(null); private set
    var name by mutableStateOf("")
    var text by mutableStateOf("")
    private var typed by mutableStateOf("")
    private var typedFor by mutableStateOf<String?>(null)
    /** Blank once another provider is set up, because a model name belongs to the provider it was entered for. */
    val model get() = typed.takeIf { typedFor == ai.config?.provider?.id }.orEmpty()
    var effort by mutableStateOf<String?>(null)
    /** A preset that starts chats with web search on. */
    var search by mutableStateOf(false)
    var models by mutableStateOf<List<AiModel>>(emptyList()); private set
    var choosing by mutableStateOf(false)
    var loading by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null)
    /** The saved choice. It is kept when it belongs to another provider and no new model is picked. */
    var saved by mutableStateOf<AiModelChoice?>(null); private set
    val foreign get() = saved?.takeIf { it.provider != ai.config?.provider?.id }

    val builtIn get() = TextAction.entries.firstOrNull { it.id == target }
    val preset get() = target?.startsWith(AiLibraryCodec.PRESET) == true
    val isNew get() = target == AiLibraryCodec.ACTION || target == AiLibraryCodec.PRESET

    fun open(id: String) {
        val item = ai.library.content.run { actions + presets }.firstOrNull { it.id == id }
        close()
        target = id; error = null; choosing = false; models = emptyList()
        name = builtIn?.label ?: item?.name.orEmpty()
        text = if (id == INSTRUCTIONS) ai.library.content.instructions else item?.text.orEmpty().ifBlank { builtIn?.let(TextActionPrompt::task).orEmpty() }
        saved = item?.choice; search = item?.search == true
        changeModel(saved?.takeIf { foreign == null }?.use?.model?.id.orEmpty())
        effort = saved?.takeIf { foreign == null }?.use?.effort
    }
    /** A model list that is still loading belongs to the editor that asked for it. */
    fun close() { listing?.cancel(); target = null }
    fun changeModel(value: String) { typed = value; typedFor = ai.config?.provider?.id; error = null }
    fun loadModels() {
        val config = ai.config ?: return
        if (loading) return
        loading = true; error = null
        listing = viewModelScope.launch {
            try {
                models = ai.models(config.endpoint, "")
                if (models.isEmpty()) error = "This provider returned no models. Type the model name instead." else choosing = true
            } catch (failure: Exception) { ensureActive(); error = aiProblem(failure) } finally { loading = false }
        }
    }
    /** What is known about the typed model: from the loaded list, or from when it was picked before. */
    private fun known(config: AiConfig): AiModel {
        val id = model.trim()
        return models.firstOrNull { it.id == id } ?: saved?.takeIf { foreign == null }?.use?.model?.takeIf { it.id == id } ?: config.use.model.takeIf { it.id == id } ?: AiModel(id, id)
    }
    val efforts: List<String> get() = ai.config?.takeIf { model.isNotBlank() }?.let { AiEffort.levels(it.provider, known(it)) }.orEmpty()
    private fun choice(): AiModelChoice? {
        val id = model.trim()
        val config = ai.config
        if (id.isEmpty() || config == null) return foreign
        require(AiProtocol.validModel(id)) { "Enter a model name without spaces" }
        return AiModelChoice(config.provider.id, AiModelUse(known(config).copy(name = id), effort?.takeIf { it in efforts }))
    }
    fun save() {
        val id = target ?: return
        try {
            if (id == INSTRUCTIONS) ai.library.saveInstructions(text)
            else {
                val choice = choice()
                val own = builtIn
                val body = if (own != null && text.trim() == TextActionPrompt.task(own)) "" else text.trim()
                if (own != null && text.isBlank()) throw IllegalArgumentException("Write the instructions first")
                if (own != null && body.isEmpty() && choice == null) ai.library.delete(id)
                else ai.library.save(AiPrompt(if (isNew) id + UUID.randomUUID() else id, name.trim(), body, choice, search))
            }
            close()
        } catch (failure: IllegalArgumentException) { error = failure.message }
    }
    companion object { const val INSTRUCTIONS = "instructions" }
}

/** The list of actions, presets and instructions, or the editor for one of them. */
@Composable
internal fun AiLibrarySection(store: PaletteStore, embedded: Boolean, back: () -> Unit) {
    val ai = store.ai
    val editor = viewModel<AiEditor>()
    if (editor.target != null) { AiEditorForm(ai, editor, embedded) { store.delete(it) }; return }
    if (!embedded) { Shell("Actions and presets", "Saved on this device and in your backups. A prompt is sent only when you use it.", back) { AiLibraryList(ai, editor) }; return }
    HorizontalDivider(color = PaletteTheme.separator, modifier = Modifier.padding(vertical = 20.dp))
    AiLibraryList(ai, editor)
}

@Composable
private fun AiLibraryList(ai: Ai, editor: AiEditor) {
    val content = ai.library.content
    val config = ai.config
    if (config == null) {
        Text(if (content.size == 0) "Add a provider in AI settings to make text actions, chat presets and custom instructions."
            else "Your text actions, chat presets and custom instructions are kept. Add a provider in AI settings to use them.",
            fontSize = 13.sp, lineHeight = 19.sp, color = PaletteTheme.secondary, modifier = Modifier.testTag("ai-library-off"))
        return
    }
    AiListHeading("Text actions", "Each action is a command you can search for, and give an alias or shortcut.")
    ai.library.actions.forEach { action ->
        val detail = listOfNotNull(if (action.builtIn != null && action.edited != null) "Edited" else if (action.builtIn == null) action.edited else null, modelNote(config, action.choice))
        AiLibraryRow(action.name, detail.joinToString(" · ").ifEmpty { "Built in" }, "ai-library-${action.id}") { editor.open(action.id) }
    }
    AiAddButton("Add text action…", "ai-add-action") { editor.open(AiLibraryCodec.ACTION) }
    AiListHeading("Chat presets", "Instructions and a model you can pick when you start a chat.")
    content.presets.forEach { preset ->
        AiLibraryRow(preset.name, listOfNotNull(modelNote(config, preset.choice), "Web search".takeIf { preset.search && AiSearch.offered(config) }, preset.text).joinToString(" · "), "ai-library-preset") { editor.open(preset.id) }
    }
    AiAddButton("Add chat preset…", "ai-add-preset") { editor.open(AiLibraryCodec.PRESET) }
    AiListHeading("Custom instructions", "Sent with each new chat that has no preset.")
    AiLibraryRow(content.instructions.ifBlank { "None" }, "", "ai-library-instructions") { editor.open(AiEditor.INSTRUCTIONS) }
}

private fun modelNote(config: AiConfig, choice: AiModelChoice?): String? = choice?.takeIf { it.provider == config.provider.id }?.use?.let(::describe)
private fun describe(use: AiModelUse) = use.model.id + use.effort?.let { ", ${AiEffort.labels[it]?.lowercase()} effort" }.orEmpty()

/** Nothing is shown for a model that takes no effort setting, or for which that can't be known. */
@Composable
internal fun AiEffortChips(levels: List<String>, selected: String?, tag: String, change: (String?) -> Unit) {
    if (levels.isEmpty()) return
    Text("Reasoning effort", fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
    FlowRow(Modifier.padding(top = 4.dp), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(4.dp)) {
        AiChip("Default", selected !in levels, "$tag-default") { change(null) }
        levels.forEach { AiChip(AiEffort.labels.getValue(it), selected == it, "$tag-$it") { change(it) } }
    }
    Text("Higher levels can take longer and cost more. If the provider refuses a level, choose Default.", fontSize = 12.sp, lineHeight = 17.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 4.dp))
}

@Composable
private fun AiListHeading(title: String, detail: String) {
    Text(title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp).semantics { heading() })
    Text(detail, fontSize = 12.sp, lineHeight = 18.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 4.dp, bottom = 6.dp))
}
@Composable
private fun AiLibraryRow(title: String, detail: String, tag: String, open: () -> Unit) = Row(Modifier.fillMaxWidth()
    .clickable(role = Role.Button, onClickLabel = "Edit", onClick = open).heightIn(min = 52.dp).padding(vertical = 7.dp).testTag(tag), verticalAlignment = Alignment.CenterVertically) {
    Column(Modifier.weight(1f)) {
        Text(title, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (detail.isNotEmpty()) Text(detail.replace(Regex("\\s+"), " "), fontSize = 12.sp, lineHeight = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 2.dp))
    }
    Text("Edit", fontSize = 13.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(start = 12.dp))
}
@Composable
private fun AiAddButton(label: String, tag: String, click: () -> Unit) =
    OutlinedButton(onClick = click, modifier = Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 20.dp).heightIn(min = 48.dp).testTag(tag)) { Text(label) }

/** Shown only in a chat without messages, because a chat keeps what it started with. */
@Composable
internal fun AiPresetPicker(ai: Ai, manage: () -> Unit) {
    var choosing by remember { mutableStateOf(false) }
    val presets = ai.library.content.presets
    OutlinedButton(onClick = { if (presets.isEmpty()) manage() else choosing = true }, modifier = Modifier.padding(top = 14.dp).heightIn(min = 48.dp).testTag("ai-preset")) {
        Text(if (presets.isEmpty()) "Add chat presets…" else "Preset: ${ai.preset?.name ?: "None"}")
    }
    ai.settings()?.instructions?.let { Text(if (ai.preset == null) "Your custom instructions are sent too." else "Sent with each message: ${it.replace(Regex("\\s+"), " ")}", maxLines = 3, overflow = TextOverflow.Ellipsis,
        fontSize = 12.sp, lineHeight = 18.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 6.dp).testTag("ai-preset-note")) }
    PaletteChoiceMenu(choosing, { choosing = false }, listOf(PaletteChoice("ai-preset-none", "No preset", checked = ai.preset == null) { ai.choosePreset(null); choosing = false }) + presets.map {
        PaletteChoice(it.id, it.name, checked = ai.preset?.id == it.id) { ai.choosePreset(it.id); choosing = false }
    } + PaletteChoice("ai-preset-manage", "Edit presets…", icon = "settings") { choosing = false; manage() }, title = "Start with a preset")
}

/** What the open chat keeps using, so an older chat never looks like it follows the current settings. */
@Composable
internal fun AiChatCaption(ai: Ai, config: AiConfig) {
    val settings = ai.chat.settings
    val moved = settings != null && settings.address != config.endpoint.base
    Text(listOfNotNull(settings?.preset, describe(ai.use(settings, config)), if (settings?.instructions != null && settings.preset == null) "Custom instructions" else null).joinToString(" · ") +
        if (moved) "\nThis chat started with ${settings!!.use.model.id} at another address." else "",
        fontSize = 12.sp, lineHeight = 17.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(bottom = 6.dp).testTag("ai-chat-settings"))
}

@Composable
private fun AiEditorForm(ai: Ai, editor: AiEditor, embedded: Boolean, delete: (String) -> Unit) {
    val builtIn = editor.builtIn
    val instructions = editor.target == AiEditor.INSTRUCTIONS
    val kind = if (editor.preset) "preset" else "action"
    var deleting by remember { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current // The list needs the room.
    val title = when { instructions -> "Custom instructions"; builtIn != null -> builtIn.label; editor.isNew -> "New ${if (editor.preset) "chat preset" else "text action"}"; else -> "Edit $kind" }
    val subtitle = when {
        instructions -> "Sent with every message of a new chat that has no preset. A chat keeps the ones it started with. Text actions don't use them."
        editor.preset -> "A preset's instructions are sent with each message, instead of your custom instructions. A chat keeps the ones it started with."
        else -> "Droidcast adds a rule that the reply is only the new text, then sends your prompt and the text you choose."
    }
    Shell(title, subtitle, editor::close, embedded = embedded, backLabel = "Back to actions and presets", footer = {
        Column(Modifier.fillMaxWidth()) {
            // Beside the button that causes it. The end of a long form can be off the screen.
            editor.error?.let { AiNote(it, true, "ai-edit-error") }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (!editor.isNew && !instructions && builtIn == null) TextButton(onClick = { deleting = true }, modifier = Modifier.heightIn(min = 48.dp).testTag("ai-edit-delete")) { Text("Delete…") }
                Spacer(Modifier.weight(1f))
                if (embedded) TextButton(onClick = editor::close, modifier = Modifier.heightIn(min = 48.dp).testTag("ai-edit-cancel")) { Text("Cancel") }
                Button(onClick = editor::save, modifier = Modifier.heightIn(min = 48.dp).testTag("ai-edit-save")) { Text("Save") }
            }
        }
    }) {
        if (!instructions && builtIn == null) Field("Name", editor.name, { editor.name = it.filterNot(Char::isISOControl).take(AiLibraryCodec.MAX_NAME); editor.error = null },
            if (editor.preset) "Travel planner" else "Make it friendlier", "ai-edit-name")
        OutlinedTextField(editor.text, { editor.text = it; editor.error = null }, label = { Text(if (instructions || editor.preset) "Instructions" else "Prompt", fontSize = 12.sp) },
            placeholder = { Text(if (instructions || editor.preset) "Answer in plain language and keep it short." else "Rewrite the text so it sounds friendlier.", fontSize = 13.sp) },
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences), shape = RoundedCornerShape(10.dp), textStyle = TextStyle(fontSize = 14.sp, lineHeight = 21.sp),
            modifier = Modifier.padding(top = 8.dp).paletteFocusBookmark().fillMaxWidth().heightIn(min = 120.dp, max = 240.dp).testTag("ai-edit-text"))
        if (builtIn == TextAction.TRANSLATE) Text("${TextActionPrompt.LANGUAGE} becomes the language you pick when you run it.", fontSize = 12.sp, lineHeight = 17.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 4.dp))
        if (builtIn != null && editor.text.trim() != TextActionPrompt.task(builtIn)) TextButton(onClick = { editor.text = TextActionPrompt.task(builtIn); editor.error = null },
            modifier = Modifier.heightIn(min = 48.dp).testTag("ai-edit-default")) { Text("Use the original prompt") }
        val config = ai.config
        if (!instructions && config != null) {
            AiExactField("Model", editor.model, editor::changeModel, "Same as AI settings (${config.model})", "ai-edit-model", Modifier.padding(top = 8.dp))
            editor.foreign?.let { other -> AiNote("${other.use.model.id} belongs to ${AiProvider.entries.first { it.id == other.provider }.label}, so the model in AI settings is used.", false, "ai-edit-foreign") }
            TextButton(onClick = { keyboard?.hide(); editor.loadModels() }, enabled = !editor.loading, modifier = Modifier.heightIn(min = 48.dp).testTag("ai-edit-models")) { Text(if (editor.loading) "Loading models…" else "Choose from the provider's list…") }
            PaletteChoiceMenu(editor.choosing, { editor.choosing = false }, listOf(PaletteChoice("ai-model-default", "Same as AI settings", checked = editor.model.isBlank()) { editor.changeModel(""); editor.choosing = false }) + editor.models.map {
                PaletteChoice("ai-model-${it.id}", it.name, checked = it.id == editor.model) { editor.changeModel(it.id); editor.choosing = false }
            }, title = "Choose a model", searchable = true, list = MenuList.MODELS)
            AiEffortChips(editor.efforts, editor.effort, "ai-edit-effort") { editor.effort = it }
            if (editor.preset && AiSearch.offered(config)) AiSearchPresetSwitch(config.provider, editor.search) { editor.search = it }
        }
    }
    PaletteChoiceMenu(deleting, { deleting = false }, listOf(
        PaletteChoice("ai-confirm-delete-item", "Delete $kind", icon = "trash") { deleting = false; editor.target?.let(delete); editor.close() },
        PaletteChoice("ai-keep-item", "Keep $kind", icon = "close") { deleting = false }), title = "Delete “${editor.name}”?")
}
