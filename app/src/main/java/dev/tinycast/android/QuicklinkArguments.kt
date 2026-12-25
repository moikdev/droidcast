package dev.tinycast.android

import android.content.res.Configuration
import android.view.KeyEvent
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Where a quicklink's fields fit. Read from the configuration, so an opening keyboard never moves them. */
internal enum class ArgumentPlacement {
    HEADER, BELOW, NONE;

    companion object {
        fun of(configuration: Configuration) = of(configuration.screenWidthDp, configuration.screenHeightDp, configuration.fontScale, InterfaceSize.current)
        /** A larger interface leaves less room, as a smaller screen does. */
        fun of(width: Int, height: Int, fontScale: Float, size: InterfaceSize = InterfaceSize.STANDARD) = when {
            width / size.scale >= 700 && fontScale <= 1.3f -> HEADER
            height / size.scale >= 600 -> BELOW
            else -> NONE
        }
    }
}

/**
 * The fields beside the launcher's search. On a wide screen the selected quicklink always shows them. Elsewhere they
 * appear below the search once the quicklink is run, so the list does not jump while typing.
 *
 * The focus rules follow Tinycast's inline row arguments (AGPL-3.0-or-later, Copyright (C) 2026 Abue Ammar).
 */
internal class QuicklinkArguments {
    enum class Step { OPEN, ASK, FILL }

    private data class Place(val query: String, val category: String, val selected: Int)
    private class Asked(val id: String, val place: Place, val defaultApp: Boolean)

    private var asked by mutableStateOf<Asked?>(null)
    private val values = mutableStateMapOf<Pair<String, String>, TextFieldValue>()
    private val left = mutableStateMapOf<Pair<String, String>, Unit>()
    private val requesters = HashMap<Pair<String, String>, FocusRequester>()
    var focused by mutableStateOf<String?>(null)
    var wanted by mutableStateOf<String?>(null)
    var choosing by mutableStateOf<String?>(null)

    private fun place(store: PaletteStore) = Place(store.query, store.category, store.selected)
    private fun askedNow(store: PaletteStore) = asked?.takeIf { it.place == place(store) }

    fun value(id: String, name: String) = values[id to name] ?: TextFieldValue("")
    fun set(id: String, name: String, value: TextFieldValue) { values[id to name] = value }
    /** A choice may be empty text, which is an answer and not an empty field. */
    fun choose(id: String, name: String, option: String) = set(id, name, TextFieldValue(option))
    fun clear(id: String, name: String) { values -= id to name }
    fun answered(id: String, field: TemplateEngine.Argument) =
        if (field.options.isEmpty()) value(id, field.name).text.isNotEmpty()
        // The quicklink can be edited after a choice was made, so the choice has to be offered still.
        else values[id to field.name]?.text.let { it != null && (it in field.options || it == field.default) }
    fun requester(id: String, name: String) = requesters.getOrPut(id to name) { FocusRequester() }
    fun leave(id: String, name: String) { left[id to name] = Unit }
    /** A field says it is missing only after it was visited and left empty. */
    fun missing(id: String, field: TemplateEngine.Argument) = field.required && !answered(id, field) &&
        (id to field.name) in left && focused != field.name && choosing != field.name

    fun clear() { asked = null; values.clear(); left.clear(); requesters.clear(); focused = null; wanted = null; choosing = null }

    /** The launcher moved its selection because a row above it came or went. The fields stay with their quicklink. */
    fun follow(from: Int, to: Int) { asked = asked?.let { if (it.place.selected == from) Asked(it.id, it.place.copy(selected = to), it.defaultApp) else it } }

    /** The quicklink whose fields are on screen, or null. */
    fun shown(store: PaletteStore, selected: Command?, placement: ArgumentPlacement): SavedItem? {
        if (placement == ArgumentPlacement.NONE) return null
        val id = askedNow(store)?.id
            ?: selected?.takeIf { placement == ArgumentPlacement.HEADER && it.kind == Kind.LINK && it.argument == null }?.id ?: return null
        return store.links.firstOrNull { it.id == id && '{' in it.body }
    }

