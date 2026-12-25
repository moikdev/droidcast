@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dev.tinycast.android

import android.graphics.Bitmap
import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.onPreInterceptKeyBeforeSoftKeyboard
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*

private val categories = listOf("All", "Pinned", "Apps", "Notes", "Quicklinks", "Clips", "Files", "Extensions", "Snippets", CustomCommands.CATEGORY)
private fun categoryLabel(category: String) = when (category) {
    "All" -> tr(R.string.launcher_all); "Pinned" -> tr(R.string.favorites); "Apps" -> tr(R.string.launcher_apps); "Notes" -> tr(R.string.notes); "Quicklinks" -> tr(R.string.quicklinks); "Clips" -> tr(R.string.launcher_clips)
    "Files" -> tr(R.string.files); "Extensions" -> tr(R.string.extensions); "Snippets" -> tr(R.string.snippets); else -> tr(R.string.custom_commands)
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun TinycastApp(store: PaletteStore, globalEnabled: Boolean, run: (Command) -> Unit, copy: (String) -> Unit,
                enableGlobal: () -> Unit, dismiss: () -> Unit, shortcut: (String, KeyChord) -> Unit) {
    MaterialTheme(colorScheme = PaletteTheme.materialColors()) {
      CompositionLocalProvider(LocalContentColor provides PaletteTheme.ink) {
       PaletteMenuHost(store, contextEpoch = store.focusEpoch, feedback = true) {
        // These survive a route being replaced, including caret and scroll position.
        val launcherSearch = remember { mutableStateOf(TextFieldValue(store.query, TextRange(store.query.length))) }
        val launcherList = rememberLazyListState()
        val launcherScrollHistory = remember(store, InterfaceSize.current) { PaletteScrollHistory() }
        val launcherKeyboard = remember { mutableStateOf(false) }
        val reviewOwner = store.textReview
        val route = store.dialog
        val extensionEpoch = store.extensions.launchEpoch
        val routeEpoch = store.focusEpoch
        fun closeRoute() {
            // Queued Back/Cancel callbacks from an older surface cannot dismiss
            // a newer incoming review or a replacement command.
            if (store.dialog != route || ((route == "snippet-fill" || route?.startsWith("custom-") == true) && store.focusEpoch != routeEpoch)) return
            if (route in setOf("extension-run", "extension-setup") && store.extensions.launchEpoch != extensionEpoch) return
            if (reviewOwner != null) {
                if (store.textReview !== reviewOwner) return
                if (store.returnTextReview(reviewOwner)) dismiss()
                return
            }
            if (store.textReview != null) return
            if (store.dialog == "snippet-fill") store.snippetSession = null
            if (store.dialog?.startsWith("custom-") == true) store.custom.close()
            if (store.dialog in setOf("note", "link", "clip", "snippet")) { store.discardEditorDraft(); store.editing = null }
            if (store.recordingTarget != null) { store.cancelShortcutRecording(); return }
            if (store.dialog?.startsWith("backup") == true) {
                if (store.backupBusy) return
                store.discardImport()
            }
            if (store.dialog == "extension-run" || store.dialog == "extension-setup") {
                store.extensions.close()
                store.dialog = store.extensionReturnTo; store.extensionReturnTo = null; store.extensionSetupFromRun = false
                store.actionCommand = null; store.focusEpoch++; return
            }
            store.dialog = null; store.actionCommand = null; store.focusEpoch++
        }
        if (commandLinkHost(store, run, dismiss)) return@PaletteMenuHost
        if (store.dialog != null && store.dialog !in setOf("emoji", "actions")) {
            // Notes save while they are typed, so an open note must not search every command again.
            val selected = store.actionCommand ?: if (store.dialog == "note") null else store.results().getOrNull(store.selected)
            PaletteDialogs(store, selected, globalEnabled, enableGlobal, run, copy, ::closeRoute)
            return@PaletteMenuHost
        }
        if (store.dialog == "emoji") {
            val emojiEpoch = store.focusEpoch
            EmojiPicker(store.emoji, emojiEpoch,
                { store.dialog == "emoji" && store.focusEpoch == emojiEpoch && store.textReview == null &&
                    !store.backupBusy && ShortcutRuntime.recordingOwner == null },
                { store.dialog = null; store.focusEpoch++ }, { copy(it); store.message = null })
            return@PaletteMenuHost
        }
        val focus = remember { FocusRequester() }
        var searchValue by launcherSearch
        // Programmatic mode changes place typing after the prefix; user edits retain their selection/composition.
        val displayedSearch = if (searchValue.text == store.query) searchValue else TextFieldValue(store.query, TextRange(store.query.length))
        SideEffect { if (searchValue != displayedSearch) searchValue = displayedSearch }
        val keyboard = LocalSoftwareKeyboardController.current
        val paletteMenus = LocalPaletteMenus.current
        val view = LocalView.current
        val windowFocused = LocalWindowInfo.current.isWindowFocused
        val searchEpoch = store.focusEpoch
        var searchFocused by remember { mutableStateOf(false) }
        var keyboardRequested by launcherKeyboard
        val list = launcherList
        val results by remember(store) {
            var shown: List<Command>? = null
            // Running a command changes its rank. A closing palette keeps the list it shows:
            // sorting it again would only hold up the screen that is opening.
            derivedStateOf { shown?.takeIf { store.closing } ?: store.results().also { shown = it } }
        }
        val resultSelected = results.getOrNull(store.selected.coerceIn(0, (results.size - 1).coerceAtLeast(0)))
        val selected = if (store.dialog in setOf("actions", "alias", "delete")) store.actionCommand ?: resultSelected else resultSelected
        val shortcutEngine = remember { ShortcutEngine() }
        val quicklinkStrip = rememberQuicklinkStrip(store, resultSelected, focus, run)
        val calculatorKeys = remember { ShortcutEngine() }
        var calculatorTypingRequest by remember { mutableStateOf<CalculatorSelection?>(null) }
        DisposableEffect(windowFocused) {
            if (!windowFocused) calculatorKeys.clear()
            onDispose { calculatorKeys.clear() }
        }
        var menu by remember { mutableStateOf(false) }
        fun close() = closeRoute()
        fun escape() {
            when { store.dialog != null -> close(); menu -> menu = false; store.query.isNotEmpty() -> store.search(""); store.category != "All" -> store.filter("All"); else -> dismiss() }
        }
        // Key events can arrive back-to-back before Compose draws another frame.
        // Resolve the logical selection at receipt time, not from the rendered row.
        fun currentSelection(): Command? {
            // Reading the derived State here observes invalidations immediately,
            // while selection-only events reuse its cached command search.
            if (store.widgets.selected != null) return null
            val current = results
            return current.getOrNull(store.selected.coerceIn(0, current.lastIndex.coerceAtLeast(0)))
        }
        fun activateCurrent() {
            store.widgets.selected?.let { store.widgets.runPrimary(it); return }
            if (searchValue.text == store.query && !searchValue.isConverting(view)) currentSelection()?.let(run)
        }
        fun activateExplicitly() {
            // A pointer/accessibility click is an explicit choice, unlike Enter
            // while the IME owns composition. Retain its text and commit it.
            searchValue = searchValue.copy(composition = null)
            currentSelection()?.let(run)
        }
        fun performCalculatorAction(expected: CalculatorActionSnapshot, action: CalculatorAction, explicit: Boolean) {
            if (!view.hasWindowFocus() || store.backupBusy || store.textReview != null || ShortcutRuntime.recordingOwner != null) return
            if (!expected.isCurrent(store.calculatorSelection(currentSelection()))) return
            if (store.dialog !in listOf(null, "actions") || (store.dialog == "actions" && store.actionCommand != expected.selection.command)) return
            if (!explicit && (searchValue.text != store.query || searchValue.isConverting(view))) return
            if (action == CalculatorAction.PUT_ANSWER && expected.chainQuery == null) return
            if (store.dialog == "actions") close()
            store.used("result")
            store.calculatorHistory.record(expected.selection.command!!)
            when (action) {
                CalculatorAction.COPY_ANSWER -> copy(expected.answer)
                CalculatorAction.COPY_CALCULATION -> copy(expected.calculation)
                CalculatorAction.PUT_ANSWER -> {
                    val query = expected.chainQuery!!
                    store.search(query)
                    searchValue = TextFieldValue(query, TextRange(query.length))
                    keyboardRequested = true
                    store.focusEpoch++
                    calculatorTypingRequest = store.calculatorSelection(currentSelection())
                }
            }
        }
        LaunchedEffect(calculatorTypingRequest) {
            val request = calculatorTypingRequest ?: return@LaunchedEffect
            fun current() = request == store.calculatorSelection(currentSelection()) && store.dialog == null && !menu && paletteMenus.current == null &&
                store.textReview == null && !store.backupBusy && ShortcutRuntime.recordingOwner == null && view.hasWindowFocus()
            if (current()) {
                focus.requestFocus()
                // Let the old menu's input session finish before asking Android
                // to show the newly focused launcher editor's keyboard.
                withFrameNanos { }
                if (current()) {
                    keyboard?.show()
                    androidx.core.view.ViewCompat.getWindowInsetsController(view)?.show(androidx.core.view.WindowInsetsCompat.Type.ime())
                }
            }
            if (calculatorTypingRequest === request) calculatorTypingRequest = null
        }
        val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
        LaunchedEffect(store.widgets.selected) { if (store.widgets.selected != null) list.requestScrollToItem(0) }
        val handleKey: (KeyEvent) -> Boolean = { event ->
            val currentResults = results
            val currentSelected = currentSelection()
            val configured = if (event.action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) shortcutEngine.handle(event.asShortcutInput(), store.shortcutConfiguration.byChord, store.dialog != null || store.paletteMenuOpen || store.backupBusy || ShortcutRuntime.recordingOwner != null) else ShortcutEngine.Result(false)
            if (configured.target != null && !ShortcutRuntime.passesSettingsNavigation(event)) shortcut(configured.target, configured.chord!!)
            val calculatorKey = if (event.action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) calculatorKeys.handle(event.asShortcutInput(), CalculatorAccelerators.bindings,
                configured.consumed || store.dialog != null || store.paletteMenuOpen || store.backupBusy || ShortcutRuntime.recordingOwner != null || currentSelected?.kind != Kind.CALC)
                else ShortcutEngine.Result(false)
            // An unmatched repeat (for example after focus loss) still belongs
            // to this accelerator. It must not fall through to plain Enter.
            val calculatorEnter = currentSelected?.kind == Kind.CALC && store.dialog == null && event.asChord() in CalculatorAccelerators.bindings
            val ctrl = (event.isCtrlPressed xor event.isMetaPressed) && !event.isShiftPressed && !event.isAltPressed
            val preferencesKey = event.keyCode == KeyEvent.KEYCODE_COMMA && (event.isCtrlPressed xor event.isMetaPressed) && !event.isAltPressed && store.dialog == null
            if (event.action == KeyEvent.ACTION_DOWN && preferencesKey) {
                val target = currentSelected?.takeIf { !it.isTransient && ShortcutRules.targetAllowed(it.id) }
                run(if (event.isShiftPressed && target != null) Command("configure-command", "Configure command", "", payload = QuicklinkFallbacks.linkId(target.id)) else Command("app-settings", "Settings", "")); true
            }
            else if (configured.consumed) true
            else if (calculatorKey.consumed || (calculatorEnter && event.action == KeyEvent.ACTION_DOWN)) {
                calculatorKey.target?.let { action ->
                    CalculatorActionSnapshot.capture(store.calculatorSelection(currentSelected))?.let {
                        performCalculatorAction(it, CalculatorAction.valueOf(action), explicit=false)
                    }
                }
                true
            }
            else if (event.action != KeyEvent.ACTION_DOWN) false
            else if (store.dialog == null && quicklinkStrip.key(event, searchFocused, view)) true
            else if (event.keyCode == KeyEvent.KEYCODE_ESCAPE) { escape(); true }
            else if (store.dialog != null) false
            else if (store.widgets.key(event, store, rtl)) true
            else when {
                ctrl && event.keyCode == KeyEvent.KEYCODE_L -> { keyboardRequested = true; focus.requestFocus(); keyboard?.show(); true }
                ctrl && event.keyCode == KeyEvent.KEYCODE_K -> { if(currentSelected != null) { store.actionCommand = currentSelected; store.dialog = "actions" }; true }
                ctrl && event.keyCode == KeyEvent.KEYCODE_N -> { store.editing = null; store.dialog = "note"; true }
                ctrl && event.keyCode == KeyEvent.KEYCODE_D -> { currentSelected?.takeUnless { it.isTransient }?.let { store.togglePin(it.id) }; true }
                ctrl && event.keyCode in KeyEvent.KEYCODE_1..KeyEvent.KEYCODE_8 -> { store.filter(categories[event.keyCode-KeyEvent.KEYCODE_1]); true }
                event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN -> { store.selected=(store.selected+1).coerceAtMost((currentResults.size-1).coerceAtLeast(0)); true }
                event.keyCode == KeyEvent.KEYCODE_DPAD_UP -> { store.selected=(store.selected-1).coerceAtLeast(0); true }
                ctrl && event.keyCode in listOf(KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER) && currentSelected != null && PasteIntoApp.handles(view.context, currentSelected) -> {
                    if (!searchValue.isConverting(view)) run(PasteIntoApp.copyCommand(currentSelected)); true
                }
                ctrl && event.keyCode in listOf(KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER) && currentSelected != null && quicklinkActions(store, currentSelected, run).any { it.key == "Ctrl Enter" } -> {
                    if (!searchValue.isConverting(view)) quicklinkActions(store, currentSelected, run).first { it.key == "Ctrl Enter" }.perform(); true
                }
                event.keyCode in listOf(KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER) -> { activateCurrent(); true }
                else -> false
            }
        }
        BackHandler {
            PaletteBackTrace.handler("launcher-dispatcher-before", paletteMenus.current != null, store.query.length)
            escape()
            PaletteBackTrace.handler("launcher-dispatcher-after", paletteMenus.current != null, store.query.length)
        }
        // Reset before the next measure so stable item keys cannot preserve an old
        // anchor for a frame. Moving selection inside the viewport never scrolls.
        val scrollHistory = launcherScrollHistory
        val resultIds = remember(results) { results.map { it.id } }
        SideEffect {
            val index = store.selected.coerceIn(0, results.lastIndex.coerceAtLeast(0))
            if (store.selected != index) store.selected = index
            val layout = list.layoutInfo
            val item = layout.visibleItemsInfo.firstOrNull { it.index == index }
            val visible = item != null && item.offset >= layout.viewportStartOffset && item.offset + item.size <= layout.viewportEndOffset
            if (scrollHistory.update(store.query, store.category, resultIds, index, visible)) list.requestScrollToItem(index)
        }
        LaunchedEffect(list, scrollHistory) {
            snapshotFlow {
                val layout = list.layoutInfo
                val index = store.selected.coerceIn(0, (layout.totalItemsCount - 1).coerceAtLeast(0))
                val item = layout.visibleItemsInfo.firstOrNull { it.index == index }
                val visible = item != null && item.offset >= layout.viewportStartOffset && item.offset + item.size <= layout.viewportEndOffset
                Triple(layout.viewportEndOffset - layout.viewportStartOffset, index, visible) to list.isScrollInProgress
            }.collectLatest { (measured, scrolling) ->
                val (height, index, visible) = measured
                if (scrollHistory.viewportMeasured(height, visible, scrolling)) { awaitSettledViewport(); list.requestScrollToItem(index) }
            }
        }
        PaletteViewport(Modifier.onPreInterceptKeyBeforeSoftKeyboard {
            val event = it.nativeKeyEvent
            (store.dialog == null && (quicklinkStrip.typing ?: searchValue).takesEscapeFromKeyboard(event, view)).also { taken ->
                if (taken) { paletteMenus.claimPress(event); if (quicklinkStrip.typing != null) focus.requestFocus() else escape() }
            }
        }.onPreviewKeyEvent { handleKey(it.nativeKeyEvent) }, emptyFeedback=results.isEmpty()) { wide, top, paletteHeight ->
            val compactEmpty = paletteHeight < 180.dp
            LaunchedEffect(store.focusEpoch) { focus.requestFocus() }
            val imeVisible = WindowInsets.isImeVisible
            LaunchedEffect(wide, imeVisible, keyboardRequested, windowFocused, searchFocused) {
                if (wide && !keyboardRequested && windowFocused && searchFocused) {
                    withFrameNanos { }
                    keyboard?.hide()
                    androidx.core.view.ViewCompat.getWindowInsetsController(view)?.hide(androidx.core.view.WindowInsetsCompat.Type.ime())
                }
            }
            Box(Modifier.fillMaxSize().clickable(indication=null, interactionSource=remember { MutableInteractionSource() }) { if(store.dialog==null) dismiss() }.semantics { role=Role.Button;contentDescription=tr(R.string.launcher_dismiss_droidcast) }.testTag("palette-backdrop"))
            PaletteColumn(Modifier.padding(top=top).padding(horizontal=12.dp).widthIn(max=PaletteTheme.width).fillMaxWidth().height(paletteHeight).align(Alignment.TopCenter)
                .shadow(24.dp,RoundedCornerShape(PaletteTheme.radius))
                .clip(RoundedCornerShape(PaletteTheme.radius))
                .background(Brush.linearGradient(PaletteTheme.panel))
                .border(1.dp,PaletteTheme.border,RoundedCornerShape(PaletteTheme.radius))
                .pointerInput(Unit) { detectTapGestures {} }.testTag("palette").paletteMenuSurface()) {
                Row(Modifier.fillMaxWidth().heightIn(min=PaletteTheme.header).paletteHeaderSurface().padding(horizontal=16.dp,vertical=4.dp).testTag("palette-header"),verticalAlignment=Alignment.CenterVertically) {
                    Glyph("search",PaletteTheme.secondary,22);Spacer(Modifier.width(12.dp))
                    BasicTextField(value=displayedSearch,onValueChange={ next ->
                        // A menu borrows focus. CoreTextField's blur collapse
                        // must not overwrite the unchanged caller's selection.
                        val current = searchValue
                        val keepMenuRange = paletteMenus.current != null && current.text == store.query && next.text == current.text &&
                            !current.selection.collapsed && next.selection == TextRange(current.selection.max)
                        searchValue = if(keepMenuRange) next.copy(selection=current.selection) else next
                        // Typing moves on from the last action, and its notice could cover what the search shows.
                        if (next.text != store.query) { store.message = null; store.search(next.text) }
                    },modifier=Modifier.weight(1f).heightIn(min=48.dp).paletteFocusBookmark(focus).onFocusChanged { searchFocused = it.isFocused }.testTag("search"),
                        textStyle=TextStyle(color=PaletteTheme.ink,fontSize=20.sp,lineHeight=26.sp),singleLine=true,cursorBrush=SolidColor(PaletteTheme.accent),
                        keyboardOptions=KeyboardOptions(autoCorrectEnabled=false,imeAction=ImeAction.Search,showKeyboardOnFocus=!wide || keyboardRequested),keyboardActions=KeyboardActions(onSearch={activateCurrent()}),
                        decorationBox={inner -> Box(Modifier.fillMaxWidth().heightIn(min=48.dp),contentAlignment=Alignment.CenterStart){if(store.query.isEmpty())Text(tr(R.string.launcher_search_for_apps_and_commands),color=PaletteTheme.secondary,fontSize=20.sp,lineHeight=26.sp,maxLines=1,overflow=TextOverflow.Ellipsis);inner()}})
                    SearchClearButton(store.query.isNotEmpty(), Triple(store, searchEpoch, windowFocused), "search-clear",
                        current = { store.query.isNotEmpty() && store.focusEpoch == searchEpoch && store.dialog == null &&
                            store.textReview == null && !store.backupBusy && ShortcutRuntime.recordingOwner == null &&
                            view.hasWindowFocus() && !menu && paletteMenus.current == null }) {
                        searchValue = TextFieldValue("")
                        store.search("")
                    }
                    QuicklinkHeaderFields(quicklinkStrip, showKeyboard = !wide || keyboardRequested)
                    if (wide) SearchKeyboardButton(imeVisible, Triple(store, searchEpoch, windowFocused), "search-keyboard", quicklinkStrip.focus ?: focus,
                        searchFocused || quicklinkStrip.focus != null,
                        current = { store.focusEpoch == searchEpoch && store.dialog == null && store.textReview == null &&
                            !store.backupBusy && ShortcutRuntime.recordingOwner == null && !menu && paletteMenus.current == null },
                        requested = { keyboardRequested = it })
                }
                QuicklinkFieldsBelow(quicklinkStrip, focus, showKeyboard = !wide || keyboardRequested)
                if (store.category == "Files") FileSearchToolbar(store, run)
                if (store.category == "Clips") ClipToolbar(store, run)
                LaunchedEffect(store.folderSearch.includeInLauncher) { store.syncFileSearch() }
                if(results.isEmpty()) Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                    .padding(horizontal=24.dp,vertical=if(compactEmpty)0.dp else 24.dp),
                    verticalArrangement=if(compactEmpty)Arrangement.Top else Arrangement.Center,horizontalAlignment=Alignment.CenterHorizontally){
                    // A short IME viewport can show the header and one natural
                    // text line. Keep the status first; decoration must not
                    // push it below that strip. The route still scrolls to help
                    // text and full-size footer controls.
                    if(!compactEmpty) { Glyph("search",PaletteTheme.tertiary,28);Spacer(Modifier.height(12.dp)) }
                    val loadingExtensions = store.category in setOf("Extensions", "Pinned", "All") && !store.extensions.inventoryReady
                    Text(if (loadingExtensions) tr(R.string.loading_installed_extensions) else if (store.category == "Clips" && store.query.isBlank()) store.clipType.emptyLabel else if (store.shownAppView != null) tr(R.string.launcher_nothing_to_show) else tr(R.string.no_matching_commands),fontSize=14.sp,lineHeight=if(compactEmpty)18.sp else TextUnit.Unspecified)
                    if(!compactEmpty && !loadingExtensions) Text(if(store.category=="Clips" && store.query.isBlank()) tr(R.string.launcher_copy_text_or_an_image_then_choose_save) else store.shownAppView?.empty?.takeIf { store.query.isBlank() } ?: tr(R.string.launcher_try_another_name_or_category),fontSize=12.sp,color=PaletteTheme.secondary)
                    if(store.category=="Files") TextButton(onClick={run(Command("search-folders","Search folders",""))}){Text(tr(R.string.launcher_choose_search_folders))}
                    if(store.category=="Snippets") TextButton(onClick={run(Command("new-snippet","Create a snippet",""))},modifier=Modifier.testTag("empty-new-snippet")){Text(tr(R.string.create_a_snippet))}
                    if(store.category=="Quicklinks") TextButton(onClick={run(Command("new-link","Create a quicklink",""))},modifier=Modifier.testTag("empty-new-link")){Text(tr(R.string.create_a_quicklink))}
                    if(store.category==CustomCommands.CATEGORY) TextButton(onClick={run(Command("new-custom-command","Create a custom command",""))},modifier=Modifier.testTag("empty-new-custom")){Text(tr(R.string.create_a_custom_command))}
                    if(store.category=="Extensions") TextButton(onClick={store.dialog="extensions"}){Text(tr(R.string.launcher_browse_raycast_store))}
                } else FileResults(store,selected,wide) { area -> LazyColumn(state=list,modifier=area.testTag("results"),contentPadding=PaddingValues(horizontal=8.dp,vertical=4.dp)) {
                    itemsIndexed(results,key={_,c->c.id}){i,c->
                        // Inside the first item, so the row scrolls away with it and no list index moves.
                        if(i==0) WidgetRow(store,run,copy)
                        val section=sectionTitle(c,store)
                        val previous=results.getOrNull(i-1)?.let { sectionTitle(it,store) }
                        if(i==0 || section!=previous) Text(section,color=PaletteTheme.secondary,fontSize=12.sp,fontWeight=FontWeight.Medium,
                            modifier=Modifier.fillMaxWidth().padding(start=8.dp,end=8.dp,top=if(i==0)4.dp else 12.dp,bottom=4.dp).semantics { heading() })
                        // Choosing a result by touch leaves the cards, or the footer would keep showing a card's actions.
                        fun choose() { store.selected=i;store.widgets.selected=null }
                        if(c.kind==Kind.CALC) LeadCard(c,store.query,store.rates,i==store.selected,{choose();run(c)},{choose();store.actionCommand=c;store.dialog="actions"}) {
                            CalculatorCard(c,i==store.selected,{choose();run(c)},{choose();store.actionCommand=c;store.dialog="actions"},compact=!wide)
                        }
                        else CommandRow(c,i==store.selected && store.widgets.selected==null,store.shortcutConfiguration.bindings[c.id]?.label(),{if(showsFilePane(store,wide) && i!=store.selected)choose() else {choose();run(c)}},{choose();store.actionCommand=c;store.dialog="actions"},compact=!wide)
                    }
                } }
                PaletteFooter(leading={
                    Box {
                        Box(Modifier.paletteFocusBookmark().size(48.dp).clip(CircleShape).background(PaletteTheme.control).border(1.dp,PaletteTheme.border,CircleShape)
                            .clickable(role=Role.Button){menu=!menu}.semantics{contentDescription=tr(R.string.launcher_droidcast_menu)}.testTag("palette-menu"),contentAlignment=Alignment.Center){Glyph("menu",PaletteTheme.secondary,18)}
                        PaletteChoiceMenu(menu, { menu = false }, categories.map { c ->
                            PaletteChoice("filter-$c", categoryLabel(c), checked = store.category == c) { store.filter(c); menu = false }
                        } + listOf(
                            PaletteChoice("menu-preferences", tr(R.string.launcher_preferences)) { menu=false; run(Command("app-settings","Settings","")) },
                            PaletteChoice("menu-shortcuts", tr(R.string.keyboard_shortcuts)) { menu=false; run(Command("shortcuts","Shortcuts","")) },
                            PaletteChoice("menu-dismiss", tr(R.string.launcher_dismiss_droidcast)) { dismiss() }
                        ), title = "Droidcast", returnFocus = focus)
                    }
                },showActions=selected!=null) {
                    if(store.widgets.selected!=null) WidgetFooterActions(store,compact=!wide)
                    else if(selected!=null) Box {
                        PaletteActionCapsule(primaryActionTitle(selected, PasteIntoApp.active(view.context)), {activateExplicitly()}, {currentSelection()?.let { store.actionCommand=it;store.dialog="actions" }},
                            "primary-action", "actions-button", compact=!wide)
                        if(store.dialog=="actions") ActionsMenu(store,store.actionCommand ?: selected,run,copy,::close) { owner, action ->
                            performCalculatorAction(owner, action, explicit=true)
                        }
                    }
                }
            }
        }
       }
      }
    }
}

