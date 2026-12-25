@file:OptIn(ExperimentalLayoutApi::class)

package dev.tinycast.android

import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.os.Process
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun CustomCommandDialogs(store: PaletteStore, run: (Command) -> Unit, close: () -> Unit) {
    val library = store.custom
    when (store.dialog) {
        "custom-edit" -> library.draft?.let { draft -> key(draft) { if (draft.picking) TargetPicker(store, draft) else CustomEditor(store, draft, close) } }
        "custom-run" -> library.session?.let { session -> key(session) {
            val view = LocalView.current
            CustomRun(session, {
                // A key or tap can arrive after another command has taken this one's place. It must not answer for that command.
                if (library.session === session && store.dialog == "custom-run" && view.hasWindowFocus()) run(Command("custom-command-run", "Run command", ""))
            }, close)
        } }
        "custom-review" -> library.review?.let { item -> key(item) { CustomReview(store, item, close) } }
    }
}

internal fun editCustomCommand(store: PaletteStore, item: SavedItem?) {
    val spec = item?.customSpec()
    if (item != null && spec == null) { store.message = tr(R.string.custom_this_command_cant_be_read_delete_it_and); return }
    store.custom.close()
    store.custom.draft = if (item == null) CustomDraft() else CustomDraft(item.id, item.title, spec!!)
    store.focusEpoch++
    store.dialog = "custom-edit"
}

/** Extra entries for a custom command's action menu. */
internal fun customCommandActions(store: PaletteStore, command: Command): List<Pair<String, () -> Unit>> {
    val item = store.custom.items.firstOrNull { it.id == command.id } ?: return emptyList()
    return buildList {
        add(tr(R.string.launcher_edit_custom_command) to { editCustomCommand(store, item) })
        if (store.custom.isEnabled(item.id)) add(tr(R.string.launcher_turn_off_command) to { store.custom.disable(item.id); store.message = tr(R.string.launcher_turned_off_find_it_in_search_custom_commands) })
    }
}

private fun Modifier.submitKey(keys: Set<Key>, submit: () -> Unit) = onPreviewKeyEvent {
    if (it.type == KeyEventType.KeyDown && it.key in keys && (it.isCtrlPressed xor it.isMetaPressed) && !it.isAltPressed && !it.isShiftPressed) {
        // A key still held from the launcher must not answer a confirmation.
        if (it.nativeKeyEvent.repeatCount == 0) submit()
        true
    } else false
}

@Composable
private fun ErrorText(message: String, tag: String) = Text(message, color = MaterialTheme.colorScheme.error, fontSize = 13.sp, lineHeight = 18.sp,
    modifier = Modifier.padding(vertical = 4.dp).testTag(tag).semantics { liveRegion = LiveRegionMode.Polite })

@Composable
private fun Note(text: String) = Text(text, fontSize = 11.sp, lineHeight = 17.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 6.dp))

@Composable
private fun appName(packageName: String): String {
    val packages = LocalContext.current.packageManager
    return remember(packageName, Languages.shown) {
        runCatching { "${packages.getApplicationLabel(packages.getApplicationInfo(packageName, 0))} ($packageName)" }
            .getOrElse { tr(R.string.custom_not_installed_or_android_hides_it, packageName) }
    }
}

private const val DETAIL_LIMIT = 4000

@Composable
private fun Details(spec: CustomSpec) {
    val app = if (spec.packageName.isEmpty()) "" else appName(spec.packageName)
    Surface(color = PaletteTheme.control, border = BorderStroke(1.dp, PaletteTheme.separator), shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp).testTag("custom-details")) {
        SelectionContainer {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                spec.details { app }.forEach { detail -> key(detail.id) {
                    val value = detail.value
                    val none = tr(R.string.custom_no_text); val showAll = tr(R.string.custom_show_all_of, detail.label)
                    var all by rememberSaveable { mutableStateOf(false) }
                    Column(Modifier.fillMaxWidth()) {
                        Text(spellHidden(detail.label), fontSize = 11.sp, lineHeight = 16.sp, color = PaletteTheme.secondary)
                        if (value.isEmpty()) Text(tr(R.string.empty), fontSize = 14.sp, lineHeight = 20.sp, fontStyle = FontStyle.Italic, color = PaletteTheme.secondary,
                            modifier = Modifier.semantics { contentDescription = none }.testTag("custom-detail-${detail.id}"))
                        val parts = remember(value) { pieces(value, DETAIL_LIMIT) }
                        (if (all) parts else parts.take(1)).forEachIndexed { index, part ->
                            Text(spellHidden(part, lines = true), fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.testTag(if (index == 0) "custom-detail-${detail.id}" else "custom-detail-${detail.id}-$index"))
                        }
                        if (parts.size > 1 && !all) {
                            Text(tr(R.string.custom_only_the_first_of_characters_are_shown, Languages.number(parts[0].length), Languages.number(value.length)), fontSize = 12.sp, lineHeight = 17.sp, color = PaletteTheme.ink, modifier = Modifier.padding(top = 6.dp))
                            TextButton(onClick = { all = true }, modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = showAll }.testTag("custom-detail-all-${detail.id}")) { Text(tr(R.string.custom_show_all_of_it)) }
                        }
                    }
                } }
            }
        }
    }
}

