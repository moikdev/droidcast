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
import androidx.compose.ui.platform.LocalDensity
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
    var error by mutableStateOf<KeptText?>(null)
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
        name = item?.name.orEmpty()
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
                if (models.isEmpty()) error = KeptText(R.string.ai_this_provider_returned_no_models_type_the) else choosing = true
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
        require(AiProtocol.validModel(id)) { tr(R.string.ai_enter_a_model_name_without_spaces) }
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
                if (own != null && text.isBlank()) throw IllegalArgumentException(tr(R.string.ai_write_the_instructions_first))
                if (own != null && body.isEmpty() && choice == null) ai.library.delete(id)
                else ai.library.save(AiPrompt(if (isNew) id + UUID.randomUUID() else id, own?.storedName ?: name.trim(), body, choice, search))
            }
            close()
        } catch (failure: IllegalArgumentException) { error = failure.message?.let(KeptText::raw) }
    }
    companion object { const val INSTRUCTIONS = "instructions" }
}

/** The list of actions, presets and instructions, or the editor for one of them. */
@Composable
internal fun AiLibrarySection(store: PaletteStore, embedded: Boolean, back: () -> Unit) {
    val ai = store.ai
    val editor = viewModel<AiEditor>()
    if (editor.target != null) { AiEditorForm(ai, editor, embedded) { store.delete(it) }; return }
    if (!embedded) { Shell(tr(R.string.ai_actions_and_presets), tr(R.string.ai_saved_on_this_device_and_in_your_backups_a), back) { AiLibraryList(ai, editor) }; return }
    HorizontalDivider(color = PaletteTheme.separator, modifier = Modifier.padding(vertical = 20.dp))
    AiLibraryList(ai, editor)
}

@Composable
private fun AiLibraryList(ai: Ai, editor: AiEditor) {
    val content = ai.library.content
    val config = ai.config
    if (config == null) {
        Text(if (content.size == 0) tr(R.string.ai_add_a_provider_in_ai_settings_to_make_text)
            else tr(R.string.ai_your_text_actions_chat_presets_and_custom),
            fontSize = 13.sp, lineHeight = 19.sp, color = PaletteTheme.secondary, modifier = Modifier.testTag("ai-library-off"))
        return
    }
    AiListHeading(tr(R.string.ai_text_actions), tr(R.string.ai_each_action_is_a_command_you_can_search_for))
    ai.library.actions.forEach { action ->
        val detail = listOfNotNull(if (action.builtIn != null && action.edited != null) tr(R.string.ai_edited) else if (action.builtIn == null) action.edited else null, modelNote(config, action.choice))
        AiLibraryRow(action.name, detail.joinToString(" · ").ifEmpty { tr(R.string.ai_built_in) }, "ai-library-${action.id}") { editor.open(action.id) }
    }
    AiAddButton(tr(R.string.ai_add_text_action), "ai-add-action") { editor.open(AiLibraryCodec.ACTION) }
    AiListHeading(tr(R.string.ai_chat_presets), tr(R.string.ai_instructions_and_a_model_you_can_pick_when))
    content.presets.forEach { preset ->
        AiLibraryRow(preset.name, listOfNotNull(modelNote(config, preset.choice), tr(R.string.ai_web_search).takeIf { preset.search && AiSearch.offered(config) }, preset.text).joinToString(" · "), "ai-library-preset") { editor.open(preset.id) }
    }
    AiAddButton(tr(R.string.ai_add_chat_preset), "ai-add-preset") { editor.open(AiLibraryCodec.PRESET) }
    AiListHeading(tr(R.string.ai_custom_instructions), tr(R.string.ai_sent_with_each_new_chat_that_has_no_preset))
    AiLibraryRow(content.instructions.ifBlank { tr(R.string.ai_no_instructions) }, "", "ai-library-instructions") { editor.open(AiEditor.INSTRUCTIONS) }
}

private fun modelNote(config: AiConfig, choice: AiModelChoice?): String? = choice?.takeIf { it.provider == config.provider.id }?.use?.let(::describe)
private fun describe(use: AiModelUse) = AiEffort.describe(use.model.id, use.effort)

/** Nothing is shown for a model that takes no effort setting, or for which that can't be known. */
@Composable
internal fun AiEffortChips(levels: List<String>, selected: String?, tag: String, change: (String?) -> Unit) {
    if (levels.isEmpty()) return
    Text(tr(R.string.ai_reasoning_effort), fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
    FlowRow(Modifier.padding(top = 4.dp), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(4.dp)) {
        AiChip(tr(R.string.default_text), selected !in levels, "$tag-default") { change(null) }
        levels.forEach { AiChip(AiEffort.label(it), selected == it, "$tag-$it") { change(it) } }
    }
    Text(tr(R.string.ai_higher_levels_can_take_longer_and_cost_more), fontSize = 12.sp, lineHeight = 17.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 4.dp))
}

