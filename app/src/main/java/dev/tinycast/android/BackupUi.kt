package dev.tinycast.android

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private fun describe(item: AiPrompt) = item.text.take(200).ifEmpty { tr(R.string.backup_original_prompt) } + (item.choice?.let { "\n" + tr(R.string.backup_model, it.use.model.id) }.orEmpty())

@Composable
internal fun BackupDialog(store: PaletteStore, run: (Command) -> Unit, close: () -> Unit, embedded: Boolean = false) {
    val preview = store.backupDocument
    val busy = store.backupBusy
    // Escape and Back leave a preview for the backup page. Only the backup page itself closes.
    // While a file is read they stop the reading. Writing and applying finish first.
    fun dismiss() { if (busy) store.cancelImport() else { store.discardImport(); if (preview == null) close() } }
    fun command(id: String) = run(Command(id, "Backup", ""))
    store.lockedImport?.let { ImportPasswordDialog(store, it, embedded); return }
    if (store.dialog == "backup-confirm" && preview != null) {
        val plan = runCatching { store.restorePlan() }
        Shell(tr(R.string.backup_apply_this_backup), tr(R.string.backup_only_your_selected_categories_will_change), { if (!busy) store.dialog = "backup-preview" }, embedded = embedded) {
            Text(if (store.restorePolicy == RestorePolicy.REPLACE) tr(R.string.backup_replace_deletes_the_current_contents_of) else tr(R.string.backup_merge_keeps_existing_items_and_their), fontSize = 13.sp, lineHeight = 20.sp)
            plan.getOrNull()?.let { Text(it.reviewSummary(), color = PaletteTheme.secondary, fontSize = 12.sp, modifier = Modifier.padding(top = 16.dp)) }
            Text(tr(R.string.backup_pins_aliases_ranking_and_keyboard_bindings), color = PaletteTheme.secondary, fontSize = 12.sp, modifier = Modifier.padding(top = 12.dp))
            if (BackupCategory.SHORTCUTS in store.restoreCategories) Text(tr(R.string.backup_selected_keyboard_bindings_take_effect_after), color = PaletteTheme.ink, fontSize = 12.sp, modifier = Modifier.padding(top = 12.dp).testTag("backup-shortcut-warning"))
            if (BackupCategory.CUSTOM in store.restoreCategories) Text(if (store.restorePolicy == RestorePolicy.REPLACE) tr(R.string.backup_every_custom_command_will_be_off_until_you) else tr(R.string.backup_custom_commands_added_from_this_backup_stay), color = PaletteTheme.ink, fontSize = 12.sp, modifier = Modifier.padding(top = 12.dp).testTag("backup-custom-warning"))
            store.backupError?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 12.dp)) }
            if (busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(top = 12.dp))
            Row(Modifier.fillMaxWidth().padding(top = 20.dp), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { store.dialog = "backup-preview" }, enabled = !busy) { Text(tr(R.string.back)) }
                Button(onClick = store::applyBackup, enabled = plan.isSuccess && !busy, modifier = Modifier.testTag("backup-confirm")) { Text(tr(R.string.backup_apply_backup)) }
            }
        }
        return
    }
    val importing = preview != null && store.dialog == "backup-preview"
    // A new page starts at its top, not where the last one was scrolled to.
    key(importing) { Shell(if (importing) tr(R.string.backup_preview_backup) else tr(R.string.backup_and_restore), if (importing) tr(R.string.backup_review_categories_and_conflicts_before) else tr(R.string.backup_portable_collections_and_settings), ::dismiss, embedded = embedded) {
        val available = if (importing) preview!!.categories else BackupCategory.entries.toSet()
        val selected = if (importing) store.restoreCategories else store.backupCategories
        val data = if (importing) preview!!.data else store.backupSnapshot()
        BackupCategory.entries.forEach { category ->
            val enabled = category in available && !busy
            Row(Modifier.fillMaxWidth().toggleable(value = category in selected, enabled = enabled, role = Role.Checkbox, onValueChange = { checked ->
                val next = if (checked) selected + category else selected - category
                if (importing) store.restoreCategories = next else store.backupCategories = next
                store.backupFailure = null
            }).testTag("backup-category-${category.name}").padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = category in selected, enabled = enabled, onCheckedChange = null)
                val state = if (category in available) data.count(category).toString() else tr(R.string.backup_not_included)
                // With large text the words need a line of their own, or a long label is cut in the middle of a word.
                val below = category !in available && LocalDensity.current.fontScale > 1.3f
                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(category.label, color = if (enabled) PaletteTheme.ink else PaletteTheme.secondary)
                    if (below) Text(state, fontSize = 12.sp, color = PaletteTheme.secondary)
                }
                if (!below) Text(state, fontSize = 12.sp, color = PaletteTheme.secondary)
            }
        }
        HorizontalDivider(modifier = Modifier.padding(vertical = 14.dp), color = PaletteTheme.separator)
        Text(tr(R.string.backup_backups_contain_readable_text_including), color = PaletteTheme.secondary, fontSize = 12.sp, lineHeight = 18.sp)
        if (importing) {
            ForeignImportSummary(preview!!, store.clips, store.restoreCategories, store.restorePolicy)
            var inspect by remember(preview) { mutableStateOf(false) }
            TextButton(onClick = { inspect = !inspect }, modifier = Modifier.testTag("backup-inspect")) { Text(if (inspect) tr(R.string.backup_hide_backup_contents) else tr(R.string.backup_inspect_backup_contents)) }
            if (inspect) {
                val entries = remember(preview, selected, store.emoji.entries, Languages.shown) { buildList<Pair<String, String>> {
                    if (BackupCategory.NOTES in selected) data.notes.forEach { add(tr(R.string.backup_note, it.title) to it.body.take(200)) }
                    if (BackupCategory.LINKS in selected) data.links.forEach { add(tr(R.string.backup_quicklink, it.title) to it.body + "\n" + tr(R.string.backup_alias, it.alias.ifEmpty { tr(R.string.none) }) + if (it.hidden) "\n" + tr(R.string.itemfiles_hidden_from_main_search) else "") }
                    if (BackupCategory.CLIPS in selected) data.clips.forEach { add(tr(R.string.backup_saved_clip, it.title) to it.body.take(200)) }
                    if (BackupCategory.SNIPPETS in selected) data.snippets.forEach { add(tr(R.string.backup_snippet, it.title) to it.body.take(200) + if (it.alias.isEmpty()) "" else "\n" + tr(R.string.backup_keyword, it.alias)) }
                    if (BackupCategory.CUSTOM in selected) data.custom.forEach { item -> add(tr(R.string.backup_custom_command, item.title) to item.customSpec()?.preview().orEmpty()) }
                    if (BackupCategory.CALCULATIONS in selected) data.calculations.forEach { add(tr(R.string.backup_saved_answer, it.asked) to it.answer.take(200) + if (it.copy == it.answer) "" else "\n" + tr(R.string.backup_copies, it.copy.take(200))) }
                    if (BackupCategory.AI in selected) {
                        data.ai.actions.forEach { add(tr(R.string.backup_text_action, it.name) to describe(it)) }
                        data.ai.presets.forEach { add(tr(R.string.backup_chat_preset, it.name) to describe(it)) }
                        if (data.ai.instructions.isNotEmpty()) add(tr(R.string.backup_custom_instructions_2) to data.ai.instructions.take(200))
                    }
                    if (BackupCategory.PREFERENCES in selected) {
                        data.pins.sorted().forEach { add(tr(R.string.backup_pin) to it) }
                        data.widgets?.let { layout ->
                            layout.slots.forEach { slot -> add(tr(R.string.backup_widget, widthLabel(slot.span)) to widgetKinds.first { it.id == slot.id }.title) }
                            add(tr(R.string.backup_world_clocks) to layout.zones.joinToString(", "))
                        }
                        data.aliases.toSortedMap().forEach { (id, alias) -> add(tr(R.string.backup_alias_2, id) to alias.ifEmpty { tr(R.string.backup_disabled) }) }
                    }
                    if (BackupCategory.EMOJI in selected) {
                        add(tr(R.string.backup_emoji_grid) to (data.emoji.gridColumns?.let { trCount(R.plurals.backup_columns, it) } ?: tr(R.string.backup_automatic)))
                        val emojiById = store.emoji.entries.associateBy { it.id }
                        data.emoji.favorites.forEachIndexed { index, id ->
                            val entry = emojiById[id]
                            add(tr(R.string.backup_emoji_favorite, index + 1) to (entry?.let { "${it.glyph} · ${it.name}" } ?: tr(R.string.backup_unavailable_emoji, id)))
                        }
                    }
                    if (BackupCategory.FILE_RULES in selected) data.fileRules.let { rules ->
                        add(tr(R.string.backup_hidden_files_in_search) to if (rules.includeHidden) tr(R.string.backup_included) else tr(R.string.backup_left_out))
                        rules.added.forEach { add(tr(R.string.backup_ignored_in_file_search) to it) }
                        rules.removedDefaults.forEach { add(tr(R.string.backup_no_longer_ignored_in_file_search) to it) }
                    }
                    if (BackupCategory.LEARNING in selected) data.usage.toSortedMap().forEach { (id, count) -> add(tr(R.string.backup_usage, id) to count.toString()) }
                    if (BackupCategory.SHORTCUTS in selected) data.shortcuts.bindings.toSortedMap().forEach { (id, chord) ->
                        val name = (data.notes + data.links + data.clips + data.snippets + data.custom).firstOrNull { it.id == id }?.title ?: data.ai.actions.firstOrNull { it.id == id }?.name ?: store.shortcutTitle(id)
                        add(tr(R.string.backup_keyboard_shortcut, name) to chord.label())
                    }
                } }
                Text(tr(R.string.backup_all_selected_entries_note_clip_snippet), fontSize = 11.sp, color = PaletteTheme.secondary)
                LazyColumn(Modifier.fillMaxWidth().height(180.dp).testTag("backup-contents")) {
                    items(entries) { (title, detail) ->
                        Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                            Text(title, fontSize = 12.sp)
                            Text(detail, fontSize = 11.sp, color = PaletteTheme.secondary)
                        }
                    }
                }
            }
            listOf(RestorePolicy.MERGE to tr(R.string.backup_merge_keep_existing_conflicts), RestorePolicy.REPLACE to tr(R.string.backup_replace_selected_categories)).forEach { (policy, label) ->
                Row(Modifier.fillMaxWidth().toggleable(store.restorePolicy == policy, role = Role.RadioButton, onValueChange = { store.restorePolicy = policy; store.backupFailure = null }).testTag("backup-policy-${policy.name}"), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = store.restorePolicy == policy, onClick = null)
                    Text(label, fontSize = 13.sp)
                }
            }
            val plan = runCatching { store.restorePlan() }
            // With nothing to import there is nothing to select. The line above says so.
            if (available.isNotEmpty()) plan.exceptionOrNull()?.message?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp).testTag("backup-plan-error").semantics { liveRegion = LiveRegionMode.Polite }) }
            plan.getOrNull()?.let { Text(it.reviewSummary(), fontSize = 12.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 8.dp).testTag("backup-plan-summary")) }
            Row(Modifier.fillMaxWidth().padding(top = 20.dp), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = store::discardImport, modifier = Modifier.testTag("backup-cancel-import")) { Text(tr(R.string.backup_cancel_import)) }
                Button(onClick = { store.dialog = "backup-confirm" }, enabled = plan.isSuccess, modifier = Modifier.testTag("backup-review")) { Text(tr(R.string.backup_review_changes)) }
            }
        } else {
            store.backupError?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp, modifier = Modifier.padding(top = 14.dp).testTag("backup-error").semantics { liveRegion = LiveRegionMode.Polite }) }
            if (busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(top = 14.dp))
            Button(onClick = { command("backup-write") }, enabled = selected.isNotEmpty() && !busy, modifier = Modifier.fillMaxWidth().padding(top = 20.dp).testTag("backup-export")) { Text(tr(R.string.backup_export_selected_categories)) }
            OutlinedButton(onClick = { command("backup-read") }, enabled = !busy, modifier = Modifier.fillMaxWidth().padding(top = 8.dp).testTag("backup-import")) { Text(tr(R.string.backup_choose_backup_to_preview)) }
            Text(IMPORT_FORMATS, color = PaletteTheme.secondary, fontSize = 12.sp, lineHeight = 18.sp, modifier = Modifier.padding(top = 8.dp))
            SeparateFiles(::command, busy)
            if (store.importJob != null) TextButton(onClick = store::cancelImport, modifier = Modifier.align(Alignment.End).testTag("import-cancel")) { Text(tr(R.string.backup_cancel_import)) }
            TextButton(onClick = ::dismiss, enabled = !busy, modifier = Modifier.align(Alignment.End).padding(top = 8.dp)) { Text(tr(R.string.done)) }
        }
    } }
}