    /** Decides what running [session]'s quicklink does next, and moves to the first field that still needs a value. */
    fun next(store: PaletteStore, session: SnippetSession, placement: ArgumentPlacement): Step {
        val id = session.item.id
        val fields = session.arguments
        val inline = placement != ArgumentPlacement.NONE && fields.isNotEmpty() && !session.readsSelection
        if (inline && shown(store, store.results().getOrNull(store.selected), placement)?.id == id) {
            if (askedNow(store)?.defaultApp == true) session.defaultApp = true
            val owed = fields.filter { it.required && !answered(id, it) }
            if (owed.isNotEmpty()) {
                owed.forEach { leave(id, it.name) }
                ask(store, session, owed.first().name)
                return Step.ASK
            }
            session.values.clear()
            fields.filter { answered(id, it) }.forEach { session.choose(it.name, value(id, it.name).text) }
            return if (session.opensNow) Step.OPEN else Step.FILL
        }
        if (!session.asksForInput) return Step.OPEN
        if (!inline) {
            // Turning the device can leave no room for the fields, and what was typed in them must not be lost.
            fields.filter { answered(id, it) && (it.options.isNotEmpty() || it.name !in session.values) }.forEach { session.choose(it.name, value(id, it.name).text) }
            return Step.FILL
        }
        val typed = fields.filter { it.options.isEmpty() && it.name in session.values }
        val owed = fields.filter { it.required && it !in typed }
        // Everything is answered, so the full screen has to explain what is wrong.
        if (typed.isNotEmpty() && owed.isEmpty()) return Step.FILL
        typed.forEach { field -> session.values.getValue(field.name).let { set(id, field.name, TextFieldValue(it, TextRange(it.length))) } }
        ask(store, session, (owed.firstOrNull() ?: fields.first()).name)
        return Step.ASK
    }

    private fun ask(store: PaletteStore, session: SnippetSession, field: String) {
        val id = session.item.id
        // A shortcut or shared text can name a quicklink that is not the selected row.
        if (askedNow(store)?.id != id && store.results().getOrNull(store.selected)?.let { QuicklinkFallbacks.linkId(it.id) } != id) {
            store.filter("Quicklinks")
            store.selected = store.results().indexOfFirst { it.id == id }.coerceAtLeast(0)
        }
        asked = Asked(id, place(store), session.defaultApp)
        wanted = field
    }
}

/** One frame's fields, shared by the header, the row below it and the key handler. */
internal class QuicklinkStrip(val state: QuicklinkArguments, val placement: ArgumentPlacement, val item: SavedItem?,
                              val fields: List<TemplateEngine.Argument>, private val search: FocusRequester, val submit: () -> Unit) {
    val focus: FocusRequester? get() = item?.let { state.focused?.let { name -> state.requester(it.id, name) } }
    /** The text of the focused field. */
    val typing: TextFieldValue? get() = item?.let { state.focused?.let { name -> state.value(it.id, name) } }

    fun move(by: Int): Boolean {
        val id = item?.id ?: return false
        val at = fields.indexOfFirst { it.name == state.focused } + by
        if (at < 0) search.requestFocus() else state.requester(id, (fields.getOrNull(at) ?: return false).name).requestFocus()
        return true
    }

    fun key(event: KeyEvent, searchFocused: Boolean, view: View): Boolean {
        val id = item?.id ?: return false
        if (event.action != KeyEvent.ACTION_DOWN || fields.isEmpty() || event.isCtrlPressed || event.isMetaPressed || event.isAltPressed) return false
        val field = fields.firstOrNull { it.name == state.focused }
        // Past the last field Tab goes on to the other controls, so the keyboard is never trapped here.
        if (event.keyCode == KeyEvent.KEYCODE_TAB) return if (field != null) move(if (event.isShiftPressed) -1 else 1)
            else searchFocused && !event.isShiftPressed && move(1)
        if (field == null) return false
        val value = state.value(id, field.name)
        val choice = field.options.isNotEmpty()
        when (event.keyCode) {
            KeyEvent.KEYCODE_ESCAPE -> search.requestFocus()
            KeyEvent.KEYCODE_DEL -> if (!state.answered(id, field)) { if (event.repeatCount == 0) move(-1) }
                else if (choice) state.clear(id, field.name) else return false
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> when {
                value.isConverting(view) -> Unit
                choice && !state.answered(id, field) -> state.choosing = field.name
                event.repeatCount == 0 -> submit()
            }
            KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_DPAD_CENTER -> if (choice) state.choosing = field.name else return false
            // The launcher moves the selection; its fields go with it.
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> { search.requestFocus(); return false }
            else -> return false
        }
        return true
    }
}