@Composable
private fun AiListHeading(title: String, detail: String) {
    Text(title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp).semantics { heading() })
    Text(detail, fontSize = 12.sp, lineHeight = 18.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 4.dp, bottom = 6.dp))
}
@Composable
private fun AiLibraryRow(title: String, detail: String, tag: String, open: () -> Unit) = Row(Modifier.fillMaxWidth()
    .clickable(role = Role.Button, onClickLabel = tr(R.string.edit), onClick = open).heightIn(min = 52.dp).padding(vertical = 7.dp).testTag(tag), verticalAlignment = Alignment.CenterVertically) {
    val stacked = LocalDensity.current.fontScale > 1.3f
    Column(Modifier.weight(1f)) {
        Text(title, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (detail.isNotEmpty()) Text(detail.replace(Regex("\\s+"), " "), fontSize = 12.sp, lineHeight = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 2.dp))
        if (stacked) Text(tr(R.string.edit), fontSize = 13.sp, color = PaletteTheme.secondary)
    }
    if (!stacked) Text(tr(R.string.edit), fontSize = 13.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(start = 12.dp))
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
        Text(if (presets.isEmpty()) tr(R.string.ai_add_chat_presets) else ai.preset?.let { tr(R.string.ai_preset, it.name) } ?: tr(R.string.ai_preset_none))
    }
    ai.settings()?.instructions?.let { Text(if (ai.preset == null) tr(R.string.ai_your_custom_instructions_are_sent_too) else tr(R.string.ai_sent_with_each_message, it.replace(Regex("\\s+"), " ")), maxLines = 3, overflow = TextOverflow.Ellipsis,
        fontSize = 12.sp, lineHeight = 18.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 6.dp).testTag("ai-preset-note")) }
    PaletteChoiceMenu(choosing, { choosing = false }, listOf(PaletteChoice("ai-preset-none", tr(R.string.ai_no_preset), checked = ai.preset == null) { ai.choosePreset(null); choosing = false }) + presets.map {
        PaletteChoice(it.id, it.name, checked = ai.preset?.id == it.id) { ai.choosePreset(it.id); choosing = false }
    } + PaletteChoice("ai-preset-manage", tr(R.string.ai_edit_presets), icon = "settings") { choosing = false; manage() }, title = tr(R.string.ai_start_with_a_preset))
}

/** What the open chat keeps using, so an older chat never looks like it follows the current settings. */
@Composable
internal fun AiChatCaption(ai: Ai, config: AiConfig) {
    val settings = ai.chat.settings
    val moved = settings != null && settings.address != config.endpoint.base
    Text(listOfNotNull(settings?.preset, describe(ai.use(settings, config)), if (settings?.instructions != null && settings.preset == null) tr(R.string.ai_custom_instructions) else null).joinToString(" · ") +
        if (moved) "\n" + tr(R.string.ai_this_chat_started_with_at_another_address, settings!!.use.model.id) else "",
        fontSize = 12.sp, lineHeight = 17.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(bottom = 6.dp).testTag("ai-chat-settings"))
}

