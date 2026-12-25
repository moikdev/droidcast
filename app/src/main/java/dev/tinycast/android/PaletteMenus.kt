@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dev.tinycast.android

import android.os.Build
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.view.ViewTreeObserver
import android.view.KeyEvent
import androidx.annotation.StringRes
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.*
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.onPreInterceptKeyBeforeSoftKeyboard
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.unit.*
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext

internal data class PaletteChoice(val id: String, val label: String, val checked: Boolean = false,
                                  val enabled: Boolean = true, val tag: String = id,
                                  val shortcut: List<String> = emptyList(), val icon: String? = null,
                                  val separator: Boolean = false, val chord: KeyChord? = null,
                                  val labelLines: Int = 3, val activateBeforeDismiss: Boolean = false,
                                  val isCurrent: () -> Boolean = { true }, val iconContent: (@Composable () -> Unit)? = null,
                                  val activate: () -> Unit)

/** One menu owned by this activity's existing palette surface, never a new window. */
internal class PaletteMenus(private val view: View? = null) {
    class Request(val owner: Any, val choices: State<List<PaletteChoice>>, val anchor: State<Rect?>,
                  val title: State<String?>, val dismiss: State<() -> Unit>, val returnFocus: State<FocusRequester?>, val searchable: Boolean, val list: MenuList = MenuList.ACTIONS,
                  /** A query, and the choices a slower search found for it. */ val found: State<Pair<String, List<String>>>? = null)
    var current by mutableStateOf<Request?>(null); private set
    var activation by mutableStateOf<Any?>(null); private set
    var surface by mutableStateOf<Rect?>(null)
    var header by mutableStateOf<Rect?>(null); private set
    var footer by mutableStateOf<Rect?>(null); private set
    var headerHeight by mutableIntStateOf(0); private set
    var footerHeight by mutableIntStateOf(0); private set
    private var headerOwner: Any? = null
    private var footerOwner: Any? = null
    fun chrome(owner: Any, isHeader: Boolean, bounds: Rect?, height: Int) {
        if (isHeader) { headerOwner=owner;header=bounds;headerHeight=height }
        else { footerOwner=owner;footer=bounds;footerHeight=height }
    }
    fun forgetChrome(owner: Any, isHeader: Boolean) {
        if (isHeader && headerOwner === owner) { header=null;headerHeight=0;headerOwner=null }
        if (!isHeader && footerOwner === owner) { footer=null;footerHeight=0;footerOwner=null }
    }
    var selectedId by mutableStateOf<String?>(null); private set
    var query by mutableStateOf(TextFieldValue("")); private set
    private fun converting() = view?.let { query.isConverting(it) } ?: (query.composition != null)
    fun choices(): List<PaletteChoice> {
        val words=query.text.trim().split(Regex("""\s+""")).filter { it.isNotEmpty() }
        val all=current?.choices?.value.orEmpty()
        val named=all.filter { choice -> words.all { choice.label.contains(it,true) } }
        val found=current?.found?.value?.takeIf { words.isNotEmpty() && it.first==query.text.trim() && it.second.isNotEmpty() }?.second ?: return named
        val shown=named.mapTo(HashSet()) { it.id }; val byId=all.associateBy { it.id }
        return named + found.filter { it !in shown }.mapNotNull(byId::get)
    }
    fun searching() = current?.found?.let { it.value.first!=query.text.trim() } == true
    fun search(value: TextFieldValue) {
        val changed=value.text!=query.text; query=value
        if(changed) selectedId=choices().firstOrNull { it.enabled }?.id
    }
    val surfaceFocus = FocusRequester()
    var activeFocus: FocusRequester? = null
    var restoreTarget: FocusRequester? = null
    private var restoreOwner: Any? = null
    fun focusChanged(requester: FocusRequester, focused: Boolean) {
        if(focused) activeFocus = requester else if(activeFocus === requester) activeFocus = null
    }
    fun forgetFocus(requester: FocusRequester) {
        if(activeFocus === requester) activeFocus = null
        if(restoreTarget === requester) restoreTarget = null
    }
    fun forgetOwner(owner: Any) {
        remove(owner)
        if(restoreOwner === owner) restoreOwner = null
    }
    private val presses = mutableMapOf<Pair<Int, Int>, Long>()
    private var prefix = ""
    private var prefixTime = 0L
    fun open(request: Request) {
        restoreTarget = request.returnFocus.value ?: activeFocus
        restoreOwner = request.owner
        activation = Any()
        current = request; prefix = ""; query=TextFieldValue("")
        selectedId = request.choices.value.firstOrNull { it.enabled && it.checked }?.id
            ?: request.choices.value.firstOrNull { it.enabled }?.id
    }
    fun remove(owner: Any) { if (current?.owner === owner) { current = null; activation = null } }
    fun dismiss() { val old = current; current = null; activation = null; old?.dismiss?.value?.invoke() }
    fun choose(id: String) {
        val request = current ?: return
        val choice = request.choices.value.firstOrNull { it.id == id && it.enabled } ?: return
        choose(request, activation, choice)
    }
    fun choose(request: Request, opening: Any?, expected: PaletteChoice) {
        if (current !== request || opening == null || activation !== opening) return
        val currentChoice = request.choices.value.firstOrNull { it.id == expected.id && it.enabled } ?: return
        if (currentChoice.label != expected.label) return
        if (!expected.isCurrent() || !currentChoice.isCurrent()) return
        // Invoke the captured choice: its own live-target guard must assess the
        // item the user saw, rather than adopting a replacement's callback.
        if (expected.activateBeforeDismiss) {
            current = null; activation = null
            try { expected.activate() } finally { request.dismiss.value.invoke() }
        } else {
            dismiss(); expected.activate()
        }
    }
    fun activateSelected(request: Request, opening: Any? = activation) {
        if (current !== request || opening == null || activation !== opening || converting()) return
        val enabled = choices().filter { it.enabled }
        (enabled.firstOrNull { it.id == selectedId } ?: enabled.firstOrNull())?.let { choose(request, opening, it) }
    }
    fun normalizeSelection() {
        val choices = choices()
        if(choices.none { it.id == selectedId && it.enabled }) selectedId = choices.firstOrNull { it.enabled }?.id
    }
    // A handled key can stay down while a sibling menu or editor gains focus.
    // The host sees subsequent events before the IME in either subtree.
    fun claimPress(event: KeyEvent) { presses[event.deviceId to event.keyCode] = event.downTime }
    fun clearPresses() = presses.clear()
    fun index(): Int = choices().indexOfFirst { it.id == selectedId }.coerceAtLeast(0)
    fun key(event: KeyEvent, stage: String = "direct"): Boolean {
        PaletteBackTrace.key(stage, "before", event, current != null)
        val handled = handleKey(event)
        PaletteBackTrace.key(stage, "after", event, current != null, handled)
        return handled
    }
    private fun handleKey(event: KeyEvent): Boolean {
        // System Back also reaches the activity's Back dispatcher. Dismissing
        // here on DOWN lets that same press act on the caller again on UP.
        // Leave the complete sequence to the dispatcher on every API level.
        if (event.keyCode == KeyEvent.KEYCODE_BACK) return false
        val id = event.deviceId to event.keyCode
        if (presses[id] == event.downTime) {
            if (event.action == KeyEvent.ACTION_UP) presses.remove(id)
            return true
        }
        val request = current ?: return false
        val chord = event.asChord().let { if(it.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) it.copy(keyCode=KeyEvent.KEYCODE_ENTER) else it }
        // A disabled accelerator still owns its chord. Falling through to Enter
        // would activate a different selected row (for example Copy Answer).
        val shortcut=request.choices.value.firstOrNull { it.chord!=null && it.chord==chord }
        if(shortcut!=null && event.action==KeyEvent.ACTION_DOWN && !converting()) {
            claimPress(event)
            if(shortcut.enabled && event.repeatCount==0) choose(shortcut.id)
            return true
        }
        if(request.searchable) {
            val navigation=event.keyCode in setOf(KeyEvent.KEYCODE_DPAD_UP,KeyEvent.KEYCODE_DPAD_DOWN,KeyEvent.KEYCODE_TAB,
                KeyEvent.KEYCODE_ENTER,KeyEvent.KEYCODE_NUMPAD_ENTER,KeyEvent.KEYCODE_DPAD_CENTER,KeyEvent.KEYCODE_ESCAPE)
            val toggle=(event.isCtrlPressed xor event.isMetaPressed) && !event.isAltPressed && !event.isShiftPressed && event.keyCode==KeyEvent.KEYCODE_K
            if(!navigation && !toggle) return false
            if(event.keyCode != KeyEvent.KEYCODE_ESCAPE && converting()) return false
            if(toggle && event.action==KeyEvent.ACTION_DOWN) { claimPress(event); if(event.repeatCount==0) dismiss(); return true }
        }
        if (event.action != KeyEvent.ACTION_DOWN) return !request.searchable
        claimPress(event)
        if (event.repeatCount > 0) return true
        val enabled = choices().filter { it.enabled }
        val index = enabled.indexOfFirst { it.id == selectedId }.coerceAtLeast(0)
        when (event.keyCode) {
            KeyEvent.KEYCODE_ESCAPE -> dismiss()
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_DPAD_CENTER -> activateSelected(request)
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_TAB -> if (enabled.isNotEmpty()) {
                val delta = if (event.keyCode == KeyEvent.KEYCODE_TAB && event.isShiftPressed) -1 else 1
                selectedId = enabled[Math.floorMod(index + delta, enabled.size)].id
            }
            KeyEvent.KEYCODE_DPAD_UP -> if (enabled.isNotEmpty()) selectedId = enabled[Math.floorMod(index - 1, enabled.size)].id
            KeyEvent.KEYCODE_MOVE_HOME -> selectedId = enabled.firstOrNull()?.id
            KeyEvent.KEYCODE_MOVE_END -> selectedId = enabled.lastOrNull()?.id
            else -> if (!event.isCtrlPressed && !event.isMetaPressed && !event.isAltPressed && event.unicodeChar > 31) {
                prefix = if (event.eventTime - prefixTime > 1000) "" else prefix
                prefix += event.unicodeChar.toChar(); prefixTime = event.eventTime
                enabled.firstOrNull { it.label.startsWith(prefix, ignoreCase = true) }?.let { selectedId = it.id }
            }
        }
        return true
    }
}