private fun sectionTitle(command:Command,store:PaletteStore):String = fileSection(command,store) ?: when {
    command.kind==Kind.CALC -> listOf(tr(R.string.calculator),command.note).filter(String::isNotEmpty).joinToString(" · ")
    store.shownAppView!=null -> store.shownAppView!!.title
    QuicklinkFallbacks.isRow(command.id) -> QuicklinkFallbacks.title(store.query)
    store.category=="Files" && command.kind==Kind.FILE -> if(command.id.startsWith("files:index:"))tr(R.string.launcher_selected_folders) else tr(R.string.launcher_recent_documents)
    store.query.isBlank() && command.id in store.pins -> tr(R.string.favorites)
    store.query.isBlank() && dev.tinycast.android.extensions.ExtensionDrafts.isRow(command.id) -> tr(R.string.launcher_drafts)
    store.query.isNotBlank() -> tr(R.string.results)
    else -> command.kind.label
}

internal fun primaryActionTitle(command:Command,paste:Boolean=false):String = when(command.kind) {
    Kind.APP -> if(command.id.startsWith(AppActions.PAIR))tr(R.string.launcher_open_side_by_side) else tr(R.string.launcher_open_application)
    Kind.CALC -> LeadCards.actionTitle(command)
    Kind.CLIP -> if(paste && command.mimeType==null)tr(R.string.launcher_paste_into_app) else tr(R.string.launcher_copy_to_clipboard)
    Kind.SNIPPET -> if(paste)tr(R.string.launcher_paste_snippet) else tr(R.string.launcher_copy_snippet)
    Kind.NOTE -> tr(R.string.launcher_open_note)
    Kind.FILE -> if(command.mimeType == "vnd.android.document/directory")tr(R.string.launcher_browse_folder) else tr(R.string.launcher_open_file)
    Kind.LINK -> if(QuicklinkFile.parse(command.payload)?.folder == true)tr(R.string.launcher_browse_folder) else if(QuicklinkFile.parse(command.payload) != null)tr(R.string.launcher_open_file) else tr(R.string.launcher_open_link)
    Kind.EXTENSION -> tr(R.string.launcher_run_command)
    Kind.CUSTOM -> if(command.payload==CustomCommands.OFF)tr(R.string.launcher_review_command) else tr(R.string.launcher_run_command)
    Kind.EVENT -> if(command.payload==CalendarCommands.JOIN)tr(R.string.launcher_join_meeting) else tr(R.string.launcher_show_details)
    Kind.COMMAND -> when(command.id) { "web" -> tr(R.string.launcher_search_web); "define" -> tr(R.string.launcher_define_word); else -> if(command.id.startsWith(SystemActions.PREFIX))tr(R.string.launcher_run_command) else tr(R.string.launcher_open_command) }
}

