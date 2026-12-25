@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dev.tinycast.android

import dev.tinycast.android.updates.UpdatesPalette

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val ink get() = PaletteTheme.ink
private val muted get() = PaletteTheme.secondary
private val line get() = PaletteTheme.separator

@Composable
fun PaletteDialogs(store: PaletteStore, provided: Command?, globalEnabled: Boolean, enableGlobal: () -> Unit,
                   run: (Command) -> Unit, copy: (String) -> Unit, close: () -> Unit) {
    val dialog = store.dialog ?: return
    val selected = if (dialog in setOf("actions", "alias", "delete")) store.actionCommand ?: provided else provided
    if (dialog == "text-input") { ReviewedTextScreen(store, close, run); return }
    if (dialog.startsWith("custom-")) { CustomCommandDialogs(store, run, close); return }
    if (dialog == "search-folders") { FolderSearchDialog(store, run, close); return }
    if (dialog.startsWith("extension")) { dev.tinycast.android.extensions.ExtensionDialogs(store, close); return }
    if (dialog.startsWith("calendar")) { CalendarDialogs(store, run, close); return }
    if (dialog == "usage-access" || dialog == "shortcut-access") { AppAccessDialog(dialog, run, close); return }
    if (dialog.startsWith("ai-")) { AiScreens(store, copy, close); return }
    if (dialog.startsWith("backup")) { BackupDialog(store, run, close); return }
    if (dialog.startsWith("shortcut-") && dialog != "shortcut-help") { ShortcutDialogs(store, globalEnabled, enableGlobal, close); return }
    SystemActions.find(dialog)?.let { SystemActionScreen(it, close); return }
    when (dialog) {
        MenuSearch.COMMAND -> MenuSearchScreen(enableGlobal, close)
        "updates" -> UpdatesPalette(store.updates, close)
        "file-preview" -> provided?.let { FilePreviewScreen(store, it, run, close) }
        "calculator-history" -> CalculatorHistoryScreen(store, copy, close)
        "note" -> NoteEditor(store, run, close)
        "note-import" -> NoteImportReport(store.noteTransfer, close)
        "notes-deleted" -> DeletedNotesScreen(store, close)
        "link", "clip", "snippet" -> Editor(store, dialog, close)
        "clip-image" -> store.clipImage?.let { ClipImageScreen(store, it, run) { if (store.clipImage === it) { store.closeClipImage(); close() } } }
        "snippet-fill" -> store.snippetSession?.let { SnippetFill(it, { store.snippetSession === it && store.dialog == "snippet-fill" && store.textReview == null && !store.backupBusy }, { text -> run(Command("link-open", it.item.title, "", payload = text)) }, close) }
        "link-problem" -> QuicklinkProblemScreen(store, run, close)
        "define" -> DictionaryScreen(store.dictionary, run, copy, close)
        "camera" -> CameraScreen(store.camera, { store.message = it }, close)
        "dictate" -> DictationScreen(store, copy, close)
        "shortcut-help" -> Shell(tr(R.string.launcher_keyboard_shortcut_help), tr(R.string.launcher_less_reaching_more_doing), close) {
            Text(tr(R.string.launcher_in_droidcast), color = ink, fontSize = 10.sp, letterSpacing = 1.sp, modifier = Modifier.padding(bottom = 8.dp))
            listOf(tr(R.string.launcher_focus_search) to "Ctrl + L", tr(R.string.open_actions) to "Ctrl + K", tr(R.string.launcher_navigate_results) to "↑ / ↓", tr(R.string.launcher_run_selected_command) to "Enter", tr(R.string.launcher_pin_unpin_selected) to "Ctrl + D", tr(R.string.create_a_note) to "Ctrl + N", tr(R.string.launcher_switch_category) to "Ctrl + 1…8", tr(R.string.launcher_save_an_editor) to "Ctrl + S / Ctrl + Enter", tr(R.string.launcher_clear_go_back_dismiss) to "Esc").forEach { ShortcutRow(it.first, it.second) }
            HorizontalDivider(color = line, modifier = Modifier.padding(vertical = 14.dp))
            ShortcutRow(tr(R.string.launcher_show_or_hide_from_another_app), store.shortcutConfiguration.bindings[ShortcutRules.PALETTE]?.label() ?: tr(R.string.not_assigned))
            Text(if (globalEnabled) tr(R.string.launcher_android_approval_is_enabled_check_service) else tr(R.string.launcher_enable_the_optional_keyboard_service_in), color = muted, fontSize = 12.sp, lineHeight = 18.sp, modifier = Modifier.padding(top = 10.dp))
            Spacer(Modifier.height(16.dp)); Button(onClick = close, modifier = Modifier.fillMaxWidth()) { Text(tr(R.string.launcher_got_it)) }
        }
        "preferences" -> Shell(tr(R.string.preferences), "Droidcast · ${BuildConfig.VERSION_NAME}", close) {
            Row(verticalAlignment = Alignment.CenterVertically) { Glyph("keyboard", ink, 26); Spacer(Modifier.width(12.dp)); Column { Text(tr(R.string.launcher_global_keyboard_shortcuts), fontSize = 16.sp, fontWeight = FontWeight.Medium); Text(if (globalEnabled) tr(R.string.launcher_android_approval_enabled) else tr(R.string.launcher_optional_keyboard_service), color = ink, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp)) } }
            Text(tr(R.string.launcher_open_the_palette_and_run_assigned_commands), color = muted, fontSize = 13.sp, lineHeight = 20.sp, modifier = Modifier.padding(top = 18.dp))
            Text(tr(R.string.launcher_the_service_filters_your_configured_key), color = muted, fontSize = 12.sp, lineHeight = 19.sp, modifier = Modifier.padding(top = 12.dp))
            TextButton(onClick = { store.dialog = "shortcut-settings" }) { Text(tr(R.string.launcher_configure_keyboard_shortcuts)) }
            Button(onClick = enableGlobal, modifier = Modifier.fillMaxWidth().padding(top = 20.dp).testTag("enable-global")) { Text(if (globalEnabled) tr(R.string.launcher_manage_keyboard_service) else tr(R.string.open_accessibility_settings)) }
            HorizontalDivider(color = line, modifier = Modifier.padding(vertical = 22.dp))
            Text(tr(R.string.launcher_your_data_stays_on_your_device_unless_you), fontWeight = FontWeight.Medium, fontSize = 15.sp)
            Text(tr(R.string.launcher_no_account_analytics_or_background_clipboard), color = muted, fontSize = 12.sp, lineHeight = 19.sp, modifier = Modifier.padding(top = 10.dp))
            Text(tr(R.string.launcher_raycast_store_extensions_run_with_a_subset), color = muted, fontSize = 12.sp, lineHeight = 19.sp, modifier = Modifier.padding(top = 12.dp))
            TextButton(onClick = { store.refreshApps(); store.message = tr(R.string.launcher_application_list_refreshed) }, modifier = Modifier.padding(top = 12.dp)) { Text(tr(R.string.launcher_refresh_installed_apps)) }
            TextButton(onClick = { store.dialog = "search-folders" }) { Text(tr(R.string.search_folders)) }
            TextButton(onClick = { store.beginBackup() }) { Text(tr(R.string.backup_and_restore)) }
            TextButton(onClick = { run(Command("web", "Source code", "", payload = "https://github.com/moikdev/droidcast")) }) { Text(tr(R.string.launcher_source_code)) }
            TextButton(onClick = { store.dialog = "licenses" }) { Text(tr(R.string.launcher_license_and_attribution)) }
        }
        "licenses" -> Shell(tr(R.string.launcher_license_and_attribution), tr(R.string.launcher_droidcast_android_adaptation_of_tinycast), close) {
            Text(tr(R.string.launcher_tinycast_copyright_c_2026_abue_ammar_android), fontSize = 13.sp, lineHeight = 20.sp)
            Text(tr(R.string.launcher_licensed_under_the_gnu_affero_general_public, DICTIONARY_CREDIT), color = muted, fontSize = 12.sp, lineHeight = 19.sp, modifier = Modifier.padding(top = 12.dp))
            TextButton(onClick = { run(Command("web", "License", "", payload = "https://github.com/moikdev/droidcast/blob/main/LICENSE")) }) { Text(tr(R.string.launcher_view_full_license)) }
            TextButton(onClick = { run(Command("web", "Source code", "", payload = "https://github.com/moikdev/droidcast")) }) { Text(tr(R.string.launcher_get_source_code)) }
        }
        "alias" -> if (selected != null) {
            var alias by remember(selected.id) { mutableStateOf(selected.alias) }
            var error by remember { mutableStateOf<String?>(null) }
            Shell(tr(R.string.launcher_set_an_alias), tr(R.string.launcher_a_shorter_way_to_find_it, selected.title), close) {
                Field(tr(R.string.alias), alias, { alias = it; error = null }, tr(R.string.launcher_e_g_calc), "alias-field", autoCorrect = false)
                Text(tr(R.string.launcher_use_one_lowercase_word_leave_empty_to_remove), color = muted, fontSize = 12.sp, modifier = Modifier.padding(top = 10.dp))
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
                Button(onClick = { runCatching { store.setAlias(selected.id, alias) }.onSuccess { close() }.onFailure { error = it.message } }, modifier = Modifier.fillMaxWidth().padding(top = 18.dp).testTag("save-alias")) { Text(tr(R.string.launcher_save_alias)) }
            }
        }
        "delete" -> if (selected != null) Shell(
            if (selected.kind == Kind.FILE) tr(R.string.launcher_remove_recent_document) else when (selected.kind) {
                Kind.NOTE -> tr(R.string.launcher_delete_note); Kind.LINK -> tr(R.string.launcher_delete_quicklink); Kind.SNIPPET -> tr(R.string.launcher_delete_snippet); Kind.CLIP -> tr(R.string.launcher_delete_saved_clip)
                Kind.CUSTOM -> tr(R.string.launcher_delete_custom_command); else -> tr(R.string.launcher_delete_command)
            },
            selected.title, close
        ) {
            Text(if (selected.kind == Kind.NOTE) NoteTrash.EXPLAINED else if (selected.kind == Kind.FILE) tr(R.string.launcher_your_file_stays_on_your_device_removing_its)
                else tr(R.string.launcher_this_removes_the_item_from_droidcast), color = muted, fontSize = 13.sp, lineHeight = 20.sp)
            Row(Modifier.fillMaxWidth().padding(top = 20.dp), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = close) { Text(tr(R.string.cancel)) }; Spacer(Modifier.width(10.dp))
                Button(onClick = { if (selected.kind == Kind.NOTE) store.deletedNotes.delete(selected.id) else store.delete(selected.id); close() }, colors = ButtonDefaults.buttonColors(containerColor = PaletteTheme.destructive), modifier = Modifier.testTag("confirm-delete")) { Text(if (selected.kind == Kind.FILE) tr(R.string.remove) else tr(R.string.delete)) }
            }
        }
    }
}

