@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package dev.tinycast.android.extensions

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import dev.tinycast.android.Glyph
import dev.tinycast.android.KeptText
import dev.tinycast.android.MenuList
import dev.tinycast.android.PaletteStore
import dev.tinycast.android.PaletteTheme
import dev.tinycast.android.PaletteChoice
import dev.tinycast.android.PaletteChoiceMenu
import dev.tinycast.android.LONG_CHOICE_LIST
import dev.tinycast.android.R
import dev.tinycast.android.paletteHeaderSurface
import dev.tinycast.android.paletteFooterSurface
import dev.tinycast.android.paletteFocusBookmark
import dev.tinycast.android.isConverting
import dev.tinycast.android.LocalPaletteMenus
import dev.tinycast.android.tr
import dev.tinycast.android.trCount
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

private val ink get() = PaletteTheme.ink
private val muted get() = PaletteTheme.secondary
private val line get() = PaletteTheme.separator
private val card get() = PaletteTheme.control

private class CompletionReturnSlot {
    var active = true
    var consumed = false
}

@Composable
private fun CompletionReturn(isCurrent: () -> Boolean, close: () -> Unit) {
    val slot = remember { CompletionReturnSlot() }
    val windowInfo = LocalWindowInfo.current
    DisposableEffect(slot) { onDispose { slot.active = false } }
    Button(onClick = {
        if (slot.active && !slot.consumed && windowInfo.isWindowFocused && isCurrent()) {
            slot.consumed = true
            close()
        }
    }, enabled = isCurrent() && windowInfo.isWindowFocused,
        modifier = Modifier.heightIn(min = 48.dp).widthIn(min = 112.dp).testTag("extension-completion-return")) {
        Text(tr(R.string.extensions_return_text))
    }
}

private class StoreBrowserState {
    val search = mutableStateOf(TextFieldValue(""))
    val installedTab = mutableStateOf(false)
    val found = mutableStateOf<List<StoreExtension>>(emptyList())
    val loading = mutableStateOf(false)
    val error = mutableStateOf<KeptText?>(null)
    val pending = mutableStateOf<StoreExtension?>(null)
    val removing = mutableStateOf<InstalledExtension?>(null)
    val page = mutableIntStateOf(1)
    val retry = mutableIntStateOf(0)
    val installTarget = mutableStateOf<String?>(null)
    val recorded = mutableStateOf<InstalledExtension?>(null)
    val scroll = androidx.compose.foundation.lazy.LazyListState()
    var lastRequest: Triple<String, Int, Int>? = null
}
private class StoreSurfaceLifetime { var active = true }

internal class ExtensionListState {
    var search by mutableStateOf(TextFieldValue(""))
    private var place by mutableIntStateOf(0)
    private var chosen by mutableStateOf<String?>(null)
    /** Where the chosen row is now: it stays selected while other rows arrive around it. Without a choice this is the first row. */
    fun selected(rows: List<JSONObject>): Int = (chosen?.let { id -> rows.indexOfFirst { it.optString("id") == id } }?.takeIf { it >= 0 } ?: place)
        .coerceIn(0, rows.lastIndex.coerceAtLeast(0))
    fun choose(index: Int, rows: List<JSONObject>) { place = index; chosen = rows.getOrNull(index)?.optString("id") }
    fun startOver() { place = 0; chosen = null }
    val selectionDelivery = ExtensionSelectionDelivery()
    val scroll = androidx.compose.foundation.lazy.LazyListState()
    var detailRowId by mutableStateOf<String?>(null)
    var detailOnly by mutableStateOf(false)
    val details = mutableMapOf<String, ScrollState>()
    val dropdown = ExtensionDropdownState()
    val echo = SearchEcho()
    private var remoteSelection: String? = null
    /** Applies a controlled search text or selection once; a wanted row may still be on its way. */
    fun adopt(root: JSONObject, rows: List<JSONObject>) {
        echo.receive(root.props().opt("searchText") as? String, receivedSearch(root), search.text)?.let { search = adoptFieldText(search, it); startOver() }
        val wanted = root.props().opt("selectedItemId") as? String
        if (wanted == null) remoteSelection = null
        else if (wanted != remoteSelection) rows.indexOfFirst { it.props().opt("id") == wanted }.takeIf { it >= 0 }?.let { choose(it, rows); remoteSelection = wanted }
        // A chosen row that disappears leaves its latest place selected, not an old one.
        if (rows.isNotEmpty()) place = selected(rows)
    }
}

@Composable
fun ExtensionDialogs(store: PaletteStore, close: () -> Unit) {
    val browser = remember { StoreBrowserState() }
    if(store.dialog == "extensions") StoreBrowser(store, browser, close)
    else store.extensions.running?.let { (extension, command) ->
        key(store.extensions.launchEpoch) { ExtensionTooltipHost { ExtensionSession(store, extension, command, close) } }
    }
}

@Composable
private fun ExtensionSession(store: PaletteStore, extension: InstalledExtension, command: ExtensionCommand, close: () -> Unit) {
    if(command.mode !in listOf("view","no-view")) {
        ExtensionWindow(command.title,extension.listing.title,close){Text(tr(R.string.extensions_this_command_needs_a_desktop_menu_bar_it_can),color=muted,fontSize=15.sp,modifier=Modifier.padding(24.dp))}
        return
    }
    val context = LocalContext.current
    val detailImages = remember { ExtensionDetailImages(extension.directory, java.io.File(context.filesDir, "extension-data/${extension.listing.id}")) { store.extensions.runtimeTree } }
    val grids = remember { mutableMapOf<String, ExtensionGridState>() }
    val lists = remember { mutableMapOf<String, ExtensionListState>() }
    val details = remember { mutableMapOf<String, ScrollState>() }
    val currentClose by rememberUpdatedState(close)
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val palette = androidx.activity.compose.LocalActivity.current as? dev.tinycast.android.MainActivity
    val runtime = remember { ExtensionRuntime(context, store.extensions, extension, command,
        { store.dialog == "extension-run" && !store.backupBusy && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED) }, ExtensionSessionScreen(store, lists, grids, palette) { currentClose() }) }
    var started by remember { mutableStateOf(false) }
    DisposableEffect(runtime) { onDispose { runtime.close(); detailImages.close() } }
    // Android may end the process once the app is hidden.
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_STOP) { runtime.keepDraft(last = false) }
    LaunchedEffect(store.dialog) {
        if(store.dialog == "extension-run" && !started) { started = true; runtime.start() }
    }
    // A session remains attached while its preferences replace the body.
    Box(Modifier.size(0.dp).clipToBounds()) { AndroidView(factory={runtime.webView},modifier=Modifier.requiredSize(1.dp)) }
    if(store.dialog == "extension-setup") key(extension, command, store.extensions.launchEpoch) {
        CommandSetup(store, extension, command) {
            if(store.extensionSetupFromRun && started) { store.extensionSetupFromRun = false; store.dialog="extension-run" }
            else close()
        }
    }
    else CommandRunner(store, extension, command, runtime, detailImages, grids, lists, details, close)
    store.extensions.prompts.current?.let { ExtensionPromptDialog(it, extension.listing.title) }
}

