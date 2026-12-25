@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)

package dev.tinycast.android

import android.app.Application
import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.tinycast.android.extensions.NativeMarkdownContent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

internal fun aiCommands(ai: Ai): List<Command> = if (ai.config == null) listOfNotNull(
    builtIn("ai-setup", R.string.commands_set_up_ai, R.string.commands_chat_and_text_actions_with_a_provider_you, icon = "command", keywords = "ai chat provider api key openai anthropic claude gemini openrouter assistant"),
    if (ai.hasChats) builtIn("ai-chats", R.string.commands_saved_ai_chats, R.string.commands_read_search_or_delete_saved_chats, icon = "note", keywords = "ai history conversations") else null
) else listOf(
    ai.config!!.let { config -> Command("ai-chat", tr(R.string.commands_ai_chat), tr(R.string.commands_ask, config.provider.label.takeIf { config.provider != AiProvider.CUSTOM } ?: config.endpoint.host),
        keywords = "ask assistant conversation model gpt claude gemini", englishName = Languages.englishName(R.string.commands_ai_chat)) },
    builtIn("ai-chats", R.string.commands_saved_ai_chats, R.string.commands_read_search_or_delete_saved_chats, icon = "note", keywords = "ai history conversations"),
    builtIn(TextAction.FIX.id, R.string.commands_fix_grammar, R.string.commands_correct_spelling_and_punctuation_with_ai, icon = "note", keywords = "ai text proofread spelling"),
    builtIn(TextAction.REWRITE.id, R.string.commands_rewrite_text, R.string.commands_make_text_clearer_with_ai, icon = "note", keywords = "ai improve rephrase"),
    builtIn(TextAction.TRANSLATE.id, R.string.commands_translate_text, R.string.commands_translate_with_ai, icon = "note", keywords = "ai language"),
    builtIn(TextAction.SUMMARIZE.id, R.string.commands_summarize_text, R.string.commands_shorten_text_to_its_main_points_with_ai, icon = "note", keywords = "ai summary tldr"),
    *ai.library.actions.filter { it.builtIn == null }.map { Command(it.id, it.name, tr(R.string.commands_your_text_action), icon = "note", keywords = "ai text prompt") }.toTypedArray(),
    builtIn("ai-new-action", R.string.commands_create_a_text_action, R.string.commands_save_a_prompt_you_can_run_on_any_text, icon = "note", keywords = "new text action ai prompt custom quick"),
    builtIn("ai-library", R.string.commands_ai_actions_and_presets, R.string.commands_edit_prompts_chat_presets_and_custom, icon = "settings", keywords = "ai prompt model edit system instructions"),
    builtIn("ai-setup", R.string.commands_ai_settings, R.string.commands_provider_model_and_api_key, icon = "settings", keywords = "ai provider key model openai anthropic remove")
)

/** Returns false for a command that isn't an AI command. [asked] is for the user running it, not for a button that has already chosen a chat. */
internal fun PaletteStore.runAiCommand(id: String, asked: Boolean = false): Boolean {
    if (asked && id == "ai-chat") ai.arrive() else if (id == "ai-chats") ai.prune()
    if (ai.library.action(id) != null) openTextAction(id)
    else if (id == "ai-new-action") editAi(AiLibraryCodec.ACTION)
    else if (id in setOf("ai-setup", "ai-chat", "ai-chats", "ai-library")) { dialog = id; focusEpoch++ }
    else return false
    return true
}

/** Opens the editor for a text action or preset, or for a new one when [target] is only its prefix. */
internal fun PaletteStore.editAi(target: String) { dialog = "ai-edit $target"; focusEpoch++ }