@Composable
private fun Editor(store: PaletteStore, kind: String, close: () -> Unit) {
    val old = store.editing
    val draft = remember(store, kind, old?.id, store.focusEpoch) { store.editorDraft(kind) }
    var title by draft::title
    var body by draft::body
    var alias by draft::alias
    val snippetText = remember(draft) { SnippetText(draft.body) }
    var error by remember(draft) { mutableStateOf<String?>(null) }
    val focus = remember { FocusRequester() }
    var fieldReady by remember { mutableStateOf(false) }
    val savedMessage = when (kind) { "link" -> tr(R.string.launcher_quicklink_saved); "snippet" -> tr(R.string.launcher_snippet_saved); else -> tr(R.string.launcher_clip_saved) }
    fun save() {
        runCatching { store.saveEditor(draft) }
            .onSuccess { store.message = savedMessage; close() }
            .onFailure {
                if (store.message == savedMessage) store.message = null
                error = it.message ?: tr(R.string.could_not_save)
            }
    }
    val new = old?.id.isNullOrEmpty()
    Shell(when (kind) {
        "link" -> if (new) tr(R.string.create_a_quicklink) else tr(R.string.launcher_edit_quicklink)
        "snippet" -> if (new) tr(R.string.create_a_snippet) else tr(R.string.launcher_edit_snippet)
        else -> if (new) tr(R.string.launcher_create_a_clip) else tr(R.string.launcher_edit_clip)
    }, when (kind) { "link" -> tr(R.string.launcher_your_favorite_destination_one_command_away); "snippet" -> tr(R.string.launcher_text_you_reuse_with_the_parts_that_change); else -> tr(R.string.launcher_keep_useful_text_close_stored_only_on_this) }, close,
        Modifier.onPreviewKeyEvent {
            if (it.type == KeyEventType.KeyDown && (it.isCtrlPressed xor it.isMetaPressed) && !it.isAltPressed && !it.isShiftPressed && (it.key == Key.S || it.key == Key.Enter)) { save(); true } else false
        }, footer = {
            Column(Modifier.fillMaxWidth()) {
                error?.let { feedback ->
                    Text(feedback, color = MaterialTheme.colorScheme.error, fontSize = 13.sp, lineHeight = 18.sp,
                        modifier = Modifier.padding(top = 4.dp).semantics { liveRegion = LiveRegionMode.Polite })
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if(draft.quicklink?.file != null) Unit
                    else if(kind == "snippet" || kind == "link") SnippetInsertButton(snippetText, link = kind == "link") { body = it; error = null }
                    else if(LocalPaletteWide.current && LocalDensity.current.fontScale<=1.3f) Text("Ctrl + S", color=muted,fontSize=11.sp)
                    // With large text the buttons go below each other instead of breaking a word.
                    FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                        TextButton(onClick = close,modifier=Modifier.heightIn(min=48.dp).testTag("cancel-editor")) { Text(tr(R.string.cancel), color = muted) }
                        Button(onClick = ::save, modifier = Modifier.heightIn(min=48.dp).testTag("save-editor")) { Text(when (kind) { "link" -> tr(R.string.launcher_save_quicklink); "snippet" -> tr(R.string.launcher_save_snippet); else -> tr(R.string.launcher_save_clip) }) }
                    }
                }
            }
        }) {
        LaunchedEffect(fieldReady) { if (fieldReady) focus.requestFocus() }
        Field(tr(R.string.title), title, { title = it; error = null }, tr(R.string.launcher_give_it_a_name), "editor-title", modifier = Modifier.focusRequester(focus).onGloballyPositioned { fieldReady = true })
        Spacer(Modifier.height(16.dp))
        if (kind == "link") {
            QuicklinkTargetFields(store, draft, snippetText) { error = null }
            Spacer(Modifier.height(16.dp)); Field(tr(R.string.launcher_alias_optional), alias, { alias = it; error = null }, tr(R.string.launcher_e_g_g), "editor-alias", autoCorrect = false)
            draft.quicklink?.let { QuicklinkLookFields(it) }
        } else if (kind == "snippet") {
            SnippetBodyField(snippetText) { body = it; error = null }
            Spacer(Modifier.height(16.dp)); Field(tr(R.string.launcher_keyword_optional), alias, { alias = it; error = null }, tr(R.string.launcher_e_g_sig), "editor-alias", autoCorrect = false)
            Text(tr(R.string.launcher_type_the_keyword_in_the_palette_to_find_this), color = muted, fontSize = 11.sp, lineHeight = 17.sp, modifier = Modifier.padding(top = 10.dp))
        } else {
            OutlinedTextField(body, { body = it }, label = { Text(tr(R.string.text)) }, placeholder = { Text(tr(R.string.launcher_your_saved_text)) },
                modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp, max = 260.dp).testTag("editor-body"), textStyle = androidx.compose.ui.text.TextStyle(fontSize = 14.sp, lineHeight = 22.sp), shape = RoundedCornerShape(10.dp), keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences))
        }
    }
}

