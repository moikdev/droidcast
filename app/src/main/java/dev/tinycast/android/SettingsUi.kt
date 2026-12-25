@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dev.tinycast.android

import androidx.annotation.StringRes
import dev.tinycast.android.updates.UpdateContent
import dev.tinycast.android.updates.AppUpdates

import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreInterceptKeyBeforeSoftKeyboard
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private val LocalSettingsCompact = compositionLocalOf { false }

/**
 * Stays compact while a field of the page has focus. Going back to the wide spacing when the keyboard closes takes
 * room from the page, and Compose answers that by scrolling back to the field, whatever the user was reading.
 */
private class PageSpacing { var compact = false }
private data class SettingsPage(val id: String, @StringRes val name: Int, val icon: String, val keywords: String) {
    val title get() = tr(name)
}
private val settingsPages = listOf(
    SettingsPage("general", R.string.settings_general, "settings", "appearance color mode theme light dark system language translation interface size large larger scale global hotkey keyboard service accessibility privacy activation links always allow paste into app insert calculator number format decimal comma separator"),
    SettingsPage("shortcuts", R.string.shortcuts, "keyboard", "commands apps hotkeys aliases bindings reset"),
    SettingsPage("widgets", R.string.settings_widgets, "app", "cards row launcher clock time zone weather city memory network now playing"),
    SettingsPage("folders", R.string.folders, "folder", "search files directory index scope permission refresh"),
    SettingsPage("ai", R.string.settings_ai, "command", "provider model api key chat text actions prompts presets instructions openai anthropic privacy suggested replies keep delete old chats history"),
    SettingsPage("backup", R.string.settings_backup, "clipboard", "import export restore notes links clips preferences"),
    SettingsPage("settings-file", R.string.settings_settings_file, "note", "sync json edit mirror history restore earlier"),
    SettingsPage("updates", R.string.settings_updates, "command", "ota nightly version download install upgrade"),
    SettingsPage("about", R.string.settings_about, "command", "version source license tinycast raycast")
)

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
internal fun AdvancedSettings(activity: SettingsActivity, updates: AppUpdates = activity.store.updates) {
    val store = activity.store
    var query by rememberSaveable { mutableStateOf("") }
    val searchFocus = remember { FocusRequester() }
    LaunchedEffect(activity.searchFocusEpoch) { if (activity.searchFocusEpoch > 0) searchFocus.requestFocus() }
    val snackbar = remember { SnackbarHostState() }
    val initialFocus = remember { FocusRequester() }
    var placed by remember { mutableStateOf(false) }
    var hasFocus by remember { mutableStateOf(false) }
    // Android gives Settings input focus only once its first frame is drawn. Build the page
    // in the next frame, so a slow device spends less time without a focused window.
    var firstFrameDone by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { withFrameNanos { }; firstFrameDone = true }
    val focusBackground = remember { activity.requestedEditor !in setOf("alias", "hotkey") }
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    fun changeSearch(value: String) { activity.cancelShortcutProbe(); store.cancelShortcutRecording(false); query = value }
    fun leaveSearch() { query = ""; focusManager.clearFocus(); keyboard?.hide() }
    LaunchedEffect(placed) { if (placed && focusBackground && !hasFocus) { initialFocus.requestFocus(); keyboard?.hide() } }
    BackHandler { activity.back() }
    MaterialTheme(colorScheme = PaletteTheme.materialColors(PaletteTheme.settingsBackground),
        shapes = Shapes(extraSmall = RoundedCornerShape(6.dp), small = RoundedCornerShape(8.dp), medium = RoundedCornerShape(10.dp), large = RoundedCornerShape(10.dp), extraLarge = RoundedCornerShape(10.dp)),
        typography = Typography(bodyLarge = TextStyle(fontSize = 13.sp, lineHeight = 18.sp), bodyMedium = TextStyle(fontSize = 13.sp, lineHeight = 18.sp),
            bodySmall = TextStyle(fontSize = 11.sp, lineHeight = 16.sp), labelLarge = TextStyle(fontSize = 12.sp, lineHeight = 16.sp))) {
        LaunchedEffect(store.message) { store.message?.let { snackbar.showSnackbar(it); if (store.message == it) store.message = null } }
        CompositionLocalProvider(LocalContentColor provides PaletteTheme.ink) {
        PaletteMenuHost(store, modifier = Modifier.onPreInterceptKeyBeforeSoftKeyboard { activity.handleNavigationKey(it.nativeKeyEvent) },
            openChanged = { if(it) activity.cancelShortcutProbe() }) {
        // A closed menu gives the focus back to its button. By touch a button takes none, and the page's first field would open the keyboard.
        BoxWithConstraints(Modifier.fillMaxSize().focusRequester(LocalPaletteMenus.current.surfaceFocus).focusRequester(initialFocus).onFocusChanged { hasFocus = it.hasFocus }.onGloballyPositioned { placed = true }.background(PaletteTheme.settingsBackground).safeDrawingPadding().semantics { testTagsAsResourceId = true }
            .testTag("settings-workspace").onPreviewKeyEvent { event ->
                activity.handleNavigationKey(event.nativeKeyEvent)
            }.onKeyEvent { if (it.nativeKeyEvent.action == KeyEvent.ACTION_DOWN && it.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_ESCAPE && it.nativeKeyEvent.asChord().modifiers == 0) { activity.onBackPressedDispatcher.onBackPressed(); true } else false }.focusable()) {
            val wide = maxWidth >= 760.dp
            var pageFocused by remember { mutableStateOf(false) }
            val spacing = remember { PageSpacing() }
            if (maxHeight < 540.dp) spacing.compact = true else if (!pageFocused) spacing.compact = false
            val compactHeight = spacing.compact
            var searching by remember { mutableStateOf(false) }
            // On a phone on its side the keyboard leaves room for the page's field or for this header, not for both.
            val header = !wide && (maxHeight >= 280.dp || searching || query.isNotEmpty())
            CompositionLocalProvider(LocalSettingsCompact provides compactHeight) {
            Box(Modifier.fillMaxSize().testTag("settings-viewport")) {
            Row(Modifier.fillMaxSize().background(PaletteTheme.settingsBackground).testTag("settings-frame").paletteMenuSurface(focus = false)) {
                if (wide) Column(Modifier.width(204.dp).fillMaxHeight().background(PaletteTheme.settingsSidebar).padding(12.dp)) {
                    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
                    Row(Modifier.padding(10.dp, 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(32.dp).background(Color(0xFFEF5B50), RoundedCornerShape(9.dp)), contentAlignment = Alignment.Center) { Glyph("command", Color.White, 21) }
                        Spacer(Modifier.width(10.dp))
                        Column { Text("Droidcast", fontSize = 14.sp, fontWeight = FontWeight.SemiBold); Text(tr(R.string.settings), fontSize = 11.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 2.dp)) }
                    }
                    Spacer(Modifier.height(8.dp))
                    SettingsSearchField(query, ::changeSearch, searchFocus)
                    Spacer(Modifier.height(20.dp))
                    Text(tr(R.string.settings_preferences), fontSize = 10.sp, color = PaletteTheme.tertiary, modifier = Modifier.padding(10.dp, 8.dp))
                    settingsPages.forEach { page -> SettingsNav(page, activity.page == page.id && query.isEmpty()) { leaveSearch(); activity.selectPage(page.id) } }
                    }
                    TextButton(onClick = activity::returnToPalette, modifier = Modifier.testTag("settings-return-palette")) { Text(tr(R.string.open_palette), fontSize = 12.sp) }
                    Text(tr(R.string.settings_development_build), color = PaletteTheme.tertiary, fontSize = 10.sp, modifier = Modifier.padding(10.dp, 6.dp))
                }
                Column(Modifier.weight(1f).fillMaxHeight().onFocusChanged { pageFocused = it.hasFocus }) {
                    if (header) {
                        Row(Modifier.fillMaxWidth().padding(12.dp, 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(tr(R.string.settings_droidcast_settings), fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                            TextButton(onClick = activity::returnToPalette, modifier = Modifier.testTag("settings-return-palette")) { Text(tr(R.string.settings_palette), fontSize = 12.sp) }
                        }
                        Box(Modifier.padding(horizontal = 14.dp).onFocusChanged { searching = it.hasFocus }) { SettingsSearchField(query, ::changeSearch, searchFocus) }
                        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(8.dp, 6.dp)) {
                            settingsPages.forEach { page ->
                                TextButton(onClick = { leaveSearch(); activity.selectPage(page.id) }, modifier = Modifier.background(if (page.id == activity.page && query.isEmpty()) PaletteTheme.selection else Color.Transparent, RoundedCornerShape(8.dp)).semantics { role = Role.Tab; selected = page.id == activity.page && query.isEmpty() }.testTag("settings-nav-${page.id}")) { Text(page.title, fontSize = 12.sp) }
                            }
                        }
                    }
                    if (query.isNotEmpty()) SettingsSearchResults(activity, query, ::leaveSearch)
                    else if (firstFrameDone) when (activity.page) {
                        "shortcuts" -> SettingsShortcuts(activity)
                        "widgets" -> SettingsScrollPane(tr(R.string.settings_widgets), tr(R.string.settings_up_to_four_live_cards_above_the_results)) { WidgetSettings(store) }
                        "folders" -> SettingsScrollPane(tr(R.string.folders), tr(R.string.settings_choose_where_file_search_can_look)) { FolderSearchDialog(store, activity::command, activity::back, embedded = true) }
                        "ai" -> SettingsScrollPane(tr(R.string.settings_ai), tr(R.string.settings_optional_chat_text_actions_and_mcp_servers)) {
                            AiSetupForm(store.ai, { activity.page == "ai" }) { store.message = it }
                            AiChatRulesSection(store.ai)
                            AiLibrarySection(store, embedded = true) {}
                            McpSettingsSection(store.ai.mcp, store.ai.config != null)
                        }
                        // Each step of an import starts at its top.
                        "backup" -> key(store.backupDocument != null, store.lockedImport != null, store.dialog == "backup-confirm") {
                            SettingsScrollPane(tr(R.string.settings_backup), tr(R.string.settings_export_your_data_or_inspect_an_import_before)) {
                                BackupDialog(store, activity::command, activity::back, embedded = true)
                            }
                        }
                        "settings-file" -> SettingsScrollPane(tr(R.string.settings_settings_file), tr(R.string.settings_keep_your_settings_in_a_file_you_can_read)) { SettingsFilePage(store) }
                        "updates" -> SettingsScrollPane(tr(R.string.settings_updates), tr(R.string.settings_keep_droidcast_up_to_date_without_leaving)) { UpdateContent(updates) }
                        "about" -> SettingsAbout(activity)
                        else -> SettingsGeneral(activity)
                    }
                }
            }
            }
            }
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(20.dp)) { TapToCloseMessage(it) }
        }
        }
        }
    }
}

