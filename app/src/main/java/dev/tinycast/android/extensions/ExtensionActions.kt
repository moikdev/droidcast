package dev.tinycast.android.extensions

import android.view.KeyEvent
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import dev.tinycast.android.KeyChord
import androidx.annotation.StringRes
import dev.tinycast.android.LocalPaletteMenus
import dev.tinycast.android.PaletteChoice
import dev.tinycast.android.PaletteChoiceMenu
import dev.tinycast.android.PaletteTheme
import dev.tinycast.android.R
import dev.tinycast.android.ShortcutRules
import dev.tinycast.android.asChord
import dev.tinycast.android.label
import dev.tinycast.android.tr
import org.json.JSONArray
import org.json.JSONObject

private const val SUBMENU = "ActionPanel.Submenu"
internal fun isSubmenu(node: JSONObject?) = node?.optString("type") == SUBMENU

/** An action or submenu in panel order, with a divider wherever the extension started a section. */
internal data class ExtensionActionEntry(val node: JSONObject, val startsSection: Boolean)
internal fun extensionActionEntries(panel: JSONObject?): List<ExtensionActionEntry> = buildList {
    var divide = false
    fun visit(node: JSONObject) {
        when (node.optString("type")) {
            "Action", SUBMENU -> { add(ExtensionActionEntry(node, divide && isNotEmpty())); divide = false }
            "ActionPanel.Section" -> { divide = true; node.children().forEach(::visit); divide = true }
            else -> node.children().forEach(::visit)
        }
    }
    if (isSubmenu(panel)) panel?.children()?.forEach(::visit) else panel?.let(::visit)
}

internal data class ExtensionActionScope(val rootId: String, val owner: String, val nodes: List<JSONObject>, val panel: JSONObject? = null,
                                         val quickLook: ExtensionQuickLook? = null) {
    val entries by lazy { extensionActionEntries(panel) }
    /** The first entry runs on Enter; a submenu in that place opens. */
    val primary get() = entries.firstOrNull()?.node
    fun resolve(requested: JSONObject?): JSONObject? = requested?.let { wanted ->
        (nodes + panel?.nodes(SUBMENU).orEmpty()).firstOrNull {
            it.opt("id") == wanted.opt("id") && it.optString("type") == wanted.optString("type") && it.handle("onAction") == wanted.handle("onAction")
        }
    }
}

/**
 * The words on an action. One that the extension gave no title has Raycast's English title, and `android-runtime.js` adds
 * which kind of action it is, so that the launcher shows it in its own language.
 */
internal fun JSONObject.actionTitle(@StringRes otherwise: Int): String = when (props().optString("__androidDefaultTitle")) {
    "CopyToClipboard" -> tr(R.string.launcher_copy_to_clipboard)
    "Paste" -> tr(R.string.extensions_paste_in_active_app)
    "OpenInBrowser" -> tr(R.string.extensions_action_open_in_browser)
    "OpenWith" -> tr(R.string.extensions_action_open_with)
    "ShowInFinder" -> tr(R.string.extensions_show_in_finder)
    "Trash" -> tr(R.string.extensions_move_to_trash)
    "SubmitForm" -> tr(R.string.extensions_submit_form)
    "CreateSnippet" -> tr(R.string.extensions_action_create_snippet)
    "CreateQuicklink" -> tr(R.string.extensions_action_create_quicklink)
    "ToggleQuickLook" -> tr(R.string.extensions_quick_look)
    "InstallMCPServer" -> tr(R.string.extensions_install_mcp_server)
    else -> props().optString("title", tr(otherwise))
}

private val namedKeys = mapOf("return" to KeyEvent.KEYCODE_ENTER, "enter" to KeyEvent.KEYCODE_ENTER, "tab" to KeyEvent.KEYCODE_TAB,
    "space" to KeyEvent.KEYCODE_SPACE, "delete" to KeyEvent.KEYCODE_DEL, "backspace" to KeyEvent.KEYCODE_DEL, "deleteforward" to KeyEvent.KEYCODE_FORWARD_DEL,
    "arrowup" to KeyEvent.KEYCODE_DPAD_UP, "arrowdown" to KeyEvent.KEYCODE_DPAD_DOWN, "arrowleft" to KeyEvent.KEYCODE_DPAD_LEFT,
    "arrowright" to KeyEvent.KEYCODE_DPAD_RIGHT, "pageup" to KeyEvent.KEYCODE_PAGE_UP, "pagedown" to KeyEvent.KEYCODE_PAGE_DOWN,
    "home" to KeyEvent.KEYCODE_MOVE_HOME, "end" to KeyEvent.KEYCODE_MOVE_END, "." to KeyEvent.KEYCODE_PERIOD, "," to KeyEvent.KEYCODE_COMMA,
    "/" to KeyEvent.KEYCODE_SLASH, ";" to KeyEvent.KEYCODE_SEMICOLON, "'" to KeyEvent.KEYCODE_APOSTROPHE, "[" to KeyEvent.KEYCODE_LEFT_BRACKET,
    "]" to KeyEvent.KEYCODE_RIGHT_BRACKET, "\\" to KeyEvent.KEYCODE_BACKSLASH, "-" to KeyEvent.KEYCODE_MINUS, "=" to KeyEvent.KEYCODE_EQUALS,
    "`" to KeyEvent.KEYCODE_GRAVE)