@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
internal fun ActionsMenu(store: PaletteStore, row: Command, run: (Command) -> Unit, copy: (String) -> Unit, close: () -> Unit,
                         calculatorAction: (CalculatorActionSnapshot, CalculatorAction) -> Unit) {
    // A fallback row offers its quicklink's own actions, and still opens with the typed text.
    val command = remember(row) { row.copy(id = QuicklinkFallbacks.linkId(row.id)) }
    // Keep the opening's exact query/selection even if its shared result ID is reused.
    val calculator = remember(command) { CalculatorActionSnapshot.capture(store.calculatorSelection(command)) }
    val ownerView = LocalView.current
    val linkActions = commandLinkActions(store, command, copy)
    data class Action(val label: String, val key: String, val enabled: Boolean = true, val icon: String = "command", val perform: () -> Unit)
    val copies = command.kind == Kind.CLIP || command.kind == Kind.SNIPPET || (command.kind == Kind.CALC && command.payload.isNotEmpty())
    val actions = buildList {
        if (calculator != null) {
            add(Action(tr(R.string.launcher_copy_answer), "Enter", icon = "clipboard") { calculatorAction(calculator, CalculatorAction.COPY_ANSWER) })
            add(Action(tr(R.string.launcher_put_answer_in_search_bar), "Ctrl Enter", calculator.chainQuery != null) {
                calculatorAction(calculator, CalculatorAction.PUT_ANSWER)
            })
            add(Action(tr(R.string.launcher_copy_calculation), "Ctrl Shift Enter", icon = "clipboard") { calculatorAction(calculator, CalculatorAction.COPY_CALCULATION) })
        } else if (command.kind == Kind.CALC && command.icon == LeadCards.COLOR) LeadCards.colorFormats(command).forEachIndexed { index, format ->
            add(Action(tr(R.string.launcher_copy, format), if (index == 0) "Enter" else "", icon = "clipboard") { if (index == 0) { close(); run(command) } else { copy(format); close() } })
        } else add(Action(primaryActionTitle(command, PasteIntoApp.active(ownerView.context)), "Enter", icon = if (copies) "clipboard" else "command") { close(); run(command) })
        if (PasteIntoApp.handles(ownerView.context, command)) add(Action(primaryActionTitle(command), "Ctrl Enter", icon = "clipboard") { close(); run(PasteIntoApp.copyCommand(command)) })
        if (command.kind == Kind.SNIPPET) add(Action(tr(R.string.launcher_preview_snippet), "") { close(); run(Command("snippet-preview", "Preview snippet", "", payload = command.id)) })
        if (command.kind == Kind.APP && !command.isTransient) AppActions.forApp(ownerView.context, command).forEach { add(Action(it.label, "", icon = it.icon) { close(); run(it.command) }) }
        fileActions(store, command).forEach { (label, action) -> add(Action(label, "", icon = if ("copy" in action.id) "clipboard" else "command") { close(); run(action) }) }
        clipActions(command).forEach { (label, action) -> add(Action(label, "") { close(); run(action) }) }
        if (command.kind == Kind.CUSTOM) customCommandActions(store, command).forEachIndexed { index, (label, perform) -> add(Action(label, "", icon = if (index == 0) "note" else "command", perform = perform)) }
        if (command.kind == Kind.EVENT) store.calendar.event(command.id)?.let { event ->
            CalendarCommands.actions(event, command.payload).forEach { (label, id) -> add(Action(label, "", icon = if (id == CalendarCommands.COPY || id == CalendarCommands.COPY_LINK) "clipboard" else "command") { close(); run(Command(id, label, "", payload = command.id)) }) }
        }
        else if (!command.isTransient) {
            add(Action(if (command.id in store.pins) tr(R.string.launcher_unpin_command) else tr(R.string.launcher_pin_command), "Ctrl D", icon = "star") { store.togglePin(command.id); close() })
            add(Action(tr(R.string.launcher_configure_command), "Ctrl Shift ,", icon = "settings") { close(); run(Command("configure-command", "Configure command", "", payload = command.id)) })
            add(Action(tr(R.string.launcher_set_alias), "") { close(); run(Command("configure-alias", "Set alias", "", payload = command.id)) })
            if (ShortcutRules.targetAllowed(command.id)) add(Action(tr(R.string.launcher_set_keyboard_shortcut), "", icon = "keyboard") { close(); run(Command("configure-shortcut", "Set keyboard shortcut", "", payload = command.id)) })
        }
        if (command.kind in listOf(Kind.NOTE, Kind.LINK, Kind.CLIP, Kind.SNIPPET) && command.mimeType == null) {
            add(Action(when (command.kind) {
                Kind.NOTE -> tr(R.string.launcher_edit_note); Kind.LINK -> tr(R.string.launcher_edit_quicklink); Kind.SNIPPET -> tr(R.string.launcher_edit_snippet); else -> tr(R.string.launcher_edit_saved_clip)
            }, "", icon = "note") {
                // The item can be removed while its actions are open, for example by an import.
                val item = (store.notes + store.links + store.clips + store.snippets).firstOrNull { it.id == command.id }
                if (item == null) { close(); store.message = tr(R.string.launcher_this_item_was_removed); return@Action }
                store.editing = item
                store.dialog = when (command.kind) { Kind.NOTE -> "note"; Kind.LINK -> "link"; Kind.SNIPPET -> "snippet"; else -> "clip" }
            })
            add(Action(if (command.kind == Kind.SNIPPET) tr(R.string.launcher_copy_template) else tr(R.string.launcher_copy_content), "", icon = "clipboard") { copy(if (command.kind == Kind.LINK) quicklinkText(command.payload) else command.payload); close() })
            if (command.kind == Kind.NOTE) {
                add(Action(tr(R.string.launcher_open_in_the_note_window), "") { close(); run(Command("note-window", "Open in the note window", "", payload = command.id)) })
                add(Action(tr(R.string.launcher_export_note), "") { close(); run(Command("note-export", "Export note", "", payload = command.id)) })
            }
        }
        linkActions.forEachIndexed { index, (label, act) -> add(Action(label, "", icon = if (index == 0) "clipboard" else "command") { act(); close() }) }
        if (dev.tinycast.android.extensions.ExtensionDrafts.isRow(command.id)) add(Action(tr(R.string.launcher_delete_draft), "", icon = "trash") { dev.tinycast.android.extensions.ExtensionDrafts.delete(store.extensions, command); close(); store.message = tr(R.string.launcher_draft_deleted) })
        if (command.kind == Kind.COMMAND && store.ai.library.action(command.id) != null) {
            add(Action(tr(R.string.launcher_edit_text_action), "", icon = "note") { store.editAi(command.id) })
            if (command.id.startsWith(AiLibraryCodec.ACTION)) add(Action(tr(R.string.launcher_delete_from_droidcast), "", icon = "trash") { store.actionCommand = command; store.dialog = "delete" })
        }
        quicklinkActions(store, command, run).forEach { add(Action(it.label, it.key) { close(); it.perform() }) }
        if (command.id.startsWith("files:index:")) add(Action(tr(R.string.launcher_manage_search_folder), "") { close(); run(Command("search-folders", "Search folders", "")) })
        else if (command.kind in listOf(Kind.NOTE, Kind.LINK, Kind.CLIP, Kind.SNIPPET, Kind.FILE, Kind.CUSTOM)) add(Action(tr(R.string.launcher_delete_from_droidcast), "", icon = "trash") { store.actionCommand = command; store.dialog = "delete" })
    }
    PaletteChoiceMenu(true, close, actions.mapIndexed { index, action ->
        val chord=when(action.key) {
            "Ctrl D" -> KeyChord(android.view.KeyEvent.KEYCODE_D,ShortcutRules.CTRL)
            "Ctrl Shift ," -> KeyChord(android.view.KeyEvent.KEYCODE_COMMA,ShortcutRules.CTRL or ShortcutRules.SHIFT)
            "Ctrl Enter" -> KeyChord(android.view.KeyEvent.KEYCODE_ENTER,ShortcutRules.CTRL)
            "Ctrl Shift Enter" -> KeyChord(android.view.KeyEvent.KEYCODE_ENTER,ShortcutRules.CTRL or ShortcutRules.SHIFT)
            else -> null
        }
        PaletteChoice("action-${action.label}", action.label, shortcut=if(action.key.isBlank()) emptyList() else action.key.replace("Enter","↵").split(' '),icon=action.icon,
            separator=index==1,chord=chord,enabled=action.enabled,activateBeforeDismiss=calculator!=null,
            isCurrent={ calculator == null || (!store.backupBusy && store.textReview == null && ShortcutRuntime.recordingOwner == null && ownerView.hasWindowFocus() &&
                calculator.isCurrent(store.currentCalculatorSelection()) && store.actionCommand == calculator.selection.command) }) { store.message = null; action.perform() }
    }, title = command.title, searchable = true)
}