@Composable
private fun AiEditorForm(ai: Ai, editor: AiEditor, embedded: Boolean, delete: (String) -> Unit) {
    val builtIn = editor.builtIn
    val instructions = editor.target == AiEditor.INSTRUCTIONS
    var deleting by remember { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current // The list needs the room.
    val title = when { instructions -> tr(R.string.ai_custom_instructions); builtIn != null -> builtIn.label
        editor.isNew -> if (editor.preset) tr(R.string.ai_new_chat_preset) else tr(R.string.ai_new_text_action); else -> if (editor.preset) tr(R.string.ai_edit_preset) else tr(R.string.ai_edit_action) }
    val subtitle = when {
        instructions -> tr(R.string.ai_sent_with_every_message_of_a_new_chat_that)
        editor.preset -> tr(R.string.ai_a_presets_instructions_are_sent_with_each)
        else -> tr(R.string.ai_droidcast_adds_a_rule_that_the_reply_is_only)
    }
    Shell(title, subtitle, editor::close, embedded = embedded, backLabel = tr(R.string.ai_back_to_actions_and_presets), footer = {
        Column(Modifier.fillMaxWidth()) {
            // Beside the button that causes it. The end of a long form can be off the screen.
            editor.error?.let { AiNote(it.text, true, "ai-edit-error") }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (!editor.isNew && !instructions && builtIn == null) TextButton(onClick = { deleting = true }, modifier = Modifier.heightIn(min = 48.dp).testTag("ai-edit-delete")) { Text(tr(R.string.ai_delete_3)) }
                Spacer(Modifier.weight(1f))
                if (embedded) TextButton(onClick = editor::close, modifier = Modifier.heightIn(min = 48.dp).testTag("ai-edit-cancel")) { Text(tr(R.string.cancel)) }
                Button(onClick = editor::save, modifier = Modifier.heightIn(min = 48.dp).testTag("ai-edit-save")) { Text(tr(R.string.save)) }
            }
        }
    }) {
        if (!instructions && builtIn == null) Field(tr(R.string.ai_action_or_preset_name), editor.name, { editor.name = it.filterNot(Char::isISOControl).take(AiLibraryCodec.MAX_NAME); editor.error = null },
            if (editor.preset) tr(R.string.ai_travel_planner) else tr(R.string.ai_make_it_friendlier), "ai-edit-name")
        OutlinedTextField(editor.text, { editor.text = it; editor.error = null }, label = { Text(if (instructions || editor.preset) tr(R.string.ai_instructions) else tr(R.string.ai_prompt), fontSize = 12.sp) },
            placeholder = { Text(if (instructions || editor.preset) tr(R.string.ai_answer_in_plain_language_and_keep_it_short) else tr(R.string.ai_rewrite_the_text_so_it_sounds_friendlier), fontSize = 13.sp) },
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences), shape = RoundedCornerShape(10.dp), textStyle = TextStyle(fontSize = 14.sp, lineHeight = 21.sp),
            modifier = Modifier.padding(top = 8.dp).paletteFocusBookmark().fillMaxWidth().heightIn(min = 120.dp, max = 240.dp).testTag("ai-edit-text"))
        if (builtIn == TextAction.TRANSLATE) Text(tr(R.string.ai_becomes_the_language_you_pick_when_you_run, TextActionPrompt.LANGUAGE), fontSize = 12.sp, lineHeight = 17.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 4.dp))
        if (builtIn != null && editor.text.trim() != TextActionPrompt.task(builtIn)) TextButton(onClick = { editor.text = TextActionPrompt.task(builtIn); editor.error = null },
            modifier = Modifier.heightIn(min = 48.dp).testTag("ai-edit-default")) { Text(tr(R.string.ai_use_the_original_prompt)) }
        val config = ai.config
        if (!instructions && config != null) {
            AiExactField(tr(R.string.ai_model), editor.model, editor::changeModel, tr(R.string.ai_same_as_ai_settings, config.model), "ai-edit-model", Modifier.padding(top = 8.dp))
            editor.foreign?.let { other -> AiNote(tr(R.string.ai_belongs_to_so_the_model_in_ai_settings_is, other.use.model.id, AiProvider.entries.first { it.id == other.provider }.label), false, "ai-edit-foreign") }
            TextButton(onClick = { keyboard?.hide(); editor.loadModels() }, enabled = !editor.loading, modifier = Modifier.heightIn(min = 48.dp).testTag("ai-edit-models")) { Text(if (editor.loading) tr(R.string.ai_loading_models) else tr(R.string.ai_choose_from_the_providers_list)) }
            PaletteChoiceMenu(editor.choosing, { editor.choosing = false }, listOf(PaletteChoice("ai-model-default", tr(R.string.ai_same_as_ai_settings_2), checked = editor.model.isBlank()) { editor.changeModel(""); editor.choosing = false }) + editor.models.map {
                PaletteChoice("ai-model-${it.id}", it.name, checked = it.id == editor.model) { editor.changeModel(it.id); editor.choosing = false }
            }, title = tr(R.string.ai_choose_a_model), searchable = true, list = MenuList.MODELS)
            AiEffortChips(editor.efforts, editor.effort, "ai-edit-effort") { editor.effort = it }
            if (editor.preset && AiSearch.offered(config)) AiSearchPresetSwitch(config.provider, editor.search) { editor.search = it }
        }
    }
    PaletteChoiceMenu(deleting, { deleting = false }, listOf(
        PaletteChoice("ai-confirm-delete-item", if (editor.preset) tr(R.string.ai_delete_preset) else tr(R.string.ai_delete_action), icon = "trash") { deleting = false; editor.target?.let(delete); editor.close() },
        PaletteChoice("ai-keep-item", if (editor.preset) tr(R.string.ai_keep_preset) else tr(R.string.ai_keep_action), icon = "close") { deleting = false }), title = tr(R.string.ai_delete_2, editor.name))
}