@Composable
private fun CommandRow(command:Command,active:Boolean,shortcut:String?,run:()->Unit,actions:()->Unit,compact:Boolean){
    val interaction=remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val reflow=compact || LocalDensity.current.fontScale>1.3f
    val shortcutHint=LocalDensity.current.fontScale<=1.3f &&
        (!compact || androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp.dp.ofWindow()>=360.dp)
    val kind=command.rowNote ?: when(command.kind){Kind.EXTENSION,Kind.CUSTOM,Kind.EVENT->command.subtitle;Kind.CLIP->remember(command) { ClipType.of(command) }.rowLabel;else->command.kind.single}
    Row(Modifier.fillMaxWidth().heightIn(min=48.dp).clip(RoundedCornerShape(PaletteTheme.rowRadius))
        .background(if(active)PaletteTheme.selection else if(hovered)PaletteTheme.hover else Color.Transparent)
        .hoverable(interaction).combinedClickable(onClick=run,onLongClick=actions,onLongClickLabel=tr(R.string.open_actions),role=Role.Button).padding(horizontal=8.dp,vertical=6.dp)
        .semantics{selected=active;contentDescription="${command.title}. ${command.subtitle}" +
            command.trigger.takeIf { it.isNotBlank() }?.let { ". " + if(command.alias.isNotBlank()) tr(R.string.launcher_alias, it) else tr(R.string.launcher_keyword, it) }.orEmpty()+
            shortcut?.let { ". " + tr(R.string.launcher_shortcut, it) }.orEmpty()}.testTag("result-${command.id}"),verticalAlignment=Alignment.CenterVertically){
        CommandIcon(command);Spacer(Modifier.width(10.dp))
        if(reflow) Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)) {
            Text(command.title,color=PaletteTheme.ink,fontSize=14.sp,lineHeight=20.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                Text(kind,color=PaletteTheme.secondary,fontSize=11.sp,lineHeight=16.sp,maxLines=1,overflow=TextOverflow.Ellipsis,modifier=Modifier.weight(1f))
                if(command.trigger.isNotBlank())Text(command.trigger,color=PaletteTheme.secondary,fontSize=10.sp,
                    maxLines=1,overflow=TextOverflow.Ellipsis,modifier=Modifier.widthIn(max=96.dp).clip(RoundedCornerShape(6.dp)).background(PaletteTheme.control).padding(horizontal=5.dp,vertical=2.dp))
                if(shortcut!=null && shortcutHint)Box(Modifier.widthIn(max=120.dp)){KeyCap(shortcut)}
            }
        } else {
        Row(Modifier.weight(1f),verticalAlignment=Alignment.CenterVertically){
            Text(command.title,color=PaletteTheme.ink,fontSize=14.sp,lineHeight=20.sp,maxLines=1,overflow=TextOverflow.Ellipsis,modifier=Modifier.weight(1f,fill=false))
            if(command.trigger.isNotBlank())Text(command.trigger,color=PaletteTheme.secondary,fontSize=10.sp,maxLines=1,overflow=TextOverflow.Ellipsis,
                modifier=Modifier.padding(start=8.dp).widthIn(max=96.dp).clip(RoundedCornerShape(6.dp)).background(PaletteTheme.control).padding(horizontal=5.dp,vertical=2.dp))
        }
        Spacer(Modifier.width(8.dp))
        if (shortcut != null) { Box(Modifier.widthIn(max=120.dp)) { KeyCap(shortcut) }; Spacer(Modifier.width(8.dp)) }
        Text(kind,
            color=PaletteTheme.secondary,fontSize=12.sp,maxLines=1,overflow=TextOverflow.Ellipsis,modifier=Modifier.widthIn(max=if(command.kind==Kind.EVENT)240.dp else 130.dp))
        }
    }
}