internal val LocalPaletteMenus = staticCompositionLocalOf<PaletteMenus> { error("Palette menu host is missing") }

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
internal fun PaletteMenuHost(store: PaletteStore, modifier: Modifier = Modifier, openChanged: (Boolean) -> Unit = {}, contextEpoch: Any? = null, feedback: Boolean = false, content: @Composable () -> Unit) {
    val ownerView = LocalView.current
    val menus = remember { PaletteMenus(ownerView) }
    val snackbar = remember { SnackbarHostState() }
    val message = if(feedback) store.message else null
    LaunchedEffect(message) {
        message?.let {
            snackbar.showSnackbar(it, duration=SnackbarDuration.Short)
            if(store.message == it) store.message = null
        }
    }
    val changed by rememberUpdatedState(openChanged)
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    var restore by remember { mutableStateOf(false) }
    DisposableEffect(store, menus) {
        store.attachPaletteMenuHost(menus)
        onDispose {
            if(store.paletteMenuChanged(menus, false, ownerView.hasWindowFocus())) changed(false)
            store.detachPaletteMenuHost(menus); menus.clearPresses()
        }
    }
    SideEffect {
        val open = menus.current != null
        if(store.paletteMenuChanged(menus, open, ownerView.hasWindowFocus())) changed(open)
    }
    LaunchedEffect(contextEpoch) { menus.dismiss() }
    LaunchedEffect(windowFocused) { if (!windowFocused) { menus.clearPresses(); menus.dismiss() } }
    LaunchedEffect(menus.current?.owner, windowFocused) {
        if (menus.current != null) restore = true
        else if (restore && windowFocused) {
            withFrameNanos { }
            if(menus.activeFocus == null) {
                val target = menus.restoreTarget
                if(target != null) runCatching { target.requestFocus() }
                if(menus.activeFocus == null) runCatching { menus.surfaceFocus.requestFocus() }
            }
            menus.restoreTarget = null
            restore = false
        }
    }
    CompositionLocalProvider(LocalPaletteMenus provides menus) {
        Box(Modifier.backKeyGoesBack().then(modifier).fillMaxSize().onPreInterceptKeyBeforeSoftKeyboard { menus.key(it.nativeKeyEvent, "pre-ime") }
            .onPreviewKeyEvent { menus.key(it.nativeKeyEvent, "preview") }) {
            content()
            // Routes can register callbacks after this host first composes.
            // Re-register on each opening, above every callback that existed then.
            key(menus.activation) {
                val keyboardBack = rememberKeyboardBack()
                BackHandler(enabled = menus.current != null) {
                    PaletteBackTrace.handler("menu-dispatcher-before", menus.current != null,
                        if (store.dialog == "emoji") store.emoji.query.length else store.query.length)
                    // The platform can deliver Back to the activity while the IME
                    // is still visible after focus transfers between two editors.
                    if (menus.current?.searchable == true && keyboardBack.take()) {
                        PaletteBackTrace.handler("menu-hide-ime", true, null)
                    } else {
                        menus.dismiss()
                    }
                    PaletteBackTrace.handler("menu-dispatcher-after", menus.current != null,
                        if (store.dialog == "emoji") store.emoji.query.length else store.query.length)
                }
            }
            if(feedback) menus.surface?.let { bounds -> PaletteFeedback(bounds, menus, snackbar) }
            menus.current?.let { request -> PaletteMenuOverlay(menus, request) }
        }
    }
}

