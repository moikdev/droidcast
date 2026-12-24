package dev.tinycast.android

import android.view.KeyEvent
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val TITLE get() = tr(R.string.commands_search_app_actions)

@Composable
internal fun MenuSearchScreen(openAccessibility: () -> Unit, close: () -> Unit) {
    val activity = LocalActivity.current ?: return
    // Leaving this screen in any way drops what was read. Rotation is not leaving.
    DisposableEffect(activity) { onDispose { if (!activity.isChangingConfigurations) MenuSearch.forget() } }
    val state = MenuSearch.state
    when {
        MenuSearch.service == null -> Explanation(KeyboardServiceConsent.read(activity, MenuSearchService::class.java) == KeyboardConsent.APPROVED, openAccessibility, close)
        state is MenuSearchState.Ready -> ActionList(state, { MenuSearch.activate(activity, it) }, close)
        state is MenuSearchState.Working -> Shell(TITLE, tr(R.string.mcp_reading_the_app_behind_droidcast), close) {}
        else -> Shell(TITLE, tr(R.string.mcp_finds_buttons_and_controls_in_the_app), close) {
            (state as? MenuSearchState.Message)?.let {
                Column(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
                    Text(it.title, fontSize = 16.sp, lineHeight = 22.sp, modifier = Modifier.testTag("menu-search-message"))
                    Text(it.text, fontSize = 13.sp, lineHeight = 20.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 6.dp, bottom = 16.dp).testTag("menu-search-reason"))
                }
            }
            Button(onClick = { MenuSearch.read(activity) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("menu-search-read")) {
                Text(if (state is MenuSearchState.Message) tr(R.string.mcp_read_the_app_again) else tr(R.string.mcp_show_its_actions))
            }
            TextButton(onClick = openAccessibility, modifier = Modifier.heightIn(min = 48.dp)) { Text(tr(R.string.mcp_turn_this_off_in_android_settings), color = PaletteTheme.secondary) }
        }
    }
}

@Composable
private fun Explanation(approved: Boolean, openAccessibility: () -> Unit, close: () -> Unit) {
    Shell(TITLE, if (approved) tr(R.string.mcp_android_has_not_started_this_service_turn_it) else tr(R.string.mcp_this_is_off_droidcast_cant_read_other_apps), close, footer = {
        Button(onClick = openAccessibility, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("menu-search-enable")) { Text(tr(R.string.open_accessibility_settings)) }
    }) {
        listOf(
            tr(R.string.mcp_find_a_button_switch_or_other_control_in_the),
            tr(R.string.mcp_to_do_this_android_must_let_droidcast_read),
            tr(R.string.mcp_the_screen_is_read_only_when_you_run_this),
            tr(R.string.mcp_what_was_read_is_kept_in_memory_until_you),
            tr(R.string.mcp_lock_screen_and_power_menu_use_the_same),
            tr(R.string.mcp_pasting_into_apps_uses_this_service_too_it),
            tr(R.string.mcp_in_android_settings_choose_droidcast_app)
        ).forEach { Text(it, fontSize = 13.sp, lineHeight = 20.sp, modifier = Modifier.padding(bottom = 12.dp)) }
    }
}