@Composable
internal fun ExtensionWindow(title: String, subtitle: String, close: () -> Unit, modifier: Modifier = Modifier,
                            compact: Boolean = false, onEscape: () -> Unit = close, headerless: Boolean = false,
                            headerActions: (@Composable RowScope.() -> Unit)? = null,
                            keys: ((KeyEvent, Boolean) -> Boolean)? = null,
                            content: @Composable ColumnScope.() -> Unit) {
    val escapePresses = remember { mutableMapOf<Int, Long>() }
    val focus = remember { FocusRequester() }
    var hasFocus by remember { mutableStateOf(false) }
    var directlyFocused by remember { mutableStateOf(false) }
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val menus = LocalPaletteMenus.current
    val menuOpen = menus.current != null
    LaunchedEffect(windowFocused, hasFocus, menuOpen) {
        if (windowFocused && !hasFocus && !menuOpen) { withFrameNanos { }; if (!hasFocus && menus.current == null) runCatching { focus.requestFocus() } } // The window can leave during that frame.
        if (!windowFocused) escapePresses.clear()
    }
    dev.tinycast.android.PaletteFrame(onEscape, modifier.focusRequester(focus).onFocusChanged { hasFocus = it.hasFocus; directlyFocused = it.isFocused }
        .focusable().onPreviewKeyEvent {
            val event = it.nativeKeyEvent
            if (event.keyCode != android.view.KeyEvent.KEYCODE_ESCAPE) keys?.invoke(it, directlyFocused) ?: false
            else if (event.action == android.view.KeyEvent.ACTION_DOWN) {
                if (event.repeatCount == 0) { escapePresses[event.deviceId] = event.downTime; onEscape() }; true
            } else if (escapePresses[event.deviceId] == event.downTime) { escapePresses.remove(event.deviceId); true } else false
        }, tag = "extension-palette") {
        if (!headerless) {
            Row(Modifier.fillMaxWidth().heightIn(min=PaletteTheme.header).paletteHeaderSurface().padding(end=8.dp,top=4.dp,bottom=4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onEscape, modifier = Modifier.size(48.dp).semantics { contentDescription = tr(R.string.back) }.testTag("extension-back")) { Glyph("back",PaletteTheme.ink,24) }
                Spacer(Modifier.width(2.dp))
                Text(title, fontSize = 20.sp, lineHeight = 26.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                headerActions?.invoke(this)
            }
            HorizontalDivider(color = line)
        }
        content()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExtensionSearchHeader(value: TextFieldValue, change: (TextFieldValue) -> Unit, placeholder: String, tag: String,
                                  back: () -> Unit, keys: ((KeyEvent) -> Boolean)? = null, trailing: @Composable RowScope.() -> Unit = {}) {
    val focus = remember { FocusRequester() }
    val wide = dev.tinycast.android.LocalPaletteWide.current
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val view = LocalView.current
    var requested by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(Unit) { focus.requestFocus() }
    val ime = WindowInsets.isImeVisible
    LaunchedEffect(wide, ime, requested, focused, windowFocused) {
        if(wide && !requested && focused && windowFocused) {
            withFrameNanos { }
            keyboard?.hide()
            androidx.core.view.ViewCompat.getWindowInsetsController(view)?.hide(androidx.core.view.WindowInsetsCompat.Type.ime())
        }
    }
    Row(Modifier.fillMaxWidth().heightIn(min=PaletteTheme.header).paletteHeaderSurface().padding(end=8.dp,top=4.dp,bottom=4.dp),verticalAlignment=Alignment.CenterVertically) {
        IconButton(onClick=back,modifier=Modifier.size(48.dp).semantics{contentDescription=tr(R.string.back)}.testTag("extension-back")){Glyph("back",PaletteTheme.ink,24)}
        Spacer(Modifier.width(2.dp))
        BasicTextField(value,change,singleLine=true,textStyle=TextStyle(color=ink,fontSize=20.sp,lineHeight=26.sp),cursorBrush=SolidColor(PaletteTheme.accent),
            keyboardOptions=KeyboardOptions(autoCorrectEnabled=false,showKeyboardOnFocus=!wide || requested),
            modifier=Modifier.weight(1f).heightIn(min=48.dp).paletteFocusBookmark(focus).onFocusChanged{focused=it.isFocused}
                .onPreviewKeyEvent { keys?.invoke(it) ?: false }.testTag(tag),
            decorationBox={inner->Box(Modifier.fillMaxWidth().heightIn(min=48.dp),contentAlignment=Alignment.CenterStart){if(value.text.isEmpty())Text(placeholder,color=muted,fontSize=20.sp,lineHeight=26.sp,maxLines=1,overflow=TextOverflow.Ellipsis);inner()}})
        if(wide || ime) IconButton(onClick={
            if (ime) {
                requested=false; keyboard?.hide()
                androidx.core.view.ViewCompat.getWindowInsetsController(view)?.hide(androidx.core.view.WindowInsetsCompat.Type.ime())
            } else { requested=true;focus.requestFocus();keyboard?.show() }
        },modifier=Modifier.size(48.dp).semantics{contentDescription=if(ime)tr(R.string.extensions_hide_on_screen_keyboard) else tr(R.string.extensions_show_on_screen_keyboard)}){Glyph("keyboard",muted,16)}
        trailing()
    }
    HorizontalDivider(color=line)
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun StoreBrowser(store: PaletteStore, state: StoreBrowserState, close: () -> Unit) {
    val catalog=store.extensions
    var storeSearch by state.search
    val query = storeSearch.text
    val storeScroll = state.scroll
    var installedTab by state.installedTab
    var found by state.found
    var loading by state.loading
    var error by state.error
    var pending by state.pending
    var removing by state.removing
    var page by state.page
    var retry by state.retry
    var installTarget by state.installTarget
    var recorded by state.recorded
    val window = LocalWindowInfo.current
    val view = LocalView.current
    LaunchedEffect(catalog.installed,catalog.busy){if(installTarget!=null&&catalog.busy==null&&catalog.error==null&&catalog.installed.any{it.listing.id==installTarget}){installedTab=true;installTarget=null}}
    LaunchedEffect(query,page,retry,installedTab){
        if(!installedTab){
            val request = Triple(query,page,retry)
            if(state.lastRequest == request) return@LaunchedEffect
            loading=true;error=null
            try { delay(250); val next=catalog.search(query,page); found=if(page==1)next else (found+next).distinctBy{it.id}; state.lastRequest=request }
            catch(e:CancellationException){throw e}catch(e:Throwable){error=storeProblem(e) ?: KeptText(R.string.extensions_could_not_reach_raycast_store)}finally{loading=false}
        }
    }
    if (recorded != null) {
        val target = recorded!!
        ExtensionRecordedTests(store, target, { state.recorded.value === target }, {
            if (state.recorded.value === target) state.recorded.value = null
        })
        return
    }
    if (pending != null || removing != null) {
        val installing = pending
        val uninstalling = removing
        val title = if (installing != null) tr(R.string.extensions_install, installing.title) else tr(R.string.extensions_uninstall, uninstalling!!.listing.title)
        val review = remember(installing, uninstalling) { StoreSurfaceLifetime() }
        DisposableEffect(review) { onDispose { review.active = false } }
        fun currentReview() = review.active && store.dialog == "extensions" && recorded == null &&
            window.isWindowFocused && view.isAttachedToWindow && view.hasWindowFocus() &&
            pending === installing && removing === uninstalling
        fun cancelReview() { if (currentReview()) { pending = null; removing = null } }
        ExtensionWindow(title, tr(R.string.extensions_review_extension_access), ::cancelReview) {
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(18.dp).testTag("extension-review")) {
                Text(if (installing != null) tr(R.string.extensions_this_installs_third_party_javascript_from)
                    else tr(R.string.extensions_its_commands_preferences_sign_ins_and_local), color = muted, fontSize = 13.sp, lineHeight = 20.sp)
            }
            Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = ::cancelReview) { Text(tr(R.string.cancel)) }
                Button(onClick = {
                    if (!currentReview() || catalog.busy != null || store.backupBusy) return@Button
                    if (installing != null) { pending = null; installTarget = installing.id; store.installExtension(installing) }
                    else uninstalling?.let { removing = null; store.uninstallExtension(it) }
                }, enabled = catalog.busy == null && !store.backupBusy, modifier = Modifier.testTag(if(installing!=null) "confirm-install" else "confirm-uninstall")) { Text(if(installing!=null) tr(R.string.extensions_install_extension) else tr(R.string.extensions_uninstall_2)) }
            }
        }
        return
    }
    val surface = remember { StoreSurfaceLifetime() }
    DisposableEffect(surface) { onDispose { surface.active = false } }
    fun listCurrent() = surface.active && store.dialog == "extensions" && recorded == null && pending == null && removing == null &&
        window.isWindowFocused && view.isAttachedToWindow && view.hasWindowFocus()
    fun extensionCurrent(extension: InstalledExtension) = listCurrent() && catalog.busy == null && !store.backupBusy && catalog.installed.any { it === extension }
    fun closeList() { if (listCurrent()) close() }
    // Large text on a phone leaves no room for the tabs beside the search or for a button beside a title.
    val stacked = androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.3f && !dev.tinycast.android.LocalPaletteWide.current
    val tabs: @Composable () -> Unit = {
        TextButton(onClick={if(listCurrent())installedTab=false},modifier=Modifier.heightIn(min=48.dp).testTag("store-browse")){Text(tr(R.string.extensions_store),fontSize=11.sp,color=if(!installedTab)ink else muted)}
        TextButton(onClick={if(listCurrent())installedTab=true},modifier=Modifier.heightIn(min=48.dp).testTag("store-installed")){Text(tr(R.string.extensions_installed),fontSize=11.sp,color=if(installedTab)ink else muted)}
    }
    val note: @Composable (Modifier) -> Unit = { Text(tr(R.string.extensions_native_lists_grids_details_forms_clipboard),color=muted,fontSize=10.sp,lineHeight=15.sp,modifier=it) }
    ExtensionWindow("Raycast Store",tr(R.string.extensions_install_real_store_bundles_android),::closeList,headerless=true){
        ExtensionSearchHeader(storeSearch, { next -> if(listCurrent()) { if(next.text != query) page=1; storeSearch=next } }, if(installedTab) tr(R.string.extensions_search_installed_extensions) else tr(R.string.extensions_search_raycast_store), "store-search", ::closeList) {
            if(loading) CircularProgressIndicator(Modifier.size(16.dp),strokeWidth=2.dp)
            if(!stacked) tabs()
        }
        if(stacked) Row(Modifier.fillMaxWidth().padding(horizontal=8.dp)) { tabs() }
        val visibleError=(error ?: catalog.failure)?.text
        if(visibleError!=null) Row(Modifier.fillMaxWidth().padding(18.dp),verticalAlignment=Alignment.CenterVertically){Text(visibleError,color=MaterialTheme.colorScheme.error,fontSize=12.sp,modifier=Modifier.weight(1f));TextButton(onClick={if(listCurrent())retry++}){Text(tr(R.string.extensions_retry))}}
        LazyColumn(state=storeScroll,modifier=Modifier.weight(1f).fillMaxWidth().testTag("store-results"),contentPadding=PaddingValues(18.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
            if (!catalog.inventoryReady) {
                item { Text(tr(R.string.loading_installed_extensions), color = muted, modifier = Modifier.padding(16.dp)) }
            } else if(installedTab){
                if(catalog.installed.isEmpty())item{Text(tr(R.string.extensions_installed_extensions_will_appear_here_browse),color=muted,modifier=Modifier.padding(16.dp))}
                items(catalog.installed.filter { query.isBlank() || (it.listing.title+" "+it.listing.author+" "+it.commands.joinToString { c->c.title }).contains(query,true) },key={it.listing.id}){ext->
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(card).padding(16.dp)){
                        Text(ext.listing.title,fontSize=17.sp,fontWeight=FontWeight.Medium)
                        Text(trCount(R.plurals.extensions_commands, ext.commands.size, ext.listing.author),color=muted,fontSize=11.sp)
                        FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
                            TextButton(onClick={if(extensionCurrent(ext))pending=ext.listing},enabled=extensionCurrent(ext),modifier=Modifier.heightIn(min=48.dp)){Text(tr(R.string.extensions_update_from_store),fontSize=14.sp,lineHeight=20.sp)}
                            TextButton(onClick={if(extensionCurrent(ext))removing=ext},enabled=extensionCurrent(ext),modifier=Modifier.heightIn(min=48.dp).testTag("uninstall-${ext.listing.name}")){Text(tr(R.string.extensions_uninstall_2),color=muted,fontSize=14.sp,lineHeight=20.sp)}
                            ExtensionAccessButton(store,ext){extensionCurrent(ext)}
                            ExtensionAiAccessButton(store,ext){extensionCurrent(ext)}
                            OutlinedButton(onClick={if(extensionCurrent(ext)){storeSearch=storeSearch.copy(composition=null);recorded=ext}},enabled=extensionCurrent(ext),
                                shape=RoundedCornerShape(10.dp),modifier=Modifier.heightIn(min=48.dp).testTag("recorded-tests-${ext.listing.name}")){Text(tr(R.string.extensions_recorded_tests),fontSize=14.sp,lineHeight=20.sp)}
                        }
                        ext.commands.forEach{command->
                            Row(Modifier.fillMaxWidth().heightIn(min=48.dp).clickable(enabled=extensionCurrent(ext),role=Role.Button){if(extensionCurrent(ext))store.openExtension(ext,command)}.padding(vertical=10.dp).testTag("extension-command-${command.name}"),verticalAlignment=Alignment.CenterVertically){
                                Glyph("terminal",ink,17);Spacer(Modifier.width(10.dp));val hint: @Composable () -> Unit = { Text(if(command.mode=="menu-bar")tr(R.string.extensions_desktop_only) else if(dev.tinycast.android.LocalPaletteWide.current)tr(R.string.extensions_run_2) else tr(R.string.run),fontSize=12.sp,lineHeight=18.sp,color=muted) }
                                Column(Modifier.weight(1f)) { Text(command.title,fontSize=14.sp,lineHeight=22.sp); if(stacked) hint() }
                                if(!stacked) { Spacer(Modifier.width(8.dp)); hint() }
                            }
                        }
                    }
                }
            }else{
                items(found,key={it.id}){ext->
                    val installed=catalog.installed.any{it.listing.id==ext.id}
                    val install: @Composable (Modifier) -> Unit = { place ->
                        Button(onClick={if(listCurrent()&&catalog.busy==null&&!store.backupBusy)pending=ext},enabled=catalog.busy==null&&!store.backupBusy,modifier=place.testTag("install-${ext.name}")){
                            Text(if(catalog.busy==ext.id)tr(R.string.extensions_installing) else if(installed)tr(R.string.extensions_update) else tr(R.string.extensions_install_2),fontSize=12.sp)
                        }
                    }
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(card).padding(16.dp).testTag("store-item-${ext.name}")){
                        Row(verticalAlignment=Alignment.CenterVertically){
                            Box(Modifier.size(38.dp).background(ink.copy(alpha=.1f),RoundedCornerShape(10.dp)),contentAlignment=Alignment.Center){Glyph("extension",ink,22)}
                            Spacer(Modifier.width(12.dp));Column(Modifier.weight(1f)){
                                Text(ext.title,fontSize=16.sp,fontWeight=FontWeight.Medium)
                                Text(trCount(R.plurals.extensions_commands, ext.commandCount, ext.author),color=muted,fontSize=11.sp,lineHeight=17.sp)
                            }
                            if(!stacked) install(Modifier)
                        }
                        Text(ext.description,color=muted,fontSize=12.sp,lineHeight=18.sp,maxLines=3,overflow=TextOverflow.Ellipsis,modifier=Modifier.padding(top=10.dp))
                        if(stacked) install(Modifier.padding(top=8.dp).align(Alignment.End))
                    }
                }
                if(found.isNotEmpty())item{TextButton(onClick={if(listCurrent())page++},enabled=!loading){Text(tr(R.string.load_more))}}
                if(!loading&&found.isEmpty()&&error==null)item{Text(tr(R.string.extensions_no_extensions_found_try_another_search),color=muted)}
            }
            if(stacked) item { note(Modifier) }
        }
        if(!stacked) { HorizontalDivider(color=line); note(Modifier.padding(18.dp,12.dp)) }
    }

}