/**
 * Compose uses a Back key that nothing handled to move the focus one container out, and Android then never sees it.
 * With the focus inside a form the first Back did nothing. Android 15 and older send Back as a key.
 */
@Composable
private fun Modifier.backKeyGoesBack(): Modifier {
    val dispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher ?: return this
    val pressed = remember { longArrayOf(-1) }
    return onKeyEvent {
        val event = it.nativeKeyEvent
        if (event.keyCode != KeyEvent.KEYCODE_BACK) return@onKeyEvent false
        if (event.action == KeyEvent.ACTION_DOWN) { if (event.repeatCount == 0) pressed[0] = event.downTime }
        else if (event.action == KeyEvent.ACTION_UP) {
            val mine = pressed[0] == event.downTime
            pressed[0] = -1
            if (!mine) return@onKeyEvent false
            if (!event.isCanceled) dispatcher.onBackPressed()
        }
        true
    }
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
internal fun Modifier.paletteMenuSurface(focus: Boolean = true): Modifier {
    val menus = LocalPaletteMenus.current
    val placed = onGloballyPositioned { menus.surface = it.boundsInRoot() }
    return if (focus) placed.focusRequester(menus.surfaceFocus).focusGroup() else placed
}

@Composable
internal fun Modifier.paletteHeaderSurface(): Modifier = paletteChromeSurface(true)

@Composable
internal fun Modifier.paletteFooterSurface(): Modifier = paletteChromeSurface(false)

@Composable
private fun Modifier.paletteChromeSurface(isHeader: Boolean): Modifier {
    val menus=LocalPaletteMenus.current
    val owner=remember { Any() }
    DisposableEffect(menus,owner,isHeader) { onDispose { menus.forgetChrome(owner,isHeader) } }
    return onGloballyPositioned { menus.chrome(owner,isHeader,it.boundsInRoot(),it.size.height) }
}

@Composable
internal fun Modifier.paletteFocusBookmark(requester: FocusRequester = remember { FocusRequester() }): Modifier {
    val menus = LocalPaletteMenus.current
    DisposableEffect(requester) { onDispose { menus.forgetFocus(requester) } }
    return focusRequester(requester).onFocusChanged { menus.focusChanged(requester, it.isFocused) }
}

/** What a menu holds, for the words of its search field. */
internal enum class MenuList(@StringRes val search: Int, @StringRes val empty: Int) {
    ACTIONS(R.string.launcher_search_for_actions, R.string.launcher_no_matching_actions), MODELS(R.string.launcher_search_for_models, R.string.launcher_no_matching_models),
    CHOICES(R.string.launcher_search_for_choices, R.string.launcher_no_matching_choices), LANGUAGES(R.string.launcher_search_for_languages, R.string.launcher_no_matching_languages),
    NOTES(R.string.launcher_search_for_notes, R.string.launcher_no_matching_notes), APPS(R.string.launcher_search_for_apps, R.string.launcher_no_matching_apps),
    QUICKLINKS(R.string.launcher_search_for_quicklinks, R.string.launcher_no_matching_quicklinks), OPTIONS(R.string.launcher_search_for_options, R.string.launcher_no_matching_options),
    ICONS(R.string.itemfiles_search_for_icons, R.string.itemfiles_no_matching_icons)
}

/** More choices than this are slow to scroll through, so their menu gets a search field. */
internal const val LONG_CHOICE_LIST = 10

@Composable
internal fun PaletteChoiceMenu(expanded: Boolean, onDismissRequest: () -> Unit, choices: List<PaletteChoice>, title: String? = null, returnFocus: FocusRequester? = null, searchable: Boolean = false, list: MenuList = MenuList.ACTIONS,
                               /** Finds more choices by something other than their label. */ search: (suspend (String) -> List<String>)? = null) {
    val menus = LocalPaletteMenus.current
    val found = remember { mutableStateOf("" to emptyList<String>()) }
    if (expanded && search != null) LaunchedEffect(menus) {
        found.value = "" to emptyList()
        snapshotFlow { menus.query.text.trim() }.collectLatest { query ->
            // Tinycast waits as long before it reads every note.
            if (query.isNotEmpty()) kotlinx.coroutines.delay(120)
            found.value = query to withContext(Dispatchers.Default) { search(query) }
        }
    }
    val owner = remember { Any() }
    val occurrences = mutableMapOf<String, Int>()
    val unique = choices.map { choice ->
        val number = occurrences.getOrDefault(choice.id, 0); occurrences[choice.id] = number + 1
        if(number == 0) choice else choice.copy(id = choice.id + "#duplicate-" + number)
    }
    val options = rememberUpdatedState(unique)
    val dismiss = rememberUpdatedState(onDismissRequest)
    val heading = rememberUpdatedState(title)
    val returnTarget = rememberUpdatedState(returnFocus)
    DisposableEffect(owner) { onDispose { menus.forgetOwner(owner) } }
    val anchor = remember { mutableStateOf<Rect?>(null) }
    // Measure the actual anchor Box while leaving its layout unchanged.
    Box(Modifier.size(0.dp).onGloballyPositioned { anchor.value = it.parentLayoutCoordinates?.boundsInRoot() ?: it.boundsInRoot() })
    DisposableEffect(expanded, menus, searchable) {
        if (expanded) menus.open(PaletteMenus.Request(owner, options, anchor, heading, dismiss, returnTarget, searchable, list, found.takeIf { search != null }))
        onDispose { menus.remove(owner) }
    }
}

/**
 * Back belongs to a visible keyboard first. A route opened while the keyboard is up registers its
 * callback above the platform's, so it has to give that press back.
 *
 * Android accepts a request to hide a keyboard without saying whether it will: in split screen the visible
 * keyboard can belong to the other app. So one press asks, and if the keyboard is still there the next one leaves.
 */
internal class KeyboardBack(val visible: () -> Boolean, private val hide: () -> Boolean) {
    var asked by mutableStateOf(false); private set
    /** True when this press was spent on hiding the keyboard. */
    fun take(): Boolean {
        if (!visible()) { asked = false; return false }
        if (asked) return false
        asked = hide()
        return asked
    }
    fun keyboardHidden() { asked = false }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun rememberKeyboardBack(): KeyboardBack {
    val view = LocalView.current
    val back = remember(view) { KeyboardBack({ view.hasWindowFocus() && view.rootImeVisible() == true }) {
        view.context.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(view.windowToken, 0)
    } }
    val visible = imeVisible(view)
    LaunchedEffect(back, visible) { if (!visible) back.keyboardHidden() }
    // Compose reports the keyboard only when it has finished moving. Tapping a field before that brings it
    // straight back, so watch the window itself for the moment it starts to go.
    LaunchedEffect(back, back.asked) {
        if (back.asked) repeat(100) {
            if (!back.visible()) { back.keyboardHidden(); return@LaunchedEffect }
            delay(20)
        }
    }
    return back
}

private fun View.rootImeVisible(): Boolean? =
    ViewCompat.getRootWindowInsets(this)?.isVisible(WindowInsetsCompat.Type.ime())

@Composable
private fun actionMenuImeVisible(view: View, searchable: Boolean): Boolean =
    if (searchable) imeVisible(view) else WindowInsets.isImeVisible

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun imeVisible(view: View): Boolean {
    val composeVisible = WindowInsets.isImeVisible
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) return composeVisible

    // Pre-R can resize the window after Back without delivering fresh Compose IME insets.
    var visible by remember(view) { mutableStateOf(view.rootImeVisible()) }
    DisposableEffect(view) {
        val observer = view.viewTreeObserver
        val listener = ViewTreeObserver.OnGlobalLayoutListener { visible = view.rootImeVisible() }
        observer.addOnGlobalLayoutListener(listener)
        visible = view.rootImeVisible()
        onDispose { if (observer.isAlive) observer.removeOnGlobalLayoutListener(listener) }
    }
    return visible ?: composeVisible
}

@Composable
private fun PaletteMenuOverlay(menus: PaletteMenus, request: PaletteMenus.Request) {
    val surface = menus.surface ?: return
    val choices = menus.choices()
    SideEffect { menus.normalizeSelection() }
    val focus = remember(request.owner) { FocusRequester() }
    val scroll = rememberLazyListState()
    val density = LocalDensity.current
    val wide=(surface.width/density.density).dp >= 600.dp.ofWindow()
    val showHints=wide && density.fontScale <= 1.3f
    val compact = with(density) { surface.height < 180.dp.toPx() }
    val padding = if(compact) 2.dp else 6.dp
    val heading = request.title.value
    // Compact-width action search presents as a sheet docked to the palette's
    // bottom edge, directly above the keyboard, instead of a wedged popover.
    val sheet = request.searchable && !wide
    // Large text and short palettes keep the body's height for actions: the
    // sheet header then scrolls with the list and drops the handle/subtitle.
    val roomy = density.fontScale <= 1.3f && !compact
    val scrollingHeader = sheet && !roomy
    val headingItems = if(scrollingHeader || (heading != null && !sheet)) 1 else 0
    val sheetHeader: @Composable () -> Unit = {
        Row(Modifier.fillMaxWidth().heightIn(min=48.dp).padding(start=12.dp),verticalAlignment=Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(heading ?: tr(R.string.actions),color=PaletteTheme.ink,fontSize=15.sp,lineHeight=20.sp,fontWeight=androidx.compose.ui.text.font.FontWeight.SemiBold,
                    maxLines=if(roomy) 2 else 3,overflow=TextOverflow.Ellipsis,modifier=Modifier.testTag("inline-menu-heading"))
                if(roomy && heading != null && heading != tr(R.string.actions) && request.list == MenuList.ACTIONS) Text(tr(R.string.actions),color=PaletteTheme.secondary,fontSize=12.sp,lineHeight=16.sp,maxLines=1)
            }
            IconButton(onClick={ menus.dismiss() },modifier=Modifier.size(48.dp).semantics { contentDescription=if(request.list == MenuList.ACTIONS) tr(R.string.launcher_close_actions) else tr(R.string.launcher_close_menu) }.testTag("inline-menu-close")) {
                Glyph("close",PaletteTheme.secondary,20)
            }
        }
    }
    var bodyHeight by remember { mutableIntStateOf(0) }
    val view = LocalView.current
    val imeVisible = actionMenuImeVisible(view, request.searchable)
    val keyboard=LocalSoftwareKeyboardController.current
    var keyboardRequested by remember(request.owner) { mutableStateOf(!wide || imeVisible) }
    LaunchedEffect(request.owner) { focus.requestFocus() }
    LaunchedEffect(request.owner,wide,keyboardRequested) {
        if(request.searchable && !keyboardRequested) {
            withFrameNanos { }; keyboard?.hide()
            androidx.core.view.ViewCompat.getWindowInsetsController(view)?.hide(androidx.core.view.WindowInsetsCompat.Type.ime())
        }
    }
    LaunchedEffect(request.owner, menus.selectedId, choices.map { it.id }, headingItems, bodyHeight) {
        if(bodyHeight > 0) {
            withFrameNanos { }
            val index = headingItems + menus.index()
            val layout = scroll.layoutInfo
            val item = layout.visibleItemsInfo.firstOrNull { it.index == index }
            if(item == null || item.offset < layout.viewportStartOffset || item.offset + item.size > layout.viewportEndOffset)
                scroll.requestScrollToItem(index)
        }
    }
    val opening = menus.activation
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.matchParentSize().then(if(sheet) Modifier.background(androidx.compose.ui.graphics.Color.Black.copy(alpha=.5f)) else Modifier)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { menus.dismiss() }.semantics { role = Role.Button; contentDescription = tr(R.string.launcher_close_menu) })
        Layout(modifier = Modifier.fillMaxSize(), content = {
            Surface(color = PaletteTheme.surface, shape = if(sheet) RoundedCornerShape(20.dp,20.dp,PaletteTheme.radius,PaletteTheme.radius) else RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, PaletteTheme.border),
                shadowElevation = 12.dp, modifier = (if(request.searchable) Modifier else Modifier.focusRequester(focus).focusable())
                    .pointerInput(Unit) { detectTapGestures {} }
                    .semantics { testTagsAsResourceId = true; paneTitle = heading ?: tr(R.string.launcher_menu) }.testTag("inline-menu")) {
                Column(Modifier.fillMaxWidth().padding(padding)) {
                    if(sheet && roomy) {
                        Box(Modifier.fillMaxWidth().height(16.dp),contentAlignment=Alignment.Center) {
                            Box(Modifier.size(36.dp,4.dp).background(PaletteTheme.border,RoundedCornerShape(2.dp)))
                        }
                        sheetHeader()
                    }
                    // The heading shares the bounded scroll area. Search and its
                    // keyboard toggle retain their touch height in a short IME viewport.
                    LazyColumn(state = scroll, modifier = Modifier.fillMaxWidth().weight(1f,fill=false)
                        .onSizeChanged { bodyHeight = it.height }.testTag("inline-menu-choices")) {
                        if(scrollingHeader) item { sheetHeader() }
                        if(!sheet) heading?.let { title -> item {
                            Text(title, color = PaletteTheme.secondary, fontSize = 11.sp, lineHeight=16.sp,
                                maxLines = 2, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.fillMaxWidth().heightIn(min=32.dp).padding(8.dp).testTag("inline-menu-heading"))
                        } }
                        if(choices.isEmpty()) item { Text(if(menus.searching()) tr(R.string.searching) else tr(request.list.empty),color=PaletteTheme.secondary,fontSize=12.sp,lineHeight=18.sp,
                            modifier=Modifier.fillMaxWidth().padding(horizontal=10.dp,vertical=4.dp).testTag("inline-menu-empty")) }
                        items(choices, key = { it.id }) { choice ->
                            if(choice.separator && menus.query.text.isBlank()) HorizontalDivider(color=PaletteTheme.separator,modifier=Modifier.padding(vertical=5.dp))
                            Row(Modifier.fillMaxWidth().heightIn(min=if(sheet) 52.dp else 48.dp).background(if (choice.id == menus.selectedId) PaletteTheme.selection else androidx.compose.ui.graphics.Color.Transparent, RoundedCornerShape(8.dp))
                                .focusProperties { canFocus = false }.clickable(enabled = choice.enabled,role=Role.Button) { menus.choose(request, opening, choice) }
                                .semantics { selected = choice.id == menus.selectedId; contentDescription=choice.label+
                                    if(choice.shortcut.isEmpty())"" else ". " + tr(R.string.launcher_shortcut, choice.shortcut.joinToString(" ") { if(it=="↵") "Enter" else it }); if (choice.checked) stateDescription = tr(R.string.launcher_checked); if (!choice.enabled) disabled() }
                                .testTag(choice.tag).padding(horizontal = 10.dp,vertical=8.dp), verticalAlignment = Alignment.CenterVertically) {
                                choice.icon?.let { choice.iconContent?.invoke() ?: Glyph(it,PaletteTheme.secondary,if(sheet) 20 else 17); Spacer(Modifier.width(if(sheet) 14.dp else 10.dp)) }
                                Text(choice.label, fontSize = if(sheet) 16.sp else 13.sp, lineHeight=if(sheet) 22.sp else 18.sp, maxLines = choice.labelLines.coerceAtLeast(1), overflow = TextOverflow.Ellipsis, color = if (choice.enabled) PaletteTheme.ink else PaletteTheme.tertiary, modifier = Modifier.weight(1f))
                                if(showHints && choice.shortcut.isNotEmpty()) { Spacer(Modifier.width(8.dp)); choice.shortcut.forEach { KeyCap(it); Spacer(Modifier.width(2.dp)) } }
                                if (choice.checked) Text("✓", fontSize = 12.sp, color = PaletteTheme.secondary)
                            }
                        }
                    }
                    if(request.searchable) {
                        HorizontalDivider(color=PaletteTheme.separator)
                        Row(Modifier.fillMaxWidth().heightIn(min=48.dp).padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically) {
                        BasicTextField(menus.query,menus::search,singleLine=true,
                            textStyle=TextStyle(color=PaletteTheme.ink,fontSize=if(sheet) 15.sp else 13.sp,lineHeight=if(sheet) 20.sp else 18.sp),cursorBrush=SolidColor(PaletteTheme.accent),
                            keyboardOptions=KeyboardOptions(autoCorrectEnabled=false,imeAction=ImeAction.Search,showKeyboardOnFocus=keyboardRequested),
                            keyboardActions=KeyboardActions(onSearch={ menus.activateSelected(request, opening) }),
                            modifier=Modifier.weight(1f).heightIn(min=48.dp).focusRequester(focus).testTag("inline-menu-search"),
                            decorationBox={ inner -> Box(Modifier.fillMaxWidth().heightIn(min=48.dp),contentAlignment=Alignment.CenterStart) {
                                if(menus.query.text.isEmpty()) Text(tr(request.list.search),color=PaletteTheme.secondary,fontSize=if(sheet) 15.sp else 13.sp,maxLines=1,overflow=TextOverflow.Ellipsis); inner()
                            } })
                        IconButton(onClick={
                            val currentlyVisible = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R)
                                view.rootImeVisible() ?: imeVisible else imeVisible
                            keyboardRequested = !currentlyVisible
                            focus.requestFocus()
                            if(keyboardRequested) keyboard?.show()
                            else {
                                keyboard?.hide()
                                androidx.core.view.ViewCompat.getWindowInsetsController(view)?.hide(androidx.core.view.WindowInsetsCompat.Type.ime())
                            }
                        }, modifier=Modifier.size(48.dp).semantics {
                            contentDescription=when(request.list) {
                                MenuList.ACTIONS -> if(imeVisible) tr(R.string.launcher_hide_action_search_keyboard) else tr(R.string.launcher_show_action_search_keyboard)
                                else -> if(imeVisible) tr(R.string.launcher_hide_on_screen_keyboard) else tr(R.string.launcher_show_on_screen_keyboard)
                            }
                        }.testTag("inline-menu-keyboard")) {
                            Glyph(if(imeVisible) "keyboard-hide" else "keyboard",PaletteTheme.secondary,20)
                        }
                        }
                    }
                }
            }
        }) { measurables, constraints ->
            if(sheet) {
                // Dock across the palette's full width on its bottom edge. The
                // body scrolls once the sheet reaches the palette's full height.
                val left = surface.left.roundToInt()
                val width = (surface.right.roundToInt() - left).coerceAtLeast(1)
                val top = surface.top.roundToInt()
                val bottom = surface.bottom.roundToInt().coerceAtLeast(top + 1)
                val child = measurables.single().measure(Constraints(minWidth=width,maxWidth=width,maxHeight=bottom-top))
                return@Layout layout(constraints.maxWidth, constraints.maxHeight) { child.place(left, bottom - child.height) }
            }
            val margin = (if(compact) 2.dp else 8.dp).roundToPx()
            val left = surface.left.roundToInt() + margin
            val right = (surface.right.roundToInt() - margin).coerceAtLeast(left + 1)
            val headerBottom=(menus.header?.bottom ?: (surface.top+PaletteTheme.header.toPx())).coerceIn(surface.top,surface.bottom)
            val footerTop=(menus.footer?.top ?: (surface.bottom-PaletteTheme.footer.toPx())).coerceIn(surface.top,surface.bottom)
            val searchHeight=if(request.searchable)maxOf(48.dp.toPx(),18.sp.toPx())+1.dp.toPx() else 0f
            val choiceHeight=maxOf(48.dp.toPx(),18.sp.toPx()*3+16.dp.toPx())
            val minimumMenuHeight=padding.toPx()*2+searchHeight+choiceHeight
            // The anchored gap must accommodate the scaled menu chrome and
            // one complete wrapped action. Otherwise use the palette bounds.
            val contentFits=footerTop-headerBottom >= minimumMenuHeight
            val top=(if(contentFits) headerBottom else surface.top+margin).roundToInt()
            val bottom=(if(contentFits) footerTop else surface.bottom-margin).roundToInt().coerceAtLeast(top+1)
            val width = minOf(320.dp.roundToPx(), right - left)
            // Measure real wrapped content. Fixed row estimates clip large-font
            // titles; the bounded lazy body scrolls when the menu is taller.
            val child = measurables.single().measure(Constraints(minWidth=width,maxWidth=width,maxHeight=bottom-top))
            val height=child.height
            val anchor = request.anchor.value ?: surface
            val x = (anchor.right.roundToInt() - width).coerceIn(left, right - width)
            val below = anchor.center.y < surface.center.y
            val y = if(request.searchable) bottom-height else (if (below) anchor.bottom.roundToInt() else anchor.top.roundToInt() - height).coerceIn(top, bottom - height)
            layout(constraints.maxWidth, constraints.maxHeight) { child.place(x, y) }
        }
    }
}