// Text editing, the action menu, the search filter and query editing keep these keys.
private val editorKeys = setOf(KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_C, KeyEvent.KEYCODE_V, KeyEvent.KEYCODE_X, KeyEvent.KEYCODE_Z,
    KeyEvent.KEYCODE_K, KeyEvent.KEYCODE_P, KeyEvent.KEYCODE_L, KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_FORWARD_DEL,
    KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MOVE_HOME, KeyEvent.KEYCODE_MOVE_END)

/** Command becomes Ctrl and Option becomes Alt. Null when the keys have no safe Android equivalent. */
internal fun extensionShortcut(value: Any?): KeyChord? {
    var shortcut = value as? JSONObject ?: return null
    shortcut = listOf("Windows", "windows", "macOS").firstNotNullOfOrNull(shortcut::optJSONObject) ?: shortcut
    val names = shortcut.optJSONArray("modifiers") ?: return null
    val modifiers = (0 until names.length()).map(names::optString)
    if ("cmd" in modifiers && "ctrl" in modifiers) return null
    val mask = modifiers.fold(0) { mask, name -> mask or when (name) {
        "cmd", "ctrl" -> ShortcutRules.CTRL; "opt", "alt" -> ShortcutRules.ALT; "shift" -> ShortcutRules.SHIFT; else -> return null
    } }
    val key = shortcut.optString("key").lowercase()
    val code = namedKeys[key] ?: when (key.singleOrNull()) {
        in 'a'..'z' -> KeyEvent.KEYCODE_A + (key[0] - 'a')
        in '0'..'9' -> KeyEvent.KEYCODE_0 + (key[0] - '0')
        else -> return null
    }
    // Without Ctrl or Alt the key would be taken from typing.
    if (mask and (ShortcutRules.CTRL or ShortcutRules.ALT) == 0 || (mask == ShortcutRules.CTRL && code in editorKeys)) return null
    return KeyChord(code, mask)
}

/** The first claim on a chord wins, so one press never runs two actions. Ctrl+Enter is a form's submit, or a list's second action. */
internal fun extensionActionChords(entries: List<ExtensionActionEntry>, form: Boolean, submenu: Boolean = false): Map<KeyChord, JSONObject> = buildMap {
    for (entry in entries) extensionShortcut(entry.node.props().opt("shortcut"))?.let { if (it !in this) put(it, entry.node) }
    if (submenu) return@buildMap
    val enter = KeyChord(KeyEvent.KEYCODE_ENTER, ShortcutRules.CTRL)
    entries.getOrNull(if (form) 0 else 1)?.node?.let { if (enter !in this) put(enter, it) }
}
internal fun ExtensionActionScope.shortcutAction(event: KeyEvent, form: Boolean = false): JSONObject? {
    if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount != 0) return null
    val chord = event.asChord().let { if (it.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) it.copy(keyCode = KeyEvent.KEYCODE_ENTER) else it }
    return if (chord.modifiers == 0) null else extensionActionChords(entries, form)[chord]
}

internal class ExtensionActionMenuState {
    var open by mutableStateOf(false)
    /** Native ids of the submenus entered so far. */
    var path by mutableStateOf(emptyList<String>())
    var date by mutableStateOf<Pair<JSONObject, ExtensionActionScope>?>(null)
    /** The action that opened Quick Look, and the item it was opened for. */
    var preview by mutableStateOf<Pair<JSONObject, ExtensionActionScope>?>(null)
    fun show() { path = emptyList(); open = true }
    fun close() { open = false; path = emptyList() }
    /** Runs an already resolved entry: a submenu and a date open their own native control first. */
    fun perform(node: JSONObject, scope: ExtensionActionScope, dispatch: (String?, JSONArray) -> Unit) {
        close()
        when {
            isSubmenu(node) -> { path = listOf(node.optString("id")); open = true; dispatch(node.handle("onOpen"), JSONArray()) }
            node.props().has("pickDate") -> date = node to scope
            isQuickLook(node) -> preview = node to scope
            else -> dispatch(node.handle("onAction"), JSONArray())
        }
    }
}

