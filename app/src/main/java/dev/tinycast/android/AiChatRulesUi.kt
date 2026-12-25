@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dev.tinycast.android

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import kotlinx.coroutines.launch

/** The short answers a reply offers. Each button shows all of the text that it sends. */
@Composable
internal fun AiChoiceButtons(choices: List<String>, choose: (String) -> Unit) =
    FlowRow(Modifier.fillMaxWidth().padding(top = 4.dp).testTag("ai-choices"), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) {
        choices.forEach { choice ->
            OutlinedButton(onClick = { choose(choice) }, shape = RoundedCornerShape(24.dp), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = tr(R.string.chats_reply, choice) }.testTag("ai-choice")) {
                Text(choice, fontSize = 14.sp, lineHeight = 20.sp, color = PaletteTheme.ink)
            }
        }
    }

/** A time that would delete chats, waiting for a yes. [cutoff] is the moment the chats were counted for. */
private class Shortening(val keep: AiKeep, val cutoff: Long, val count: Int)

/** Shown while a provider is set up, because nothing is asked or deleted without one. */
@Composable
internal fun AiChatRulesSection(ai: Ai) {
    if (ai.config == null) return
    val rules = ai.rules
    val scope = rememberCoroutineScope()
    var asking by remember { mutableStateOf<Shortening?>(null) }
    var failed by remember { mutableStateOf(false) }
    HorizontalDivider(color = PaletteTheme.separator, modifier = Modifier.padding(vertical = 20.dp))
    Text(tr(R.string.chats_chats), fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { heading() })
    listOf(R.string.chats_one_more_request_for_a_title, R.string.chats_stay_on_this_device).forEach { Text(tr(it), fontSize = 12.sp, lineHeight = 18.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 6.dp)) }
    Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 16.dp).heightIn(min = 48.dp).toggleable(rules.suggests, role = Role.Switch) { rules.suggests = it }.testTag("ai-suggests"), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(tr(R.string.chats_suggested_replies), fontSize = 14.sp)
            Text(tr(R.string.chats_short_answers_as_buttons), fontSize = 12.sp, lineHeight = 17.sp, color = PaletteTheme.secondary)
        }
        Switch(rules.suggests, null)
    }
    SettingsChoice(tr(R.string.chats_ai_chat_opens), tr(R.string.chats_applies_when_you_run_ai_chat), "ai-opens",
        AiOpensTo.entries.map { it.id to it.label }, rules.opensTo.id) { rules.opensTo = AiOpensTo.of(it) }
    Spacer(Modifier.height(16.dp))
    if (rules.opensTo == AiOpensTo.RECENT) {
        SettingsChoice(tr(R.string.chats_start_a_new_chat_after), tr(R.string.chats_counted_from_the_last_message), "ai-new-after",
            AiNewAfter.entries.map { it.id to it.label }, rules.newAfter.id) { rules.newAfter = AiNewAfter.of(it) }
        Spacer(Modifier.height(16.dp))
    }
    SettingsChoice(tr(R.string.chats_keep_chats_for), tr(R.string.chats_older_chats_are_deleted_except_pinned), "ai-keep",
        AiKeep.entries.map { it.id to it.label }, rules.keep.id) { id ->
        val keep = AiKeep.of(id)
        val cutoff = keep.cutoff(System.currentTimeMillis())
        failed = false
        if (keep == rules.keep) return@SettingsChoice
        if (cutoff == null) rules.keep = keep
        else scope.launch {
            when (val count = ai.expired(cutoff)) { null -> failed = true; 0 -> rules.keep = keep; else -> asking = Shortening(keep, cutoff, count) }
        }
    }
    if (failed) AiNote(tr(R.string.ai_droidcast_couldnt_use_its_saved_chats_check), true, "ai-keep-problem")
    val target = asking
    PaletteChoiceMenu(target != null, { asking = null }, listOf(
        PaletteChoice("ai-confirm-shorter", trCount(R.plurals.chats_delete_chats, target?.count ?: 0), icon = "trash") { target?.let { rules.keep = it.keep; ai.prune(it.cutoff) }; asking = null },
        PaletteChoice("ai-keep-longer", tr(R.string.ai_keep_chats), icon = "close") { asking = null }), title = trCount(R.plurals.chats_delete_chats_now, target?.count ?: 0))
}

@Composable
internal fun AiRenameDialog(title: String, close: () -> Unit, save: (String) -> Unit) {
    ScaledDialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val view = LocalView.current
        // As in the form for an MCP server: Android would otherwise move this window behind the keyboard.
        if (Build.VERSION.SDK_INT >= 30) SideEffect { (view.parent as? DialogWindowProvider)?.window?.run { attributes = attributes.apply { fitInsetsTypes = 0 } } }
        var name by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue(title, TextRange(0, title.length))) }
        val focus = remember { FocusRequester() }
        LaunchedEffect(Unit) { focus.requestFocus() }
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)).safeDrawingPadding().imePadding(), contentAlignment = Alignment.Center) {
            Surface(Modifier.padding(16.dp).widthIn(max = 480.dp).fillMaxWidth().testTag("ai-rename-dialog"), shape = RoundedCornerShape(14.dp), color = PaletteTheme.surface) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp)) {
                    Text(tr(R.string.chats_rename_chat), fontSize = 18.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { heading() })
                    OutlinedTextField(name, { name = it.copy(text = it.text.take(AiTitle.MAX)) }, label = { Text(tr(R.string.name), fontSize = 12.sp) }, singleLine = true,
                        supportingText = { Text(tr(R.string.chats_leave_empty_for_the_automatic_title)) }, shape = RoundedCornerShape(10.dp), textStyle = TextStyle(fontSize = 14.sp),
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { save(name.text) }),
                        modifier = Modifier.padding(top = 12.dp).fillMaxWidth().focusRequester(focus).testTag("ai-rename-name"))
                    FlowRow(Modifier.fillMaxWidth().padding(top = 12.dp), Arrangement.spacedBy(8.dp, Alignment.End)) {
                        TextButton(onClick = close, modifier = Modifier.heightIn(min = 48.dp).testTag("ai-rename-cancel")) { Text(tr(R.string.cancel)) }
                        Button(onClick = { save(name.text) }, modifier = Modifier.heightIn(min = 48.dp).testTag("ai-rename-save")) { Text(tr(R.string.save)) }
                    }
                }
            }
        }
    }
}