/** A message covers a row or a button for a few seconds, so a tap puts it away. Screen readers get "Dismiss" from its host. */
@Composable
internal fun TapToCloseMessage(message: SnackbarData) =
    // Its margin is not part of it: a tap there belongs to whatever is below.
    Snackbar(Modifier.padding(12.dp).pointerInput(message) { detectTapGestures { message.dismiss() } }.testTag("message")) { Text(message.visuals.message) }

@Composable
private fun FeedbackViewport(state: SnackbarHostState, scroll: ScrollState) {
    var overflow by remember(state.currentSnackbarData) { mutableStateOf(false) }
    val usingScroll=overflow
    Box(Modifier.testTag("palette-feedback")) {
        // A scroll modifier can intercept taps in Snackbar's transparent outer
        // padding even when gestures are disabled. Attach it only when the
        // natural message height requires scrolling; keep one SnackbarHost so
        // measuring/reflow never restarts its display lifetime.
        Layout(modifier=Modifier.testTag("palette-feedback-scroll").clipToBounds(),content={
            SnackbarHost(state,modifier=if(usingScroll)Modifier.verticalScroll(scroll) else Modifier) { TapToCloseMessage(it) }
        }) { children, constraints ->
            val child=children.single().measure(if(usingScroll)constraints else constraints.copy(maxHeight=Constraints.Infinity))
            val height=child.height.coerceIn(constraints.minHeight,constraints.maxHeight)
            val needsScroll=if(usingScroll)scroll.maxValue>0 else child.height>height
            if(overflow!=needsScroll)overflow=needsScroll
            layout(child.width,height) { child.place(0,0) }
        }
        if(usingScroll && scroll.maxValue>0) Canvas(Modifier.matchParentSize().padding(end=2.dp,top=4.dp,bottom=4.dp)) {
            val thumb=(size.height*size.height/(size.height+scroll.maxValue)).coerceIn(minOf(12.dp.toPx(),size.height),size.height)
            val width=3.dp.toPx()
            drawRoundRect(PaletteTheme.secondary,Offset(size.width-width,(size.height-thumb)*scroll.value/scroll.maxValue),
                Size(width,thumb),CornerRadius(width/2))
        }
    }
}