/** What a screen reader says for the card. "Expression" and "Result" under the two sides add nothing to hear. */
internal fun spokenCalculation(command:Command):String {
    val (source,target)=command.badges ?: ("Expression" to "Result")
    // `speed of light` has its own name for a label, which would be read twice.
    val named=source=="Expression" || source.equals(command.subtitle.removePrefix("=").trim().replace(Regex("^the ",RegexOption.IGNORE_CASE),""),ignoreCase=true)
    val asked=listOfNotNull(command.subtitle,CalcLabels.shown(source).takeIf { !named }).joinToString()
    val answer=listOfNotNull(command.title,CalcLabels.shown(target).takeIf { target!="Result" && target!=source }).joinToString()
    return tr(R.string.launcher_result, asked, answer)
}

@Composable
private fun CalculatorCard(command:Command,active:Boolean,run:()->Unit,actions:()->Unit,compact:Boolean){
    val conversion=if(command.badges!=null)null else Regex("^(.+?)\\s+(?:to|in)\\s+([a-zA-Z°]+)$").matchEntire(command.subtitle)
    val reflow=compact || LocalDensity.current.fontScale>1.3f
    val expression=conversion?.groupValues?.get(1) ?: command.subtitle
    val inputUnit=conversion?.groupValues?.get(1)?.substringAfterLast(' ')?.let(::unitBadge) ?: CalcLabels.shown(command.badges?.first ?: "Expression")
    // The card scrolls with the list, so an answer is always shown in full. Of a long calculation two lines are
    // enough, because its answer has to stay in view; a conversion, a place or a date is written out.
    val lines=if(conversion!=null || command.badges!=null || command.note.isNotEmpty())Int.MAX_VALUE else 2
    val outputUnit=conversion?.groupValues?.get(2)?.let(::unitBadge) ?: CalcLabels.shown(command.badges?.second ?: "Result")
    val card=Modifier.fillMaxWidth().heightIn(min=118.dp).clip(RoundedCornerShape(PaletteTheme.rowRadius))
        .background(if(active)PaletteTheme.selection else PaletteTheme.hover).border(1.dp,PaletteTheme.separator,RoundedCornerShape(PaletteTheme.rowRadius))
        .combinedClickable(onClick=run,onLongClick=actions,onLongClickLabel=tr(R.string.open_actions),role=Role.Button)
        .semantics{selected=active;contentDescription=spokenCalculation(command)}.testTag("result-${command.id}")
    if(reflow) Column(card.padding(18.dp),verticalArrangement=Arrangement.spacedBy(14.dp)) {
        CalculatorColumn(expression,inputUnit,false,Modifier.fillMaxWidth(),alignedStart=true,lines=lines)
        HorizontalDivider(color=PaletteTheme.separator)
        CalculatorColumn(command.title,outputUnit,true,Modifier.fillMaxWidth(),alignedStart=true)
    } else Row(card.padding(horizontal=12.dp,vertical=28.dp),verticalAlignment=Alignment.CenterVertically){
        CalculatorColumn(expression,inputUnit,false,Modifier.weight(1f),lines=lines)
        Glyph("arrow",PaletteTheme.tertiary,20)
        CalculatorColumn(command.title,outputUnit,true,Modifier.weight(1f))
    }
}