@Composable
internal fun rememberQuicklinkStrip(store: PaletteStore, selected: Command?, search: FocusRequester, run: (Command) -> Unit): QuicklinkStrip {
    val placement = ArgumentPlacement.of(LocalConfiguration.current)
    // A selected widget owns the keys and the footer, so no quicklink is about to run.
    val item = if (store.widgets.selected != null) null else store.quicklinkArguments.shown(store, selected, placement)
    val fields = remember(item?.body) { item?.let { QuicklinkTemplate.of(it.body) }?.takeUnless { it.readsSelection }?.arguments.orEmpty() }
    return QuicklinkStrip(store.quicklinkArguments, placement, item?.takeIf { fields.isNotEmpty() }, fields, search) {
        // Later results can move another row under the selection. The fields always run their own quicklink.
        if (item != null) run(Command(item.id, item.title, "", Kind.LINK))
    }
}

@Composable
internal fun QuicklinkHeaderFields(strip: QuicklinkStrip, showKeyboard: Boolean) {
    if (strip.placement == ArgumentPlacement.HEADER && strip.item != null) Row(Modifier.widthIn(max = 380.dp).testTag("quicklink-arguments")
        .horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        strip.fields.forEach { ArgumentField(strip, strip.item, it, showKeyboard, Modifier.width(fieldWidth(quicklinkFieldLabel(strip.item.body, it.name), if (it.options.isEmpty()) 140.dp else 72.dp))) }
    }
}

/** Always composed, after the search field, so its focus requests win over the ones that opening the palette makes. */
@Composable
internal fun QuicklinkFieldsBelow(strip: QuicklinkStrip, search: FocusRequester, showKeyboard: Boolean) {
    val state = strip.state
    val names = strip.fields.map { it.name }
    // Read before the old fields leave: a focused field that is removed would leave nothing focused.
    val hadFocus = remember(strip.item?.id) { Snapshot.withoutReadObservation { state.focused != null } }
    LaunchedEffect(strip.item?.id) { if (hadFocus && state.wanted == null) { state.focused = null; search.requestFocus() } }
    // Turning the device can move the fields between the header and the row below it. The typing goes along.
    val moved = remember(strip.placement) { Snapshot.withoutReadObservation { state.focused } }
    LaunchedEffect(strip.placement) { if (moved != null && strip.item != null) state.wanted = moved }
    LaunchedEffect(strip.item?.id, state.wanted) {
        val name = state.wanted ?: return@LaunchedEffect
        withFrameNanos { }
        if (strip.item != null && name in names) runCatching { state.requester(strip.item.id, name).requestFocus() }
        state.wanted = null
    }
    DisposableEffect(state) { onDispose { state.focused = null; state.choosing = null } }
    if (strip.placement != ArgumentPlacement.BELOW || strip.item == null) return
    val single = strip.fields.singleOrNull()
    val row = Modifier.fillMaxWidth().testTag("quicklink-arguments").padding(horizontal = 16.dp).padding(bottom = 4.dp)
    if (single != null) Row(row) { ArgumentField(strip, strip.item, single, showKeyboard, Modifier.weight(1f)) }
    else Row(row.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        strip.fields.forEach { ArgumentField(strip, strip.item, it, showKeyboard, Modifier.width(fieldWidth(quicklinkFieldLabel(strip.item.body, it.name), 120.dp))) }
    }
}

internal fun quicklinkFieldLabel(body: String, name: String) =
    if (name == TemplateEngine.DEFAULT_ARGUMENT && "{query" in body) tr(R.string.custom_search_terms) else argumentLabel(name)

/** An argument without a name of its own keeps the English one as its ID. */
internal fun argumentLabel(name: String) = if (name == TemplateEngine.DEFAULT_ARGUMENT) tr(R.string.custom_argument) else name

@Composable
private fun fieldWidth(label: String, least: Dp): Dp = (label.length * 7 + 34).dp.coerceIn(least, 160.dp) * LocalDensity.current.fontScale.coerceIn(1f, 1.6f)

