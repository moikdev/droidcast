package dev.tinycast.android

import android.content.Context
import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
internal fun ColumnScope.SettingsFilePage(store: PaletteStore) {
    val context = LocalContext.current
    val file = remember { SettingsFile.get(context) }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { file.picked(store, it) }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { file.picked(store, it) }
    fun choose() = runCatching { open.launch(arrayOf("application/json", "text/*", "application/octet-stream")) }.onFailure { store.message = tr(R.string.backup_androids_file_chooser_is_unavailable_on_this) }
    fun createNew() = runCatching { create.launch("droidcast-settings.json") }.onFailure { store.message = tr(R.string.backup_androids_file_chooser_is_unavailable_on_this) }
    LifecycleResumeEffect(file) { file.pageVisible = true; onPauseOrDispose { file.pageVisible = false } }
    var slow by remember { mutableStateOf(false) }
    LaunchedEffect(file.busy) { slow = false; if (file.busy) { delay(500); slow = true } }
    val ready = !file.busy
    val status = file.status

    if (slow || !file.loaded) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (slow) Note(tr(R.string.backup_waiting_for_the_app_that_stores_the_file), Modifier.padding(bottom = 12.dp))
    if (!file.loaded) return
    file.pickError?.let { SettingsCard { Problem(it.text, "settings-file-pick-error") } }
    val question = file.question
    if (question != null) QuestionCard(question, ready, file)
    else if (status == SettingsFileStatus.Off) SettingsCard {
        Text(tr(R.string.off), fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.testTag("settings-file-off"))
        Note(tr(R.string.backup_droidcast_writes_your_settings_to_one_file))
        Note(tr(R.string.backup_notes_clips_snippets_quicklinks_extensions))
        Actions {
            Button(onClick = { createNew() }, enabled = ready, modifier = Modifier.action("settings-file-create")) { Text(tr(R.string.backup_create_a_file)) }
            OutlinedButton(onClick = { choose() }, enabled = ready, modifier = Modifier.action("settings-file-open")) { Text(tr(R.string.backup_use_an_existing_file)) }
        }
    } else {
        SettingsCard {
            Text(file.title, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.testTag("settings-file-name"))
            when (status) {
                is SettingsFileStatus.UpToDate -> Note(tr(R.string.backup_up_to_date_checked_at, moment(context, status.at)), Modifier.live("settings-file-status"))
                is SettingsFileStatus.Conflict -> Problem(tr(R.string.backup_the_same_settings_changed_in_droidcast_and), "settings-file-status")
                is SettingsFileStatus.Unusable -> Problem(tr(R.string.backup_your_current_settings_were_kept_changes_you, status.message), "settings-file-status")
                is SettingsFileStatus.Unavailable -> Problem(tr(R.string.backup_your_current_settings_were_kept, status.message), "settings-file-status")
                SettingsFileStatus.Off -> Unit
            }
            if (status is SettingsFileStatus.UpToDate)
                Note(tr(R.string.backup_changes_in_droidcast_are_saved_to_the_file))
            var replacing by remember(status) { mutableStateOf(false) }
            if (replacing) {
                Note(tr(R.string.backup_this_deletes_what_is_in_now_and_writes_your, file.title))
                Actions {
                    Button(onClick = { file.replaceUnusable() }, enabled = ready, modifier = Modifier.action("settings-file-replace-confirm")) { Text(tr(R.string.backup_replace_the_file)) }
                    TextButton(onClick = { replacing = false }, modifier = Modifier.action()) { Text(tr(R.string.cancel)) }
                }
            } else Actions {
                if (status is SettingsFileStatus.Unavailable) {
                    Button(onClick = { choose() }, enabled = ready, modifier = Modifier.action("settings-file-open")) { Text(tr(R.string.backup_choose_the_file_again)) }
                    OutlinedButton(onClick = { createNew() }, enabled = ready, modifier = Modifier.action("settings-file-create")) { Text(tr(R.string.backup_create_a_new_file)) }
                }
                OutlinedButton(onClick = { file.checkNow() }, enabled = ready, modifier = Modifier.action("settings-file-check")) { Text(tr(R.string.backup_check_now)) }
                if (status is SettingsFileStatus.Unusable)
                    OutlinedButton(onClick = { replacing = true }, enabled = ready, modifier = Modifier.action("settings-file-replace")) { Text(tr(R.string.backup_replace_the_file_2)) }
                TextButton(onClick = { file.turnOff() }, enabled = ready, modifier = Modifier.action("settings-file-turn-off")) { Text(tr(R.string.backup_turn_off)) }
            }
            Note(tr(R.string.backup_turning_this_off_leaves_the_file_where_it_is))
        }
        if (status is SettingsFileStatus.Conflict) SettingsCard {
            Title(tr(R.string.backup_changed_in_both_places))
            Changes(status.changes)
            Actions {
                Button(onClick = { file.resolve(SettingsSide.FILE) }, enabled = ready, modifier = Modifier.action("settings-file-keep-file")) { Text(tr(R.string.backup_use_the_files_values)) }
                OutlinedButton(onClick = { file.resolve(SettingsSide.APP) }, enabled = ready, modifier = Modifier.action("settings-file-keep-app")) { Text(tr(R.string.backup_use_droidcasts_values)) }
            }
        }
        if (file.issues.isNotEmpty() && (status is SettingsFileStatus.UpToDate || status is SettingsFileStatus.Conflict)) SettingsCard { Issues(file.issues) }
    }

    SettingsSectionLabel(tr(R.string.backup_earlier_settings))
    var restoring by remember { mutableStateOf<EarlierSettings?>(null) }
    BackHandler(restoring != null) { restoring = null }
    if (file.history.isEmpty()) Note(tr(R.string.backup_nothing_here_yet_while_the_settings_file_is))
    else SettingsCard {
        file.history.forEachIndexed { index, entry ->
            if (index > 0) HorizontalDivider(color = PaletteTheme.separator)
            val time = moment(context, entry.at, withDate = true)
            Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                Text(entry.title, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                Note(time)
                if (restoring !== entry) OutlinedButton(onClick = { restoring = entry }, enabled = ready,
                    modifier = Modifier.padding(top = 8.dp).action("settings-file-restore-$index").semantics { contentDescription = tr(R.string.backup_restore_settings_from, time) }) { Text(tr(R.string.backup_restore)) }
                else {
                    val changes by produceState<List<SettingChange>?>(null, entry, store.pins, store.aliases, store.shortcutConfiguration, store.emoji.favorites, store.emoji.defaultGridColumns) {
                        value = file.changesTo(entry)
                    }
                    changes?.let { found ->
                        if (found.isEmpty()) Note(tr(R.string.backup_these_are_the_same_as_your_current_settings)) else Changes(found) { now, restored -> listOf(tr(R.string.backup_now, now), tr(R.string.backup_after_restoring, restored)) }
                        Actions {
                            if (found.isNotEmpty()) Button(onClick = { file.restore(entry); restoring = null }, enabled = ready, modifier = Modifier.action("settings-file-restore-confirm")) { Text(tr(R.string.backup_restore_these_settings)) }
                            TextButton(onClick = { restoring = null }, modifier = Modifier.action()) { Text(tr(R.string.cancel)) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QuestionCard(question: SettingsFileQuestion, ready: Boolean, file: SettingsFile) = SettingsCard {
    val name = question.name.ifEmpty { tr(R.string.backup_your_settings_file) }
    Title(if (question.error == null) tr(R.string.backup_already_has_settings, name) else tr(R.string.backup_cant_be_used_as_it_is, name), Modifier.testTag("settings-file-question"))
    if (question.error != null) {
        Problem(question.error.text, "settings-file-question-error")
        Note(tr(R.string.backup_you_can_fix_the_file_and_choose_it_again))
    } else {
        Note(tr(R.string.backup_choose_which_settings_to_keep_using_the_file))
        if (question.changes.isEmpty()) Note(tr(R.string.backup_the_file_matches_your_current_settings)) else Changes(question.changes)
        if (question.issues.isNotEmpty()) { Spacer(Modifier.height(12.dp)); Issues(question.issues) }
    }
    Actions {
        if (question.error == null) Button(onClick = { file.useFile() }, enabled = ready, modifier = Modifier.action("settings-file-use")) { Text(tr(R.string.backup_use_the_files_settings)) }
        OutlinedButton(onClick = { file.replaceCandidate() }, enabled = ready, modifier = Modifier.action("settings-file-replace-first")) { Text(tr(R.string.backup_replace_the_file)) }
        TextButton(onClick = { file.cancelQuestion() }, enabled = ready, modifier = Modifier.action("settings-file-cancel")) { Text(tr(R.string.cancel)) }
    }
}

private const val SHOWN = 12

/** The time in the shown language. A date says its year when it is another one. */
private fun moment(context: Context, millis: Long, withDate: Boolean = false): String {
    val at = Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault())
    val date = if (!withDate) "" else if (at.year == LocalDate.now().year) "MMMd" else "yMMMd"
    val pattern = DateFormat.getBestDateTimePattern(Languages.locale, date + if (DateFormat.is24HourFormat(context)) "Hm" else "hm")
    return DateTimeFormatter.ofPattern(pattern, Languages.locale).format(at)
}

@Composable
private fun Changes(changes: List<SettingChange>, sides: (String, String) -> List<String> = { app, file -> listOf(tr(R.string.backup_droidcast, app), tr(R.string.backup_file, file)) }) {
    changes.take(SHOWN).forEach { change ->
        Column(Modifier.fillMaxWidth().padding(top = 12.dp).semantics(mergeDescendants = true) {}) {
            Text(change.key, fontSize = 12.sp, lineHeight = 17.sp, fontFamily = FontFamily.Monospace)
            sides(change.app, change.file).forEach { Note(it) }
        }
    }
    if (changes.size > SHOWN) Note(trCount(R.plurals.backup_and_more_2, changes.size - SHOWN), Modifier.padding(top = 8.dp))
}

@Composable
private fun Issues(issues: List<FileIssue>) {
    Title(tr(R.string.backup_check_these_lines), Modifier.testTag("settings-file-issues"))
    Note(tr(R.string.backup_these_have_no_effect_for_now_droidcast_left))
    issues.take(SHOWN).forEach { issue ->
        Column(Modifier.fillMaxWidth().padding(top = 12.dp).semantics(mergeDescendants = true) {}) {
            Text(if (issue.line > 0) tr(R.string.backup_line_2, issue.line, issue.key) else issue.key, fontSize = 12.sp, lineHeight = 17.sp, fontFamily = FontFamily.Monospace)
            Note(issue.message)
        }
    }
    if (issues.size > SHOWN) Note(trCount(R.plurals.backup_and_more_2, issues.size - SHOWN), Modifier.padding(top = 8.dp))
}

@Composable
private fun Title(text: String, modifier: Modifier = Modifier) = Text(text, fontSize = 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.Medium, modifier = modifier.semantics { heading() })
@Composable
private fun Note(text: String, modifier: Modifier = Modifier) = Text(text, fontSize = 12.sp, lineHeight = 18.sp, color = PaletteTheme.secondary, modifier = modifier.padding(top = 6.dp))
@Composable
private fun Problem(text: String, tag: String) = Text(text, fontSize = 12.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 6.dp).live(tag))
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Actions(content: @Composable () -> Unit) = FlowRow(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { content() }
private fun Modifier.action(tag: String = "settings-file-dismiss") = heightIn(min = 48.dp).testTag(tag)
private fun Modifier.live(tag: String) = semantics { liveRegion = LiveRegionMode.Polite }.testTag(tag)