@Composable
private fun CommandSetup(store:PaletteStore,extension:InstalledExtension,command:ExtensionCommand,close:()->Unit){
    val setupEpoch=remember(extension,command){store.extensions.launchEpoch}
    var attached by remember { mutableStateOf(true) }
    DisposableEffect(Unit) { onDispose { attached = false } }
    fun currentSetup(): Boolean {
        val running = store.extensions.running
        return attached && store.dialog == "extension-setup" && store.extensions.launchEpoch == setupEpoch &&
            running?.first === extension && running?.second === command
    }
    val fields=extension.fields(command)
    val args=command.definition.optJSONArray("arguments").objects()
    var preferences by remember{mutableStateOf(store.extensions.preferences(extension,command))}
    var arguments by remember{mutableStateOf(store.extensions.arguments)}
    var message by remember{mutableStateOf<KeptText?>(null)}
    var missing by remember { mutableStateOf(emptySet<String>()) }
    ExtensionWindow(command.title,tr(R.string.extensions_arguments_preferences, extension.listing.title),{ if (currentSetup()) close() }){
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp).testTag("extension-configuration"),verticalArrangement=Arrangement.spacedBy(16.dp)){
            args.forEach { f -> val name = f.getString("name")
                key("argument", name) { Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val fieldError = if ("argument:$name" in missing) tr(R.string.extensions_this_field_is_required) else ""
                    ExtensionFieldLabel(name, "argument-title-$name")
                    OutlinedTextField(arguments[name].orEmpty(), { next ->
                        if (currentSetup() && command.definition.optJSONArray("arguments").objects().any { it.optString("name") == name }) {
                            arguments = arguments + (name to next); missing = missing - "argument:$name"; message = null
                        }
                    }, placeholder = { Text(f.optString("placeholder")) }, singleLine = true, isError = fieldError.isNotBlank(),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).paletteFocusBookmark().testTag("argument-$name")
                            .semantics { contentDescription = name; if (fieldError.isNotBlank()) error(fieldError) })
                    ExtensionFieldFeedback(fieldError, "", "argument-$name")
                } }
            }
            fields.forEach{f->val name=f.getString("name");val label=f.optString("title",name);val value=preferences.opt(name)
                val type = f.optString("type")
                fun currentField() = if (currentSetup()) extension.fields(command).firstOrNull { it.optString("name") == name && it.optString("type") == type } else null
                fun change(v:Any){if (currentField() != null) { preferences=JSONObject(preferences.toString()).put(name,v); missing=missing-"preference:$name"; message=null }}
                key("preference", name, type) { Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val fieldError = if ("preference:$name" in missing) tr(R.string.extensions_this_field_is_required) else ""
                    when(type){
                        "checkbox"->{
                            val checkboxLabel = f.optString("label", label)
                            if (label != checkboxLabel) ExtensionFieldLabel(label, "preference-title-$name")
                            ExtensionCheckboxRow(checkboxLabel, value == true, { change(it) },
                                Modifier.paletteFocusBookmark().testTag("preference-checkbox-$name"))
                        }
                        "dropdown"->{
                            var menuOwner by remember { mutableStateOf<Any?>(null) }
                            val menu = menuOwner
                            DisposableEffect(Unit) { onDispose { menuOwner = null } }
                            val options = f.optJSONArray("data").objects().mapIndexedNotNull { index, option ->
                                val optionValue = option.opt("value") as? String ?: return@mapIndexedNotNull null
                                FormChoice("preference-$name-$index", optionValue, (option.opt("title") as? String).orEmpty().ifBlank { tr(R.string.extensions_untitled_option) })
                            }
                            val selected = if (value == null || value == JSONObject.NULL) "" else value.toString()
                            val selectedTitle = formChoiceTitle(selected, options)
                            ExtensionFieldLabel(label, "preference-title-$name")
                            Box(Modifier.fillMaxWidth()) {
                                OutlinedButton(onClick = { if (currentField() != null) menuOwner = Any() }, enabled = options.isNotEmpty(),
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).paletteFocusBookmark().testTag("preference-choice-$name")
                                        .semantics { contentDescription = label; stateDescription = selectedTitle }) {
                                    Text(selectedTitle, fontSize = 14.sp, lineHeight = 20.sp)
                                }
                                PaletteChoiceMenu(menu != null, { if (menuOwner === menu) menuOwner = null }, options.map { option ->
                                    PaletteChoice("preference-option-$name-${option.nativeId}-${option.value}", option.title,
                                        checked = selected == option.value, labelLines = Int.MAX_VALUE, activateBeforeDismiss = true) choose@{
                                        if (menu == null || menuOwner !== menu) return@choose
                                        val current = currentField()?.optJSONArray("data").objects().any {
                                            it.opt("value") == option.value && (it.opt("title") as? String).orEmpty().ifBlank { tr(R.string.extensions_untitled_option) } == option.title
                                        }
                                        menuOwner = null
                                        if (current) change(option.value)
                                    }
                                }, title = label, searchable = options.size > LONG_CHOICE_LIST, list = MenuList.OPTIONS)
                            }
                            if (options.isEmpty()) Text(tr(R.string.extensions_no_choices_available), color = muted, fontSize = 13.sp, lineHeight = 20.sp)
                        }
                        else->{
                            ExtensionFieldLabel(label, "preference-title-$name")
                            OutlinedTextField(if(value==null||value==JSONObject.NULL)"" else value.toString(),{change(it)},
                                placeholder = { Text(f.optString("placeholder")) }, singleLine=true, isError = fieldError.isNotBlank(),
                                visualTransformation=if(type=="password")PasswordVisualTransformation()else VisualTransformation.None,
                                keyboardOptions=if(type=="password")KeyboardOptions(keyboardType=KeyboardType.Password,autoCorrectEnabled=false)else KeyboardOptions.Default,
                                modifier=Modifier.fillMaxWidth().heightIn(min = 56.dp).paletteFocusBookmark().testTag("preference-$name")
                                    .semantics { contentDescription = label; if (fieldError.isNotBlank()) error(fieldError) })
                        }
                    }
                    ExtensionFieldFeedback(fieldError, (f.opt("description") as? String).orEmpty(), "preference-$name")
                } }
            }
            message?.let{Text(it.text,color=MaterialTheme.colorScheme.error,fontSize=13.sp,lineHeight=20.sp,modifier=Modifier.testTag("extension-configuration-error"))}
        }
        Button(onClick={
            if (!currentSetup()) return@Button
            val missingArgs=command.definition.optJSONArray("arguments").objects().filter{it.optBoolean("required")&&arguments[it.getString("name")].isNullOrBlank()}
            val missingPrefs=extension.fields(command).filter{
                val value=preferences.opt(it.getString("name"))
                it.optBoolean("required")&&it.optString("type")!="checkbox"&&(value==null||value==JSONObject.NULL||value.toString().isBlank())
            }
            missing = missingArgs.map { "argument:${it.getString("name")}" }.toSet() + missingPrefs.map { "preference:${it.getString("name")}" }
            if(missing.isNotEmpty())message=KeptText(R.string.extensions_complete_the_required_arguments_and)
            else try {
                if(store.extensions.launchConfigured(extension,command,preferences,arguments,setupEpoch)) {
                    store.extensionSetupFromRun=false;store.dialog="extension-run"
                }
            } catch(failure:Exception) { message=KeptText(R.string.extensions_could_not_start_this_command_check_its) }
        },modifier=Modifier.fillMaxWidth().paletteFooterSurface().padding(20.dp).heightIn(min=48.dp).testTag("run-extension-setup")){Text(tr(R.string.extensions_run_command),fontSize=14.sp,lineHeight=20.sp)}
    }
}

