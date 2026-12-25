package dev.tinycast.android

import android.text.format.DateUtils
import android.view.KeyEvent
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.onPreInterceptKeyBeforeSoftKeyboard
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

private fun answers(count: Int) = if (count == 1) "1 saved answer" else "$count saved answers"

@Composable
internal fun CalculatorHistoryScreen(store: PaletteStore, copy: (String) -> Unit, close: () -> Unit) {
    val history = store.calculatorHistory
    var page by rememberSaveable { mutableStateOf("list") }
    fun list() { page = "list" }
    when (page) {
        "clear" -> {
            val pinned = history.entries.count { it.pinned }
            Shell("Clear history?", if (pinned == 0) "This deletes ${answers(history.entries.size)}." else "This deletes ${answers(history.entries.size)}, including $pinned pinned.",
                ::list, backLabel = "Back") {
                Text("You can’t undo this.", color = PaletteTheme.secondary, fontSize = 13.sp, lineHeight = 20.sp)
                Choices(::list, "Clear all", "calc-history-confirm-clear", destructive = true) { history.clear(); list() }
            }
        }
        "off" -> Shell("Turn off history?", "Answers you copy or use will no longer be saved.", ::list, backLabel = "Back") {
            Text(if (history.entries.isEmpty()) "You have no saved answers. You can turn history on again at any time."
                else "${answers(history.entries.size).replaceFirstChar { it.uppercase() }} will stay here until you delete ${if (history.entries.size == 1) "it" else "them"}. You can turn history on again at any time.",
                color = PaletteTheme.secondary, fontSize = 13.sp, lineHeight = 20.sp)
            Choices(::list, "Turn off", "calc-history-confirm-off") { history.turnOn(false); list() }
        }
        else -> HistoryList(store, copy, close) { page = it }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Choices(cancel: () -> Unit, label: String, tag: String, destructive: Boolean = false, confirm: () -> Unit) {
    FlowRow(Modifier.fillMaxWidth().padding(top = 20.dp), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)) {
        TextButton(cancel, Modifier.heightIn(min = 48.dp)) { Text(tr(R.string.cancel)) }
        Button(confirm, Modifier.heightIn(min = 48.dp).testTag(tag),
            colors = if (destructive) ButtonDefaults.buttonColors(containerColor = PaletteTheme.destructive) else ButtonDefaults.buttonColors()) { Text(label) }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalComposeUiApi::class)
@Composable
private fun HistoryList(store: PaletteStore, copy: (String) -> Unit, close: () -> Unit, show: (String) -> Unit) {
    val history = store.calculatorHistory
    val results = history.results
    val index = history.selected.coerceIn(0, results.lastIndex.coerceAtLeast(0))
    val selected = results.getOrNull(index)
    val focus = remember { FocusRequester() }
    val list = rememberLazyListState()
    val view = LocalView.current
    val keyboard = LocalSoftwareKeyboardController.current
    val menus = LocalPaletteMenus.current
    var menu by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var input by remember { mutableStateOf(TextFieldValue(history.query, TextRange(history.query.length))) }
    fun type(value: TextFieldValue) { input = value; if (value.text != history.query) { history.search(value.text); status = "" } }
    fun back() { if (history.query.isNotEmpty()) type(TextFieldValue("")) else close() }

    // Keys can arrive before the next frame, so each action reads the selection when it runs.
    fun put(text: String, done: String) { copy(text); store.message = null; status = done }
    fun copyAnswer() { history.current()?.let { put(it.copy, "Copied ${it.copy}") } }
    fun copyCalculation() { history.current()?.let { put(it.calculation, "Copied ${it.calculation}") } }
    fun useAgain() { history.current()?.let { store.filter("All"); store.search(it.question); close() } }
    fun pin() { history.current()?.let {
        status = if (!history.togglePin(it)) "Unpin an answer first. Droidcast keeps up to ${CalculationRules.MAX_PINNED} pinned." else if (it.pinned) "Unpinned ${it.asked}" else "Pinned ${it.asked}"
    } }
    fun delete() { history.current()?.let { history.delete(it); status = "Deleted ${it.asked}" } }

    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val imeVisible = WindowInsets.isImeVisible
    var keyboardRequested by remember { mutableStateOf(false) }
    LaunchedEffect(keyboardRequested, windowFocused, searching, imeVisible) {
        if (!keyboardRequested && windowFocused && searching) {
            // The command search can leave its keyboard open. The list matters more here, so the
            // keyboard stays closed until someone taps the field or the keyboard button.
            withFrameNanos { }
            keyboard?.hide()
            ViewCompat.getWindowInsetsController(view)?.hide(WindowInsetsCompat.Type.ime())
        }
    }
    // The field asks for the keyboard again when Actions closes, so a keyboard closed with Back stays closed.
    fun openActions() { keyboardRequested = keyboardRequested && view.showsKeyboard(); menu = true }
    val notice = if (history.enabled) 0 else 1
    val height by remember { derivedStateOf { list.layoutInfo.viewportSize.height } }
    val viewport = remember { PaletteScrollHistory() }
    fun visible(): Boolean {
        val layout = list.layoutInfo
        val row = layout.visibleItemsInfo.firstOrNull { it.index == index + notice }
        return row != null && row.offset >= layout.viewportStartOffset && row.offset + row.size <= layout.viewportEndOffset
    }
    suspend fun reveal() { if (selected != null && !visible()) list.scrollToItem(if (index == 0) 0 else index + notice) }
    LaunchedEffect(index, selected?.key, history.query) { reveal() }
    // Closing the keyboard makes room and must not undo the reader's own scrolling.
    LaunchedEffect(height) { if (viewport.viewportMeasured(height, visible())) reveal() }
    LaunchedEffect(list.isScrollInProgress) { if (!list.isScrollInProgress) viewport.viewportMeasured(height, visible(), scrolling = true) }

    PaletteFrame(::back, Modifier.onPreInterceptKeyBeforeSoftKeyboard {
        input.takesEscapeFromKeyboard(it.nativeKeyEvent, view).also { taken -> if (taken) { menus.claimPress(it.nativeKeyEvent); back() } }
    }.onPreviewKeyEvent { key ->
        val event = key.nativeKeyEvent
        val control = (event.isCtrlPressed xor event.isMetaPressed) && !event.isAltPressed
        val ctrl = control && !event.isShiftPressed
        val plain = !event.isCtrlPressed && !event.isMetaPressed && !event.isAltPressed && !event.isShiftPressed
        val first = event.repeatCount == 0
        // Holding a key must not repeat its action here or on the next screen.
        fun once(action: () -> Unit): Boolean { menus.claimPress(event); if (first) action(); return true }
        when {
            event.action != KeyEvent.ACTION_DOWN || menus.current != null -> false
            event.keyCode == KeyEvent.KEYCODE_ESCAPE -> once(::back)
            ctrl && event.keyCode == KeyEvent.KEYCODE_L -> { focus.requestFocus(); true }
            ctrl && event.keyCode == KeyEvent.KEYCODE_K -> once { openActions() }
            ctrl && event.keyCode == KeyEvent.KEYCODE_D -> once(::pin)
            !searching || input.isConverting(view) -> false
            plain && event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN -> { history.selected = (history.selected + 1).coerceIn(0, history.results.lastIndex.coerceAtLeast(0)); true }
            plain && event.keyCode == KeyEvent.KEYCODE_DPAD_UP -> { history.selected = (history.selected - 1).coerceAtLeast(0); true }
            event.keyCode in setOf(KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_DPAD_CENTER) -> when {
                plain -> once(::copyAnswer)
                ctrl -> once(::useAgain)
                control -> once(::copyCalculation)
                else -> false
            }
            else -> false
        }
    }, tag = "calc-history") {
        // The frame composes this content after measuring, so the field does not exist any earlier.
        LaunchedEffect(Unit) { focus.requestFocus() }
        val wide = LocalPaletteWide.current
        val reflow = !wide || LocalDensity.current.fontScale > 1.3f
        Row(Modifier.fillMaxWidth().heightIn(min = PaletteTheme.header).paletteHeaderSurface().padding(end = 8.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(close, Modifier.size(48.dp).semantics { contentDescription = "Back to commands" }.testTag("inline-back")) { Glyph("back", PaletteTheme.ink, 24) }
            Spacer(Modifier.width(2.dp))
            BasicTextField(input, ::type, Modifier.weight(1f).heightIn(min = 48.dp).paletteFocusBookmark(focus).onFocusChanged { searching = it.isFocused }
                .pointerInput(Unit) { awaitEachGesture { awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial); keyboardRequested = true } }
                .onSearchFieldClick { if (menus.current == null) { keyboardRequested = true; focus.requestFocus(); keyboard?.show() } }
                .semantics { contentDescription = "Search calculator history" }.testTag("calc-history-search"),
                textStyle = TextStyle(color = PaletteTheme.ink, fontSize = 20.sp, lineHeight = 26.sp), singleLine = true, cursorBrush = SolidColor(PaletteTheme.accent),
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search, showKeyboardOnFocus = keyboardRequested), keyboardActions = KeyboardActions(onSearch = { keyboardRequested = false; keyboard?.hide() }),
                decorationBox = { inner -> Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) {
                    if (input.text.isEmpty()) Text("Search history…", color = PaletteTheme.secondary, fontSize = 20.sp, lineHeight = 26.sp, maxLines = 1, overflow = TextOverflow.Ellipsis); inner()
                } })
            SearchClearButton(input.text.isNotEmpty(), store, "calc-history-search-clear", { true }) { type(TextFieldValue("")) }
            if (wide) SearchKeyboardButton(imeVisible, store to windowFocused, "calc-history-keyboard", focus, searching, current = { menus.current == null }) { keyboardRequested = it }
        }
        HorizontalDivider(color = PaletteTheme.separator)
        if (results.isEmpty()) Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            val (message, hint) = when {
                history.entries.isNotEmpty() -> "No matching answers" to "Search looks at questions and answers."
                history.enabled -> "No saved answers yet" to "Answers you copy or use from the calculator appear here."
                else -> "Calculator history is off" to "Answers you copy or use are not saved."
            }
            Text(message, fontSize = 14.sp, textAlign = TextAlign.Center, modifier = Modifier.testTag("calc-history-empty").semantics { liveRegion = LiveRegionMode.Polite })
            Text(hint, fontSize = 12.sp, textAlign = TextAlign.Center, lineHeight = 18.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 6.dp))
            if (!history.enabled && history.entries.isEmpty()) TurnOn(history)
        } else LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("calc-history-list"), list, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
            if (!history.enabled) item(key = "notice") {
                Row(Modifier.fillMaxWidth().padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("History is off. New answers are not saved.", color = PaletteTheme.secondary, fontSize = 12.sp, lineHeight = 18.sp, modifier = Modifier.weight(1f).testTag("calc-history-off"))
                    TurnOn(history)
                }
            }
            itemsIndexed(results, key = { _, item -> item.key }) { i, item ->
                if (i == 0 && item.pinned) Heading("Pinned")
                else if (!item.pinned && (i == 0 || results[i - 1].pinned)) Heading("Recent")
                AnswerRow(item, i, i == index, reflow, { history.selected = i; copyAnswer() }) { history.selected = i; openActions() }
            }
        }
        HorizontalDivider(color = PaletteTheme.separator)
        val text = status.ifEmpty { if (wide && history.entries.isNotEmpty()) answers(history.entries.size) else "" }
        PaletteFooter(metadata = { modifier ->
            // The live region must exist before a copy, or TalkBack stays silent about it.
            Text(text, modifier.then(if (text.isEmpty()) Modifier.height(1.dp) else Modifier).semantics { liveRegion = LiveRegionMode.Polite }.testTag("calc-history-status"),
                color = PaletteTheme.secondary, fontSize = 12.sp, lineHeight = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }) {
            Box {
                PaletteActionCapsule("Copy answer", ::copyAnswer, { openActions() }, "calc-history-copy", "calc-history-actions", compact = !wide, enabled = selected != null, actionsEnabled = true)
                val on = selected != null
                val enter = KeyEvent.KEYCODE_ENTER
                PaletteChoiceMenu(menu, { menu = false }, listOf(
                    PaletteChoice("calc-copy-answer", "Copy answer", enabled = on, shortcut = listOf("↵"), icon = "clipboard") { copyAnswer() },
                    PaletteChoice("calc-copy-calculation", "Copy question and answer", enabled = on, shortcut = listOf("Ctrl", "Shift", "↵"), icon = "clipboard", chord = KeyChord(enter, ShortcutRules.CTRL or ShortcutRules.SHIFT)) { copyCalculation() },
                    PaletteChoice("calc-use-again", "Use again", enabled = on, shortcut = listOf("Ctrl", "↵"), icon = "calculator", chord = KeyChord(enter, ShortcutRules.CTRL)) { useAgain() },
                    PaletteChoice("calc-pin", if (selected?.pinned == true) "Unpin" else "Pin", enabled = on, shortcut = listOf("Ctrl", "D"), icon = "pin", separator = true, chord = KeyChord(KeyEvent.KEYCODE_D, ShortcutRules.CTRL)) { pin() },
                    PaletteChoice("calc-delete", "Delete", enabled = on, icon = "trash") { delete() },
                    PaletteChoice("calc-clear", "Clear all…", enabled = history.entries.isNotEmpty(), icon = "trash", separator = true) { show("clear") },
                    if (history.enabled) PaletteChoice("calc-turn-off", "Turn off history…", icon = "settings") { show("off") }
                    else PaletteChoice("calc-turn-on", "Turn on history", icon = "settings") { history.turnOn(true) }
                ), title = selected?.asked ?: "Calculator history", returnFocus = focus, searchable = true)
            }
        }
    }
}