@Composable
private fun SettingsSearchField(value: String, change: (String) -> Unit, focus: FocusRequester) {
    SettingsInput(value, change, tr(R.string.settings_search_settings), "settings-search", Modifier.focusRequester(focus), leading = true)
}
@Composable
private fun SettingsInput(value: String, change: (String) -> Unit, placeholder: String, tag: String,
                          modifier: Modifier = Modifier, leading: Boolean = false, enabled: Boolean = true, done: (() -> Unit)? = null) {
    BasicTextField(value, change, singleLine = true, enabled = enabled,
        textStyle = TextStyle(color = PaletteTheme.ink, fontSize = 13.sp, lineHeight = 18.sp),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, imeAction = if (done != null) ImeAction.Done else ImeAction.Default),
        keyboardActions = KeyboardActions(onDone = { done?.invoke() }), cursorBrush = SolidColor(PaletteTheme.ink),
        modifier = modifier.fillMaxWidth().heightIn(min = 40.dp).testTag(tag), decorationBox = { inner ->
            Row(Modifier.fillMaxWidth().heightIn(min = 40.dp).clip(RoundedCornerShape(8.dp))
                .background(PaletteTheme.ink.copy(alpha = .035f)).border(1.dp, PaletteTheme.fieldOutline, RoundedCornerShape(8.dp))
                .padding(horizontal = 12.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                if (leading) { Glyph("search", PaletteTheme.tertiary, 15); Spacer(Modifier.width(9.dp)) }
                Box(Modifier.weight(1f)) { if (value.isEmpty()) Text(placeholder, fontSize = 12.sp, color = PaletteTheme.tertiary, maxLines = 1, overflow = TextOverflow.Ellipsis); inner() }
            }
        })
}
@Composable
private fun SettingsNav(page: SettingsPage, selected: Boolean, click: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp).clip(RoundedCornerShape(8.dp))
        .background(if (selected) PaletteTheme.ink.copy(alpha = .085f) else Color.Transparent)
        .clickable(role = Role.Tab, onClick = click).semantics { this.selected = selected }.heightIn(min = 44.dp).padding(horizontal = 10.dp, vertical = 7.dp).testTag("settings-nav-${page.id}"), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(26.dp).background(PaletteTheme.ink.copy(alpha = if (selected) .10f else .045f), RoundedCornerShape(7.dp)), contentAlignment = Alignment.Center) {
            Glyph(page.icon, if (selected) PaletteTheme.ink else PaletteTheme.secondary, 16)
        }
        Text(page.title, fontSize = 13.sp, fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal, modifier = Modifier.padding(start = 10.dp))
    }
}
@Composable
private fun SettingsHeading(title: String, subtitle: String) {
    val compact = LocalSettingsCompact.current
    Text(title, fontSize = if (compact) 18.sp else 21.sp, lineHeight = 27.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-.3).sp, modifier = Modifier.semantics { heading() })
    if (compact) Spacer(Modifier.height(12.dp))
    else Text(subtitle, fontSize = 12.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 5.dp, bottom = 20.dp))
}
@Composable
private fun SettingsScrollPane(title: String, subtitle: String, content: @Composable ColumnScope.() -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 800.dp).fillMaxSize().verticalScroll(rememberScrollState()).padding(26.dp)) { SettingsHeading(title, subtitle); content() }
    }
}
@Composable
internal fun SettingsCard(content: @Composable ColumnScope.() -> Unit) {
    Surface(color = PaletteTheme.ink.copy(alpha = .025f), shape = RoundedCornerShape(10.dp), border = BorderStroke(1.dp, PaletteTheme.ink.copy(alpha = .08f)), modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
        Column(Modifier.padding(16.dp), content = content)
    }
}
@Composable
internal fun SettingsSectionLabel(title: String) {
    Text(title.uppercase(), fontSize = 10.sp, letterSpacing = .9.sp, fontWeight = FontWeight.Medium,
        color = PaletteTheme.tertiary, modifier = Modifier.padding(start = 2.dp, top = 8.dp, bottom = 10.dp).semantics { heading() })
}
@Composable
private fun SettingsPreferenceRow(title: String, detail: String, controls: @Composable () -> Unit) {
    SettingsRow(Modifier.fillMaxWidth().padding(vertical = 8.dp), gap = 16.dp, text = {
        Text(title, fontSize = 13.sp, fontWeight = FontWeight.Medium)
        Text(detail, fontSize = 11.sp, color = PaletteTheme.secondary, lineHeight = 16.sp, modifier = Modifier.padding(top = 4.dp))
    }, controls = controls)
}
@Composable
private fun SettingsGeneral(activity: SettingsActivity) {
    val store = activity.store
    val chord = store.shortcutConfiguration.bindings[ShortcutRules.PALETTE]
    val connection = ShortcutRuntime.keyboardConnection.connected
    val connectionEpoch = ShortcutRuntime.keyboardConnection.epoch
    val readiness = ShortcutReadiness(chord, activity.serviceConsent, connection)
    val probe = activity.shortcutProbe
    var showSetup by rememberSaveable { mutableStateOf(false) }
    DisposableEffect(activity) {
        activity.shortcutProbeVisibilityChanged(true)
        onDispose { activity.shortcutProbeVisibilityChanged(false) }
    }
    LaunchedEffect(chord, activity.serviceConsent, connection, connectionEpoch) {
        if (probe.status == ShortcutProbeStatus.LISTENING && (!readiness.ready || probe.expected != chord || !probe.usesConnection(connectionEpoch))) activity.cancelShortcutProbe()
    }
    SettingsScrollPane(tr(R.string.settings_general), tr(R.string.settings_make_droidcast_fit_the_way_you_work)) {
        SettingsSectionLabel(tr(R.string.settings_appearance))
        SettingsCard { AppearanceChoice() }
        SettingsSectionLabel(tr(R.string.settings_activation))
        SettingsCard {
            SettingsPreferenceRow(tr(R.string.settings_android_assistant), if (activity.assistantSelected) tr(R.string.settings_droidcast_is_selected_use_your_system) else tr(R.string.settings_open_with_androids_assistant_gesture_or_key)) {
                TextButton(onClick = activity::chooseAssistant, modifier = Modifier.semantics { if (activity.assistantSelected) contentDescription = tr(R.string.settings_manage_android_assistant) }.testTag("settings-choose-assistant")) { Text(if (activity.assistantSelected) tr(R.string.settings_manage) else tr(R.string.settings_choose_droidcast), fontSize = 12.sp) }
            }
            HorizontalDivider(color = PaletteTheme.separator)
            Column(Modifier.fillMaxWidth().padding(16.dp).testTag("settings-assistant-touch")) {
                Text(tr(R.string.settings_swipe_from_a_bottom_corner), fontSize = 12.sp, fontWeight = FontWeight.Medium)
                Text(tr(R.string.settings_with_gesture_navigation_swipe_diagonally),
                    color = PaletteTheme.secondary, fontSize = 11.sp, lineHeight = 16.sp, modifier = Modifier.padding(top = 4.dp).testTag("settings-assistant-swipe"))
                Spacer(Modifier.height(12.dp))
                Text(tr(R.string.settings_press_and_hold_home), fontSize = 12.sp, fontWeight = FontWeight.Medium)
                Text(tr(R.string.settings_with_button_navigation_hold_the_on_screen),
                    color = PaletteTheme.secondary, fontSize = 11.sp, lineHeight = 16.sp, modifier = Modifier.padding(top = 4.dp).testTag("settings-assistant-home"))
                Text(tr(R.string.settings_choose_droidcast_as_your_digital_assistant),
                    color = PaletteTheme.tertiary, fontSize = 11.sp, lineHeight = 16.sp, modifier = Modifier.padding(top = 12.dp).testTag("settings-assistant-limitations"))
                TextButton(onClick = activity::openNavigationSettings, modifier = Modifier.testTag("settings-assistant-navigation")) { Text(tr(R.string.settings_navigation_settings), fontSize = 12.sp) }
                Text(tr(R.string.settings_manual_path_android_settings_system_gestures), color = PaletteTheme.tertiary, fontSize = 11.sp, lineHeight = 16.sp)
            }
            HorizontalDivider(color = PaletteTheme.separator)
            Text(tr(R.string.settings_choosing_droidcast_replaces_your_current), color = PaletteTheme.tertiary, fontSize = 11.sp, lineHeight = 16.sp, modifier = Modifier.padding(16.dp))
        }
        Spacer(Modifier.height(16.dp))
        SettingsCard {
            SettingsPreferenceRow(tr(R.string.settings_global_shortcut), tr(R.string.settings_show_or_hide_the_palette_from_another_app)) {
                Text(store.shortcutConfiguration.bindings[ShortcutRules.PALETTE]?.label() ?: tr(R.string.not_assigned), fontSize = 12.sp, color = PaletteTheme.ink,
                    modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(PaletteTheme.control).padding(8.dp, 6.dp).testTag("settings-global-value"))
                OutlinedButton(onClick = { activity.configure(ShortcutRules.PALETTE, "hotkey") }, contentPadding = PaddingValues(12.dp, 4.dp), modifier = Modifier.heightIn(min = 36.dp).semantics { contentDescription = tr(R.string.settings_change_global_shortcut) }.testTag("settings-edit-global")) { Text(tr(R.string.change), fontSize = 12.sp) }
            }
            HorizontalDivider(color = PaletteTheme.separator, modifier = Modifier.padding(vertical = 8.dp))
            SettingsPreferenceRow(tr(R.string.settings_android_approval), when (activity.serviceConsent) {
                KeyboardConsent.APPROVED -> tr(R.string.settings_approved_in_android_accessibility_settings)
                KeyboardConsent.OFF -> tr(R.string.settings_not_enabled_required_for_custom_hotkeys_in)
                KeyboardConsent.UNKNOWN -> tr(R.string.settings_could_not_read_approval_reopen_android)
            }) {
                TextButton(onClick = activity::enableService, contentPadding = PaddingValues(8.dp), modifier = Modifier.testTag("settings-service")) { Text(if (activity.serviceEnabled) tr(R.string.settings_manage_service) else tr(R.string.settings_enable_service), fontSize = 12.sp) }
            }
            SettingsPreferenceRow(tr(R.string.settings_service_connection), tr(R.string.settings_live_connection_reported_by_the_keyboard)) {
                Text(if (connection) tr(R.string.settings_connected) else tr(R.string.settings_not_connected), fontSize = 12.sp,
                    color = if (connection) PaletteTheme.accent else PaletteTheme.secondary, modifier = Modifier.testTag("settings-service-connection"))
            }
            HorizontalDivider(color = PaletteTheme.separator, modifier = Modifier.padding(vertical = 8.dp))
            Text(readiness.title, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.testTag("settings-shortcut-readiness"))
            SettingsRow(Modifier.fillMaxWidth(), text = { Text(tr(R.string.settings_check_delivery_in_this_settings_screen), fontSize = 11.sp, color = PaletteTheme.secondary) }) {
                OutlinedButton(onClick = activity::beginShortcutProbe, enabled = readiness.ready && probe.status != ShortcutProbeStatus.LISTENING,
                    modifier = Modifier.testTag("settings-shortcut-test")) { Text(if (probe.status == ShortcutProbeStatus.LISTENING) tr(R.string.settings_listening) else tr(R.string.settings_check_shortcut), fontSize = 12.sp) }
            }
            Text(when (probe.status) {
                ShortcutProbeStatus.IDLE -> tr(R.string.settings_after_checking_here_switch_to_another_app)
                ShortcutProbeStatus.LISTENING -> tr(R.string.settings_press_now_waiting_up_to_15_seconds, probe.expected?.label())
                ShortcutProbeStatus.RECEIVED -> tr(R.string.settings_received_in_settings_now_try_it_from_another, probe.expected?.label())
                ShortcutProbeStatus.EXPIRED -> tr(R.string.settings_nothing_received_check_the_service)
            }, fontSize = 11.sp, lineHeight = 16.sp, color = PaletteTheme.secondary,
                modifier = Modifier.padding(top = 6.dp).semantics { liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite }.testTag("settings-shortcut-test-result"))
            if (readiness.ready) TextButton(onClick = { showSetup = !showSetup }, modifier = Modifier.testTag("settings-shortcut-help")) { Text(if (showSetup) tr(R.string.settings_hide_setup_steps) else tr(R.string.settings_setup_steps), fontSize = 12.sp) }
            if (!readiness.ready || showSetup) {
                Text(tr(R.string.settings_keyboard_service_steps),
                    color = PaletteTheme.secondary, fontSize = 11.sp, lineHeight = 17.sp, modifier = Modifier.testTag("settings-shortcut-steps"))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = activity::openAppInfo, modifier = Modifier.testTag("settings-shortcut-app-info")) { Text(tr(R.string.settings_app_info), fontSize = 12.sp) }
                    TextButton(onClick = { activity.command(Command("web", "Android help", "", payload = "https://support.google.com/android/answer/12623953?hl=en")) }) { Text(tr(R.string.settings_androids_instructions), fontSize = 12.sp) }
                }
            }
        }
        Text(tr(R.string.settings_the_keyboard_service_filters_matching_key), color = PaletteTheme.tertiary, fontSize = 11.sp, lineHeight = 17.sp, modifier = Modifier.padding(start = 2.dp, bottom = 12.dp))
        Text(tr(R.string.settings_without_keyboard_approval_open_the_app_icon), color = PaletteTheme.secondary, fontSize = 11.sp, lineHeight = 17.sp, modifier = Modifier.padding(bottom = 6.dp).testTag("settings-shortcut-alternatives"))
        TextButton(onClick = activity::returnToPalette, modifier = Modifier.testTag("settings-shortcut-open-palette")) { Text(tr(R.string.open_palette), fontSize = 12.sp) }
        SettingsPaste(activity)
        SettingsSectionLabel(tr(R.string.settings_settings_navigation))
        SettingsCard {
            listOf(tr(R.string.settings_open_settings) to "Ctrl / Meta + ,", tr(R.string.settings_configure_selected_command) to "Ctrl / Meta + Shift + ,", tr(R.string.settings_search_settings) to "Ctrl / Meta + F").forEachIndexed { index, (title, chord) ->
                if (index > 0) HorizontalDivider(color = PaletteTheme.separator)
                SettingsRow(Modifier.fillMaxWidth().heightIn(min = 44.dp), text = { Text(title, fontSize = 12.sp) }) { KeyCap(chord) }
            }
        }
        Text(tr(R.string.settings_these_keys_take_precedence_inside_droidcast), color = PaletteTheme.tertiary, fontSize = 11.sp, lineHeight = 17.sp, modifier = Modifier.padding(start = 2.dp, bottom = 18.dp))
        SettingsSectionLabel(tr(R.string.links))
        SettingsCard { AllowedLinks(store) }
        SettingsSectionLabel(tr(R.string.settings_your_workspace))
        SettingsCard {
            SettingsPreferenceRow(tr(R.string.search_folders), tr(R.string.settings_choose_which_folders_droidcast_can_index)) { TextButton(onClick = { activity.selectPage("folders") }, modifier = Modifier.semantics { contentDescription = tr(R.string.settings_manage_search_folders) }) { Text(tr(R.string.settings_manage), fontSize = 12.sp) } }
            HorizontalDivider(color = PaletteTheme.separator, modifier = Modifier.padding(vertical = 6.dp))
            SettingsPreferenceRow(tr(R.string.backup_and_restore), tr(R.string.settings_export_collections_or_inspect_an_import)) { TextButton(onClick = { activity.selectPage("backup") }, modifier = Modifier.semantics { contentDescription = tr(R.string.settings_open_backup_and_restore) }) { Text(tr(R.string.open), fontSize = 12.sp) } }
        }
        Text(tr(R.string.settings_collections_and_folder_indexes_stay_on_this), color = PaletteTheme.tertiary, fontSize = 11.sp, lineHeight = 17.sp, modifier = Modifier.padding(start = 2.dp, top = 4.dp))
        store.shortcutError?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
    }
}