@Composable
internal fun AiScreens(store: PaletteStore, copy: (String) -> Unit, close: () -> Unit) {
    val ai = store.ai
    // Saved chats and settings opened from a chat go back to it.
    var fromChat by rememberSaveable { mutableStateOf(false) }
    val back = { if (fromChat) { fromChat = false; store.dialog = "ai-chat" } else close() }
    val backLabel = if (fromChat) tr(R.string.ai_back_to_chat) else tr(R.string.back_to_commands)
    fun showChat() { fromChat = false; store.dialog = "ai-chat" }
    val editor = viewModel<AiEditor>()
    store.dialog?.takeIf { it.startsWith("ai-edit ") }?.let { route -> LaunchedEffect(route) { editor.open(route.removePrefix("ai-edit ")); store.dialog = "ai-library" } }
    // "AI is on" would cover Copy under the first reply on a small phone.
    LaunchedEffect(ai.draft) { if (store.dialog == "ai-chat" && ai.draft.isNotEmpty()) store.message = null }
    when (store.dialog) {
        "ai-chat" -> AiChatScreen(ai, copy, { store.message = null; ai.send() }, {
            fromChat = true
            store.message = null // "Copied" would cover the next screen's first rows.
            store.dialog = it
        }, close)
        "ai-chats" -> AiChatsScreen(ai, ::showChat, backLabel, back)
        "ai-setup" -> Shell(tr(R.string.commands_ai_settings), tr(R.string.ai_ai_is_optional_nothing_is_sent_until_you_add), back, backLabel = backLabel) {
            AiSetupForm(ai, { store.dialog == "ai-setup" }) { store.message = it; showChat() }
            AiChatRulesSection(ai)
            McpSettingsSection(ai.mcp, ai.config != null)
        }
        "ai-library" -> AiLibrarySection(store, embedded = false, back)
        "ai-text" -> store.textAction?.let { TextActionScreen(it, copy, null) { close(); store.textAction = null } }
    }
}

@Composable
internal fun AiChip(label: String, selected: Boolean, tag: String, click: () -> Unit) = FilterChip(selected = selected, onClick = click, label = { Text(label) },
    colors = FilterChipDefaults.filterChipColors(labelColor = PaletteTheme.secondary, selectedContainerColor = PaletteTheme.selection, selectedLabelColor = PaletteTheme.ink),
    modifier = Modifier.heightIn(min = 48.dp).testTag(tag))

@Composable
internal fun AiNote(text: String, error: Boolean, tag: String) = Text(text, color = if (error) MaterialTheme.colorScheme.error else PaletteTheme.secondary,
    fontSize = 13.sp, lineHeight = 19.sp, modifier = Modifier.padding(top = 6.dp).testTag(tag).semantics { liveRegion = LiveRegionMode.Polite })

@Composable
private fun AiIcon(glyph: String, label: String, tag: String, enabled: Boolean = true, click: () -> Unit) =
    IconButton(onClick = click, enabled = enabled, modifier = Modifier.paletteFocusBookmark().size(48.dp).semantics { contentDescription = label }.testTag(tag)) {
        Glyph(glyph, if (enabled) PaletteTheme.ink else PaletteTheme.tertiary, 22)
    }