@Composable
private fun TurnOn(history: CalculatorHistory) =
    TextButton({ history.turnOn(true) }, Modifier.heightIn(min = 48.dp).testTag("calc-history-turn-on")) { Text("Turn on") }

@Composable
private fun Heading(text: String) = Text(text, color = PaletteTheme.secondary, fontSize = 12.sp, fontWeight = FontWeight.Medium,
    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp).semantics { heading() })

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AnswerRow(item: SavedCalculation, position: Int, active: Boolean, reflow: Boolean, run: () -> Unit, actions: () -> Unit) {
    val date = DateUtils.formatDateTime(LocalContext.current, item.savedAt,
        DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH)
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    @Composable fun Saved(modifier: Modifier) = Text(date, modifier, color = PaletteTheme.secondary, fontSize = 12.sp, lineHeight = 17.sp)
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(PaletteTheme.rowRadius))
        .background(if (active) PaletteTheme.selection else if (hovered) PaletteTheme.hover else Color.Transparent)
        .hoverable(interaction).combinedClickable(onClick = run, onClickLabel = "Copy answer", onLongClick = actions, onLongClickLabel = "Open actions", role = Role.Button)
        .padding(horizontal = 8.dp, vertical = 8.dp)
        .semantics(mergeDescendants = true) { selected = active; contentDescription = "${item.asked}. Answer ${item.answer}. Saved $date" + if (item.pinned) ". Pinned" else "" }
        .testTag("calc-history-$position"), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(item.asked, color = PaletteTheme.secondary, fontSize = 12.sp, lineHeight = 17.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(item.answer, color = PaletteTheme.ink, fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium, maxLines = 6, overflow = TextOverflow.Ellipsis)
            if (reflow) Saved(Modifier)
        }
        if (!reflow) Saved(Modifier.padding(start = 12.dp))
    }
}