/** The searchable action menu shared by every extension view. Back leaves a submenu before it leaves the menu. */
@Composable
internal fun ExtensionActionMenu(state: ExtensionActionMenuState, scope: ExtensionActionScope, title: String, images: ExtensionDetailImages,
    live: () -> ExtensionActionScope, dispatch: (String?, JSONArray) -> Unit, run: (JSONObject, ExtensionActionScope) -> Unit,
    form: Boolean = false, blocked: (JSONObject) -> Boolean = { false }, returnFocus: FocusRequester? = null) {
    val window = LocalWindowInfo.current
    // Moving between levels reopens the menu; closing still returns to the control that had focus first.
    val menus = LocalPaletteMenus.current
    var home by remember { mutableStateOf<FocusRequester?>(null) }
    val reached = mutableListOf<JSONObject>()
    for (id in state.path) reached += extensionActionEntries(reached.lastOrNull() ?: scope.panel).map { it.node }.firstOrNull { isSubmenu(it) && it.optString("id") == id } ?: break
    val submenu = reached.lastOrNull()
    val path = reached.map { it.optString("id") }
    val entries = if (submenu == null) scope.entries else extensionActionEntries(submenu)
    val chords = extensionActionChords(entries, form, submenu != null).entries.reversed().associate { (chord, node) -> node to chord } // An action's own keys are the ones to show.
    // A late update can put another item under an open menu. Its actions would then run on an item nobody chose, so the menu closes.
    val subject = scope.rootId to scope.owner
    val opened = remember(state.open) { subject }
    val open = state.open && subject == opened
    SideEffect { if (state.open && !open) state.close() }
    LaunchedEffect(state.open, path) { home = if (state.open) home ?: menus.restoreTarget else null }
    key(path) {
        PaletteChoiceMenu(open, { if (path.isNotEmpty() && window.isWindowFocused) state.path = path.dropLast(1) else state.close() },
            entries.mapIndexed { index, entry ->
                val node = entry.node; val props = node.props()
                val name = node.actionTitle(R.string.extensions_action)
                val stopped = blocked(node)
                val chord = chords[node]
                val visual = props.opt("icon")?.takeIf { it != JSONObject.NULL }
                PaletteChoice("extension-action-${node.optString("id", index.toString())}",
                    if (stopped) tr(R.string.extensions_correct_highlighted_fields, name) else if (isSubmenu(node)) "$name…" else name, enabled = !stopped,
                    tag = "extension-action-$index", shortcut = if (index == 0 && submenu == null) listOf("↵") else chord?.label()?.split(" + ").orEmpty(),
                    icon = "command", separator = entry.startsSection, chord = chord, labelLines = if (stopped) Int.MAX_VALUE else 3,
                    iconContent = visual?.let { value -> {
                        val plain = gridVisual(value)
                        val color = visualTint(value) ?: if (props.optString("style") == "destructive") extensionColor("raycast-red") else PaletteTheme.secondary
                        VisualIcon(plain, color.takeIf { plain is GridVisual.Icon || visualTint(value) != null }, images, Modifier.size(20.dp).clearAndSetSemantics { }, 20.dp, "")
                    } }) {
                    if (isSubmenu(node)) { state.path = path + node.optString("id"); state.open = true; dispatch(node.handle("onOpen"), JSONArray()) }
                    else { state.close(); run(node, scope) }
                }
            }.ifEmpty { listOf(PaletteChoice("extension-action-none", if (submenu?.props()?.optBoolean("isLoading") == true) tr(R.string.loading) else tr(R.string.extensions_no_actions_here), enabled = false) {}) },
            title = submenu?.props()?.optString("title") ?: title, returnFocus = returnFocus ?: home, searchable = true)
    }
    state.preview?.let { (node, opened) -> ExtensionQuickLookDialog(opened.quickLook, images.extensionId, extensionShortcut(node.props().opt("shortcut"))) { state.preview = null } }
    state.date?.let { (node, opened) ->
        val pick = node.props().optJSONObject("pickDate") ?: JSONObject()
        val form = remember(node) {
            val field = JSONObject().put("type", "Form.DatePicker").put("id", node.optString("id")).put("props", JSONObject(pick.toString())
                .put("id", "action").put("title", node.actionTitle(R.string.extensions_choose_date)))
            JSONObject().put("type", "Form").put("id", "action-date").put("props", JSONObject()).put("children", JSONArray().put(field))
        }
        val field = form.children().single()
        NativeFormDatePicker(field, formFieldOwner(form, field), { form }, Modifier, {}, change = { instant ->
            val now = live()
            if (now.rootId == opened.rootId && now.owner == opened.owner)
                now.resolve(node)?.let { dispatch(it.handle("onTinycastChange"), JSONArray().put(instant?.toString() ?: JSONObject.NULL)) }
            true
        }, closed = { state.date = null })
    }
}