@Composable
private fun AiFrame(title: String, backLabel: String, back: () -> Unit, actions: @Composable RowScope.() -> Unit, content: @Composable ColumnScope.() -> Unit) {
    // Without a focused element, Escape would never arrive.
    val focus = remember { FocusRequester() }
    var ready by remember { mutableStateOf(false) }
    var hasFocus by remember { mutableStateOf(false) }
    LaunchedEffect(ready) { if (ready && !hasFocus) focus.requestFocus() }
    PaletteFrame(back, Modifier.focusRequester(focus).onFocusChanged { hasFocus = it.hasFocus }.onGloballyPositioned { ready = true }.onPreviewKeyEvent { if (it.type == KeyEventType.KeyDown && it.key == Key.Escape) { back(); true } else false }.focusable()) {
        Row(Modifier.fillMaxWidth().heightIn(min = PaletteTheme.header).paletteHeaderSurface().padding(end = 8.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            AiIcon("back", backLabel, "inline-back", click = back)
            Text(title, fontSize = 20.sp, maxLines = if (LocalDensity.current.fontScale > 1.3f) 2 else 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(start = 2.dp))
            actions()
        }
        HorizontalDivider(color = PaletteTheme.separator)
        content()
    }
}

// Chat

@Composable
private fun AiChatScreen(ai: Ai, copy: (String) -> Unit, sendDraft: () -> Unit, go: (String) -> Unit, close: () -> Unit) {
    val chat = ai.chat
    val list = rememberLazyListState()
    val focus = remember { FocusRequester() }
    // Remembered through rotation, so only a new message or another chat moves the list.
    val latest = "${chat.id} ${chat.messages.size}"
    var scrolled by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(latest) { if (scrolled != latest) { scrolled = latest; list.scrollToItem(0) } }
    // The list is anchored to its newest end. Someone who scrolled up to read keeps their place while the reply grows below.
    LaunchedEffect(list) {
        var previous: Pair<Any, Int>? = null
        snapshotFlow { list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == 0 }?.run { key to size } }.collect { newest ->
            val grown = previous?.takeIf { it.first == newest?.first && ai.chat.replying }?.let { newest!!.second - it.second } ?: 0
            if (grown > 0 && list.firstVisibleItemScrollOffset > 0) list.dispatchRawDelta(grown.toFloat())
            previous = newest
        }
    }
    // A failed or stopped reply shows a note that is read out. A finished one would only make "Replying…" disappear.
    val view = LocalView.current
    val input = LocalInputModeManager.current
    val message = chat.messages.lastOrNull()
    var waiting by remember(message) { mutableStateOf(false) }
    LaunchedEffect(message, message?.state) {
        if (message?.state == AiMessageState.REPLYING) waiting = true
        else if (waiting) { waiting = false; if (message?.state == AiMessageState.COMPLETE && message.note == null) view.announceForAccessibility(tr(R.string.ai_reply_finished)) }
    }
    AiFrame(chat.title ?: tr(R.string.commands_ai_chat), tr(R.string.back_to_commands), close, {
        AiIcon("menu", tr(R.string.ai_saved_chats), "ai-open-chats") { ai.prune(); go("ai-chats") }
        AiIcon("settings", tr(R.string.commands_ai_settings), "ai-open-setup") { go("ai-setup") }
        AiIcon("plus", tr(R.string.ai_new_chat), "ai-new", enabled = chat.messages.isNotEmpty()) { ai.newChat(); runCatching { focus.requestFocus() } }
    }) {
        ai.mcp.pendingApproval?.let { McpTrustDialog(it, ai::stop) }
        LifecycleStartEffect(ai) { onStopOrDispose { ai.keepDraft() } }
        val config = ai.config
        if (chat.messages.isEmpty()) Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(18.dp)) {
            if (config == null) Text(tr(R.string.ai_ai_is_off_add_a_provider_to_start_a_chat), fontSize = 15.sp, lineHeight = 22.sp)
            else {
                Text(tr(R.string.ai_ask_a_question_to_start), fontSize = 15.sp, lineHeight = 22.sp)
                Text(tr(R.string.ai_your_messages_and_this_chats_history_are, config.endpoint.host, ai.use(ai.settings(), config).model.id),
                    fontSize = 13.sp, lineHeight = 20.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 8.dp).testTag("ai-disclosure"))
                Text(tr(R.string.chats_one_more_request_for_a_title), fontSize = 13.sp, lineHeight = 20.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 8.dp).testTag("ai-title-disclosure"))
                val servers = ai.mcp.activeSlugs()
                if (servers.isNotEmpty()) Text(tr(R.string.ai_send_also_contacts_your_mcp_servers_for, servers.joinToString { "@$it" }, config.endpoint.host),
                    fontSize = 13.sp, lineHeight = 20.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 8.dp).testTag("mcp-disclosure"))
                AiPresetPicker(ai) { go("ai-library") }
            }
        } else LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("ai-messages"), list, reverseLayout = true, contentPadding = PaddingValues(18.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.Top)) {
            // Newest first in a reversed list, so a growing reply stays in view without scrolling.
            itemsIndexed(chat.messages.asReversed(), key = { index, _ -> chat.messages.size - index }) { index, message ->
                if (message.user) AiQuestion(message) else AiAnswer(message, last = index == 0 && config != null, copy, ai::retry, if (index == 0 && config != null && ai.rules.suggests) { answer ->
                    ai.choose(answer)
                    // The button is gone now, and keys need somewhere to go. On a touch screen this would open the keyboard.
                    if (input.inputMode == InputMode.Keyboard) runCatching { focus.requestFocus() }
                } else null)
            }
        }
        HorizontalDivider(color = PaletteTheme.separator)
        Column(Modifier.fillMaxWidth().paletteFooterSurface().padding(horizontal = 12.dp, vertical = 8.dp)) {
            ai.problem?.let { AiNote(it.text, true, "ai-problem"); Spacer(Modifier.height(6.dp)) }
            if (config != null) AiChatOptions(ai, config)
            if (config == null) Button(onClick = { go("ai-setup") }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("ai-set-up")) { Text(tr(R.string.ai_set_up_ai)) }
            else AiFileStrip(ai, config.endpoint.host)
            val stacked = LocalDensity.current.fontScale > 1.3f
            val action = @Composable { modifier: Modifier ->
                if (chat.replying) Button(onClick = ai::stop, modifier = modifier.heightIn(min = 56.dp).testTag("ai-stop")) { Text(tr(R.string.stop)) }
                else Button(onClick = sendDraft, enabled = ai.draft.isNotBlank() && !ai.attaching, modifier = modifier.heightIn(min = 56.dp).testTag("ai-send")) { Text(tr(R.string.ai_send)) }
            }
            if (config != null) Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AiAttachButton(ai)
                LaunchedEffect(Unit) { if (chat.messages.isEmpty()) runCatching { focus.requestFocus() } }
                val view = LocalView.current
                var typed by remember { mutableStateOf(TextFieldValue()) }
                var replaced by remember { mutableStateOf<String?>(null) }
                // An on-screen keyboard can still answer for the text as it was before the new line, and would take the line away.
                LaunchedEffect(replaced) { if (replaced != null) { repeat(2) { withFrameNanos { } }; replaced = null } }
                fun draft() = typed.takeIf { it.text == ai.draft } ?: TextFieldValue(ai.draft, TextRange(ai.draft.length))
                val message = draft()
                // Enter sends and Shift+Enter adds a line. A touch keyboard inserts text instead of sending this key.
                fun send(it: KeyEvent): Boolean {
                    if ((it.key != Key.Enter && it.key != Key.NumPadEnter) || it.isShiftPressed || it.isAltPressed) return false
                    if (it.type == KeyEventType.KeyDown) sendDraft()
                    return true
                }
                // Most keyboards have added the line by now. Older ones pass the key on, and a text field ignores Shift+Enter.
                fun addLine(it: KeyEvent): Boolean {
                    if ((it.key != Key.Enter && it.key != Key.NumPadEnter) || !it.isShiftPressed || it.isAltPressed || it.isCtrlPressed || it.isMetaPressed) return false
                    if (it.type == KeyEventType.KeyDown) draft().let { now ->
                        replaced = now.text
                        typed = TextFieldValue(now.text.replaceRange(now.selection.min, now.selection.max, "\n"), TextRange(now.selection.min + 1))
                        ai.draft = typed.text; ai.problem = null
                    }
                    return true
                }
                // The field would write a tab, and keys could never reach the reply above it.
                val focusManager = LocalFocusManager.current
                fun leave(it: KeyEvent): Boolean {
                    if (it.key != Key.Tab || it.isAltPressed || it.isCtrlPressed || it.isMetaPressed) return false
                    if (it.type == KeyEventType.KeyDown) focusManager.moveFocus(if (it.isShiftPressed) FocusDirection.Previous else FocusDirection.Next)
                    return true
                }
                OutlinedTextField(message, { if (it.text != replaced) { typed = it; if (it.text != ai.draft) { ai.draft = it.text; ai.problem = null } } }, placeholder = { Text(tr(R.string.ai_message), fontSize = 14.sp) }, maxLines = 5,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences), shape = RoundedCornerShape(10.dp), textStyle = TextStyle(fontSize = 14.sp, lineHeight = 21.sp),
                    modifier = Modifier.weight(1f).paletteFocusBookmark(focus).testTag("ai-input").semantics { contentDescription = tr(R.string.ai_message) }
                        // Gboard turns Enter into a line break before the field sees the key. Text being converted keeps its Enter.
                        .onPreInterceptKeyBeforeSoftKeyboard { !message.isConverting(view) && send(it) }.onPreviewKeyEvent { send(it) || addLine(it) || leave(it) })
                if (!stacked) action(Modifier)
            }
            if (config != null && stacked) action(Modifier.align(Alignment.End).padding(top = 6.dp))
        }
    }
}

