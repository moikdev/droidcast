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

private const val TITLE = "Search app actions"

@Composable
internal fun MenuSearchScreen(openAccessibility: () -> Unit, close: () -> Unit) {
    val activity = LocalActivity.current ?: return
    // Leaving this screen in any way drops what was read. Rotation is not leaving.
    DisposableEffect(activity) { onDispose { if (!activity.isChangingConfigurations) MenuSearch.forget() } }
    val state = MenuSearch.state
    when {
        MenuSearch.service == null -> Explanation(KeyboardServiceConsent.read(activity, MenuSearchService::class.java) == KeyboardConsent.APPROVED, openAccessibility, close)
        state is MenuSearchState.Ready -> ActionList(state, { MenuSearch.activate(activity, it) }, close)
        state is MenuSearchState.Working -> Shell(TITLE, "Reading the app behind Droidcast…", close) {}
        else -> Shell(TITLE, "Finds buttons and controls in the app directly behind Droidcast.", close) {
            (state as? MenuSearchState.Message)?.let {
                Column(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
                    Text(it.title, fontSize = 16.sp, lineHeight = 22.sp, modifier = Modifier.testTag("menu-search-message"))
                    Text(it.text, fontSize = 13.sp, lineHeight = 20.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 6.dp, bottom = 16.dp).testTag("menu-search-reason"))
                }
            }
            Button(onClick = { MenuSearch.read(activity) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("menu-search-read")) {
                Text(if (state is MenuSearchState.Message) "Read the app again" else "Show its actions")
            }
            TextButton(onClick = openAccessibility, modifier = Modifier.heightIn(min = 48.dp)) { Text("Turn this off in Android settings", color = PaletteTheme.secondary) }
        }
    }
}

@Composable
private fun Explanation(approved: Boolean, openAccessibility: () -> Unit, close: () -> Unit) {
    Shell(TITLE, if (approved) "Android has not started this service. Turn it off and on again." else "This is off. Droidcast can’t read other apps.", close, footer = {
        Button(onClick = openAccessibility, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("menu-search-enable")) { Text("Open accessibility settings") }
    }) {
        listOf(
            "Find a button, switch or other control in the app behind Droidcast by name, and press it from here.",
            "To do this, Android must let Droidcast read that app’s screen. It uses its own accessibility service, “Droidcast app actions”. The keyboard shortcuts service is separate and still can’t read the screen.",
            "The screen is read only when you run this command, and again when you choose an action. Password fields and text fields are skipped. Droidcast presses only what you choose.",
            "What was read is kept in memory until you close the list, for 2 minutes at most. It is not saved, logged, backed up or sent.",
            "Lock screen and Power menu use the same service. They only ask Android to do that one thing and read nothing.",
            "Pasting into apps uses this service too. It has its own switch in Droidcast settings and stays off until you turn it on.",
            "In Android settings, choose “Droidcast app actions” and turn it on. You can turn it off there at any time. If the switch is blocked, open App info for Droidcast, choose the menu at the top, then “Allow restricted settings”."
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
            IconButton(onClick = close, modifier = Modifier.size(48.dp).semantics { contentDescription = "Back to commands" }.testTag("inline-back")) { Glyph("back", PaletteTheme.ink, 24) }
            BasicTextField(query, { if (it.text != query.text) selected = 0; query = it }, singleLine = true, cursorBrush = SolidColor(PaletteTheme.accent),
                modifier = Modifier.weight(1f).heightIn(min = 48.dp).focusRequester(focus).onFocusChanged { searching = it.isFocused }.semantics { contentDescription = "Search actions in ${ready.app}" }.testTag("menu-search-field"),
                textStyle = TextStyle(color = PaletteTheme.ink, fontSize = 20.sp, lineHeight = 26.sp),
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Go, showKeyboardOnFocus = !wide), keyboardActions = KeyboardActions(onGo = { submit() }),
                decorationBox = { field ->
                    Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) {
                        if (query.text.isEmpty()) Text("Search ${ready.app}", color = PaletteTheme.secondary, fontSize = 20.sp, lineHeight = 26.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        field()
                    }
                })
            SearchClearButton(query.text.isNotEmpty(), ready, "menu-search-clear", { true }) { query = TextFieldValue(""); selected = 0 }
        }
        HorizontalDivider(color = PaletteTheme.separator)
        LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("menu-search-list"), list, PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
            itemsIndexed(rows) { index, action -> ActionRow(action, index == selected) { activate(action) } }
            item {
                val note = listOfNotNull("No matching actions in ${ready.app}.".takeIf { rows.isEmpty() }, MenuSearch.PARTLY_READ.takeIf { ready.truncated }).joinToString(" ")
                if (note.isNotEmpty()) Text(note, fontSize = 13.sp, lineHeight = 18.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(8.dp).testTag("menu-search-note"))
            }
        }
        rows.getOrNull(selected)?.let { action ->
            PaletteFooter { PaletteActionCapsule(action.kind.verb, { activate(action) }, {}, "menu-search-run", "", compact = !wide, showActions = false, description = "${action.kind.verb}: ${action.title}") }
        }
    }
}

@Composable
private fun ActionRow(action: MenuAction, active: Boolean, activate: () -> Unit) {
    val note = listOfNotNull(action.checked?.let { if (it) "On" else "Off" }, when (action.kind) {
        MenuActionKind.TAP -> null
        MenuActionKind.HOLD -> "Touch and hold"
        MenuActionKind.CUSTOM -> "App action"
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