@Composable
private fun PaletteFeedback(surface: Rect, menus: PaletteMenus, state: SnackbarHostState) {
    val scroll=key(state.currentSnackbarData) { rememberScrollState() }
    Layout(modifier = Modifier.fillMaxSize(), content = { FeedbackViewport(state,scroll) }) { children, constraints ->
        val margin = 12.dp.roundToPx()
        val surfaceWidth=surface.width.roundToInt().coerceAtLeast(1)
        val surfaceHeight=surface.height.roundToInt().coerceAtLeast(1)
        val horizontalInset=minOf(margin,(surfaceWidth-1)/2)
        val verticalInset=minOf(margin,(surfaceHeight-1)/2)
        val width=surfaceWidth-2*horizontalInset
        val top=surface.top.roundToInt()+verticalInset
        val bottom=top+surfaceHeight-2*verticalInset
        // Measure against the palette before choosing the chrome gap. A
        // scrolled-off header/footer has non-null but clipped/empty bounds;
        // using that gap as a measurement constraint can crush feedback to 1px.
        val child = children.single().measure(Constraints(maxWidth=width,maxHeight=bottom-top))
        // Footerless forms still place their controls near the lower edge.
        // Retain the legacy chrome reservation when no measured owner exists;
        // a non-null empty offscreen bound still selects the full-palette fallback.
        val headerBottom=(menus.header?.bottom ?: surface.top+PaletteTheme.header.toPx()).roundToInt().coerceIn(top,bottom)
        val footerTop=(menus.footer?.top ?: surface.bottom-PaletteTheme.footer.toPx()).roundToInt().coerceIn(top,bottom)
        val preferredBottom=footerTop-margin
        val x = (surface.center.x-child.width/2f).roundToInt()
        val y=if(preferredBottom-headerBottom>=child.height)preferredBottom-child.height else bottom-child.height
        layout(constraints.maxWidth,constraints.maxHeight) { child.place(x,y) }
    }
}