@Composable
private fun AiQuestion(message: AiMessage) = Column(Modifier.fillMaxWidth().padding(start = 32.dp), horizontalAlignment = Alignment.End) {
    SelectionContainer {
        Text(message.text, fontSize = 14.sp, lineHeight = 21.sp, modifier = Modifier.semantics { contentDescription = tr(R.string.ai_you, message.text) }
            .background(PaletteTheme.control, RoundedCornerShape(12.dp)).padding(horizontal = 12.dp, vertical = 9.dp).testTag("ai-question"))
    }
    if (message.fileNames.isNotEmpty()) Text(tr(R.string.ai_attached, message.fileNames.joinToString(", ")), fontSize = 12.sp, lineHeight = 17.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 4.dp).testTag("ai-question-files"))
}

@Composable
private fun AiAnswer(message: AiMessage, last: Boolean, copy: (String) -> Unit, retry: () -> Unit, choose: ((String) -> Unit)?) = Column(Modifier.fillMaxWidth()) {
    val links = LocalUriHandler.current
    val parts = remember(message.text) { AiChoices.split(message.text) }
    val choices = if (choose != null && message.state == AiMessageState.COMPLETE) parts.choices else emptyList()
    // A reply that is only choices would be empty once its buttons are gone.
    val text = if (message.state == AiMessageState.REPLYING || choices.isNotEmpty()) parts.text else parts.text.ifEmpty { message.text }
    if (message.toolUses.isNotEmpty()) Column(Modifier.padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        message.toolUses.forEach { McpToolUseRow(it) }
    }
    if (!message.searches.isNullOrEmpty()) Column(Modifier.padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { message.searches!!.forEach { AiSearchRow(it) } }
    if (message.state == AiMessageState.REPLYING) {
        if (text.isNotEmpty()) Text(text, fontSize = 14.sp, lineHeight = 22.sp, modifier = Modifier.testTag("ai-answer"))
        Text(tr(R.string.ai_replying), fontSize = 12.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 6.dp).testTag("ai-replying").semantics { liveRegion = LiveRegionMode.Polite })
    } else {
        if (text.isNotBlank()) SelectionContainer(Modifier.testTag("ai-answer")) {
            // Pictures are named, never loaded: fetching one would contact an address the model chose.
            NativeMarkdownContent(text, onLink = { if (it.destination.startsWith("https://") || it.destination.startsWith("http://")) runCatching { links.openUri(it.destination) } },
                image = { picture, modifier, _ -> Text(tr(R.string.ai_image, picture.alternative.ifBlank { picture.source }), fontSize = 13.sp, color = PaletteTheme.secondary, modifier = modifier) },
                // About as tall as the result, so the list doesn't jump when a reply finishes or the screen rotates.
                loading = { Text(text, fontSize = 14.sp, lineHeight = 22.sp) }, tooLarge = { Text(text, fontSize = 14.sp, lineHeight = 22.sp) })
        }
        message.searches?.let { if (text.isNotBlank()) AiSources(text, it.isNotEmpty()) }
        message.note?.let { AiNote(it.text, message.state == AiMessageState.FAILED, "ai-note") }
        Row {
            if (text.isNotBlank()) TextButton(onClick = { copy(text) }, modifier = Modifier.heightIn(min = 48.dp).testTag("ai-copy")) { Text(tr(R.string.copy)) }
            if (last) TextButton(onClick = retry, modifier = Modifier.heightIn(min = 48.dp).testTag("ai-retry")) { Text(tr(R.string.try_again)) }
        }
        if (choose != null && choices.isNotEmpty()) AiChoiceButtons(choices, choose)
    }
}