internal fun extensionSearchText(title: String, subtitle: String, keywords: JSONArray?): String = buildString {
    append(title)
    append(' ')
    append(subtitle)
    if (keywords != null) for (index in 0 until keywords.length()) {
        val keyword = keywords.opt(index) as? String ?: continue
        append(' ')
        append(keyword)
    }
}

internal fun JSONObject.props()=optJSONObject("props")?:JSONObject()
internal fun JSONObject.children()=optJSONArray("children").objects()
internal fun JSONObject.handle(name:String)=props().optJSONObject(name)?.optString("\$fn")
internal fun JSONObject.nodes(type:String):List<JSONObject> = (if(optString("type")==type)listOf(this)else emptyList()) + children().flatMap{it.nodes(type)}
/** A large view sends an item's panel as text. It is read once, when the item is chosen. */
internal fun JSONObject.actionPanel():JSONObject? = when(val panel=props().opt("actions")) {
    is JSONObject -> panel
    is String -> runCatching { JSONObject(panel) }.getOrNull()?.also { props().put("actions",it) }
    else -> null
}
internal fun JSONObject.actions():List<JSONObject> = actionPanel()?.nodes("Action").orEmpty()
internal fun activeRoot(tree:JSONObject?):JSONObject? {
    if(tree==null)return null
    val screens=tree.nodes("__screen");val active=screens.lastOrNull{it.props().optBoolean("active")}
    val start=active ?: tree
    fun find(node:JSONObject):JSONObject? { if(node.optString("type") in listOf("List","Grid","Detail","Form"))return node;return node.children().firstNotNullOfOrNull{find(it)} }
    return find(start)
}

