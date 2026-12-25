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
            Shell("Record a shortcut", store.shortcutTitle(target), { store.cancelShortcutRecording() }, Modifier.onPreviewKeyEvent { composeEvent ->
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
                    Text(store.recordingCandidate?.label() ?: store.recordingTap?.label() ?: "Press a shortcut…", fontSize = if (embedded) 18.sp else 21.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(if (embedded) 14.dp else 20.dp))
                }
                Text("Use Ctrl, Alt or Meta with a key, F1–F12, or quickly tap the same Ctrl, Alt, Shift or Meta key twice. Release between taps; holding or using another key cancels a tap sequence. Tab / Shift+Tab move focus; Escape cancels.", fontSize = 12.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 14.dp).testTag("shortcut-record-help"))
                store.recordingTap?.let { tap ->
                    Text("MODIFIER SIDE", color = PaletteTheme.secondary, fontSize = 10.sp, modifier = Modifier.padding(top = 12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ModifierSide.entries.forEach { side ->
                            FilterChip(selected = tap.side == side, onClick = { store.setRecordingModifierSide(side) },
                                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = PaletteTheme.control, selectedLabelColor = PaletteTheme.ink),
                                label = { Text(when (side) { ModifierSide.ANY -> "Either"; ModifierSide.LEFT -> "Left"; ModifierSide.RIGHT -> "Right" }, fontSize = 12.sp) },
                                modifier = Modifier.testTag("shortcut-side-${side.name}"))
                        }
                    }
                }
                Text("Global shortcuts are paused until you save or cancel.", fontSize = 11.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 10.dp))
                store.recordingError?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp, modifier = Modifier.padding(top = 14.dp).bringIntoViewRequester(errorVisibility).testTag("shortcut-record-error")) }
                FlowRow(Modifier.fillMaxWidth().padding(top = 20.dp), horizontalArrangement = Arrangement.End) {
                    if (target in store.shortcutConfiguration.bindings) TextButton(onClick = { store.setShortcut(target, null); store.cancelShortcutRecording() }, modifier = Modifier.testTag("shortcut-clear")) { Text(if (embedded) "Clear" else "Clear binding", fontSize = 12.sp) }
                    TextButton(onClick = { store.cancelShortcutRecording() }) { Text("Cancel", fontSize = 12.sp) }
                    Button(onClick = store::saveRecordedShortcut, enabled = store.recordingCandidate != null && store.recordingError == null, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp), modifier = Modifier.testTag("shortcut-save")) { Text("Save shortcut", fontSize = 12.sp) }
                }
            }
        }
        "shortcut-reset" -> Shell("Reset all shortcuts?", "Restore the original keyboard configuration.", { store.dialog = "shortcut-settings" }, embedded = embedded) {
            Text("This removes all command bindings and restores Ctrl + Space for showing or hiding Droidcast. Your notes, links, pins and Android service consent stay unchanged.", fontSize = 13.sp)
            FlowRow(Modifier.fillMaxWidth().padding(top = 20.dp), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { store.dialog = "shortcut-settings" }) { Text("Cancel", fontSize = 12.sp) }
                Button(onClick = { store.resetShortcuts(); store.dialog = "shortcut-settings" }, modifier = Modifier.testTag("shortcut-reset-confirm")) { Text("Reset shortcuts") }
            }
        }
        "shortcut-settings" -> Shell("Keyboard shortcuts", "Your commands, one key combination away.", close, embedded = embedded) {
            Text("SHOW OR HIDE DROIDCAST", fontSize = 11.sp, color = PaletteTheme.secondary)
            Text(store.shortcutConfiguration.bindings[ShortcutRules.PALETTE]?.label() ?: "Not assigned", fontSize = 20.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 8.dp).testTag("shortcut-global-value"))
            FlowRow(Modifier.fillMaxWidth().padding(top = 10.dp)) {
                Button(onClick = { store.beginShortcutRecording(ShortcutRules.PALETTE) }, modifier = Modifier.testTag("shortcut-global-record")) { Text("Change global shortcut") }
                TextButton(onClick = { runCatching { store.setShortcut(ShortcutRules.PALETTE, ShortcutConfiguration().bindings.getValue(ShortcutRules.PALETTE)) }.onFailure { store.shortcutError = it.message } }) { Text("Restore default") }
            }
            Text(if (enabled) "Android approval is enabled. Check service connection and delivery in Settings → General." else "Bindings work in the main palette. Enable the optional keyboard service to use them from other apps.", fontSize = 12.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 14.dp))
            TextButton(onClick = enable, modifier = Modifier.testTag("shortcut-enable-service")) { Text(if (enabled) "Manage keyboard service" else "Open accessibility settings") }
            HorizontalDivider(color = PaletteTheme.separator, modifier = Modifier.padding(vertical = 14.dp))
            Text("COMMAND BINDINGS", fontSize = 11.sp, color = PaletteTheme.secondary)
            Text("Select a command, open Actions (Ctrl + K), then choose Set keyboard shortcut. Unavailable commands stay listed here so their bindings can be cleared.", fontSize = 12.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 8.dp))
            val titles = store.commands().associate { it.id to it.title }
            val bindings = store.shortcutConfiguration.bindings.filterKeys { it != ShortcutRules.PALETTE }.entries.sortedBy { titles[it.key] ?: it.key }
            if (bindings.isEmpty()) Text("No command shortcuts assigned", fontSize = 13.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 12.dp))
            else LazyColumn(Modifier.fillMaxWidth().heightIn(max = 220.dp).testTag("shortcut-bindings")) {
                items(bindings, key = { it.key }) { (id, chord) ->
                    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                        Text(titles[id] ?: "Unavailable command · $id", fontSize = 13.sp)
                        Text(chord.label(), fontSize = 12.sp, color = PaletteTheme.secondary)
                        Row {
                            TextButton(onClick = { store.beginShortcutRecording(id) }) { Text("Change") }
                            TextButton(onClick = { store.setShortcut(id, null) }, modifier = Modifier.testTag("shortcut-remove-$id")) { Text("Clear") }
                        }
                    }
                }
            }
            store.shortcutError?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp, modifier = Modifier.testTag("shortcut-settings-error")) }
            TextButton(onClick = { store.dialog = "shortcut-reset" }, modifier = Modifier.testTag("shortcut-reset")) { Text("Reset all shortcuts…") }
            TextButton(onClick = { store.dialog = "shortcut-help" }) { Text("In-palette keyboard help") }
            Text("The service filters configured key pairs only. It does not retrieve screen content or save keystrokes. Android/OEM shortcuts may affect which combinations reach the app.", fontSize = 11.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 10.dp))
        }
    }
}