@Composable
private fun CustomReview(store: PaletteStore, item: SavedItem, close: () -> Unit) {
    val spec = remember(item) { item.customSpec() } ?: return
    var error by remember(Languages.shown) { mutableStateOf<String?>(null) }
    Shell(item.title, tr(R.string.custom_this_command_is_off_so_nothing_ran_check), close, footer = {
        Column(Modifier.fillMaxWidth()) {
            error?.let { ErrorText(it, "custom-review-error") }
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                TextButton(onClick = { editCustomCommand(store, item) }, modifier = Modifier.heightIn(min = 48.dp).testTag("custom-review-edit")) { Text(tr(R.string.edit), color = PaletteTheme.secondary) }
                Button(onClick = {
                    runCatching { store.custom.enable(item) }.onSuccess { close(); store.message = tr(R.string.custom_command_turned_on) }.onFailure { error = it.message }
                }, modifier = Modifier.heightIn(min = 48.dp).testTag("custom-enable")) { Text(tr(R.string.custom_turn_on)) }
            }
        }
    }) {
        Details(spec)
        if (spec.confirm) Note(tr(R.string.custom_asks_before_it_runs))
        Note(tr(R.string.custom_parts_in_braces_are_filled_in_when_it_runs))
    }
}

@Composable
private fun CustomRun(session: CustomSession, run: () -> Unit, close: () -> Unit) {
    val expansion = session.expansion
    val asks = session.arguments.isNotEmpty() || session.readsSelection
    Shell(session.item.title, if (asks) tr(R.string.custom_fill_in_the_parts_that_change_then_run) else tr(R.string.custom_this_is_what_the_command_will_do), close,
        Modifier.submitKey(setOf(Key.Enter), run), footer = {
            Column(Modifier.fillMaxWidth()) {
                (session.failure?.invoke() ?: expansion.problem)?.let { ErrorText(it, "custom-run-error") }
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    TextButton(onClick = close, modifier = Modifier.heightIn(min = 48.dp).testTag("custom-cancel")) { Text(tr(R.string.cancel), color = PaletteTheme.secondary) }
                    Button(onClick = run, enabled = expansion.ready, modifier = Modifier.heightIn(min = 48.dp).testTag("custom-run")) { Text(if (session.failure == null) tr(R.string.custom_run_command) else tr(R.string.try_again)) }
                }
            }
        }) {
        val focus = remember { FocusRequester() }
        var fieldReady by remember { mutableStateOf(false) }
        LaunchedEffect(fieldReady) { if (fieldReady) focus.requestFocus() }
        val firstField = if (session.readsSelection) null else session.arguments.firstOrNull { it.options.isEmpty() && it.required }
        fun Modifier.initial(first: Boolean) = if (first) focusRequester(focus).onGloballyPositioned { fieldReady = true } else this
        if (session.readsSelection) {
            OutlinedTextField(session.selection, { session.failure = null; session.selection = it }, label = { Text(tr(R.string.selected_text), fontSize = 12.sp) },
                supportingText = { Text(tr(R.string.custom_android_doesnt_share_another_apps_selection)) },
                shape = RoundedCornerShape(10.dp), textStyle = TextStyle(fontSize = 14.sp), maxLines = 5, keyboardOptions = KeyboardOptions(autoCorrectEnabled = session.prose),
                modifier = Modifier.paletteFocusBookmark().initial(true).fillMaxWidth().testTag("custom-selection"))
            Spacer(Modifier.height(12.dp))
        }
        session.arguments.forEach { argument ->
            if (argument.options.isNotEmpty()) {
                Text(argumentLabel(argument.name), fontSize = 12.sp, color = PaletteTheme.secondary)
                Choices((listOfNotNull(argument.default) + argument.options).distinct(), session.values[argument.name] ?: argument.default, { it.ifEmpty { tr(R.string.none) } },
                    { "custom-option-${argument.name}-$it" }) { session.choose(argument.name, it) }
            } else OutlinedTextField(session.values[argument.name].orEmpty(), { session.set(argument.name, it) },
                label = { Text(argumentLabel(argument.name), fontSize = 12.sp) }, singleLine = true,
                supportingText = if (argument.name in expansion.missing) { { Text(tr(R.string.custom_required)) } }
                    else argument.default?.takeIf { !argument.required && it.isNotEmpty() }?.let { { Text(tr(R.string.custom_leave_empty_to_use, it), maxLines = 2, overflow = TextOverflow.Ellipsis) } },
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = session.prose, imeAction = if (argument == session.arguments.last()) ImeAction.Done else ImeAction.Next),
                keyboardActions = KeyboardActions(onDone = { run() }),
                shape = RoundedCornerShape(10.dp), textStyle = TextStyle(fontSize = 14.sp),
                modifier = Modifier.paletteFocusBookmark().initial(argument == firstField).fillMaxWidth().testTag("custom-argument-${argument.name}"))
            Spacer(Modifier.height(12.dp))
        }
        if (session.clipboardIsEmpty) {
            Note(tr(R.string.custom_there_is_no_clipboard_text_to_fill_in_right))
            Spacer(Modifier.height(12.dp))
        }
        if (asks) Text(tr(R.string.custom_what_will_run), fontSize = 12.sp, color = PaletteTheme.secondary)
        Details(expansion.spec)
    }
}