// Saved chats

@Composable
private fun AiChatsScreen(ai: Ai, open: () -> Unit, backLabel: String, close: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var deleting by remember { mutableStateOf<AiSavedChat?>(null) }
    var clearing by remember { mutableStateOf(false) }
    var renaming by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(query) { ai.find(query) }
    val chats = ai.chats
    val list = rememberLazyListState()
    // The list keeps its place when a chat moves to the pinned section, which would hide that section from someone at the top.
    var atTop by remember { mutableStateOf(false) }
    LaunchedEffect(chats) { if (atTop) { atTop = false; list.scrollToItem(0) } }
    AiFrame(tr(R.string.ai_saved_chats), backLabel, close, { AiIcon("plus", tr(R.string.ai_new_chat), "ai-new") { ai.newChat(); open() } }) {
        Column(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp)) {
            Field(tr(R.string.ai_search_chats), query, { query = it }, tr(R.string.ai_words_in_a_title_or_message), "ai-chats-search", Modifier.padding(top = 8.dp), autoCorrect = false)
            when {
                chats == null -> Text(tr(R.string.ai_loading_chats), fontSize = 14.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(12.dp))
                chats.isEmpty() -> Text(if (query.isBlank()) tr(R.string.ai_no_saved_chats_yet) else tr(R.string.ai_no_chats_match, query.trim()), fontSize = 14.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(12.dp).testTag("ai-chats-empty"))
                else -> LazyColumn(Modifier.weight(1f).testTag("ai-chats"), list, contentPadding = PaddingValues(vertical = 8.dp)) {
                    val (pinned, others) = chats.partition { it.pinned }
                    @Composable fun ChatRow(chat: AiSavedChat) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f).clickable(role = Role.Button, onClickLabel = tr(R.string.ai_open_chat)) { ai.open(chat.id); open() }.heightIn(min = 56.dp).padding(horizontal = 12.dp, vertical = 8.dp).testTag("ai-chat-row"),
                                verticalArrangement = Arrangement.Center) {
                                Text(chat.title, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(chatTime(chat.updated), fontSize = 12.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 2.dp))
                            }
                            AiIcon("edit", tr(R.string.chats_rename, chat.title), "ai-chat-rename") { renaming = chat.id }
                            AiIcon("pin", if (chat.pinned) tr(R.string.ai_unpin, chat.title) else tr(R.string.ai_pin, chat.title), "ai-chat-pin") { atTop = !list.canScrollBackward; ai.setPinned(chat.id, !chat.pinned, query) }
                            AiIcon("trash", tr(R.string.ai_delete, chat.title), "ai-chat-delete") { deleting = chat }
                        }
                    }
                    if (pinned.isNotEmpty()) item(key = "pinned") { AiChatsHeading(tr(R.string.ai_pinned)) }
                    items(pinned, key = { it.id }) { ChatRow(it) }
                    if (pinned.isNotEmpty() && others.isNotEmpty()) item(key = "others") { AiChatsHeading(tr(R.string.ai_other_chats)) }
                    items(others, key = { it.id }) { ChatRow(it) }
                    // Part of the list, because a footer would leave no room for results above a tablet's touch keyboard.
                    if (query.isBlank()) item(key = "all") {
                        Text(trCount(R.plurals.ai_keeps_your_newest_chats_and_every_pinned_one, AiChatStore.MAX_CHATS), fontSize = 12.sp, lineHeight = 17.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 12.dp))
                        if (ai.config != null && ai.rules.keep != AiKeep.FOREVER) Text(tr(R.string.chats_older_ones_are_deleted, ai.rules.keep.label), fontSize = 12.sp, lineHeight = 17.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 6.dp).testTag("ai-chats-kept"))
                        if (others.isNotEmpty()) TextButton(onClick = { clearing = true }, modifier = Modifier.heightIn(min = 48.dp).testTag("ai-delete-all")) { Text(tr(R.string.ai_delete_all_chats)) }
                    }
                }
            }
            ai.problem?.let { AiNote(it.text, true, "ai-problem") }
        }
        chats?.firstOrNull { it.id == renaming }?.let { chat -> AiRenameDialog(chat.title, { renaming = null }) { ai.rename(chat.id, it); renaming = null } }
        val target = deleting
        PaletteChoiceMenu(target != null, { deleting = null }, listOf(
            PaletteChoice("ai-confirm-delete", tr(R.string.ai_delete_chat), icon = "trash") { target?.let { ai.delete(it.id, query) }; deleting = null },
            PaletteChoice("ai-keep", tr(R.string.ai_keep_chat), icon = "close") { deleting = null }), title = tr(R.string.ai_delete_2, target?.title.orEmpty()))
        PaletteChoiceMenu(clearing, { clearing = false }, listOf(
            PaletteChoice("ai-confirm-delete-all", tr(R.string.ai_delete_all_chats_2), icon = "trash") { query = ""; ai.deleteAll(); clearing = false },
            PaletteChoice("ai-keep-all", tr(R.string.ai_keep_chats), icon = "close") { clearing = false }), title = if (chats.orEmpty().any { it.pinned }) tr(R.string.ai_delete_every_chat_that_isnt_pinned) else tr(R.string.ai_delete_every_saved_chat))
    }
}
/** "5 minutes ago" for a week, then the date. */
private fun chatTime(updated: Long): String {
    val age = System.currentTimeMillis() - updated
    return if (age < 60_000) tr(R.string.ai_just_now) else if (age < 7 * 24 * 60 * 60_000L) Languages.ago(age) else DateFormat.getDateInstance(DateFormat.MEDIUM, Languages.locale).format(Date(updated))
}

