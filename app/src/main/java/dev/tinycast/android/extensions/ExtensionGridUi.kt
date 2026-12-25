package dev.tinycast.android.extensions

import android.view.KeyEvent
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import dev.tinycast.android.BoxWithConstraints
import dev.tinycast.android.Glyph
import dev.tinycast.android.PaletteScrollHistory
import dev.tinycast.android.Appearance
import dev.tinycast.android.PaletteTheme
import dev.tinycast.android.R
import dev.tinycast.android.paletteHeaderSurface
import dev.tinycast.android.paletteFocusBookmark
import dev.tinycast.android.isConverting
import dev.tinycast.android.tr
import dev.tinycast.android.trCount
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collect
import org.json.JSONArray
import org.json.JSONObject

private data class EvenGridCells(val count: Int) : GridCells {
    override fun Density.calculateCrossAxisCellSizes(availableSize: Int, spacing: Int) = evenTracks(availableSize, count)
}
private class GridVisibilityRecovery { var pending = false }
private data class GridMeasurement(val height: Int, val selected: Int, val visible: Boolean,
                                   val rows: List<Triple<Int, Int, Int>>, val scrolling: Boolean)

internal class ExtensionGridState {
    var search by mutableStateOf(TextFieldValue(""))
    var selectedKey by mutableStateOf<String?>(null)
    val echo = SearchEcho()
    var lastRemoteSelection: String? = null
    var pendingRemoteSelection by mutableStateOf<String?>(null)
    val dropdown = ExtensionDropdownState()
    val scroll = LazyGridState()
    val history = PaletteScrollHistory()
    val selectionDelivery = ExtensionSelectionDelivery()
    fun resolve(items: List<ExtensionGridItem>, remote: String?) = gridSelection(
        items.map { GridIdentity(it.key, it.id) }, selectedKey, remote, lastRemoteSelection, pendingRemoteSelection)
    fun adopt(remote: String?, choice: GridSelectionChoice) {
        lastRemoteSelection = remote
        pendingRemoteSelection = choice.pendingId
        selectedKey = choice.key
    }
    fun selectLocally(key: String?) {
        pendingRemoteSelection = null
        selectedKey = key
    }
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun NativeExtensionGrid(
    state: ExtensionGridState, rootProvider: () -> JSONObject?, images: ExtensionDetailImages,
    title: String, status: String, preferences: android.content.SharedPreferences, commandKey: String, dispatch: (String?, JSONArray) -> Unit, choose: (String?, JSONArray) -> Unit, back: () -> Unit, configure: () -> Unit,
) {
    val root = rootProvider() ?: return
    val props = root.props()
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val wide = dev.tinycast.android.LocalPaletteWide.current
    var keyboardRequested by remember { mutableStateOf(false) }
    var searchFocused by remember { mutableStateOf(false) }
    var gridFocused by remember { mutableStateOf(false) }
    var editingQuery by remember { mutableStateOf(false) }
    val menu = remember { ExtensionActionMenuState() }
    var gridHeight by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    // Two scaled title lines and a subtitle, plus cell/grid padding and
    // rounding space, must fit before assigning any height to the preview.
    val cellOverhead = with(density) { 40.dp + 16.sp.toDp() * 2 + 12.sp.toDp() }
    val claims = remember { mutableMapOf<Pair<Int, Int>, Long>() }
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    LaunchedEffect(windowFocused) { if (!windowFocused) claims.clear() }
    val view = LocalView.current
    val remoteQuery = props.opt("searchText") as? String
    val remoteSelection = props.opt("selectedItemId") as? String
    SideEffect {
        state.echo.receive(remoteQuery, receivedSearch(root), state.search.text)?.let { state.search = adoptFieldText(state.search, it) }
    }
    val sections = gridSections(root, state.search.text)
    val items = sections.flatMap { it.items }
    val selection = state.resolve(items, remoteSelection)
    val selectedIndex = items.indexOfFirst { it.key == selection.key }.coerceAtLeast(0)
    val selected = items.getOrNull(selectedIndex)
    SideEffect { state.adopt(remoteSelection, selection) }
    LaunchedEffect(Unit) { focus.requestFocus() }
    LaunchedEffect(wide, keyboardRequested, windowFocused, searchFocused, imeVisible) {
        if (wide && !keyboardRequested && windowFocused && searchFocused) { withFrameNanos { }; keyboard?.hide() }
    }
    fun current(latest: JSONObject? = rootProvider()): Pair<List<ExtensionGridSection>, ExtensionGridItem?> {
        if (latest == null) return emptyList<ExtensionGridSection>() to null
        val groups = gridSections(latest, state.search.text)
        val all = groups.flatMap { it.items }
        val remote = latest.props().opt("selectedItemId") as? String
        val choice = state.resolve(all, remote)
        state.adopt(remote, choice)
        return groups to all.firstOrNull { it.key == choice.key }
    }
    fun notifyCurrentSelection() {
        val latest = rootProvider() ?: return
        val callback = latest.handle("onSelectionChange") ?: return
        val (_, chosen) = current(latest)
        // Retain unresolved controlled IDs until their items arrive.
        if (state.pendingRemoteSelection != null) return
        state.selectionDelivery.deliver(latest.optString("id"), chosen?.id) {
            dispatch(callback, JSONArray().put(chosen?.id ?: JSONObject.NULL))
        }
    }
    LaunchedEffect(root.optString("id"), selected?.id, selection.pendingId, root.handle("onSelectionChange")) { notifyCurrentSelection() }
    fun currentActionScope(): ExtensionActionScope {
        val latest = rootProvider()
        val (groups, chosen) = current(latest)
        return extensionActionScope(latest,chosen?.node,groups.sumOf { it.items.size },state.search.text)
    }
    fun action(node: JSONObject?, expected: ExtensionActionScope? = null) {
        val live = currentActionScope()
        val current = if(expected == null || (expected.rootId == live.rootId && expected.owner == live.owner)) live.resolve(node) else null
        current?.let {
            state.search = state.search.copy(composition = null)
            notifyCurrentSelection()
            menu.perform(it, live, choose)
        } ?: menu.close()
    }
    val actionScope = extensionActionScope(root,selected?.node,items.size,state.search.text)
    val history = state.history
    val recovery = remember { GridVisibilityRecovery() }

    BoxWithConstraints(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }.testTag("extension-grid-screen")) {
        val widthDp = maxWidth.value
        val geometry = sections.map { gridGeometry(root, it, widthDp) }
        val columns = geometry.map { it.columns }
        val tracks = gridTracks(columns)
        val sectionOf = sections.flatMapIndexed { index, section -> section.items.map { index } }
        val slots = gridSlots(sections.map { it.items.size }, sections.map { it.title.isNotBlank() || it.subtitle.isNotBlank() })
        val layoutIndices = slots.mapIndexedNotNull { index, slot -> index.takeIf { slot is GridSlot.Cell } }
        val selectedLayout = layoutIndices.getOrNull(selectedIndex) ?: 0
        val currentLayoutIndex by rememberUpdatedState(selectedLayout)
        SideEffect {
            val layout = state.scroll.layoutInfo
            val cell = layout.visibleItemsInfo.firstOrNull { it.index == selectedLayout }
            val visible = cell != null && cell.offset.y >= layout.viewportStartOffset && cell.offset.y + cell.size.height <= layout.viewportEndOffset
            if (history.update(state.search.text, columns.toString(), items.map { it.key }, selectedLayout, visible)) {
                recovery.pending = true
                state.scroll.requestScrollToItem(if (selectedIndex == 0) 0 else selectedLayout)
            } else if (visible) recovery.pending = false
        }
        LaunchedEffect(state.scroll, history) {
            snapshotFlow {
                val layout = state.scroll.layoutInfo
                val cell = layout.visibleItemsInfo.firstOrNull { it.index == currentLayoutIndex }
                GridMeasurement(layout.viewportEndOffset - layout.viewportStartOffset, currentLayoutIndex,
                    cell != null && cell.offset.y >= layout.viewportStartOffset && cell.offset.y + cell.size.height <= layout.viewportEndOffset,
                    layout.visibleItemsInfo.map { Triple(it.index, it.offset.y, it.size.height) }, state.scroll.isScrollInProgress)
            }.collect { measured ->
                if (history.viewportMeasured(measured.height, measured.visible, measured.scrolling)) recovery.pending = true
                if (measured.visible || measured.scrolling) recovery.pending = false
                // Data and IME changes can invalidate a snap before its next
                // measure. Retry against measured rows, then stop once visible.
                if (recovery.pending && measured.height > 0) state.scroll.requestScrollToItem(measured.selected)
            }
        }
        fun key(event: KeyEvent): Boolean {
            val id = event.deviceId to event.keyCode
            if (claims[id] == event.downTime) {
                if (event.action == KeyEvent.ACTION_UP) claims.remove(id)
                return true
            }
            if (event.action != KeyEvent.ACTION_DOWN || menu.open || state.dropdown.open || !(searchFocused || gridFocused) || state.search.isConverting(view)) return false
            val plain = !event.isCtrlPressed && !event.isMetaPressed && !event.isAltPressed && !event.isShiftPressed
            val ctrl = (event.isCtrlPressed xor event.isMetaPressed) && !event.isAltPressed && !event.isShiftPressed
            if (ctrl && event.keyCode == KeyEvent.KEYCODE_L) { editingQuery = true; focus.requestFocus(); claims[id] = event.downTime; return true }
            currentActionScope().let { live -> live.shortcutAction(event)?.let { action(it, live); claims[id] = event.downTime; return true } }
            val move = when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> GridMove.LEFT; KeyEvent.KEYCODE_DPAD_RIGHT -> GridMove.RIGHT
                KeyEvent.KEYCODE_DPAD_UP -> GridMove.UP; KeyEvent.KEYCODE_DPAD_DOWN -> GridMove.DOWN
                KeyEvent.KEYCODE_MOVE_HOME -> GridMove.HOME; KeyEvent.KEYCODE_MOVE_END -> GridMove.END; else -> null
            }
            if (plain && move != null && (!editingQuery || !searchFocused || move in listOf(GridMove.UP, GridMove.DOWN))) {
                val (groups, current) = current(); val all = groups.flatMap { it.items }
                if (all.isNotEmpty()) {
                    val index = all.indexOf(current).coerceAtLeast(0)
                    state.selectLocally(all[gridMove(index, move, groups.map { it.items.size }, groups.map { gridGeometry(rootProvider() ?: root, it, widthDp).columns })].key)
                    notifyCurrentSelection()
                }
                editingQuery = false; claims[id] = event.downTime; return true
            }
            if (plain && event.keyCode in listOf(KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_DPAD_CENTER)) {
                if (event.repeatCount == 0) action(currentActionScope().primary)
                claims[id] = event.downTime; return true
            }
            if (ctrl && event.keyCode == KeyEvent.KEYCODE_K) { if (currentActionScope().entries.isNotEmpty()) menu.show(); claims[id] = event.downTime; return true }
            if (ctrl && event.keyCode == KeyEvent.KEYCODE_P && searchDropdown(root) != null) { state.dropdown.open = true; claims[id] = event.downTime; return true }
            if (move != null && !plain) editingQuery = true
            return false
        }
        // A phone or large text has no room for the filter beside the search text.
        val roomy = wide && density.fontScale <= 1.3f
        val filter: @Composable (Dp) -> Unit = { width ->
            ExtensionSearchDropdown(root, state.dropdown, preferences, commandKey, images, width, focus, { state.selectLocally(null) }, dispatch)
        }
        val loadMore = { dispatch(rootProvider()?.props()?.optJSONObject("pagination")?.optJSONObject("onLoadMore")?.optString("\$fn"), JSONArray()) }
        ExtensionNextPage(root, root.nodes("Grid.Item").size, state.search.text, {
            val layout = state.scroll.layoutInfo
            // Two rows ahead of the end, and at once when the first page does not fill the view.
            layout.totalItemsCount > 0 && (layout.visibleItemsInfo.lastOrNull()?.index ?: 0) >= layout.totalItemsCount - 1 - 2 * (columns.lastOrNull() ?: 1)
        }, loadMore)
        Column(Modifier.fillMaxSize().onPreInterceptKeyBeforeSoftKeyboard { key(it.nativeKeyEvent) }.onPreviewKeyEvent { key(it.nativeKeyEvent) }) {
            Row(Modifier.fillMaxWidth().heightIn(min=PaletteTheme.header).paletteHeaderSurface().padding(end=8.dp,top=4.dp,bottom=4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = back, modifier = Modifier.size(48.dp).semantics { contentDescription = tr(R.string.back) }.testTag("extension-back")) { Glyph("back",PaletteTheme.ink,24) }
                Spacer(Modifier.width(2.dp))
                BasicTextField(state.search, { next ->
                    val changed = next.text != state.search.text
                    state.search = next
                    if (changed) { state.echo.sent(next.text); state.selectLocally(null); dispatch(rootProvider()?.handle("onSearchTextChange"), JSONArray().put(next.text)) }
                }, singleLine = true, textStyle = TextStyle(color = PaletteTheme.ink, fontSize = 20.sp, lineHeight = 26.sp), cursorBrush = SolidColor(PaletteTheme.accent),
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search, showKeyboardOnFocus = !wide || keyboardRequested),
                    keyboardActions = KeyboardActions(onSearch = { if (!state.search.isConverting(view)) action(currentActionScope().primary) }),
                    modifier = Modifier.weight(1f).heightIn(min=48.dp).paletteFocusBookmark(focus).onFocusChanged { searchFocused = it.isFocused }.testTag("extension-search"),
                    decorationBox = { inner -> Box(Modifier.fillMaxWidth().heightIn(min=48.dp), contentAlignment = Alignment.CenterStart) { if (state.search.text.isEmpty()) Text(props.optString("searchBarPlaceholder", tr(R.string.extensions_search_extension)), color = PaletteTheme.secondary, fontSize = 20.sp, lineHeight = 26.sp, maxLines = 1, overflow = TextOverflow.Ellipsis); inner() } })
                if (wide) IconButton(onClick = { keyboardRequested = true; focus.requestFocus(); keyboard?.show() }, modifier = Modifier.size(48.dp).semantics { contentDescription = tr(R.string.extensions_show_on_screen_keyboard) }.testTag("extension-grid-keyboard")) { Glyph("keyboard", PaletteTheme.secondary, 16) }
                if (roomy) filter(140.dp)
                IconButton(onClick = configure, modifier = Modifier.size(48.dp).semantics { contentDescription = tr(R.string.extensions_extension_preferences) }) { Glyph("settings",PaletteTheme.secondary,20) }
            }
            Box(Modifier.fillMaxWidth().height(2.dp)) { if (props.optBoolean("isLoading")) LinearProgressIndicator(Modifier.fillMaxWidth().testTag("extension-grid-loading")) }
            // With large text the count takes its own line instead of breaking inside the word.
            FlowRow(Modifier.fillMaxWidth().heightIn(min = 28.dp).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.Center) {
                Text(trCount(R.plurals.extensions_results, items.size), fontSize = 11.sp, color = PaletteTheme.secondary, modifier = Modifier.align(Alignment.CenterVertically).testTag("extension-grid-count"))
                val pagination = props.optJSONObject("pagination")
                Row(Modifier.align(Alignment.CenterVertically), verticalAlignment = Alignment.CenterVertically) {
                    if (pagination?.optBoolean("hasMore") == true) TextButton(onClick = loadMore, enabled = !props.optBoolean("isLoading"), modifier = Modifier.testTag("extension-grid-more")) { Text(tr(R.string.load_more), fontSize = 11.sp) }
                    if (!roomy) filter(140.dp)
                    if (roomy) Text(if (editingQuery) tr(R.string.extensions_editing_query_select) else tr(R.string.extensions_type_to_search_arrows_select_ctrl_l_edit), color = PaletteTheme.secondary, fontSize = 10.sp)
                }
            }
            if (items.isEmpty()) NativeExtensionEmptyView(extensionEmptyView(root,0,state.search.text),props.optBoolean("isLoading") && state.search.text.isEmpty(),images,
                "extension-grid-empty",Modifier.weight(1f).fillMaxWidth().testTag("extension-grid-empty"))
            else LazyVerticalGrid(EvenGridCells(tracks), state = state.scroll, modifier = Modifier.weight(1f).fillMaxWidth().onFocusChanged { gridFocused = it.hasFocus }.focusable().onSizeChanged { gridHeight = it.height }.testTag("extension-grid"),
                contentPadding = PaddingValues(11.dp, 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                slots.forEach { slot ->
                    when (slot) {
                    is GridSlot.Boundary -> {
                        val section = sections[slot.sectionIndex]
                        item(key = "header-${section.key}", span = { GridItemSpan(maxLineSpan) }) {
                            // The subtitle moves below a title it no longer fits beside.
                            if (slot.heading) FlowRow(Modifier.fillMaxWidth().padding(start = 5.dp, end = 5.dp, top = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(section.title, color = PaletteTheme.ink, fontSize = 12.sp, modifier = Modifier.padding(end = 12.dp)); Text(section.subtitle, color = PaletteTheme.secondary, fontSize = 11.sp)
                            } else Spacer(Modifier.fillMaxWidth().height(0.dp))
                        }
                    }
                    is GridSlot.Cell -> {
                        val itemIndex = slot.itemIndex
                        val entry = items[itemIndex]
                        val shape = geometry[sectionOf[itemIndex]]
                        item(key = "cell-${entry.key}", span = { GridItemSpan(tracks / shape.columns) }) {
                            GridCell(entry, itemIndex, selected?.key == entry.key, shape, images,
                                minOf(((widthDp - 22 - shape.columns * 10) / shape.columns - 16) / shape.aspectRatio,
                                    if (gridHeight > 0) (with(density) { gridHeight.toDp() } - cellOverhead).value.coerceAtLeast(0f) else Float.MAX_VALUE).dp) { state.selectLocally(entry.key); focus.requestFocus() }
                        }
                    }
                    }
                }
            }
            HorizontalDivider(color = PaletteTheme.separator)
            dev.tinycast.android.PaletteFooter(metadata={ modifier ->
                Column(modifier) {
                    Text(title,color=PaletteTheme.secondary,fontSize=12.sp,lineHeight=16.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
                    Text(status.ifBlank { selected?.title.orEmpty() },color=PaletteTheme.tertiary,fontSize=11.sp,lineHeight=15.sp,
                        maxLines=2,overflow=TextOverflow.Ellipsis,modifier=Modifier.testTag("extension-grid-selected"))
                }
            }) {
                Box {
                    val primary = actionScope.primary
                    dev.tinycast.android.PaletteActionCapsule(primary?.actionTitle(R.string.extensions_run_action) ?: tr(R.string.extensions_run_action),
                        { action(currentActionScope().primary) }, menu::show, "extension-primary", "extension-actions", compact=!wide, enabled=primary != null)
                    ExtensionActionMenu(menu, actionScope, selected?.title ?: tr(R.string.actions), images, ::currentActionScope, dispatch, ::action, returnFocus = focus)
                }
            }
        }
    }
}

@Composable
private fun GridCell(entry: ExtensionGridItem, index: Int, selected: Boolean, geometry: GridGeometry, images: ExtensionDetailImages, visualHeight: Dp, select: () -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    val content = entry.node.props().opt("content")
    val tooltip = extensionTooltip(content)
    val badge = entry.node.props().optJSONObject("accessory")
    val badgeTooltip = extensionTooltip(badge)
    Column(Modifier.fillMaxWidth().padding(horizontal = 5.dp).clip(shape).background(if (selected) PaletteTheme.accent.copy(alpha = .14f) else PaletteTheme.control)
        .border(if (selected) 2.dp else 1.dp, if (selected) PaletteTheme.accent else PaletteTheme.separator, shape)
        .extensionTooltip(tooltip, touch = listOfNotNull(tooltip, badgeTooltip).distinct().joinToString("\n").ifEmpty { null })
        .focusProperties { canFocus = false }.clickable(onClick = select).semantics(mergeDescendants = true) {
            this.selected = selected; contentDescription = listOfNotNull(entry.title, tooltip, badgeTooltip).filter(String::isNotBlank).distinct().joinToString(", ").ifEmpty { tr(R.string.extensions_grid_item, index + 1) }
        }
        .padding(8.dp).testTag("extension-grid-cell-$index")) {
        val visual = gridVisual(content)
        val tint = visualTint(content)
        val inset = (when (geometry.inset) { "zero" -> 0; "sm" -> 4; "lg" -> 20; else -> 10 }).coerceAtMost((visualHeight.value / 10).toInt())
        BoxWithConstraints(Modifier.fillMaxWidth().height(visualHeight).padding(inset.dp), contentAlignment = Alignment.Center) {
            val side = minOf(maxWidth, maxHeight)
            if (visualHeight >= 16.dp) when (visual) {
                is GridVisual.Swatch -> Box(Modifier.fillMaxSize().clip(RoundedCornerShape(6.dp)).background(extensionColor(visual.value) ?: PaletteTheme.control)
                    .semantics { contentDescription = tr(R.string.extensions_color, visual.value) })
                is GridVisual.Image -> GridImage(visual, tint, geometry.fill, images, index, side)
                is GridVisual.Unsupported -> Text(tr(visual.reason), color = PaletteTheme.secondary, fontSize = 10.sp, lineHeight = 14.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                // A symbol is a thumbnail: it fits the preview, while the caption keeps the reader's text size.
                else -> minOf(side * .8f, 56.dp).let { VisualIcon(visual, tint, images, Modifier.size(it).clearAndSetSemantics { }, it, "") }
            }
        }
        val accessory = badge?.opt("icon")?.takeIf { it != JSONObject.NULL }
        if (entry.title.isNotBlank() || accessory != null) Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(entry.title, color = PaletteTheme.ink, fontSize = 12.sp, lineHeight = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            accessory?.let { NativeDetailIcon(it, images, Modifier.extensionTooltip(badgeTooltip, touch = null).clearAndSetSemantics { }, 16.dp) }
        }
        if (entry.subtitle.isNotBlank()) Text(entry.subtitle, color = PaletteTheme.secondary, fontSize = 10.sp, lineHeight = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun GridImage(visual: GridVisual.Image, tint: Color?, fill: Boolean, images: ExtensionDetailImages, index: Int, side: Dp) {
    val edge = if (with(LocalDensity.current) { side.toPx() } > 320) 512 else 256
    val loaded by key(visual.source, edge) { produceState<Result<android.graphics.Bitmap>?>(null, images, visual.source, images.version(visual.source), edge, Appearance.dark) {
        value = try { Result.success(loadForMain { images.load(detailImageRequest(visual.source).source, edge) }) }
            catch (cancel: CancellationException) { throw cancel } catch (error: Exception) { Result.failure(error) }
    } }
    val bitmap = loaded?.getOrNull(); val fallback = visual.fallback
    if (bitmap != null) Image(bitmap.asImageBitmap(), null,
        modifier = (if (visual.mask == "circle") Modifier.size(side) else Modifier.fillMaxSize()).clip(maskShape(visual.mask)).testTag("extension-grid-image-$index"),
        contentScale = if (fill || visual.mask == "circle") ContentScale.Crop else ContentScale.Fit, colorFilter = tint?.let { androidx.compose.ui.graphics.ColorFilter.tint(it) })
    else if (loaded == null) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
    else if (fallback != null) (if (fallback is GridVisual.Image) side else minOf(side * .8f, 56.dp)).let { VisualIcon(fallback, tint, images, Modifier.size(it), it, tr(R.string.extensions_fallback_image)) }
    else Text(tr(R.string.extensions_image_unavailable), color = PaletteTheme.secondary, fontSize = 10.sp, modifier = Modifier.testTag("extension-grid-image-error-$index"))
}