@Composable
private fun ActionList(ready: MenuSearchState.Ready, activate: (MenuAction) -> Unit, close: () -> Unit) {
    var query by remember(ready) { mutableStateOf(TextFieldValue("")) }
    var selected by remember(ready) { mutableIntStateOf(0) }
    val rows = remember(ready, query.text) { MenuReader.search(ready.actions, query.text) }
    val list = rememberLazyListState()
    val focus = remember { FocusRequester() }
    var searching by remember { mutableStateOf(false) }
    LaunchedEffect(ready) { withFrameNanos { runCatching { focus.requestFocus() } } }
    LaunchedEffect(rows, selected) {
        val layout = list.layoutInfo
        val row = layout.visibleItemsInfo.firstOrNull { it.index == selected }
        if (row == null || row.offset < layout.viewportStartOffset || row.offset + row.size > layout.viewportEndOffset) list.scrollToItem(selected.coerceAtMost(rows.size))
    }
    val view = LocalView.current
    fun submit() { if (!query.isConverting(view)) rows.getOrNull(selected)?.let(activate) }
    PaletteFrame(close, Modifier.onPreviewKeyEvent { event ->
        val key = event.nativeKeyEvent
        if (key.action != KeyEvent.ACTION_DOWN) false else when (key.keyCode) {
            KeyEvent.KEYCODE_ESCAPE -> { if (query.text.isEmpty()) close() else { query = TextFieldValue(""); selected = 0 }; true }
            KeyEvent.KEYCODE_DPAD_DOWN -> { selected = (selected + 1).coerceAtMost(rows.lastIndex.coerceAtLeast(0)); true }
            KeyEvent.KEYCODE_DPAD_UP -> { selected = (selected - 1).coerceAtLeast(0); true }
            // On Back or Clear, Enter belongs to that button. It must not press something in the other app.
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> if (searching) { if (key.repeatCount == 0) submit(); true } else false
            else -> false
        }
    }) {
        val wide = LocalPaletteWide.current
        Row(Modifier.fillMaxWidth().heightIn(min = PaletteTheme.header).paletteHeaderSurface().padding(end = 8.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = close, modifier = Modifier.size(48.dp).semantics { contentDescription = tr(R.string.back_to_commands) }.testTag("inline-back")) { Glyph("back", PaletteTheme.ink, 24) }
            BasicTextField(query, { if (it.text != query.text) selected = 0; query = it }, singleLine = true, cursorBrush = SolidColor(PaletteTheme.accent),
                modifier = Modifier.weight(1f).heightIn(min = 48.dp).focusRequester(focus).onFocusChanged { searching = it.isFocused }.semantics { contentDescription = tr(R.string.mcp_search_actions_in, ready.app) }.testTag("menu-search-field"),
                textStyle = TextStyle(color = PaletteTheme.ink, fontSize = 20.sp, lineHeight = 26.sp),
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Go, showKeyboardOnFocus = !wide), keyboardActions = KeyboardActions(onGo = { submit() }),
                decorationBox = { field ->
                    Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) {
                        if (query.text.isEmpty()) Text(tr(R.string.mcp_search, ready.app), color = PaletteTheme.secondary, fontSize = 20.sp, lineHeight = 26.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        field()
                    }
                })
            SearchClearButton(query.text.isNotEmpty(), ready, "menu-search-clear", { true }) { query = TextFieldValue(""); selected = 0 }
        }
        HorizontalDivider(color = PaletteTheme.separator)
        LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("menu-search-list"), list, PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
            itemsIndexed(rows) { index, action -> ActionRow(action, index == selected) { activate(action) } }
            item {
                val note = when {
                    rows.isEmpty() && ready.truncated -> tr(R.string.mcp_no_matching_actions_partly_read, ready.app)
                    rows.isEmpty() -> tr(R.string.mcp_no_matching_actions_in, ready.app)
                    ready.truncated -> tr(R.string.mcp_this_screen_is_large_so_only_part_of_it_was)
                    else -> null
                }
                if (note != null) Text(note, fontSize = 13.sp, lineHeight = 18.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(8.dp).testTag("menu-search-note"))
            }
        }
        rows.getOrNull(selected)?.let { action ->
            PaletteFooter { PaletteActionCapsule(action.kind.verb, { activate(action) }, {}, "menu-search-run", "", compact = !wide, showActions = false, description = "${action.kind.verb}: ${action.title}") }
        }
    }
}

@Composable
private fun ActionRow(action: MenuAction, active: Boolean, activate: () -> Unit) {
    val note = listOfNotNull(action.checked?.let { if (it) tr(R.string.on) else tr(R.string.off) }, when (action.kind) {
        MenuActionKind.TAP -> null
        MenuActionKind.HOLD -> tr(R.string.mcp_touch_and_hold)
        MenuActionKind.CUSTOM -> tr(R.string.mcp_app_action)
    }).joinToString(" · ")
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(PaletteTheme.rowRadius)).background(if (active) PaletteTheme.selection else Color.Transparent)
        .clickable(role = Role.Button, onClick = activate).semantics { selected = active }.testTag("menu-action").padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f)) {
            Text(action.title, fontSize = 14.sp, lineHeight = 20.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (action.detail.isNotEmpty()) Text(action.detail, fontSize = 11.sp, lineHeight = 16.sp, color = PaletteTheme.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (note.isNotEmpty()) Text(note, fontSize = 11.sp, lineHeight = 16.sp, color = PaletteTheme.secondary, modifier = Modifier.widthIn(max = 120.dp))
    }
}
