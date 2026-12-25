@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dev.tinycast.android

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
private fun RuleSwitch(title: String, detail: String, checked: Boolean, enabled: Boolean, tag: String, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = change).heightIn(min = 48.dp).testTag(tag).padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, fontSize = 13.sp)
            Text(detail, fontSize = 11.sp, lineHeight = 16.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 2.dp))
        }
        Switch(checked, onCheckedChange = null, enabled = enabled)
    }
}

/** What a scan reads and what it leaves out. */
@Composable
internal fun FileRulesSection(model: FolderSearch) {
    val rules = model.rules
    val ready = !model.loading && !model.changing
    var open by rememberSaveable { mutableStateOf(false) }
    var draft by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    RuleSwitch("Search inside text files", "Reads the first ${FileTextIndex.MAX_FILE_BYTES / 1024} KB of each text file on this device and keeps a private copy to search. Turning this off deletes the copy.",
        model.searchText, ready && model.enabled, "folder-text", model::changeSearchText)
    RuleSwitch("Include hidden files", "Files and folders whose names start with a dot.", rules.includeHidden, ready, "folder-hidden") { model.changeRules(rules.copy(includeHidden = it)) }
    Row(Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button) { open = !open }.heightIn(min = 48.dp)
        .semantics { stateDescription = if (open) "Expanded" else "Collapsed" }.testTag("folder-ignore"), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text("Ignored files and folders", fontSize = 13.sp)
            Text("${rules.patterns.size} rules. A matching folder is skipped with everything in it.", fontSize = 11.sp, lineHeight = 16.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 2.dp))
        }
        Text(if (open) "Hide" else "Show", fontSize = 12.sp, color = PaletteTheme.accent)
    }
    if (!open) return
    fun add() {
        runCatching { rules.add(draft) }.onSuccess { model.changeRules(it); draft = ""; error = null }.onFailure { error = it.message }
    }
    Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        // After a rotation, typing goes on after the text that is already there.
        var typed by remember { mutableStateOf(TextFieldValue(draft, TextRange(draft.length))) }
        val field = if (typed.text == draft) typed else TextFieldValue(draft, TextRange(draft.length))
        SideEffect { if (typed != field) typed = field }
        OutlinedTextField(field, { next ->
            if (next.text != typed.text) { draft = next.text; error = null }
            typed = next
        }, label = { Text("Name or pattern", fontSize = 12.sp) }, placeholder = { Text("Old backups, *.tmp or Documents/Archive", fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            singleLine = true, shape = RoundedCornerShape(10.dp), textStyle = androidx.compose.ui.text.TextStyle(fontSize = 14.sp), modifier = Modifier.weight(1f).paletteFocusBookmark().testTag("folder-ignore-field"),
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(autoCorrectEnabled = false, imeAction = androidx.compose.ui.text.input.ImeAction.Done),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { add() }))
        TextButton(onClick = ::add, modifier = Modifier.padding(start = 8.dp).heightIn(min = 48.dp).testTag("folder-ignore-add")) { Text("Add") }
    }
    error?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 4.dp).testTag("folder-ignore-error").semantics { liveRegion = LiveRegionMode.Polite }) }
    Text("Without a slash, a rule matches a name anywhere. With one, it matches the path from the folder you chose. * stands for any text.", fontSize = 11.sp, lineHeight = 16.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 6.dp))
    FlowRow(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        rules.patterns.forEach { pattern ->
            Row(Modifier.heightIn(min = 48.dp).clickable(role = Role.Button, onClickLabel = "Remove") { model.changeRules(rules.remove(pattern)) }
                .semantics(mergeDescendants = true) { contentDescription = "Remove $pattern" }.testTag("folder-rule-$pattern"), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.clip(RoundedCornerShape(8.dp)).background(PaletteTheme.control).padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(pattern, fontSize = 12.sp, lineHeight = 17.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f, fill = false))
                    Spacer(Modifier.width(8.dp)); Glyph("close", PaletteTheme.secondary, 11)
                }
            }
        }
    }
    if (rules.added.isNotEmpty() || rules.removedDefaults.isNotEmpty())
        TextButton(onClick = { model.changeRules(rules.restoreDefaults()); error = null }, modifier = Modifier.heightIn(min = 48.dp).testTag("folder-ignore-restore")) { Text("Restore defaults") }
}