@Composable
private fun ArgumentField(strip: QuicklinkStrip, item: SavedItem, field: TemplateEngine.Argument, showKeyboard: Boolean, modifier: Modifier) {
    val state = strip.state
    val value = state.value(item.id, field.name)
    val label = quicklinkFieldLabel(item.body, field.name)
    val focused = state.focused == field.name
    val missing = state.missing(item.id, field)
    val requester = state.requester(item.id, field.name)
    val edge = when { focused -> PaletteTheme.accent; missing -> MaterialTheme.colorScheme.error; else -> PaletteTheme.border }
    // The minimum includes the padding, so rounding never makes a field taller than the search row.
    val box = Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(vertical = 5.dp).clip(RoundedCornerShape(PaletteTheme.rowRadius))
        .background(PaletteTheme.control).border(1.dp, edge, RoundedCornerShape(PaletteTheme.rowRadius)).padding(horizontal = 10.dp, vertical = 4.dp)
    val described = when {
        field.required -> tr(R.string.custom_required_2, label)
        field.default.isNullOrEmpty() -> tr(R.string.custom_optional, label)
        else -> tr(R.string.custom_optional_uses_when_empty, label, field.default)
    }
    val shared = modifier.heightIn(min = 48.dp).paletteFocusBookmark(requester).onFocusChanged {
        if (it.isFocused) state.focused = field.name
        else if (state.focused == field.name) { state.focused = null; state.leave(item.id, field.name) }
    }
    val facts: SemanticsPropertyReceiver.() -> Unit = { contentDescription = described; if (missing) error(tr(R.string.custom_is_required, label)) }
    val style = TextStyle(color = PaletteTheme.ink, fontSize = 14.sp, lineHeight = 20.sp)
    if (field.options.isEmpty()) {
        val last = field == strip.fields.last()
        BasicTextField(value, { state.set(item.id, field.name, it) }, singleLine = true, textStyle = style, cursorBrush = SolidColor(PaletteTheme.accent),
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = if (last) ImeAction.Go else ImeAction.Next, showKeyboardOnFocus = showKeyboard),
            keyboardActions = KeyboardActions(onNext = { strip.move(1) }, onGo = { strip.submit() }),
            modifier = shared.semantics(properties = facts).testTag("quicklink-argument-${field.name}"),
            decorationBox = { inner ->
                Box(box, contentAlignment = Alignment.CenterStart) {
                    // Stays when there is text, so the field keeps its height from the first letter.
                    Text(if (value.text.isEmpty()) label else "", color = PaletteTheme.secondary, fontSize = 14.sp, lineHeight = 20.sp, maxLines = 1,
                        overflow = TextOverflow.Ellipsis, modifier = Modifier.clearAndSetSemantics { })
                    inner()
                }
            })
        return
    }
    val chosen = if (state.answered(item.id, field)) value.text.ifEmpty { tr(R.string.none) } else null
    Box(shared.focusable().focusProperties { canFocus = false }
        .clickable(role = Role.DropdownList, onClickLabel = tr(R.string.choose)) { requester.requestFocus(); state.choosing = field.name }
        .semantics { facts(); stateDescription = chosen ?: tr(R.string.custom_nothing_chosen) }.testTag("quicklink-argument-${field.name}")) {
        Row(box, verticalAlignment = Alignment.CenterVertically) {
            Text(chosen ?: label, color = if (chosen == null) PaletteTheme.secondary else PaletteTheme.ink, fontSize = 14.sp, lineHeight = 20.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).clearAndSetSemantics { })
            // Its font has taller lines, which would make a choice taller than a typed field at large text sizes.
            Text("▾", color = PaletteTheme.secondary, fontSize = 12.sp, modifier = Modifier.padding(start = 4.dp).height(20.dp)
                .wrapContentHeight(unbounded = true).clearAndSetSemantics { })
        }
        // Before Android 9 a closing menu gives focus to the first field on screen, so ask for this one again.
        PaletteChoiceMenu(state.choosing == field.name, { state.choosing = null; state.wanted = field.name }, (listOfNotNull(field.default) + field.options).distinct().map { option ->
            PaletteChoice("quicklink-option-$option", option.ifEmpty { tr(R.string.none) }, checked = chosen != null && value.text == option) { state.choose(item.id, field.name, option) }
        }, title = label, returnFocus = requester, list = MenuList.CHOICES)
    }
}