private fun unitBadge(unit:String):String = when(unit.lowercase()) {
    "mm"->tr(R.string.launcher_millimeters);"cm"->tr(R.string.launcher_centimeters);"m"->tr(R.string.launcher_meters);"km"->tr(R.string.launcher_kilometers);"in"->tr(R.string.launcher_inches);"ft"->tr(R.string.launcher_feet);"mi"->tr(R.string.launcher_miles)
    "g"->tr(R.string.launcher_grams);"kg"->tr(R.string.launcher_kilograms);"lb"->tr(R.string.launcher_pounds);"oz"->tr(R.string.launcher_ounces);"ms"->tr(R.string.launcher_milliseconds);"s"->tr(R.string.launcher_seconds);"min"->tr(R.string.launcher_minutes);"h"->tr(R.string.launcher_hours);"day"->tr(R.string.launcher_days)
    "c","°c"->tr(R.string.launcher_celsius);"f","°f"->tr(R.string.launcher_fahrenheit);"k"->tr(R.string.launcher_kelvin);else->Currencies.find(unit)?.shownName ?: unit.uppercase()
}

@Composable
private fun CalculatorColumn(value:String,badge:String,strong:Boolean,modifier:Modifier,alignedStart:Boolean=false,lines:Int=Int.MAX_VALUE){
    BoxWithConstraints(modifier){
      val valueSize=if(maxWidth<220.dp)18.sp else 24.sp
      Column(Modifier.fillMaxWidth(),horizontalAlignment=if(alignedStart)Alignment.Start else Alignment.CenterHorizontally){
        Text(value,fontSize=valueSize,fontWeight=if(strong)FontWeight.SemiBold else FontWeight.Normal,maxLines=lines,overflow=TextOverflow.Ellipsis,lineHeight=30.sp)
        Text(badge,fontSize=10.sp,color=PaletteTheme.secondary,modifier=Modifier.padding(top=8.dp).clip(RoundedCornerShape(6.dp)).background(PaletteTheme.control).padding(horizontal=6.dp,vertical=2.dp))
      }
    }
}