@Composable
private fun <T> Choices(options: List<T>, selected: T?, label: (T) -> String, tag: (T) -> String, choose: (T) -> Unit) {
    FlowRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { option ->
            FilterChip(selected = option == selected, onClick = { choose(option) }, label = { Text(label(option)) },
                colors = FilterChipDefaults.filterChipColors(labelColor = PaletteTheme.secondary, selectedContainerColor = PaletteTheme.selection, selectedLabelColor = PaletteTheme.ink),
                modifier = Modifier.heightIn(min = 48.dp).semantics { role = Role.RadioButton }.testTag(tag(option)))
        }
    }
}

@Composable
private fun CustomEditor(store: PaletteStore, draft: CustomDraft, close: () -> Unit) {
    var error by remember(Languages.shown) { mutableStateOf<String?>(null) }
    val focus = remember { FocusRequester() }
    var fieldReady by remember { mutableStateOf(false) }
    LaunchedEffect(fieldReady) { if (fieldReady && draft.title.isEmpty()) focus.requestFocus() }
    fun save() {
        runCatching { store.custom.saveOpen(draft) ?: return }
            .onSuccess { close(); store.message = if (store.custom.isEnabled(it.id)) tr(R.string.custom_custom_command_saved) else tr(R.string.custom_saved_this_command_is_still_off) }
            .onFailure { error = it.message ?: tr(R.string.could_not_save) }
    }
    Shell(if (draft.id == null) tr(R.string.create_a_custom_command) else tr(R.string.custom_edit_custom_command), tr(R.string.custom_give_something_you_often_do_in_another_app), close,
        Modifier.submitKey(setOf(Key.S, Key.Enter), ::save), footer = {
            Column(Modifier.fillMaxWidth()) {
                error?.let { ErrorText(it, "custom-editor-error") }
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    TextButton(onClick = close, modifier = Modifier.heightIn(min = 48.dp).testTag("custom-editor-cancel")) { Text(tr(R.string.cancel), color = PaletteTheme.secondary) }
                    Button(onClick = ::save, modifier = Modifier.heightIn(min = 48.dp).testTag("custom-save")) { Text(tr(R.string.custom_save_command)) }
                }
            }
        }) {
        // Any edit answers the last complaint.
        LaunchedEffect(draft, Languages.shown) { snapshotFlow { draft.title to draft.spec() }.collect { error = null } }
        Field(tr(R.string.name), draft.title, { draft.title = it }, tr(R.string.custom_e_g_app_info), "custom-title", Modifier.focusRequester(focus).onGloballyPositioned { fieldReady = true })
        Spacer(Modifier.height(16.dp))
        Text(tr(R.string.custom_what_it_does), fontSize = 12.sp, color = PaletteTheme.secondary)
        Choices(CustomAction.entries, draft.action, { it.label }, { "custom-action-${it.name}" }) { draft.choose(it) }
        Spacer(Modifier.height(8.dp))
        when (draft.action) {
            CustomAction.APP -> TargetButton(if (draft.packageName.isEmpty()) tr(R.string.custom_choose_an_app) else appName(draft.packageName)) { draft.picking = true }
            CustomAction.SHORTCUT -> TargetButton(if (draft.shortcutId.isEmpty()) tr(R.string.custom_choose_an_app_shortcut) else "${draft.shortcutLabel} · ${appName(draft.packageName)}") { draft.picking = true }
            CustomAction.SEND -> {
                TemplateField(tr(R.string.text), draft.text, { draft.text = it }, tr(R.string.custom_on_my_way_to_argument_name_place), "custom-text", lines = 6)
                Spacer(Modifier.height(12.dp))
                TargetButton(if (draft.packageName.isEmpty()) tr(R.string.custom_send_to_ask_each_time) else tr(R.string.custom_send_to, appName(draft.packageName))) { draft.picking = true }
            }
            CustomAction.INTENT -> IntentFields(draft)
        }
        if (draft.action == CustomAction.SEND || draft.action == CustomAction.INTENT)
            Note(tr(R.string.custom_use_the_button_in_a_field_to_insert_a_value))
        Row(Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 48.dp).toggleable(draft.confirm, role = Role.Checkbox) { draft.confirm = it }.testTag("custom-confirm"),
            verticalAlignment = Alignment.CenterVertically) {
            Checkbox(draft.confirm, onCheckedChange = null)
            Text(tr(R.string.custom_ask_before_it_runs), fontSize = 14.sp, modifier = Modifier.padding(start = 12.dp))
        }
    }
}