@Composable
private fun AiChatsHeading(title: String) = Text(title, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = PaletteTheme.secondary, modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 4.dp).semantics { heading() })

// Setup

/** The form's text, kept in memory only: a typed key must never reach saved instance state. */
internal class AiSetup(app: Application) : AndroidViewModel(app) {
    private val ai = Ai.get(app)
    private var loaded: AiConfig? = null
    private var job: Job? = null
    var provider by mutableStateOf(AiProvider.OPENAI); private set
    var address by mutableStateOf("")
    var localHttp by mutableStateOf(false)
    var key by mutableStateOf("")
    var model by mutableStateOf("")
    var effort by mutableStateOf<String?>(null)
    var models by mutableStateOf<List<AiModel>>(emptyList()); private set
    var choosing by mutableStateOf(false)
    /** What this form is doing, or null. */
    var busy by mutableStateOf<KeptText?>(null); private set
    var error by mutableStateOf<KeptText?>(null)
    init { reset() }

    fun reset() {
        val config = ai.config.also { loaded = it }
        provider = config?.provider ?: AiProvider.OPENAI
        address = config?.endpoint?.base ?: provider.address
        localHttp = config?.endpoint?.local == true
        key = ""; model = config?.model.orEmpty(); effort = config?.use?.effort; models = emptyList(); choosing = false; error = null
    }
    /** The provider may have been changed or removed in another window since this form was filled in. */
    fun refresh() { if (ai.config != loaded) reset() }
    fun choose(value: AiProvider) {
        if (value == provider) return
        if (loading) stop()
        provider = value; address = value.address; localHttp = false; key = ""; model = ""; effort = null; models = emptyList(); error = null
    }
    private fun endpoint() = AiEndpoint.parse(provider.format, address, localHttp)
    /** What the provider's list said about the typed model, if it was loaded for this or an earlier setup. */
    private fun known(): AiModel {
        val name = model.trim()
        return models.firstOrNull { it.id == name } ?: ai.config?.takeIf { it.model == name && it.endpoint == runCatching { endpoint() }.getOrNull() }?.use?.model ?: AiModel(name, name)
    }
    val efforts get() = AiEffort.levels(provider, known())
    /** The saved key stays usable only while the address is the one it was entered for. */
    val keepsKey get() = ai.config?.let { it.hasKey && it.endpoint == runCatching { endpoint() }.getOrNull() } == true