@Composable
private fun CommandIcon(command:Command){
    if(command.kind==Kind.CLIP) { ClipIcon(command); return }
    val context=LocalContext.current
    val appIcon=remember(command.id){if(command.kind==Kind.APP) runCatching {
        val icon=ProfileApps.icon(context,command.payload)!!
        val bitmap=Bitmap.createBitmap(80,80,Bitmap.Config.ARGB_8888)
        icon.setBounds(0,0,80,80);icon.draw(android.graphics.Canvas(bitmap));bitmap.asImageBitmap()
    }.getOrNull() else null}
    Box(Modifier.size(PaletteTheme.icon).clip(RoundedCornerShape(6.dp)).background(if(appIcon==null)PaletteTheme.control else Color.Transparent),contentAlignment=Alignment.Center){
        if(appIcon!=null)Image(appIcon,contentDescription=null,modifier=Modifier.fillMaxSize()) else Glyph(command.icon,PaletteTheme.secondary,17)
    }
}

@Composable
internal fun KeyCap(text:String){Text(text,color=PaletteTheme.secondary,fontSize=10.sp,lineHeight=14.sp,maxLines=1,overflow=TextOverflow.Ellipsis,
    modifier=Modifier.heightIn(min=18.dp).clip(RoundedCornerShape(6.dp)).border(1.dp,PaletteTheme.border,RoundedCornerShape(6.dp)).padding(horizontal=4.dp,vertical=1.dp))}