@Composable
internal fun Shell(title: String, subtitle: String, close: () -> Unit, modifier: Modifier = Modifier, embedded: Boolean = false, backLabel: String = tr(R.string.back_to_commands), footer: (@Composable RowScope.() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    if (embedded) {
        val focus = remember { FocusRequester() }; var ready by remember { mutableStateOf(false) }; var hasFocus by remember { mutableStateOf(false) }
        LaunchedEffect(ready) { if (ready && !hasFocus) focus.requestFocus() }
        Surface(shape = RoundedCornerShape(12.dp), color = PaletteTheme.surface, border = BorderStroke(1.dp, line), modifier = Modifier.fillMaxWidth().then(modifier)
            .focusRequester(focus).onFocusChanged { hasFocus = it.hasFocus }.onGloballyPositioned { ready = true }
            .onPreviewKeyEvent { if (it.type == KeyEventType.KeyDown && it.key == Key.Escape) { close(); true } else false }.focusable()) {
            Column(Modifier.padding(16.dp)) {
                Text(title, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { heading() })
                Text(subtitle, fontSize = 11.sp, color = muted, modifier = Modifier.padding(top = 6.dp, bottom = 16.dp))
                content()
                footer?.let { Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, content = it) }
            }
        }
        return
    }
    val focus = remember { FocusRequester() }
    var ready by remember { mutableStateOf(false) }
    var hasFocus by remember { mutableStateOf(false) }
    LaunchedEffect(ready) { if (ready && !hasFocus) focus.requestFocus() }
    PaletteFrame(close, modifier.focusRequester(focus).onFocusChanged { hasFocus = it.hasFocus }
        .onGloballyPositioned { ready = true }
        .onPreviewKeyEvent { if (it.type == KeyEventType.KeyDown && it.key == Key.Escape) { close(); true } else false }.focusable()) {
        Row(Modifier.fillMaxWidth().heightIn(min=PaletteTheme.header).paletteHeaderSurface().padding(end=8.dp,top=4.dp,bottom=4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = close, modifier = Modifier.size(48.dp).semantics { contentDescription = backLabel }.testTag("inline-back")) { Glyph("back",PaletteTheme.ink,24) }
            Spacer(Modifier.width(2.dp))
            Text(title, fontSize = 20.sp, maxLines = if (LocalDensity.current.fontScale > 1.3f) 3 else 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f).semantics { heading() })
        }
        HorizontalDivider(color = line)
        Column(Modifier.weight(1f).fillMaxWidth().testTag("shell-content-scroll").verticalScroll(rememberScrollState()).padding(18.dp)) {
            Text(subtitle, fontSize = 12.sp, color = muted, lineHeight = 18.sp, modifier = Modifier.padding(bottom = 16.dp))
            content()
        }
        footer?.let {
            HorizontalDivider(color = line)
            Row(Modifier.fillMaxWidth().heightIn(min=PaletteTheme.footer).paletteFooterSurface().testTag("palette-footer").padding(horizontal=12.dp,vertical=4.dp), verticalAlignment = Alignment.CenterVertically, content = it)
        }
    }
}

@Composable
internal fun Field(label: String, value: String, change: (String) -> Unit, placeholder: String, tag: String, modifier: Modifier = Modifier, autoCorrect: Boolean = true) {
    OutlinedTextField(value, change, label = { Text(label, fontSize = 12.sp) }, placeholder = { Text(placeholder, fontSize = 13.sp) }, singleLine = true,
        shape = RoundedCornerShape(10.dp), textStyle = androidx.compose.ui.text.TextStyle(fontSize = 14.sp),
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = autoCorrect), modifier = modifier.paletteFocusBookmark().fillMaxWidth().testTag(tag))
}

@Composable
private fun ShortcutRow(label: String, key: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = PaletteTheme.ink, fontSize = 12.sp, modifier = Modifier.weight(1f))
        Text(key, color = muted, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
    }
}