/** The name of a view that rendered but has no native counterpart, such as a menu bar item. */
internal fun unsupportedView(tree:JSONObject?):String? = if(tree==null||activeRoot(tree)!=null)null
    else (tree.nodes("__screen").lastOrNull{it.props().optBoolean("active")}?:tree).children().firstOrNull()?.optString("type")?.takeIf{it.isNotBlank()&&!it.startsWith("__")&&!it.startsWith("#")}

private class CommandChromeLifetime { var active = true }

private class PasteCopyLifetime { var active = true; var consumed = false }

@Composable
private fun ColumnScope.PasteCopyFallback(catalog: ExtensionCatalog, offer: ExtensionCatalog.PasteCopyOffer,
                                          isCurrent: () -> Boolean, close: () -> Unit) {
    val lifetime = remember(offer) { PasteCopyLifetime() }
    val context = LocalContext.current
    val window = LocalWindowInfo.current
    val view = LocalView.current
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    DisposableEffect(offer) { onDispose { lifetime.active = false; catalog.clearPasteCopy(expected = offer) } }
    LaunchedEffect(offer) {
        if (window.isWindowFocused && isCurrent()) { focus.clearFocus(force = true); keyboard?.hide() }
    }
    fun current(): Boolean = lifetime.active && !lifetime.consumed && window.isWindowFocused &&
        view.isAttachedToWindow && view.hasWindowFocus() &&
        isCurrent() && catalog.isCurrentPasteCopy(offer)
    val title = when (offer.status) {
        ExtensionCatalog.PasteCopyStatus.READY -> tr(R.string.extensions_paste_is_unavailable)
        ExtensionCatalog.PasteCopyStatus.COPIED -> tr(R.string.extensions_result_copied)
        ExtensionCatalog.PasteCopyStatus.FAILED -> tr(R.string.extensions_couldnt_copy_this_result)
    }
    val message = when (offer.status) {
        ExtensionCatalog.PasteCopyStatus.READY -> tr(R.string.extensions_copy_the_result_then_return_to_your_app_and)
        ExtensionCatalog.PasteCopyStatus.COPIED -> tr(R.string.extensions_return_to_your_app_and_paste_it_yourself)
        ExtensionCatalog.PasteCopyStatus.FAILED -> tr(R.string.extensions_return_to_your_app_you_can_run_the_command)
    }
    Column(Modifier.weight(1f).fillMaxWidth().testTag("extension-paste-fallback")) {
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(title, fontSize = 18.sp, lineHeight = 26.sp, color = ink, modifier = Modifier.testTag("extension-paste-title"))
            Text(message, fontSize = 14.sp, lineHeight = 22.sp, color = muted, modifier = Modifier.testTag("extension-paste-message"))
        }
        val copyButton: @Composable (Modifier) -> Unit = { modifier ->
            Button(onClick = {
                if (current()) {
                    lifetime.consumed = true
                    catalog.copyPasteResult(offer) { text ->
                        context.getSystemService(android.content.ClipboardManager::class.java)
                            .setPrimaryClip(android.content.ClipData.newPlainText(offer.extension.listing.title, text))
                    }
                }
            }, enabled = current(), shape = RoundedCornerShape(10.dp),
                modifier = modifier.heightIn(min = 48.dp).testTag("extension-paste-copy")) {
                Text(tr(R.string.extensions_copy_result_instead), fontSize = 14.sp, lineHeight = 20.sp)
            }
        }
        val returnButton: @Composable (Modifier) -> Unit = { modifier ->
            OutlinedButton(onClick = { if (current()) { lifetime.consumed = true; close() } }, enabled = current(), shape = RoundedCornerShape(10.dp),
                modifier = modifier.heightIn(min = 48.dp).testTag("extension-paste-return")) {
                Text(tr(R.string.extensions_return_text), fontSize = 14.sp, lineHeight = 20.sp)
            }
        }
        val ready = offer.status == ExtensionCatalog.PasteCopyStatus.READY
        if (dev.tinycast.android.LocalPaletteWide.current) {
            Row(Modifier.fillMaxWidth().paletteFooterSurface().padding(20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (ready) copyButton(Modifier.weight(1f))
                returnButton(Modifier.weight(1f))
            }
        } else {
            Column(Modifier.fillMaxWidth().paletteFooterSurface().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (ready) copyButton(Modifier.fillMaxWidth())
                returnButton(Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun CommandRunner(store:PaletteStore,extension:InstalledExtension,command:ExtensionCommand,
                          runtime:ExtensionRuntime,detailImages:ExtensionDetailImages,gridStates:MutableMap<String,ExtensionGridState>,
                          listStates:MutableMap<String,ExtensionListState>,detailStates:MutableMap<String,ScrollState>,closeRoute:()->Unit){
    val view = LocalView.current
    val catalog=store.extensions
    val launchEpoch=remember(runtime){catalog.launchEpoch}
    val chrome=remember(runtime){CommandChromeLifetime()}
    DisposableEffect(chrome) { onDispose { chrome.active = false } }
    fun currentChrome(): Boolean = chrome.active && store.dialog == "extension-run" &&
        catalog.launchEpoch == launchEpoch && catalog.running?.first === extension && catalog.running?.second === command
    val close: () -> Unit = { if (currentChrome()) closeRoute() }
    fun configure() {
        if (currentChrome() && catalog.pasteCopyOffer == null && runtime.isCurrentInvocation()) {
            store.extensionSetupFromRun=true;store.dialog="extension-setup"
        }
    }
    if(command.mode !in listOf("view","no-view")){
        ExtensionWindow(command.title,extension.listing.title,close){Text(tr(R.string.extensions_this_command_needs_a_desktop_menu_bar_it_can),color=muted,fontSize=15.sp,modifier=Modifier.padding(24.dp))}
        return
    }
    fun canReturnCompletedCommand(): Boolean {
        val running = catalog.running
        return command.mode == "no-view" && currentChrome() && catalog.pasteCopyOffer == null &&
            catalog.launchEpoch == launchEpoch && running != null && running.first === extension && running.second === command &&
            catalog.runtimeReady && catalog.runtimeError == null && activeRoot(catalog.runtimeTree) == null && runtime.isCurrentInvocation()
    }
    fun liveRoot():JSONObject? {
        val running=catalog.running
        if(!currentChrome() || catalog.pasteCopyOffer != null || running?.first!==extension || running?.second!==command || catalog.runtimeError!=null) return null
        return activeRoot(catalog.runtimeTree)
    }
    val context=LocalContext.current
    val root=activeRoot(catalog.runtimeTree)
    val pasteCopy = catalog.pasteCopyOffer?.takeIf { catalog.isCurrentPasteCopy(it) }
    val failed=catalog.runtimeError!=null
    val formSubmission = remember(runtime, root?.optString("id")) { FormSubmitPreparation() }
    val listState = listStates.getOrPut(root?.optString("id").orEmpty()) { ExtensionListState() }
    var listSearch by listState::search
    val query = listSearch.text
    val menu = remember { ExtensionActionMenuState() }
    val shortcutPresses = remember { mutableMapOf<Pair<Int, Int>, Long>() }
    val rows = extensionListRows(root, query)
    val item=rows.getOrNull(listState.selected(rows))
    val actionScope=extensionActionScope(root,item,rows.size,query)
    val primary=actionScope.primary
    fun liveRows(): List<JSONObject> {
        val liveRoot = liveRoot() ?: return emptyList()
        if (liveRoot.optString("type") != "List" || liveRoot.optString("id") != root?.optString("id")) return emptyList()
        return extensionListRows(liveRoot, listState.search.text)
    }
    fun liveActionScope(): ExtensionActionScope {
        val liveRoot = liveRoot() ?: return ExtensionActionScope("", "", emptyList())
        if (liveRoot.optString("id") != root?.optString("id") || liveRoot.optString("type") != root?.optString("type")) return ExtensionActionScope("", "", emptyList())
        if (liveRoot.optString("type") != "List") return extensionActionScope(liveRoot,null,0,"")
        val liveRows = liveRows()
        return extensionActionScope(liveRoot,liveRows.getOrNull(listState.selected(liveRows)),liveRows.size,listState.search.text)
    }
    fun notifyCurrentSelection() {
        val currentRoot = liveRoot() ?: return
        if (catalog.runtimeError != null || currentRoot.optString("type") != "List" || currentRoot.optString("id") != root?.optString("id")) return
        val callback = currentRoot.handle("onSelectionChange") ?: return
        val currentRows = liveRows()
        val id = currentRows.getOrNull(listState.selected(currentRows))?.props()?.opt("id") as? String
        listState.selectionDelivery.deliver(currentRoot.optString("id"), id) {
            runtime.dispatch(callback, JSONArray().put(id ?: JSONObject.NULL))
        }
    }
    fun action(a: JSONObject?, expected: ExtensionActionScope? = null) {
        val live = liveActionScope()
        var current = if(expected == null || (expected.rootId == live.rootId && expected.owner == live.owner)) {
            if (liveRoot()?.optString("type") == "Form" && isFormSubmit(a)) liveFormSubmitAction(live.rootId, a, liveRoot()) else live.resolve(a)
        } else null
        if (catalog.runtimeError == null && current != null) {
            if (liveRoot()?.optString("type") == "Form" && isFormSubmit(current)) {
                if (formSubmitBlocked(liveRoot(), current) || !formSubmission.prepare()) { menu.close(); return }
                val after = liveActionScope()
                current = if (after.rootId == live.rootId && after.owner == live.owner) liveFormSubmitAction(live.rootId, current, liveRoot()) else null
                if (current == null || formSubmitBlocked(liveRoot(), current)) { menu.close(); return }
            }
            listState.search = listState.search.copy(composition = null)
            // Queue selection before activation, including back-to-back keys
            // before Compose's selection effect can run. JS refs see this first.
            notifyCurrentSelection()
            menu.perform(current, live, runtime::choose)
        } else menu.close()
    }
    fun activateCurrent() {
        if (root?.optString("type") != "List" || !listState.search.isConverting(view)) action(liveActionScope().primary)
    }
    fun showActions() {
        // The menu belongs to the row it opened on, wherever later rows move that row.
        liveRows().let { if (it.isNotEmpty()) listState.choose(listState.selected(it), it) }
        menu.show()
    }
    fun moveSelection(delta: Int) {
        val current = liveRows()
        if (current.isEmpty()) return
        val next = (listState.selected(current) + delta).coerceIn(0, current.lastIndex)
        listState.choose(next, current)
        if (listState.detailOnly) listState.detailRowId = current[next].optString("id")
        notifyCurrentSelection()
    }
    fun back() {
        if (!currentChrome()) return
        if (catalog.pasteCopyOffer != null) { close(); return }
        if (root?.optString("type") == "List" && listState.detailOnly) {
            listState.detailRowId = null
            listState.detailOnly = false
        } else if (catalog.runtimeError != null) close()
        else if (catalog.navigationDepth > 1) runtime.back() else close()
    }
    LaunchedEffect(root?.optString("id"), item?.props()?.optString("id"), root?.handle("onSelectionChange"), failed) {
        if (!failed) notifyCurrentSelection()
    }
    fun defaultKeys(event: KeyEvent): Boolean = with(event) {
        if(!currentChrome() || catalog.pasteCopyOffer!=null || catalog.runtimeError!=null || root?.optString("type")=="Grid" || type!=KeyEventType.KeyDown)false else {
        val eventRows=if(key in listOf(Key.DirectionDown,Key.DirectionUp)) liveRows() else emptyList()
        when{
            key==Key.K&&isCtrlPressed->{if(liveActionScope().entries.isNotEmpty())showActions();true}
            key==Key.P&&isCtrlPressed&&root?.let(::searchDropdown)!=null->{listState.dropdown.open=true;true}
            key==Key.DirectionDown&&eventRows.isNotEmpty()->{moveSelection(1);true}
            key==Key.DirectionUp&&eventRows.isNotEmpty()->{moveSelection(-1);true}
            key in listOf(Key.Enter, Key.NumPadEnter)&&root?.optString("type")!="Form"->{
                // An Enter still held from the screen before chose nothing here.
                if(nativeKeyEvent.repeatCount==0)activateCurrent();true
            }
            else->false
        }
        }
    }
    ExtensionWindow((if(pasteCopy==null)root?.props()?.opt("navigationTitle") as? String else null)?.takeIf { it.isNotBlank() } ?: command.title,extension.listing.title,close,
        compact=true,onEscape=::back,headerless=pasteCopy==null && !failed && root?.optString("type") in listOf("Grid","List"),
        keys={ event, frameFocused ->
            // Descendant buttons and links own their normal Enter/arrow keys.
            // Search receives the same list navigation explicitly below.
            val press = event.nativeKeyEvent; val pressed = press.deviceId to press.keyCode
            val live = if (root?.optString("type") != "Grid" && catalog.runtimeError == null) liveActionScope() else null
            val shortcut = live?.shortcutAction(press, root?.optString("type") == "Form")
            // Submitting moves focus, possibly to a button, and an Enter released there would click it.
            // The shortcut therefore owns its repeats and its release as well.
            if (shortcutPresses[pressed] == press.downTime) { if (press.action == android.view.KeyEvent.ACTION_UP) shortcutPresses.remove(pressed); true }
            else if (shortcut != null) { shortcutPresses[pressed] = press.downTime; action(shortcut, live); true }
            else if (frameFocused || (event.isCtrlPressed && event.key in listOf(Key.K, Key.P))) defaultKeys(event) else false
        },headerActions={
        if(failed || pasteCopy!=null)TextButton(onClick=close,modifier=Modifier.testTag("extension-error-close")){Text(tr(R.string.close),fontSize=11.sp)}
        else {
            if(catalog.navigationDepth>1)TextButton(onClick={if(currentChrome())runtime.back()}){Text(tr(R.string.back),fontSize=11.sp)}
            TextButton(onClick=::configure, modifier=Modifier.testTag("extension-preferences")){Text(tr(R.string.preferences),fontSize=11.sp)}
        }
    }){
        if(pasteCopy!=null){
            PasteCopyFallback(catalog,pasteCopy,{ currentChrome() && !store.backupBusy },close)
        }else if(catalog.runtimeError!=null){
            val engineProblem = catalog.runtimeEngineProblem
            if (engineProblem != null) EngineRecovery(catalog, engineProblem, { currentChrome() && !store.backupBusy }, close)
            else Column(Modifier.weight(1f).padding(24.dp).verticalScroll(rememberScrollState())){Text(tr(R.string.extensions_this_command_stopped),fontSize=17.sp,color=ink);Text(catalog.runtimeError!!,color=muted,fontSize=12.sp,lineHeight=19.sp,modifier=Modifier.padding(top=15.dp).testTag("extension-error"))}
        }else if(root==null){
            Column(Modifier.weight(1f).fillMaxWidth().testTag("extension-completion")) {
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),verticalArrangement=Arrangement.Center,horizontalAlignment=Alignment.CenterHorizontally){
                    val unsupported=if(catalog.runtimeReady && command.mode == "view")unsupportedView(catalog.runtimeTree) else null
                    if(!catalog.runtimeReady)CircularProgressIndicator(Modifier.size(30.dp))else if(unsupported==null)Glyph("extension",ink,36)
                    Text(catalog.runtimeStatus,fontSize=16.sp,color=ink,textAlign=TextAlign.Center,modifier=Modifier.padding(top=20.dp).testTag("extension-status"))
                    unsupported?.let {
                        Text(tr(R.string.extensions_droidcast_cannot_show_this_commands_view, it),color=muted,fontSize=13.sp,lineHeight=20.sp,textAlign=TextAlign.Center,modifier=Modifier.padding(top=10.dp).testTag("extension-unsupported-view"))
                    }
                    if(catalog.runtimeReady && command.mode != "no-view")
                        Text(tr(R.string.extensions_escape_to_return_to_the_palette),color=muted,fontSize=12.sp,modifier=Modifier.padding(top=10.dp))
                }
                if(catalog.runtimeReady && command.mode == "no-view") {
                    Row(Modifier.fillMaxWidth().padding(horizontal=24.dp,vertical=12.dp),horizontalArrangement=Arrangement.Center) {
                        CompletionReturn(::canReturnCompletedCommand, close)
                    }
                }
            }
        }else when(root.optString("type")){
            "Grid" -> Box(Modifier.weight(1f).fillMaxWidth()) {
                val state = gridStates.getOrPut(root.optString("id")) { ExtensionGridState() }
                NativeExtensionGrid(state, { liveRoot()?.takeIf { it.optString("type")=="Grid" } }, detailImages, extension.listing.title, catalog.runtimeStatus, context.getSharedPreferences("extension-${extension.listing.id}", android.content.Context.MODE_PRIVATE), command.name, { handle,args -> if(liveRoot()?.optString("type")=="Grid")runtime.dispatch(handle,args) }, { handle,args -> if(liveRoot()?.optString("type")=="Grid")runtime.choose(handle,args) }, back=::back, configure=::configure)
            }
            "List"->{
                val roomy=dev.tinycast.android.LocalPaletteWide.current && LocalDensity.current.fontScale<=1.3f
                val filter: @Composable () -> Unit = { ExtensionSearchDropdown(root,listState.dropdown,
                    context.getSharedPreferences("extension-${extension.listing.id}", android.content.Context.MODE_PRIVATE),command.name,detailImages,
                    if(roomy)160.dp else 280.dp,null,listState::startOver,{ handle,args -> if(liveRoot()?.optString("type")=="List")runtime.dispatch(handle,args) }) }
                NativeExtensionList(root, rows, listState, runtime, detailImages, ::liveRoot, ::liveRows,
                    select = { expected ->
                        val currentRows = liveRows()
                        val current = currentRows.indexOfFirst { it.optString("id") == expected.optString("id") &&
                            it.props().opt("title") == expected.props().opt("title") }
                        if (current < 0) false else { listState.choose(current, currentRows); notifyCurrentSelection(); true }
                    }, dispatch = { handle, args -> runtime.dispatch(handle, args) }, choose = { handle, args -> runtime.choose(handle, args) }, status = { if(currentChrome())catalog.runtimeSaid = it },
                    empty = { modifier -> NativeExtensionEmptyView(extensionEmptyView(root,0,query),root.props().optBoolean("isLoading") && query.isEmpty(),detailImages,
                        "extension-list-empty", modifier) }, modifier = Modifier.weight(1f).fillMaxWidth(), searchHeader = {
                ExtensionSearchHeader(listSearch,{next->
                    val current = liveRoot()?.takeIf { it.optString("type") == "List" && it.optString("id") == root.optString("id") }
                    if(current != null && next.text != query){listState.echo.sent(next.text);listState.startOver();listState.detailRowId=null;runtime.dispatch(current.handle("onSearchTextChange"),JSONArray().put(next.text))}
                    listSearch=next
                },root.props().optString("searchBarPlaceholder",tr(R.string.extensions_search_extension)),"extension-search",::back,keys=::defaultKeys) {
                    if(roomy) filter()
                    IconButton(onClick=::configure,modifier=Modifier.size(48.dp).semantics{contentDescription=tr(R.string.extensions_extension_preferences)}){Glyph("settings",muted,16)}
                }
                if(!roomy && searchDropdown(root)!=null) Row(Modifier.fillMaxWidth().padding(horizontal=8.dp)) { filter() }
                })
            }
            "Detail"->NativeExtensionDetail(root,
                { liveRoot()?.takeIf { it.optString("type") == "Detail" && it.optString("id") == root.optString("id") } },
                runtime, detailImages,
                { handle, args -> runtime.choose(handle, args) }, { if(currentChrome())catalog.runtimeSaid = it },
                detailStates.getOrPut(root.optString("id")) { ScrollState(0) }, Modifier.weight(1f).fillMaxWidth())
            "Form"->NativeExtensionForm(root, { liveRoot()?.takeIf { it.optString("type") == "Form" } },
                { handle, args -> runtime.dispatch(handle, args) },
                { handle, id, focused, value -> runtime.dispatchFormFocus(handle, id, focused, value) }, formSubmission,
                { runtime.formFileStorage() }, detailImages, runtime.forms::edited, runtime.fieldFocus, { if (runtime.fieldFocus == it) runtime.fieldFocus = null }, Modifier.weight(1f))
            else->Text(tr(R.string.extensions_unsupported_extension_view),modifier=Modifier.weight(1f).padding(20.dp))
        }
        if (pasteCopy==null) ExtensionAiSetupBar(store)
        if (pasteCopy==null && !failed) ExtensionToastBar(catalog.runtimeToast, runtime::runToastAction)
        if (pasteCopy==null && !failed && root?.optString("type") != "Grid") {
        HorizontalDivider(color=line)
        dev.tinycast.android.PaletteFooter(metadata={ modifier ->
            Column(modifier) {
                if (root?.optString("type") == "Form" && formHasErrors(root) && actionScope.nodes.any(::isFormSubmit)) {
                    Text(tr(R.string.extensions_correct_the_highlighted_fields_before), color = MaterialTheme.colorScheme.error,
                        fontSize = 12.sp, lineHeight = 18.sp, modifier = Modifier.testTag("extension-form-validation-summary"))
                }
                Text(extension.listing.title,color=muted,fontSize=12.sp,lineHeight=16.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
                Text(catalog.runtimeStatus,color=muted,fontSize=11.sp,lineHeight=15.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
            }
        },showActions=primary!=null) {
            if(primary!=null){
                Box {
                    dev.tinycast.android.PaletteActionCapsule(primary.actionTitle(R.string.extensions_run_action),{
                        if (root?.optString("type") == "Form") action(primary, actionScope) else action(liveActionScope().primary)
                    },::showActions, "extension-primary","extension-actions",compact=!dev.tinycast.android.LocalPaletteWide.current,
                        enabled = !formSubmitBlocked(root, primary), actionsEnabled = true)
                    ExtensionActionMenu(menu, actionScope, item?.let { extensionLabelText(it.props().opt("title")) } ?: command.title, detailImages, ::liveActionScope,
                        { handle, args -> if (liveRoot() != null) runtime.dispatch(handle, args) }, ::action, form = root?.optString("type") == "Form", blocked = { formSubmitBlocked(root, it) })
                }
            }
        }
        }
    }
}
