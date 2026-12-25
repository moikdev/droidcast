package dev.tinycast.android

import android.view.KeyEvent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun ShortcutDialogs(store: PaletteStore, enabled: Boolean, enable: () -> Unit, close: () -> Unit, embedded: Boolean = false) {
    when (store.dialog) {
        "shortcut-record" -> {
            val target = store.recordingTarget ?: return
            val captured = remember(target) { mutableSetOf<Pair<Int, Int>>() }
            val candidateVisibility = remember { BringIntoViewRequester() }
            val errorVisibility = remember { BringIntoViewRequester() }
            // Keys do not scroll. On a small screen or with large text the reason a shortcut cannot be saved was below the edge.
            LaunchedEffect(store.recordingCandidate, store.recordingError) {
                withFrameNanos { }
                if (store.recordingError != null) errorVisibility.bringIntoView()
                else if (store.recordingCandidate != null) candidateVisibility.bringIntoView()
            }
            Shell(tr(R.string.settings_record_a_shortcut), store.shortcutTitle(target), { store.cancelShortcutRecording() }, Modifier.onPreviewKeyEvent { composeEvent ->
                val event = composeEvent.nativeKeyEvent
                val key = event.deviceId to event.keyCode
                if (event.action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) store.observeRecordingKey(event.asShortcutInput())
                when {
                    event.action == KeyEvent.ACTION_UP -> captured.remove(key)
                    event.action != KeyEvent.ACTION_DOWN -> false
                    event.keyCode == KeyEvent.KEYCODE_ESCAPE && event.asChord().modifiers == 0 -> { store.cancelShortcutRecording(); true }
                    KeyEvent.isModifierKey(event.keyCode) -> false
                    event.asChord().modifiers in setOf(0, ShortcutRules.SHIFT) && event.keyCode in setOf(KeyEvent.KEYCODE_TAB, KeyEvent.KEYCODE_ENTER,
                        KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_DPAD_CENTER,
                        KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
                        KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_MOVE_HOME, KeyEvent.KEYCODE_MOVE_END) -> false
                    event.repeatCount > 0 -> key in captured
                    else -> { captured.add(key); store.captureShortcut(event.asChord()); true }
                }
            }, embedded = embedded) {
                Surface(border = BorderStroke(1.dp, PaletteTheme.border), modifier = Modifier.fillMaxWidth().bringIntoViewRequester(candidateVisibility).testTag("shortcut-candidate")) {
                    Text(store.recordingCandidate?.label() ?: store.recordingTap?.label() ?: tr(R.string.settings_press_a_shortcut), fontSize = if (embedded) 18.sp else 21.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(if (embedded) 14.dp else 20.dp))
                }
                Text(tr(R.string.settings_use_ctrl_alt_or_meta_with_a_key_f1_f12_or), fontSize = 12.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 14.dp).testTag("shortcut-record-help"))
                store.recordingTap?.let { tap ->
                    Text(tr(R.string.settings_modifier_side), color = PaletteTheme.secondary, fontSize = 10.sp, modifier = Modifier.padding(top = 12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ModifierSide.entries.forEach { side ->
                            FilterChip(selected = tap.side == side, onClick = { store.setRecordingModifierSide(side) },
                                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = PaletteTheme.control, selectedLabelColor = PaletteTheme.ink),
                                label = { Text(when (side) { ModifierSide.ANY -> tr(R.string.settings_either); ModifierSide.LEFT -> tr(R.string.settings_left); ModifierSide.RIGHT -> tr(R.string.settings_right) }, fontSize = 12.sp) },
                                modifier = Modifier.testTag("shortcut-side-${side.name}"))
                        }
                    }
                }
                Text(tr(R.string.settings_global_shortcuts_are_paused_until_you_save), fontSize = 11.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 10.dp))
                store.recordingError?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp, modifier = Modifier.padding(top = 14.dp).bringIntoViewRequester(errorVisibility).testTag("shortcut-record-error")) }
                FlowRow(Modifier.fillMaxWidth().padding(top = 20.dp), horizontalArrangement = Arrangement.End) {
                    if (target in store.shortcutConfiguration.bindings) TextButton(onClick = { store.setShortcut(target, null); store.cancelShortcutRecording() }, modifier = Modifier.testTag("shortcut-clear")) { Text(if (embedded) tr(R.string.clear) else tr(R.string.settings_clear_binding), fontSize = 12.sp) }
                    TextButton(onClick = { store.cancelShortcutRecording() }) { Text(tr(R.string.cancel), fontSize = 12.sp) }
                    Button(onClick = store::saveRecordedShortcut, enabled = store.recordingCandidate != null && store.recordingError == null, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp), modifier = Modifier.testTag("shortcut-save")) { Text(tr(R.string.settings_save_shortcut), fontSize = 12.sp) }
                }
            }
        }
        "shortcut-reset" -> Shell(tr(R.string.settings_reset_all_shortcuts), tr(R.string.settings_restore_the_original_keyboard_configuration), { store.dialog = "shortcut-settings" }, embedded = embedded) {
            Text(tr(R.string.settings_this_removes_all_command_bindings_and), fontSize = 13.sp)
            FlowRow(Modifier.fillMaxWidth().padding(top = 20.dp), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { store.dialog = "shortcut-settings" }) { Text(tr(R.string.cancel), fontSize = 12.sp) }
                Button(onClick = { store.resetShortcuts(); store.dialog = "shortcut-settings" }, modifier = Modifier.testTag("shortcut-reset-confirm")) { Text(tr(R.string.settings_reset_shortcuts_2)) }
            }
        }
        "shortcut-settings" -> Shell(tr(R.string.keyboard_shortcuts), tr(R.string.settings_your_commands_one_key_combination_away), close, embedded = embedded) {
            Text(tr(R.string.settings_show_or_hide_droidcast_2), fontSize = 11.sp, color = PaletteTheme.secondary)
            Text(store.shortcutConfiguration.bindings[ShortcutRules.PALETTE]?.label() ?: tr(R.string.not_assigned), fontSize = 20.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 8.dp).testTag("shortcut-global-value"))
            FlowRow(Modifier.fillMaxWidth().padding(top = 10.dp)) {
                Button(onClick = { store.beginShortcutRecording(ShortcutRules.PALETTE) }, modifier = Modifier.testTag("shortcut-global-record")) { Text(tr(R.string.settings_change_global_shortcut)) }
                TextButton(onClick = { runCatching { store.setShortcut(ShortcutRules.PALETTE, ShortcutConfiguration().bindings.getValue(ShortcutRules.PALETTE)) }.onFailure { store.shortcutError = it.message } }) { Text(tr(R.string.restore_default)) }
            }
            Text(if (enabled) tr(R.string.settings_android_approval_is_enabled_check_service) else tr(R.string.settings_bindings_work_in_the_main_palette_enable_the), fontSize = 12.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 14.dp))
            TextButton(onClick = enable, modifier = Modifier.testTag("shortcut-enable-service")) { Text(if (enabled) tr(R.string.settings_manage_keyboard_service) else tr(R.string.open_accessibility_settings)) }
            HorizontalDivider(color = PaletteTheme.separator, modifier = Modifier.padding(vertical = 14.dp))
            Text(tr(R.string.settings_command_bindings), fontSize = 11.sp, color = PaletteTheme.secondary)
            Text(tr(R.string.settings_select_a_command_open_actions_ctrl_k_then), fontSize = 12.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 8.dp))
            val titles = store.commands().associate { it.id to it.title }
            val bindings = store.shortcutConfiguration.bindings.filterKeys { it != ShortcutRules.PALETTE }.entries.sortedBy { titles[it.key] ?: it.key }
            if (bindings.isEmpty()) Text(tr(R.string.settings_no_command_shortcuts_assigned), fontSize = 13.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 12.dp))
            else LazyColumn(Modifier.fillMaxWidth().heightIn(max = 220.dp).testTag("shortcut-bindings")) {
                items(bindings, key = { it.key }) { (id, chord) ->
                    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                        Text(titles[id] ?: tr(R.string.settings_unavailable_command_2, id), fontSize = 13.sp)
                        Text(chord.label(), fontSize = 12.sp, color = PaletteTheme.secondary)
                        Row {
                            TextButton(onClick = { store.beginShortcutRecording(id) }) { Text(tr(R.string.change)) }
                            TextButton(onClick = { store.setShortcut(id, null) }, modifier = Modifier.testTag("shortcut-remove-$id")) { Text(tr(R.string.clear)) }
                        }
                    }
                }
            }
            store.shortcutError?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp, modifier = Modifier.testTag("shortcut-settings-error")) }
            TextButton(onClick = { store.dialog = "shortcut-reset" }, modifier = Modifier.testTag("shortcut-reset")) { Text(tr(R.string.settings_reset_all_shortcuts_2)) }
            TextButton(onClick = { store.dialog = "shortcut-help" }) { Text(tr(R.string.settings_in_palette_keyboard_help)) }
            Text(tr(R.string.settings_the_service_filters_configured_key_pairs), fontSize = 11.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 10.dp))
        }
    }
}