@Composable
private fun TargetButton(label: String, choose: () -> Unit) {
    OutlinedButton(onClick = choose, shape = RoundedCornerShape(10.dp), border = BorderStroke(1.dp, PaletteTheme.border),
        modifier = Modifier.paletteFocusBookmark().fillMaxWidth().heightIn(min = 48.dp).testTag("custom-target")) {
        Text(label, color = PaletteTheme.ink, fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun IntentFields(draft: CustomDraft) {
    Field(tr(R.string.custom_action), draft.intentAction, { draft.intentAction = it }, "android.intent.action.VIEW", "custom-intent-action", autoCorrect = false)
    Spacer(Modifier.height(12.dp))
    TemplateField(tr(R.string.custom_data_optional), draft.data, { draft.data = it }, "geo:0,0?q={argument name=\"Place\"}", "custom-data", autoCorrect = false)
    Note(tr(R.string.custom_values_you_insert_here_are_encoded_so_they))
    Spacer(Modifier.height(12.dp))
    Field(tr(R.string.custom_package_optional), draft.packageName, { draft.packageName = it }, "com.example.app", "custom-package", autoCorrect = false)
    TextButton(onClick = { draft.picking = true }, modifier = Modifier.heightIn(min = 48.dp).testTag("custom-target")) { Text(tr(R.string.custom_choose_from_installed_apps)) }
    Field(tr(R.string.custom_activity_optional), draft.className, { draft.className = it }, ".MainActivity", "custom-activity", autoCorrect = false)
    Spacer(Modifier.height(16.dp))
    Text(tr(R.string.custom_extras), fontSize = 12.sp, color = PaletteTheme.secondary)
    draft.extras.forEachIndexed { index, extra -> key(extra) { ExtraFields(index, extra) { draft.extras.remove(extra) } } }
    if (draft.extras.size < CustomSpec.MAX_EXTRAS)
        TextButton(onClick = { draft.extras += ExtraDraft() }, modifier = Modifier.heightIn(min = 48.dp).testTag("custom-extra-add")) { Text(tr(R.string.custom_add_an_extra)) }
}

@Composable
private fun ExtraFields(index: Int, extra: ExtraDraft, remove: () -> Unit) {
    var types by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Field(tr(R.string.custom_extra_name), extra.name, { extra.name = it }, "android.intent.extra.SUBJECT", "custom-extra-name-$index", Modifier.weight(1f), autoCorrect = false)
            IconButton(onClick = remove, modifier = Modifier.size(48.dp).semantics { contentDescription = tr(R.string.custom_remove_extra, index + 1) }.testTag("custom-extra-remove-$index")) { Glyph("trash", PaletteTheme.secondary, 20) }
        }
        Box {
            TextButton(onClick = { types = true }, modifier = Modifier.paletteFocusBookmark().heightIn(min = 48.dp).testTag("custom-extra-type-$index")) { Text(tr(R.string.custom_type, extra.type.label)) }
            PaletteChoiceMenu(types, { types = false }, ExtraType.entries.map { type ->
                PaletteChoice("custom-type-${type.name}", type.label, checked = type == extra.type) { extra.type = type; types = false }
            }, title = tr(R.string.custom_type_of_value))
        }
        TemplateField(tr(R.string.custom_value), extra.value, { extra.value = it }, "", "custom-extra-value-$index", autoCorrect = false)
    }
}

/** [id] is the same in every language, and so is [token], which people see and change in the text. */
internal class Placeholder(val id: String, @StringRes private val title: Int, val token: String) { val label get() = tr(title) }

private val placeholders = listOf(
    Placeholder("Ask for a value", R.string.custom_ask_for_a_value, "{argument name=\"Name\"}"),
    Placeholder("Ask with choices", R.string.custom_ask_with_choices, "{argument name=\"Size\" options=\"small, large\"}"),
    Placeholder("Clipboard text", R.string.custom_clipboard_text, "{clipboard}"), Placeholder("Selected text", R.string.selected_text, "{selection}"),
    Placeholder("Date", R.string.date, "{date format=\"yyyy-MM-dd\"}"), Placeholder("Time", R.string.custom_time, "{time}"), Placeholder("UUID", R.string.custom_uuid, "{uuid}")
)

@Composable
private fun TemplateField(label: String, value: String, change: (String) -> Unit, placeholder: String, tag: String, lines: Int = 1, autoCorrect: Boolean = true) {
    val state = remember { SnippetText(value) }
    var menu by remember { mutableStateOf(false) }
    OutlinedTextField(state.value, { val edited = it.text != state.value.text; state.value = it; if (edited) change(it.text) },
        label = { Text(label, fontSize = 12.sp) }, placeholder = { Text(placeholder, fontSize = 13.sp) }, singleLine = lines == 1, minLines = if (lines == 1) 1 else 3, maxLines = lines,
        trailingIcon = {
            Box {
                IconButton(onClick = { menu = true }, modifier = Modifier.size(48.dp).semantics { contentDescription = tr(R.string.custom_insert_placeholder_in, label) }.testTag("$tag-insert")) { Glyph("snippet", PaletteTheme.secondary, 20) }
                PaletteChoiceMenu(menu, { menu = false }, placeholders.map { placeholder ->
                    PaletteChoice("custom-placeholder-${placeholder.id}", placeholder.label) { state.insert(placeholder.token); change(state.value.text); menu = false }
                }, title = tr(R.string.custom_insert_placeholder))
            }
        },
        shape = RoundedCornerShape(10.dp), textStyle = TextStyle(fontSize = 14.sp, lineHeight = 20.sp), keyboardOptions = KeyboardOptions(autoCorrectEnabled = autoCorrect),
        modifier = Modifier.paletteFocusBookmark().fillMaxWidth().testTag(tag))
}

private class Target(val title: String, val detail: String, val choose: (CustomDraft) -> Unit)
private class Targets(val items: List<Target>, val problem: String? = null)

private suspend fun loadTargets(context: Context, action: CustomAction, apps: List<Command>): Targets = withContext(Dispatchers.IO) {
    val packages = context.packageManager
    try {
        when (action) {
            CustomAction.APP, CustomAction.INTENT -> Targets(apps.ofThisProfile().map { app ->
                Target(app.title, app.keywords) { draft ->
                    draft.packageName = app.keywords
                    if (action == CustomAction.APP) draft.className = app.payload.substringAfter('/')
                }
            }, if (apps.isEmpty()) tr(R.string.custom_no_apps_found) else null)
            CustomAction.SEND -> Targets(listOf(Target(tr(R.string.custom_ask_each_time), tr(R.string.custom_androids_share_sheet)) { it.packageName = "" }) +
                packages.queryIntentActivities(Intent(Intent.ACTION_SEND).setType("text/plain"), 0).map { it.activityInfo.applicationInfo }
                    .distinctBy { it.packageName }.filter { it.packageName != context.packageName }
                    .map { app -> Target(app.loadLabel(packages).toString(), app.packageName) { it.packageName = app.packageName } }.sortedBy { it.title.lowercase() })
            CustomAction.SHORTCUT -> {
                val launcher = context.getSystemService(LauncherApps::class.java)
                if (!launcher.hasShortcutHostPermission()) return@withContext Targets(emptyList(), CustomCommandRunner.SHORTCUT_ACCESS)
                val query = LauncherApps.ShortcutQuery().setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST or
                    LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED)
                val names = HashMap<String, String>()
                val found = launcher.getShortcuts(query, Process.myUserHandle()).orEmpty().filter { it.isEnabled && it.`package` != context.packageName }.map { shortcut ->
                    val app = names.getOrPut(shortcut.`package`) { runCatching { packages.getApplicationLabel(packages.getApplicationInfo(shortcut.`package`, 0)).toString() }.getOrDefault(shortcut.`package`) }
                    val label = (shortcut.shortLabel ?: shortcut.longLabel ?: shortcut.id).toString().take(200)
                    Target(label, app) { it.packageName = shortcut.`package`; it.shortcutId = shortcut.id; it.shortcutLabel = label }
                }.sortedWith(compareBy({ it.detail.lowercase() }, { it.title.lowercase() }))
                Targets(found, if (found.isEmpty()) tr(R.string.custom_your_installed_apps_dont_offer_any_shortcuts) else null)
            }
        }
    } catch (_: RuntimeException) { Targets(emptyList(), tr(R.string.custom_android_could_not_list_these_go_back_and_try)) }
}

