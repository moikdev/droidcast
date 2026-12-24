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
import androidx.compose.ui.text.font.FontFamily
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
    var error by remember(Languages.shown) { mutableStateOf<String?>(null) }
    RuleSwitch(tr(R.string.files_search_inside_text_files), tr(R.string.files_reads_the_first_kb_of_each_text_file_on_this, FileTextIndex.MAX_FILE_BYTES / 1024),
        model.searchText, ready && model.enabled, "folder-text", model::changeSearchText)
    RuleSwitch(tr(R.string.files_include_hidden_files), tr(R.string.files_files_and_folders_whose_names_start_with_a), rules.includeHidden, ready, "folder-hidden") { model.changeRules(rules.copy(includeHidden = it)) }
    Row(Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button) { open = !open }.heightIn(min = 48.dp)
        .semantics { stateDescription = if (open) tr(R.string.files_expanded) else tr(R.string.files_collapsed) }.testTag("folder-ignore"), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(tr(R.string.files_ignored_files_and_folders), fontSize = 13.sp)
            Text(trCount(R.plurals.files_rules_a_matching_folder_is_skipped_with, rules.patterns.size), fontSize = 11.sp, lineHeight = 16.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 2.dp))
        }
        Text(if (open) tr(R.string.files_hide) else tr(R.string.files_show_rules), fontSize = 12.sp, color = PaletteTheme.accent)
    }
    if (!open) return
    fun add() {
        runCatching { rules.add(draft) }.onSuccess { model.changeRules(it); draft = ""; error = null }.onFailure { error = it.message }
    }
    Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(draft, { draft = it; error = null }, label = { Text(tr(R.string.files_name_or_pattern), fontSize = 12.sp) }, placeholder = { Text(tr(R.string.files_old_backups_tmp_or_documents_archive), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            singleLine = true, shape = RoundedCornerShape(10.dp), textStyle = androidx.compose.ui.text.TextStyle(fontSize = 14.sp), modifier = Modifier.weight(1f).paletteFocusBookmark().testTag("folder-ignore-field"),
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(autoCorrectEnabled = false, imeAction = androidx.compose.ui.text.input.ImeAction.Done),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { add() }))
        TextButton(onClick = ::add, modifier = Modifier.padding(start = 8.dp).heightIn(min = 48.dp).testTag("folder-ignore-add")) { Text(tr(R.string.add)) }
    }
    error?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 4.dp).testTag("folder-ignore-error").semantics { liveRegion = LiveRegionMode.Polite }) }
    Text(tr(R.string.files_without_a_slash_a_rule_matches_a_name), fontSize = 11.sp, lineHeight = 16.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 6.dp))
    FlowRow(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        rules.patterns.forEach { pattern ->
            Row(Modifier.heightIn(min = 48.dp).clickable(role = Role.Button, onClickLabel = tr(R.string.remove)) { model.changeRules(rules.remove(pattern)) }
                .semantics(mergeDescendants = true) { contentDescription = tr(R.string.files_remove, pattern) }.testTag("folder-rule-$pattern"), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.clip(RoundedCornerShape(8.dp)).background(PaletteTheme.control).padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(pattern, fontSize = 12.sp, lineHeight = 17.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f, fill = false))
                    Spacer(Modifier.width(8.dp)); Glyph("close", PaletteTheme.secondary, 11)
                }
            }
        }
    }
    if (rules.added.isNotEmpty() || rules.removedDefaults.isNotEmpty())
        TextButton(onClick = { model.changeRules(rules.restoreDefaults()); error = null }, modifier = Modifier.heightIn(min = 48.dp).testTag("folder-ignore-restore")) { Text(tr(R.string.files_restore_defaults)) }
}
