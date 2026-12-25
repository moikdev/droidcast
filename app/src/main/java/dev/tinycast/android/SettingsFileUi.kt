package dev.tinycast.android

import android.text.format.DateUtils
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

@Composable
internal fun ColumnScope.SettingsFilePage(store: PaletteStore) {
    val context = LocalContext.current
    val file = remember { SettingsFile.get(context) }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { file.picked(store, it) }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { file.picked(store, it) }
    fun choose() = runCatching { open.launch(arrayOf("application/json", "text/*", "application/octet-stream")) }.onFailure { store.message = "Android's file chooser is unavailable on this device." }
    fun createNew() = runCatching { create.launch("droidcast-settings.json") }.onFailure { store.message = "Android's file chooser is unavailable on this device." }
    LifecycleResumeEffect(file) { file.pageVisible = true; onPauseOrDispose { file.pageVisible = false } }
    var slow by remember { mutableStateOf(false) }
    LaunchedEffect(file.busy) { slow = false; if (file.busy) { delay(500); slow = true } }
    val ready = !file.busy
    val status = file.status

    if (slow || !file.loaded) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (slow) Note("Waiting for the app that stores the file…", Modifier.padding(bottom = 12.dp))
    if (!file.loaded) return
    file.pickError?.let { SettingsCard { Problem(it, "settings-file-pick-error") } }
    val question = file.question
    // Leaving the question unanswered would keep access to the file.
    BackHandler(question != null) { file.cancelQuestion() }
    if (question != null) QuestionCard(question, ready, file)
    else if (status == SettingsFileStatus.Off) SettingsCard {
        Text("Off", fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.testTag("settings-file-off"))
        Note("Droidcast writes your settings to one file and reads your edits back. The file holds the palette shortcut, shortcuts and aliases for commands, apps and Android settings, pins, and emoji favorites and grid size.")
        Note("Notes, clips, snippets, quicklinks, extensions, permissions and passwords never go in the file.")
        Actions {
            Button(onClick = { createNew() }, enabled = ready, modifier = Modifier.action("settings-file-create")) { Text("Create a file…") }
            OutlinedButton(onClick = { choose() }, enabled = ready, modifier = Modifier.action("settings-file-open")) { Text("Use an existing file…") }
        }
    } else {
        SettingsCard {
            Text(file.name, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.testTag("settings-file-name"))
            when (status) {
                is SettingsFileStatus.UpToDate -> Note((if (file.issues.isEmpty()) "Up to date." else if (file.issues.size == 1) "Up to date, except for one entry listed below." else "Up to date, except for ${file.issues.size} entries listed below.") +
                    " Checked at ${android.text.format.DateFormat.getTimeFormat(context).format(status.at)}.", Modifier.live("settings-file-status"))
                is SettingsFileStatus.Conflict -> Problem("The same settings changed in Droidcast and in the file. Nothing is copied until you choose.", "settings-file-status")
                is SettingsFileStatus.Unusable -> Problem("${status.message} Your current settings were kept. Changes you make in Droidcast wait until the file can be used.", "settings-file-status")
                is SettingsFileStatus.Unavailable -> Problem("${status.message} Your current settings were kept.", "settings-file-status")
                SettingsFileStatus.Off -> Unit
            }
            if (status is SettingsFileStatus.UpToDate)
                Note("Changes in Droidcast are saved to the file. Your edits to the file are read when you return to Droidcast, or sooner if the app that stores the file reports them.")
            var replacing by remember(status) { mutableStateOf(false) }
            BackHandler(replacing) { replacing = false }
            if (replacing) {
                Note("This deletes what is in ${file.name} now and writes your current settings to it.")
                Actions {
                    Button(onClick = { file.replaceUnusable() }, enabled = ready, modifier = Modifier.action("settings-file-replace-confirm")) { Text("Replace the file") }
                    TextButton(onClick = { replacing = false }, modifier = Modifier.action()) { Text("Cancel") }
                }
            } else Actions {
                if (status is SettingsFileStatus.Unavailable) {
                    Button(onClick = { choose() }, enabled = ready, modifier = Modifier.action("settings-file-open")) { Text("Choose the file again…") }
                    OutlinedButton(onClick = { createNew() }, enabled = ready, modifier = Modifier.action("settings-file-create")) { Text("Create a new file…") }
                }
                OutlinedButton(onClick = { file.checkNow() }, enabled = ready, modifier = Modifier.action("settings-file-check")) { Text("Check now") }
                if (status is SettingsFileStatus.Unusable)
                    OutlinedButton(onClick = { replacing = true }, enabled = ready, modifier = Modifier.action("settings-file-replace")) { Text("Replace the file…") }
                TextButton(onClick = { file.turnOff() }, enabled = ready, modifier = Modifier.action("settings-file-turn-off")) { Text("Turn off") }
            }
            Note("Turning this off leaves the file where it is and keeps your settings.")
        }
        if (status is SettingsFileStatus.Conflict) SettingsCard {
            Title("Changed in both places")
            Changes(status.changes, "Droidcast", "File")
            Actions {
                Button(onClick = { file.resolve(SettingsSide.FILE) }, enabled = ready, modifier = Modifier.action("settings-file-keep-file")) { Text("Use the file's values") }
                OutlinedButton(onClick = { file.resolve(SettingsSide.APP) }, enabled = ready, modifier = Modifier.action("settings-file-keep-app")) { Text("Use Droidcast's values") }
            }
        }
        if (file.issues.isNotEmpty() && (status is SettingsFileStatus.UpToDate || status is SettingsFileStatus.Conflict)) SettingsCard { Issues(file.issues) }
    }

    SettingsSectionLabel("Earlier settings")
    var restoring by remember { mutableStateOf<EarlierSettings?>(null) }
    BackHandler(restoring != null) { restoring = null }
    if (file.history.isEmpty()) Note("Nothing here yet. While the settings file is on, Droidcast keeps up to 20 earlier versions on this device.")
    else SettingsCard {
        file.history.forEachIndexed { index, entry ->
            if (index > 0) HorizontalDivider(color = PaletteTheme.separator)
            val time = DateUtils.formatDateTime(context, entry.at, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH)
            Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                Text(entry.reason, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                Note(time)
                if (restoring !== entry) OutlinedButton(onClick = { restoring = entry }, enabled = ready,
                    modifier = Modifier.padding(top = 8.dp).action("settings-file-restore-$index").semantics { contentDescription = "Restore settings from $time" }) { Text("Restore…") }
                else {
                    val changes by produceState<Result<List<SettingChange>>?>(null, entry, store.pins, store.aliases, store.shortcutConfiguration, store.emoji.favorites, store.emoji.defaultGridColumns) {
                        value = file.changesTo(entry)
                    }
                    changes?.onFailure {
                        Problem(it.message.orEmpty(), "settings-file-restore-problem")
                        Actions { TextButton(onClick = { restoring = null }, modifier = Modifier.action()) { Text("Cancel") } }
                    }?.onSuccess { found ->
                        if (found.isEmpty()) Note("These are the same as your current settings.") else Changes(found, "Now", "After restoring")
                        Actions {
                            if (found.isNotEmpty()) Button(onClick = { file.restore(entry); restoring = null }, enabled = ready, modifier = Modifier.action("settings-file-restore-confirm")) { Text("Restore these settings") }
                            TextButton(onClick = { restoring = null }, modifier = Modifier.action()) { Text("Cancel") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QuestionCard(question: SettingsFileQuestion, ready: Boolean, file: SettingsFile) = SettingsCard {
    Title(if (question.error == null) "${question.name} already has settings" else "${question.name} can't be used as it is", Modifier.testTag("settings-file-question"))
    if (question.error != null) {
        Problem(question.error, "settings-file-question-error")
        Note("You can fix the file and choose it again. Replacing it deletes what is in it now and writes your current settings.")
    } else {
        Note("Choose which settings to keep. Using the file changes Droidcast. Replacing it deletes what is in the file now and writes your current settings.")
        if (question.changes.isEmpty()) Note("The file matches your current settings.") else Changes(question.changes, "Droidcast", "File")
        if (question.issues.isNotEmpty()) { Spacer(Modifier.height(12.dp)); Issues(question.issues) }
    }
    Actions {
        if (question.error == null) Button(onClick = { file.useFile() }, enabled = ready, modifier = Modifier.action("settings-file-use")) { Text("Use the file's settings") }
        OutlinedButton(onClick = { file.replaceCandidate() }, enabled = ready, modifier = Modifier.action("settings-file-replace-first")) { Text("Replace the file") }
        TextButton(onClick = { file.cancelQuestion() }, enabled = ready, modifier = Modifier.action("settings-file-cancel")) { Text("Cancel") }
    }
}

private const val SHOWN = 12

@Composable
private fun Changes(changes: List<SettingChange>, before: String, after: String) {
    changes.take(SHOWN).forEach { change ->
        Column(Modifier.fillMaxWidth().padding(top = 12.dp).semantics(mergeDescendants = true) {}) {
            Text(change.key, fontSize = 12.sp, lineHeight = 17.sp, fontFamily = FontFamily.Monospace)
            Note("$before: ${change.app}")
            Note("$after: ${change.file}")
        }
    }
    if (changes.size > SHOWN) Note("And ${changes.size - SHOWN} more.", Modifier.padding(top = 8.dp))
}

@Composable
private fun Issues(issues: List<FileIssue>) {
    Title("Check these lines", Modifier.testTag("settings-file-issues"))
    Note("These have no effect for now. Droidcast left them in the file and kept your current settings.")
    issues.take(SHOWN).forEach { issue ->
        Column(Modifier.fillMaxWidth().padding(top = 12.dp).semantics(mergeDescendants = true) {}) {
            Text((if (issue.line > 0) "Line ${issue.line} · " else "") + issue.key, fontSize = 12.sp, lineHeight = 17.sp, fontFamily = FontFamily.Monospace)
            Note(issue.message)
        }
    }
    if (issues.size > SHOWN) Note("And ${issues.size - SHOWN} more.", Modifier.padding(top = 8.dp))
}

@Composable
private fun Title(text: String, modifier: Modifier = Modifier) = Text(text, fontSize = 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.Medium, modifier = modifier.semantics { heading() })
@Composable
private fun Note(text: String, modifier: Modifier = Modifier) = Text(text, fontSize = 12.sp, lineHeight = 18.sp, color = PaletteTheme.secondary, modifier = modifier.padding(top = 6.dp))
@Composable
private fun Problem(text: String, tag: String) = Text(text, fontSize = 12.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 6.dp).live(tag))
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Actions(content: @Composable () -> Unit) = FlowRow(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
private fun Modifier.action(tag: String = "settings-file-dismiss") = heightIn(min = 48.dp).testTag(tag)
private fun Modifier.live(tag: String) = semantics { liveRegion = LiveRegionMode.Polite }.testTag(tag)