    val loading get() = busy === LOADING
    fun loadModels() = work(LOADING) {
        val endpoint = endpoint()
        val listed = runCatching { ai.models(endpoint, key.trim()) }
        currentCoroutineContext().ensureActive()
        // Another provider or address may have been entered while the list was loading.
        if (runCatching { endpoint() }.getOrNull() != endpoint) return@work
        models = listed.getOrThrow()
        if (models.isEmpty()) error = KeptText(R.string.ai_this_provider_returned_no_models_type_the) else choosing = true
    }
    /** A setup that is already being saved still finishes. */
    fun leave() { stop(); reset() }
    fun stop() { job?.cancel(); job = null; busy = null }
    fun save(done: (String) -> Unit) = work(KeptText(R.string.ai_saving)) {
        val first = ai.config == null
        val endpoint = endpoint()
        ai.configure(provider, endpoint, key.trim(), known(), effort?.takeIf { it in efforts })
        currentCoroutineContext().ensureActive() // The page may have been left meanwhile.
        reset(); done(if (first) tr(R.string.ai_ai_is_on) else tr(R.string.ai_ai_settings_saved))
    }
    fun remove() = work(KeptText(R.string.ai_removing)) { ai.remove(); reset() }

    private fun work(label: KeptText, block: suspend () -> Unit) {
        // Waiting for a list must not hold up a model name that was typed instead.
        if (loading) stop()
        if (busy != null) return
        busy = label; error = null
        job = viewModelScope.launch {
            try { block() } catch (left: CancellationException) { throw left } catch (failure: Exception) { error = aiProblem(failure) }
            busy = null
        }
    }
    private companion object { val LOADING = KeptText(R.string.ai_loading_models) }
}

/** Without autocorrect, which changes http:// to https:// and rewrites model names. */
@Composable
internal fun AiExactField(label: String, value: String, change: (String) -> Unit, placeholder: String, tag: String, modifier: Modifier) = OutlinedTextField(value, change,
    label = { Text(label, fontSize = 12.sp) }, placeholder = { Text(placeholder, fontSize = 13.sp) }, singleLine = true,
    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false), shape = RoundedCornerShape(10.dp), textStyle = TextStyle(fontSize = 14.sp),
    modifier = modifier.paletteFocusBookmark().fillMaxWidth().testTag(tag))