private const val SHOWN = 60

@Composable
private fun TargetPicker(store: PaletteStore, draft: CustomDraft) {
    val context = LocalContext.current
    val targets by produceState<Targets?>(null, draft.action, store.apps, store.loading, Languages.shown) {
        value = if (store.apps.isEmpty() && store.loading) null else loadTargets(context, draft.action, store.apps)
    }
    var query by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    val found = targets?.items.orEmpty().filter { "${it.title} ${it.detail}".contains(query.text.trim(), true) }
    fun choose(target: Target) { target.choose(draft); draft.picking = false }
    val shortcuts = draft.action == CustomAction.SHORTCUT
    Shell(if (shortcuts) tr(R.string.custom_choose_an_app_shortcut_2) else tr(R.string.custom_choose_an_app_2), if (shortcuts) tr(R.string.custom_shortcuts_your_installed_apps_offer_to_home) else tr(R.string.custom_apps_on_this_device),
        { draft.picking = false }, backLabel = tr(R.string.custom_back_to_command)) {
        val problem = targets?.problem
        if (targets == null) Text(tr(R.string.loading), fontSize = 14.sp, color = PaletteTheme.secondary)
        else if (problem != null) Text(problem, fontSize = 14.sp, lineHeight = 21.sp, modifier = Modifier.testTag("custom-target-problem").semantics { liveRegion = LiveRegionMode.Polite })
        else {
            val focus = remember { FocusRequester() }
            var fieldReady by remember { mutableStateOf(false) }
            LaunchedEffect(fieldReady) { if (fieldReady) focus.requestFocus() }
            OutlinedTextField(query, { query = it }, label = { Text(tr(R.string.custom_search), fontSize = 12.sp) }, singleLine = true, shape = RoundedCornerShape(10.dp),
                textStyle = TextStyle(fontSize = 14.sp), keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (query.text.isNotBlank()) found.firstOrNull()?.let(::choose) }),
                modifier = Modifier.focusRequester(focus).onGloballyPositioned { fieldReady = true }.fillMaxWidth().testTag("custom-target-search"))
            Spacer(Modifier.height(8.dp))
            found.take(SHOWN).forEachIndexed { index, target ->
                Column(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button) { choose(target) }.padding(horizontal = 8.dp, vertical = 6.dp).testTag("custom-target-$index"),
                    verticalArrangement = Arrangement.Center) {
                    Text(target.title, fontSize = 14.sp, lineHeight = 20.sp)
                    Text(target.detail, fontSize = 11.sp, lineHeight = 16.sp, color = PaletteTheme.secondary)
                }
            }
            if (found.isEmpty()) Text(tr(R.string.custom_no_matches_try_another_name), fontSize = 14.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(8.dp))
            else if (found.size > SHOWN) Note(tr(R.string.custom_showing_of_type_to_narrow_the_list, SHOWN, found.size))
        }
    }
}