@Composable
private fun SettingsPaste(activity: SettingsActivity) {
    val on = PasteIntoApp.enabled(activity)
    val connected = MenuSearch.service != null
    SettingsSectionLabel(tr(R.string.settings_paste_into_apps))
    SettingsCard {
        SettingsPreferenceRow(tr(R.string.settings_paste_into_the_app_behind_droidcast), tr(R.string.settings_enter_or_a_tap_on_a_snippet_clip_or_emoji)) {
            Switch(on, { PasteIntoApp.enable(activity, it) }, modifier = Modifier.testTag("settings-paste").semantics { contentDescription = tr(R.string.settings_paste_into_the_app_behind_droidcast) })
        }
        if (on) {
            HorizontalDivider(color = PaletteTheme.separator, modifier = Modifier.padding(vertical = 8.dp))
            SettingsPreferenceRow(tr(R.string.settings_droidcast_app_actions), if (connected) tr(R.string.settings_on_in_android_accessibility_settings_search)
                else tr(R.string.settings_off_until_you_turn_this_service_on_in)) {
                TextButton(onClick = activity::enableService, contentPadding = PaddingValues(8.dp), modifier = Modifier.testTag("settings-paste-service")) { Text(if (connected) tr(R.string.settings_manage_service) else tr(R.string.settings_enable_service), fontSize = 12.sp) }
            }
        }
    }
    Text(tr(R.string.settings_while_this_is_on_droidcast_notes_which), color = PaletteTheme.tertiary, fontSize = 11.sp, lineHeight = 17.sp, modifier = Modifier.padding(start = 2.dp, bottom = 18.dp))
}