@Composable
fun Glyph(name: String, tint: Color = PaletteTheme.secondary, size: Int = 20) {
    if (name.endsWith(QuicklinkIcons.SUFFIX)) { dev.tinycast.android.extensions.BuiltInIcon(name, tint, Modifier.size(size.dp)); return }
    val rtl=LocalLayoutDirection.current==LayoutDirection.Rtl
    Canvas(Modifier.size(size.dp)) {
        val scale = this.size.width / 24f
        fun line(x: Float, y: Float, x2: Float, y2: Float) { drawLine(tint, androidx.compose.ui.geometry.Offset(x * scale, y * scale), androidx.compose.ui.geometry.Offset(x2 * scale, y2 * scale), 1.65f * scale, StrokeCap.Round) }
        fun rect(x: Float, y: Float, w: Float, h: Float, r: Float = 2f) { drawRoundRect(tint, androidx.compose.ui.geometry.Offset(x * scale, y * scale), androidx.compose.ui.geometry.Size(w * scale, h * scale), androidx.compose.ui.geometry.CornerRadius(r * scale), style = Stroke(1.6f * scale)) }
        when (name) {
            "menu" -> { line(5f,9f,19f,9f); line(5f,15f,14f,15f) }
            "close" -> { line(6f,6f,18f,18f); line(6f,18f,18f,6f) }
            "back" -> { val a=if(rtl)9f else 15f;val b=24f-a;line(a,5f,b,12f);line(b,12f,a,19f) }
            "arrow" -> { line(4f,12f,20f,12f); line(14f,6f,20f,12f); line(14f,18f,20f,12f) }
            "search" -> { drawCircle(tint, 6.5f * scale, androidx.compose.ui.geometry.Offset(10.5f * scale, 10.5f * scale), style = Stroke(1.7f * scale)); line(15.5f, 15.5f, 21f, 21f) }
            "terminal", "command" -> { line(5f, 5f, 12f, 11f); line(12f, 11f, 5f, 17f); line(13f, 19f, 21f, 19f) }
            "note" -> { rect(5f, 3f, 14f, 18f); line(9f, 8f, 15f, 8f); line(9f, 12f, 15f, 12f); line(9f, 16f, 13f, 16f) }
            "snippet" -> { line(8f,4f,5f,4f); line(5f,4f,5f,20f); line(5f,20f,8f,20f); line(16f,4f,19f,4f); line(19f,4f,19f,20f); line(19f,20f,16f,20f); line(9f,9f,15f,9f); line(9f,12f,15f,12f); line(9f,15f,13f,15f) }
            "book" -> { rect(5f,3f,14f,18f); line(9f,3f,9f,21f); line(12f,8f,16f,8f); line(12f,12f,16f,12f) }
            "camera" -> { rect(3f,7f,18f,13f); line(8f,7f,10f,4f); line(10f,4f,14f,4f); line(14f,4f,16f,7f); drawCircle(tint,3.6f*scale,androidx.compose.ui.geometry.Offset(12f*scale,13.5f*scale),style=Stroke(1.6f*scale)) }
            "switch-camera" -> { line(4f,9f,20f,9f); line(16f,5f,20f,9f); line(20f,15f,4f,15f); line(4f,15f,8f,19f) }
            "mirror" -> { line(12f,3f,12f,21f); line(9f,6f,3f,18f); line(3f,18f,9f,18f); line(9f,18f,9f,6f); line(15f,6f,21f,18f); line(21f,18f,15f,18f); line(15f,18f,15f,6f) }
            "share" -> { line(12f,15f,12f,3f); line(8f,7f,12f,3f); line(12f,3f,16f,7f); line(5f,12f,5f,21f); line(5f,21f,19f,21f); line(19f,21f,19f,12f) }
            "microphone" -> { rect(9f, 2f, 6f, 12f, 3f); drawArc(tint, 0f, 180f, false, androidx.compose.ui.geometry.Offset(5f * scale, 5f * scale), androidx.compose.ui.geometry.Size(14f * scale, 13f * scale), style = Stroke(1.6f * scale, cap = StrokeCap.Round)); line(12f, 18f, 12f, 22f); line(8f, 22f, 16f, 22f) }
            "calculator" -> { rect(5f, 2f, 14f, 20f); rect(8f, 5f, 8f, 4f, .5f); listOf(12f, 16f, 19f).forEach { y -> line(8f, y, 10f, y); line(14f, y, 16f, y) } }
            "folder" -> { val p = Path().apply { moveTo(3f*scale,7f*scale); lineTo(3f*scale,5f*scale); lineTo(10f*scale,5f*scale); lineTo(12f*scale,8f*scale); lineTo(21f*scale,8f*scale); lineTo(21f*scale,20f*scale); lineTo(3f*scale,20f*scale); close() }; drawPath(p,tint,style=Stroke(1.6f*scale)) }
            "clipboard" -> { rect(5f, 5f, 14f, 17f); rect(9f, 2f, 6f, 5f, 1f); line(9f,12f,15f,12f); line(9f,16f,14f,16f) }
            "image" -> { rect(3f,4f,18f,16f); drawCircle(tint,1.6f*scale,androidx.compose.ui.geometry.Offset(8f*scale,9f*scale),style=Stroke(1.5f*scale)); line(4f,18f,10f,13f); line(10f,13f,13f,15.5f); line(13f,15.5f,16f,12f); line(16f,12f,20f,16f) }
            "edit" -> { line(4f,20f,5f,15f); line(5f,15f,16f,4f); line(16f,4f,20f,8f); line(20f,8f,9f,19f); line(9f,19f,4f,20f); line(13f,7f,17f,11f) }
            "trash" -> { line(5f,6f,19f,6f); line(9f,3f,15f,3f); line(7f,6f,8f,21f); line(8f,21f,16f,21f); line(16f,21f,17f,6f); line(10f,10f,10f,17f); line(14f,10f,14f,17f) }
            "star", "star-filled" -> { val p=Path(); for(i in 0 until 10) { val angle=-Math.PI/2+i*Math.PI/5; val radius=if(i%2==0)9f else 4f; val x=(12f+kotlin.math.cos(angle)*radius).toFloat()*scale; val y=(12f+kotlin.math.sin(angle)*radius).toFloat()*scale; if(i==0)p.moveTo(x,y)else p.lineTo(x,y) }; p.close(); drawPath(p,tint,style=if(name=="star-filled")androidx.compose.ui.graphics.drawscope.Fill else Stroke(1.6f*scale)) }
            "keyboard" -> { rect(2f, 5f, 20f, 14f); for (y in listOf(9f,12f)) for (x in listOf(6f,10f,14f,18f)) line(x,y,x+.4f,y); line(7f,16f,17f,16f) }
            "keyboard-hide" -> { rect(2f, 2f, 20f, 13f); for (y in listOf(6f,9f)) for (x in listOf(6f,10f,14f,18f)) line(x,y,x+.4f,y); line(7f,12f,17f,12f); line(8f,19f,12f,22f); line(12f,22f,16f,19f) }
            "calendar" -> { rect(4f,5f,16f,16f); line(4f,10f,20f,10f); line(8f,3f,8f,7f); line(16f,3f,16f,7f) }
            "video" -> { rect(3f,7f,12f,10f); line(15f,11f,21f,8f); line(21f,8f,21f,16f); line(21f,16f,15f,13f) }
            "app" -> { for (y in listOf(3f,14f)) for (x in listOf(3f,14f)) rect(x,y,7f,7f,1f) }
            "play" -> { line(8f,5f,19f,12f); line(19f,12f,8f,19f); line(8f,19f,8f,5f) }
            "pause" -> { line(9f,5f,9f,19f); line(15f,5f,15f,19f) }
            "sound" -> { line(4f,10f,4f,14f); line(8f,7f,8f,17f); line(12f,4f,12f,20f); line(16f,8f,16f,16f); line(20f,10f,20f,14f) }
            "pin" -> { line(8f,3f,16f,3f); line(9f,3f,9f,10f); line(15f,3f,15f,10f); line(9f,10f,6f,14f); line(15f,10f,18f,14f); line(6f,14f,18f,14f); line(12f,14f,12f,22f) }
            "link" -> { line(8f,16f,16f,8f); val p=Path().apply { moveTo(7f*scale,12f*scale); cubicTo(-1f*scale,16f*scale,8f*scale,25f*scale,13f*scale,17f*scale); moveTo(11f*scale,7f*scale); cubicTo(16f*scale,-1f*scale,25f*scale,8f*scale,17f*scale,12f*scale) }; drawPath(p,tint,style=Stroke(1.7f*scale,cap=StrokeCap.Round)) }
            "split" -> { rect(3f,5f,18f,14f); line(12f,5f,12f,19f) }
            "attach" -> { val p=Path().apply { moveTo(20f*scale,11f*scale); lineTo(12f*scale,19f*scale); cubicTo(7f*scale,24f*scale,0f*scale,17f*scale,5f*scale,12f*scale); lineTo(13f*scale,4f*scale); cubicTo(16.5f*scale,.5f*scale,21.5f*scale,5.5f*scale,18f*scale,9f*scale); lineTo(10.5f*scale,16.5f*scale); cubicTo(8.5f*scale,18.5f*scale,5.5f*scale,15.5f*scale,7.5f*scale,13.5f*scale); lineTo(14f*scale,7f*scale) }; drawPath(p,tint,style=Stroke(1.6f*scale,cap=StrokeCap.Round)) }
            "settings" -> { drawCircle(tint,7.5f*scale,style=Stroke(1.6f*scale)); drawCircle(tint,2.5f*scale,style=Stroke(1.6f*scale)); for(i in 0..7) { val a=i*Math.PI/4; line((12+8*kotlin.math.cos(a)).toFloat(),(12+8*kotlin.math.sin(a)).toFloat(),(12+10*kotlin.math.cos(a)).toFloat(),(12+10*kotlin.math.sin(a)).toFloat()) } }
            in systemGlyphs -> systemGlyph(name, tint)
            else -> { line(5f,12f,19f,12f); line(12f,5f,12f,19f) }
        }
    }
}
