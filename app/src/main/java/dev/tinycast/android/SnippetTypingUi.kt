package dev.tinycast.android

import android.os.Build
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import dev.tinycast.android.extensions.FormPickerBackdrop

@Composable
internal fun SettingsSnippetTyping(activity: SettingsActivity) {
    val on = SnippetTyping.enabled(activity)
    val connected = SnippetTyping.service != null
    var asking by rememberSaveable { mutableStateOf(false) }
    SettingsSectionLabel(tr(R.string.typing_snippet_keywords))
    SettingsCard {
        SettingsPreferenceRow(tr(R.string.typing_expand_in_other_apps), tr(R.string.typing_expand_in_other_apps_detail)) {
            Switch(on, { if (it) asking = true else SnippetTyping.enable(activity, false) },
                modifier = Modifier.testTag("settings-typing").semantics { contentDescription = tr(R.string.typing_expand_in_other_apps) })
        }
        if (on) {
            HorizontalDivider(color = PaletteTheme.separator, modifier = Modifier.padding(vertical = 8.dp))
            SettingsPreferenceRow(tr(R.string.typing_service), tr(if (connected) R.string.typing_service_on else R.string.typing_service_off)) {
                TextButton(onClick = activity::enableService, contentPadding = PaddingValues(8.dp), modifier = Modifier.testTag("settings-typing-service")) {
                    Text(if (connected) tr(R.string.settings_manage_service) else tr(R.string.settings_enable_service), fontSize = 12.sp)
                }
            }
            HorizontalDivider(color = PaletteTheme.separator, modifier = Modifier.padding(vertical = 8.dp))
            ExcludedApps(activity)
        }
    }
    Text(tr(R.string.typing_privacy), color = PaletteTheme.tertiary, fontSize = 11.sp, lineHeight = 17.sp, modifier = Modifier.padding(start = 2.dp, bottom = 18.dp))
    if (asking) TypingQuestion({ asking = false }) { asking = false; SnippetTyping.enable(activity, true) }
}

@Composable
private fun ExcludedApps(activity: SettingsActivity) {
    val excluded = SnippetTyping.excluded(activity)
    val names = remember(activity.store.apps) { activity.store.apps.reversed().associate { AppTarget.parse(it.payload).packageName to it.title } }
    var choosing by remember { mutableStateOf(false) }
    SettingsPreferenceRow(tr(R.string.typing_excluded_apps), tr(if (excluded.isEmpty()) R.string.typing_no_excluded_apps else R.string.typing_excluded_apps_detail)) {
        Box {
            TextButton(onClick = { choosing = true }, contentPadding = PaddingValues(8.dp), modifier = Modifier.testTag("settings-typing-exclude")) { Text(tr(R.string.typing_exclude_an_app), fontSize = 12.sp) }
            val choices = (names - excluded).entries.sortedWith(compareBy(Languages.byName()) { it.value }).map { (app, name) ->
                PaletteChoice("typing-exclude-$app", name) { choosing = false; SnippetTyping.exclude(activity, app, true) }
            }
            PaletteChoiceMenu(choosing, { choosing = false }, choices, title = tr(R.string.typing_exclude_an_app), searchable = choices.size > LONG_CHOICE_LIST, list = MenuList.APPS)
        }
    }
    // An app that is no longer installed stays in the list under its package name.
    excluded.map { it to (names[it] ?: it) }.sortedWith(compareBy(Languages.byName()) { it.second }).forEach { (app, name) -> key(app) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(name, fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.weight(1f))
            TextButton(onClick = { SnippetTyping.exclude(activity, app, false) }, contentPadding = PaddingValues(8.dp),
                modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = tr(R.string.typing_stop_excluding, name) }.testTag("settings-typing-include-$app")) { Text(tr(R.string.remove), fontSize = 12.sp) }
        }
    } }
}

/** Says what Droidcast can read before anything is turned on. */
@Composable
private fun TypingQuestion(dismiss: () -> Unit, turnOn: () -> Unit) {
    ScaledDialog(dismiss, DialogProperties(usePlatformDefaultWidth = false)) {
        FormPickerBackdrop()
        val focus = remember { FocusRequester() }
        val windowFocused = LocalWindowInfo.current.isWindowFocused
        LaunchedEffect(windowFocused) { if (windowFocused) focus.requestFocus() }
        Surface(Modifier.padding(12.dp).widthIn(max = 480.dp).fillMaxWidth()
            .heightIn(max = (LocalConfiguration.current.screenHeightDp - 48).coerceAtLeast(160).dp.ofWindow()).testTag("typing-question"),
            shape = MaterialTheme.shapes.extraLarge, color = PaletteTheme.surface) {
            Column(Modifier.padding(20.dp)) {
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(tr(R.string.typing_question), fontSize = 18.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold, color = PaletteTheme.ink, modifier = Modifier.semantics { heading() })
                    val reads = if (Build.VERSION.SDK_INT >= 33) R.string.typing_what_it_reads else R.string.typing_what_it_reads_before_android_13
                    // Android 10 to 12 do not let a service read the clipboard.
                    val clipboard = R.string.typing_reads_the_clipboard.takeIf { Build.VERSION.SDK_INT !in 29..32 }
                    listOfNotNull(reads, clipboard, R.string.typing_what_it_ignores, R.string.typing_what_it_keeps, R.string.typing_next_step).forEach {
                        Text(tr(it), fontSize = 14.sp, lineHeight = 21.sp, color = PaletteTheme.secondary)
                    }
                }
                @OptIn(ExperimentalLayoutApi::class)
                FlowRow(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    TextButton(dismiss, Modifier.heightIn(min = 48.dp).focusRequester(focus).testTag("typing-question-cancel")) { Text(tr(R.string.cancel), fontSize = 14.sp) }
                    Button(turnOn, Modifier.heightIn(min = 48.dp).testTag("typing-question-turn-on")) { Text(tr(R.string.typing_turn_on), fontSize = 14.sp) }
                }
            }
        }
    }
}