private data class ShortcutSettingsRow(val id: String, val title: String, val detail: String, val alias: String, val kind: Kind?, val available: Boolean, val englishName: String = "")
private fun shortcutRows(store: PaletteStore): List<ShortcutSettingsRow> {
    val commands = store.configurationCommands()
    val rows = commands.filter { ShortcutRules.targetAllowed(it.id) }.map { ShortcutSettingsRow(it.id, it.title, it.subtitle, it.alias, it.kind, true, it.englishName) }
    val known = rows.map { it.id }.toSet() + ShortcutRules.PALETTE
    val unavailableIds = store.shortcutConfiguration.bindings.keys + store.aliases.filterValues { it.isNotBlank() }.keys
    val unavailable = unavailableIds.filterNot { it in known || (it.startsWith("ext:") && !store.extensions.inventoryReady) }.map { ShortcutSettingsRow(it, tr(R.string.settings_unavailable_command), it, store.aliases[it].orEmpty(), if (it.startsWith("files:")) Kind.FILE else null, false) }
    return listOf(ShortcutSettingsRow(ShortcutRules.PALETTE, tr(R.string.settings_show_or_hide_droidcast), tr(R.string.settings_global_palette_shortcut), "", null, true)) + rows.sortedWith(compareBy(Languages.byName()) { it.title }) + unavailable
}
@Composable
private fun SettingsShortcuts(activity: SettingsActivity) {
    val store = activity.store
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var query by rememberSaveable { mutableStateOf("") }
    var assigned by rememberSaveable { mutableStateOf(false) }
    var category by rememberSaveable { mutableStateOf("all") }
    var categoryMenu by remember { mutableStateOf(false) }
    var mobileDetail by rememberSaveable { mutableStateOf(false) }
    val rows by remember(store) { derivedStateOf { shortcutRows(store) } }
    val selectedId = activity.requestedCommand ?: ShortcutRules.PALETTE
    val selected = rows.firstOrNull { it.id == selectedId } ?: ShortcutSettingsRow(selectedId, tr(R.string.settings_unavailable_command), selectedId, "", null, false)
    LaunchedEffect(activity.requestedCommand) { if (activity.requestedCommand != null) mobileDetail = true }
    LaunchedEffect(activity.requestedCommand, activity.requestedEditor, store.loading, store.folderSearch.loading) {
        if (!store.loading && !store.folderSearch.loading && activity.requestedEditor == "hotkey" && (selected.available || selected.id in store.shortcutConfiguration.bindings)) {
            store.beginShortcutRecording(selected.id); activity.consumeEditorRequest()
        }
    }
    val visible = rows.filter { row ->
        (category == "all" || row.kind?.name == category || (category == "global" && row.id == ShortcutRules.PALETTE)) &&
            (!assigned || row.id in store.shortcutConfiguration.bindings || row.alias.isNotBlank()) &&
            (query.isBlank() || "${row.title} ${row.englishName} ${row.detail} ${row.alias} ${store.shortcutConfiguration.bindings[row.id]?.label().orEmpty()}".contains(query, true))
    }
    val edge = if (LocalSettingsCompact.current) 16.dp else 24.dp
    BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = edge)) {
    val split = maxWidth >= 740.dp
    // One command covers the list on a phone, so the controls of the list would only take its room.
    val detail = !split && mobileDetail
    // On a small phone the keyboard leaves room for the matches or for what surrounds them, not for both.
    val searchingCommands = !split && !detail && LocalSettingsCompact.current && WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val categoryLabel = Kind.entries.firstOrNull { it.name == category }?.label ?: if (category == "global") tr(R.string.settings_activation) else tr(R.string.settings_all_commands)
    // With large text or long words the two filters would leave the field no room for a word.
    val measurer = rememberTextMeasurer(); val filterStyle = LocalTextStyle.current.copy(fontSize = 11.sp)
    val filterText = with(LocalDensity.current) { listOf(categoryLabel, tr(R.string.settings_assigned)).sumOf { measurer.measure(it, filterStyle).size.width }.toDp() }
    val filtersBelow = maxWidth - filterText - 70.dp < 100.dp * LocalDensity.current.fontScale
    Column(Modifier.fillMaxSize().padding(vertical = if (searchingCommands) 8.dp else edge)) {
        if (!searchingCommands) SettingsHeading(tr(R.string.shortcuts), tr(R.string.settings_manage_command_aliases_and_keyboard))
        if (!detail) {
        val filters: @Composable () -> Unit = {
            Box {
                OutlinedButton(onClick = { focusManager.clearFocus(); keyboard?.hide(); categoryMenu = true }, contentPadding = PaddingValues(10.dp, 5.dp), modifier = Modifier.heightIn(min = 40.dp).testTag("settings-category").paletteFocusBookmark()) {
                    Text(categoryLabel, fontSize = 11.sp)
                }
                PaletteChoiceMenu(categoryMenu, { categoryMenu = false },
                    (listOf("all" to tr(R.string.settings_all_commands), "global" to tr(R.string.settings_activation)) + Kind.entries.filter { it != Kind.CALC && it != Kind.EVENT }.map { it.name to it.label }).map { (id, label) ->
                        PaletteChoice("settings-category-$id", label, checked = category == id) { category = id; categoryMenu = false }
                    }, title = tr(R.string.settings_command_categories))
            }
            Spacer(Modifier.width(10.dp))
            FilterChip(assigned, onClick = { assigned = !assigned }, label = { Text(tr(R.string.settings_assigned), fontSize = 11.sp) }, modifier = Modifier.testTag("settings-assigned"))
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            SettingsInput(query, { query = it }, tr(R.string.settings_search_commands_aliases_or_hotkeys), "settings-command-search", Modifier.weight(1f), leading = true)
            if (!filtersBelow) { Spacer(Modifier.width(8.dp)); filters() }
        }
        if (filtersBelow) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) { filters() }
        Spacer(Modifier.height(if (searchingCommands) 8.dp else 16.dp))
        }
        Box(Modifier.weight(1f)) {
            if (detail) {
                BackHandler(enabled = store.recordingTarget == null && store.dialog != "shortcut-reset") { mobileDetail = false; activity.clearCommandRequest() }
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).onPreviewKeyEvent {
                    if (it.nativeKeyEvent.action == KeyEvent.ACTION_DOWN && it.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_ESCAPE && store.recordingTarget == null && store.dialog != "shortcut-reset") {
                        mobileDetail = false; activity.clearCommandRequest(); true
                    } else false
                }) {
                    TextButton(onClick = { store.cancelShortcutRecording(false); mobileDetail = false; activity.clearCommandRequest() }, modifier = Modifier.testTag("settings-command-back")) { Text(tr(R.string.settings_all_commands_2)) }
                    ShortcutInspector(activity, selected)
                }
            } else Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                Surface(Modifier.weight(1f).fillMaxHeight(), color = PaletteTheme.ink.copy(alpha = .018f), shape = RoundedCornerShape(10.dp), border = BorderStroke(1.dp, PaletteTheme.separator)) {
                    Column {
                        if (!searchingCommands) {
                            Row(Modifier.fillMaxWidth().height(36.dp).background(PaletteTheme.ink.copy(alpha = .025f)).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(tr(R.string.settings_command), fontSize = 9.sp, letterSpacing = .7.sp, color = PaletteTheme.tertiary, modifier = Modifier.weight(1f))
                                if (split) { Text(tr(R.string.settings_alias), fontSize = 9.sp, color = PaletteTheme.tertiary, modifier = Modifier.width(70.dp)); Text(tr(R.string.settings_hotkey), fontSize = 9.sp, color = PaletteTheme.tertiary, modifier = Modifier.width(112.dp)) }
                            }
                            HorizontalDivider(color = PaletteTheme.separator)
                        }
                        LazyColumn(Modifier.fillMaxSize().testTag("settings-command-list")) {
                            val grouped = visible.groupBy { if (it.id == ShortcutRules.PALETTE) tr(R.string.settings_activation) else it.kind?.label ?: tr(R.string.settings_unavailable) }
                            grouped.forEach { (group, commands) ->
                                if (!searchingCommands) item(key = "section:$group") { Text(group, color = PaletteTheme.tertiary, fontSize = 10.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(14.dp, 10.dp).semantics { heading() }) }
                                items(commands, key = { it.id }) { row ->
                                    Row(Modifier.fillMaxWidth().background(if (row.id == selectedId) PaletteTheme.ink.copy(alpha = .08f) else Color.Transparent)
                                        .clickable(role = Role.Button) { focusManager.clearFocus(); keyboard?.hide(); activity.configure(row.id); mobileDetail = true }
                                        .semantics { this.selected = row.id == selectedId }
                                        .heightIn(min = 46.dp).padding(horizontal = 14.dp, vertical = 8.dp).testTag("settings-command-${row.id}"), verticalAlignment = Alignment.CenterVertically) {
                                        Box(Modifier.size(26.dp).clip(RoundedCornerShape(7.dp)).background(PaletteTheme.ink.copy(alpha = .06f)), contentAlignment = Alignment.Center) { Glyph(shortcutIcon(row), shortcutTint(row), 16) }
                                        Spacer(Modifier.width(10.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(row.title, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            if (!split && row.alias.isNotBlank()) Text(row.alias, fontSize = 10.sp, color = PaletteTheme.tertiary, modifier = Modifier.padding(top = 3.dp))
                                        }
                                        if (split) Text(row.alias.ifEmpty { "—" }, fontFamily = FontFamily.Monospace, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = PaletteTheme.secondary, modifier = Modifier.width(70.dp).padding(end = 8.dp))
                                        Box(Modifier.width(if (split) 112.dp else 104.dp)) { store.shortcutConfiguration.bindings[row.id]?.let { KeyCap(it.label()) } }
                                    }
                                }
                            }
                            if (visible.isEmpty()) item { Text(if (store.extensions.inventoryReady) tr(R.string.no_matching_commands) else tr(R.string.loading_installed_extensions), fontSize = 12.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(18.dp)) }
                        }
                    }
                }
                if (split) Column(Modifier.width(310.dp).fillMaxHeight().verticalScroll(rememberScrollState())) { ShortcutInspector(activity, selected) }
            }
        }
        if (!searchingCommands && (!detail || !LocalSettingsCompact.current)) SettingsRow(Modifier.fillMaxWidth().padding(top = 12.dp), text = { Text(trCount(R.plurals.settings_commands, visible.size), fontSize = 11.sp, color = PaletteTheme.secondary) }) {
            TextButton(onClick = { store.cancelShortcutRecording(false); store.dialog = "shortcut-reset"; mobileDetail = true }, modifier = Modifier.testTag("settings-reset-shortcuts")) { Text(tr(R.string.settings_reset_shortcuts), fontSize = 11.sp) }
        }
    }
    }
}