@Composable
internal fun AiSetupForm(ai: Ai, open: () -> Boolean, saved: (String) -> Unit) {
    val form = viewModel<AiSetup>()
    // Rotation, or a question shown on top, keeps what was typed. Leaving the page drops it, and a typed key with it.
    val stays by rememberUpdatedState(open)
    DisposableEffect(form) { onDispose { if (!stays()) form.leave() } }
    LaunchedEffect(ai.config) { form.refresh() }
    var removing by remember { mutableStateOf(false) }
    val window = LocalActivity.current?.window
    // Keep a key that is being entered out of screenshots, recordings and the recent apps preview.
    val secure = form.key.isNotEmpty()
    DisposableEffect(window, secure) {
        if (secure) window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { if (secure) window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
    val host = runCatching { AiEndpoint.parse(form.provider.format, form.address, true).host }.getOrNull()
    Text(if (host != null) tr(R.string.ai_what_you_send_leaves_this_device_receives, host)
        else tr(R.string.ai_what_you_send_leaves_this_device_the),
        fontSize = 13.sp, lineHeight = 20.sp, modifier = Modifier.testTag("ai-setup-disclosure"))
    FlowRow(Modifier.padding(top = 12.dp), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) {
        AiProvider.entries.forEach { AiChip(it.label, form.provider == it, "ai-provider-${it.id}") { form.choose(it) } }
    }
    val gap = Modifier.padding(top = 8.dp)
    AiExactField(tr(R.string.ai_address), form.address, { form.address = it; form.error = null }, "https://example.com/v1", "ai-address", gap)
    if (AiEndpoint.isLocalHttp(form.address)) Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(form.localHttp, role = Role.Checkbox) { form.localHttp = it; form.error = null }.testTag("ai-local-http"),
        verticalAlignment = Alignment.CenterVertically) {
        Checkbox(form.localHttp, null, Modifier.padding(12.dp))
        Text(tr(R.string.ai_allow_an_unencrypted_connection_to_this), fontSize = 13.sp, lineHeight = 19.sp)
    }
    OutlinedTextField(form.key, { form.key = it; form.error = null }, label = { Text(tr(R.string.ai_api_key), fontSize = 12.sp) }, singleLine = true,
        placeholder = { Text(if (form.keepsKey) tr(R.string.ai_saved) else tr(R.string.ai_paste_your_key), fontSize = 13.sp) },
        supportingText = { Text(if (form.keepsKey) tr(R.string.ai_a_key_is_saved_leave_this_empty_to_keep_it) else tr(R.string.ai_encrypted_on_this_device_and_used_only_with)) },
        visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
        shape = RoundedCornerShape(10.dp), textStyle = TextStyle(fontSize = 14.sp), modifier = gap.paletteFocusBookmark().fillMaxWidth().testTag("ai-key"))
    AiExactField(tr(R.string.ai_model), form.model, { form.model = it; form.error = null }, tr(R.string.ai_model_name), "ai-model", gap)
    TextButton(onClick = { if (form.loading) form.stop() else form.loadModels() }, enabled = form.busy == null || form.loading, modifier = Modifier.heightIn(min = 48.dp).testTag("ai-models")) {
        Text(if (form.loading) tr(R.string.ai_stop_loading) else tr(R.string.ai_choose_from_the_providers_list))
    }
    PaletteChoiceMenu(form.choosing, { form.choosing = false }, form.models.map {
        PaletteChoice("ai-model-${it.id}", it.name, checked = it.id == form.model) { form.model = it.id; form.choosing = false }
    }, title = tr(R.string.ai_choose_a_model), searchable = true, list = MenuList.MODELS)
    AiEffortChips(form.efforts, form.effort, "ai-effort") { form.effort = it }
    form.busy?.let { AiNote(it.text, false, "ai-setup-busy") }
    form.error?.let { AiNote(it.text, true, "ai-setup-error") }
    Button(onClick = { form.save(saved) }, enabled = form.busy == null || form.loading, modifier = Modifier.fillMaxWidth().padding(top = 12.dp).heightIn(min = 48.dp).testTag("ai-save")) {
        Text(if (ai.config == null) tr(R.string.ai_turn_on_ai) else tr(R.string.save))
    }
    if (ai.config != null) {
        TextButton(onClick = { removing = true }, enabled = form.busy == null || form.loading, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("ai-remove")) { Text(tr(R.string.ai_remove_provider_and_key)) }
        PaletteChoiceMenu(removing, { removing = false }, listOf(
            PaletteChoice("ai-confirm-remove", tr(R.string.ai_remove_and_turn_off_ai), icon = "trash") { removing = false; form.remove() },
            PaletteChoice("ai-keep-provider", tr(R.string.ai_keep_provider), icon = "close") { removing = false }), title = tr(R.string.ai_remove_this_provider_saved_chats_stay))
    }
}