private class AliasReveal { var commandId: String? = null; var keyboardHeight = 0; var job: Job? = null }

@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
private fun ShortcutInspector(activity: SettingsActivity, row: ShortcutSettingsRow) {
    val store = activity.store
    if (!row.available && row.id.startsWith("ext:") && !store.extensions.inventoryReady) {
        Text(tr(R.string.loading_installed_extensions), color = PaletteTheme.secondary)
        return
    }
    val recording = store.recordingTarget == row.id
    val recordFocus = remember(row.id) { FocusRequester() }
    val aliasFocus = remember(row.id) { FocusRequester() }
    var aliasReady by remember(row.id) { mutableStateOf(false) }
    var wasRecording by remember(row.id) { mutableStateOf(false) }
    var alias by remember(row.id, row.alias) { mutableStateOf(row.alias) }
    var aliasError by remember(row.id) { mutableStateOf<String?>(null) }
    val keyboard = LocalSoftwareKeyboardController.current
    fun saveAlias(value: String = alias) {
        keyboard?.hide()
        runCatching { store.setAlias(row.id, value) }.onSuccess {
            alias = value.trim().lowercase(); aliasError = null
            store.message = if (alias.isEmpty()) tr(R.string.settings_alias_cleared) else tr(R.string.settings_alias_saved)
        }.onFailure { aliasError = it.message }
    }
    val aliasErrorVisibility = remember(row.id) { BringIntoViewRequester() }
    // Focus alone scrolls to the text, which can leave Save alias behind the keyboard.
    val aliasCardVisibility = remember(row.id) { BringIntoViewRequester() }
    val aliasFieldVisibility = remember(row.id) { BringIntoViewRequester() }
    // Another command reuses this field while it keeps focus, so focus is not tied to the command.
    var aliasFocused by remember { mutableStateOf(false) }
    val keyboardHeight = WindowInsets.ime.getBottom(LocalDensity.current)
    val revealed = remember { AliasReveal() }
    val scope = rememberCoroutineScope()
    LaunchedEffect(row.id, aliasFocused, keyboardHeight) {
        val newlyFocused = aliasFocused && revealed.commandId != row.id
        val covered = aliasFocused && keyboardHeight > revealed.keyboardHeight
        revealed.commandId = if (aliasFocused) row.id else null
        revealed.keyboardHeight = keyboardHeight
        // A keyboard that closes covers nothing new. Scrolling then would undo the user's own scrolling.
        if (!aliasFocused) revealed.job?.cancel()
        if (!newlyFocused && !covered) return@LaunchedEffect
        revealed.job?.cancel()
        revealed.job = scope.launch {
            withFrameNanos { }
            aliasCardVisibility.bringIntoView()
            aliasFieldVisibility.bringIntoView() // The field wins when the whole card does not fit.
        }
    }
    var aliasErrorPlaced by remember(row.id, aliasError) { mutableStateOf(false) }
    LaunchedEffect(aliasError, aliasErrorPlaced) { if (aliasError != null && aliasErrorPlaced) aliasErrorVisibility.bringIntoView() }
    LaunchedEffect(recording) {
        if (wasRecording && !recording && store.dialog != "shortcut-reset") recordFocus.requestFocus()
        wasRecording = recording
    }
    LaunchedEffect(row.id, row.available, activity.requestedEditor, aliasReady) {
        if (aliasReady && activity.requestedEditor == "alias" && row.available && row.id != ShortcutRules.PALETTE) { aliasFocus.requestFocus(); activity.consumeEditorRequest() }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(32.dp).background(PaletteTheme.control, RoundedCornerShape(8.dp)), contentAlignment = Alignment.Center) { Glyph(shortcutIcon(row), shortcutTint(row), 19) }
        Text(row.title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, lineHeight = 20.sp, modifier = Modifier.padding(start = 10.dp))
    }
    Text(row.detail, fontSize = 11.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 10.dp, bottom = 18.dp))
    if (!row.available) Text(tr(R.string.settings_this_command_is_unavailable_its_saved), fontSize = 12.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(bottom = 14.dp))
    if (store.dialog == "shortcut-reset") {
        ShortcutDialogs(store, activity.serviceEnabled, activity::enableService, { store.dialog = null }, embedded = true)
        return
    }
    if (recording) ShortcutDialogs(store, activity.serviceEnabled, activity::enableService, { store.cancelShortcutRecording(false) }, embedded = true)
    else SettingsCard {
        Text(tr(R.string.settings_keyboard_shortcut), fontSize = 10.sp, color = PaletteTheme.secondary)
        Text(store.shortcutConfiguration.bindings[row.id]?.label() ?: tr(R.string.not_assigned), fontSize = 13.sp, modifier = Modifier.padding(top = 12.dp).clip(RoundedCornerShape(6.dp)).background(PaletteTheme.control).padding(8.dp, 6.dp).testTag("settings-selected-shortcut"))
        Row(Modifier.padding(top = 12.dp)) {
            OutlinedButton(onClick = { store.beginShortcutRecording(row.id) }, enabled = row.available || row.id in store.shortcutConfiguration.bindings,
                modifier = Modifier.focusRequester(recordFocus).testTag("settings-record")) { Text(tr(R.string.settings_record), fontSize = 12.sp) }
            if (row.id in store.shortcutConfiguration.bindings) TextButton(onClick = { store.setShortcut(row.id, null) }, modifier = Modifier.testTag("settings-clear-shortcut")) { Text(tr(R.string.clear), fontSize = 12.sp) }
        }
    }
    if (row.id != ShortcutRules.PALETTE) {
        Spacer(Modifier.height(16.dp))
        Box(Modifier.bringIntoViewRequester(aliasCardVisibility).testTag("settings-alias-card")) { SettingsCard {
            Text(tr(R.string.settings_alias), fontSize = 10.sp, color = PaletteTheme.secondary)
            SettingsInput(alias, { alias = it; aliasError = null }, tr(R.string.settings_add_an_alias), "settings-alias", enabled = !recording && row.available, done = { saveAlias() },
                modifier = Modifier.padding(top = 10.dp).bringIntoViewRequester(aliasFieldVisibility).onFocusChanged { aliasFocused = it.hasFocus }.focusRequester(aliasFocus).onGloballyPositioned { aliasReady = true })
            aliasError?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 11.sp, modifier = Modifier.padding(top = 8.dp).bringIntoViewRequester(aliasErrorVisibility).onGloballyPositioned { aliasErrorPlaced = true }.testTag("settings-alias-error")) }
            Row(Modifier.padding(top = 10.dp)) {
                Button(onClick = { saveAlias() }, enabled = !recording && row.available, modifier = Modifier.testTag("settings-save-alias")) { Text(tr(R.string.settings_save_alias), fontSize = 12.sp) }
                TextButton(onClick = { saveAlias("") }, enabled = !recording && (row.available || row.alias.isNotBlank()), modifier = Modifier.testTag("settings-clear-alias")) { Text(tr(R.string.clear), fontSize = 12.sp) }
            }
        } }
    }
    Text(tr(R.string.settings_tab_shift_tab_to_move_enter_to_activate), fontSize = 11.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 16.dp))
}

private fun shortcutIcon(row: ShortcutSettingsRow) = when (row.kind) {
    Kind.APP -> "app"; Kind.NOTE -> "note"; Kind.LINK -> "link"; Kind.FILE -> "folder"; Kind.CLIP -> "clipboard"; Kind.SNIPPET -> "snippet"; Kind.EXTENSION -> "extension"; Kind.CUSTOM -> "terminal"; else -> if (row.id == ShortcutRules.PALETTE) "keyboard" else "command"
}
private fun shortcutTint(row: ShortcutSettingsRow) = kindTint(row.kind)
internal fun kindTint(kind: Kind?) = when (kind) {
    Kind.APP -> PaletteTheme.tint(0xFF88ADDB, 0xFF2F6DB5); Kind.NOTE -> PaletteTheme.tint(0xFFDDC68C, 0xFF7A5C0A); Kind.LINK -> PaletteTheme.tint(0xFFB6A1E5, 0xFF6B4FC0)
    Kind.FILE -> PaletteTheme.tint(0xFF8EBCCD, 0xFF23687F); Kind.EXTENSION -> PaletteTheme.tint(0xFFE5A193, 0xFFA8452F); else -> PaletteTheme.secondary
}

@Composable
private fun SettingsSearchResults(activity: SettingsActivity, query: String, selected: () -> Unit) {
    val pages = settingsPages.filter { "${it.title} ${Languages.englishName(it.name)} ${it.keywords}".contains(query, true) }
    val rows by remember(activity.store) { derivedStateOf { shortcutRows(activity.store) } }
    val commands = rows.filter { "${it.title} ${it.englishName} ${it.detail} ${it.alias}".contains(query, true) }.take(80)
    Column(Modifier.fillMaxSize().padding(28.dp)) {
        SettingsHeading(tr(R.string.settings_search_settings), tr(R.string.settings_jump_to_a_page_or_configure_a_command))
        LazyColumn {
            items(pages, key = { "page:${it.id}" }) { page ->
                ListItem(headlineContent = { Text(page.title) }, supportingContent = { Text(tr(R.string.settings_settings_page)) }, modifier = Modifier.clickable(role = Role.Button) { activity.selectPage(page.id); selected() })
            }
            items(commands, key = { "command:${it.id}" }) { command ->
                ListItem(headlineContent = { Text(command.title) }, supportingContent = { Text(tr(R.string.settings_command_shortcuts_and_alias)) }, modifier = Modifier.clickable(role = Role.Button) { activity.configure(command.id); selected() })
            }
            if (pages.isEmpty() && commands.isEmpty()) item {
                val message = if (activity.store.extensions.inventoryReady) tr(R.string.settings_no_matching_settings_or_commands)
                    else tr(R.string.loading_installed_extensions)
                Text(message, color = PaletteTheme.secondary, fontSize = 13.sp)
            }
        }
    }
}
@Composable
private fun SettingsAbout(activity: SettingsActivity) {
    SettingsScrollPane(tr(R.string.settings_about), tr(R.string.settings_droidcast_native_android_command_palette)) {
        SettingsCard {
            Text("${BuildConfig.VERSION_NAME} · build ${BuildConfig.VERSION_CODE}", fontWeight = FontWeight.Medium, fontSize = 16.sp)
            Text(tr(R.string.settings_an_unofficial_android_adaptation_of_tinycast), fontSize = 12.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 12.dp))
            Text(tr(R.string.settings_agpl_3_0_or_later_tinycast_2026_abue_ammar, DICTIONARY_CREDIT), fontSize = 12.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 12.dp))
            TextButton(onClick = { activity.command(Command("web", "Source", "", payload = "https://github.com/moikdev/droidcast")) }) { Text(tr(R.string.settings_source_and_notices)) }
        }
        SettingsCard { Text(tr(R.string.settings_compatibility_remains_partial), fontSize = 14.sp, fontWeight = FontWeight.Medium); Text(tr(R.string.settings_android_equivalents_extension_apis_and), fontSize = 12.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 10.dp)) }
    }
}
