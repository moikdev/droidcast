package dev.tinycast.android.extensions

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.tinycast.android.BoxWithConstraints
import dev.tinycast.android.InterfaceSize
import dev.tinycast.android.Glyph
import dev.tinycast.android.KeptText
import dev.tinycast.android.PaletteTheme
import dev.tinycast.android.R
import dev.tinycast.android.paletteHeaderSurface
import dev.tinycast.android.tr
import org.json.JSONArray
import org.json.JSONObject

internal fun extensionListRows(root: JSONObject?, query: String): List<JSONObject> {
    if (root?.optString("type") != "List") return emptyList()
    val rows = root.nodes("List.Item")
    if (!root.props().optBoolean("filtering", true) || query.isBlank()) return rows
    return rows.filter { row ->
        val props = row.props()
        extensionSearchText(extensionLabelText(props.opt("title")), extensionLabelText(props.opt("subtitle")),
            props.optJSONArray("keywords")).contains(query, ignoreCase = true)
    }
}

/** Detail mode uses two useful panes or an explicit, reversible touch destination. */
@Composable
internal fun NativeExtensionList(root: JSONObject, rows: List<JSONObject>, state: ExtensionListState, ownerKey: Any, images: ExtensionDetailImages,
    liveRoot: () -> JSONObject?, liveRows: () -> List<JSONObject>, select: (JSONObject) -> Boolean,
    dispatch: (String, JSONArray) -> Unit, choose: (String, JSONArray) -> Unit, status: (KeptText) -> Unit,
    empty: @Composable (Modifier) -> Unit, searchHeader: @Composable () -> Unit, modifier: Modifier = Modifier) {
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val selected = rows.getOrNull(state.selected(rows))
    val enabled = root.props().opt("isShowingDetail") == true
    LaunchedEffect(enabled) { if (!enabled) state.detailRowId = null }
    SideEffect { state.adopt(root, rows) }
    val sections = remember(root) { listRowSections(root) }
    val loadMore = { liveRoot()?.props()?.optJSONObject("pagination")?.optJSONObject("onLoadMore")?.optString("\$fn")?.takeIf(String::isNotBlank)?.let { dispatch(it, JSONArray()) }; Unit }
    ExtensionNextPage(root, root.nodes("List.Item").size, state.search.text, {
        val layout = state.scroll.layoutInfo
        rows.isEmpty() || (layout.totalItemsCount > 0 && (layout.visibleItemsInfo.lastOrNull()?.index ?: 0) >= rows.size - 4)
    }, loadMore)
    // Keys can move the selection past the edge of the list; touch scrolling on its own never snaps back.
    LaunchedEffect(selected?.optString("id"), InterfaceSize.current) {
        withFrameNanos { }
        val index = rows.indexOf(selected); val layout = state.scroll.layoutInfo
        if (index < 0 || layout.totalItemsCount == 0) return@LaunchedEffect
        val item = layout.visibleItemsInfo.firstOrNull { it.index == index }
        if (item == null) state.scroll.scrollToItem(index)
        else if (item.offset < 0) state.scroll.scrollBy(item.offset.toFloat())
        else if (item.offset + item.size > layout.viewportEndOffset) state.scroll.scrollBy((item.offset + item.size - layout.viewportEndOffset).toFloat())
    }
    DisposableEffect(state) { onDispose { state.detailOnly = false } }
    BoxWithConstraints(modifier) {
        // At larger text sizes prefer a full-width destination to cramped columns.
        val panes = enabled && maxWidth >= maxOf(640.dp, 560.dp * LocalDensity.current.fontScale)
        val detailOnly = enabled && !panes && selected != null && state.detailRowId == selected.optString("id")
        SideEffect { state.detailOnly = detailOnly }
        val rowWidth = maxWidth
        val source = selected?.props()?.optJSONObject("detail")
        val currentDetail: () -> JSONObject? = current@{
            liveRoot()?.takeIf { it.optString("type") == "List" && it.optString("id") == root.optString("id") &&
                it.props().opt("isShowingDetail") == true } ?: return@current null
            val currentRows = liveRows()
            val row = currentRows.getOrNull(state.selected(currentRows)) ?: return@current null
            if (row.optString("id") != selected?.optString("id") || (!panes && state.detailRowId != row.optString("id"))) return@current null
            row.props().optJSONObject("detail")
        }
        val detail: @Composable (Modifier) -> Unit = { detailModifier ->
            if (source == null) Box(detailModifier.padding(20.dp), contentAlignment = Alignment.Center) {
                Text(tr(R.string.extensions_no_detail_content), color = PaletteTheme.secondary, fontSize = 14.sp, lineHeight = 22.sp,
                    modifier = Modifier.testTag("extension-detail-empty"))
            } else key(selected?.optString("id")) {
                NativeExtensionDetail(source, currentDetail, ownerKey, images, choose, status,
                    state.details.getOrPut(selected?.optString("id").orEmpty()) { ScrollState(0) }, detailModifier)
            }
        }
        Column(Modifier.fillMaxSize()) {
            if (detailOnly) {
                Row(Modifier.fillMaxWidth().paletteHeaderSurface().padding(end = 12.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { state.detailRowId = null; state.detailOnly = false },
                        modifier = Modifier.size(48.dp).testTag("extension-detail-back").semantics { contentDescription = tr(R.string.extensions_back_to_results) }) {
                        Glyph("back", PaletteTheme.ink, 24)
                    }
                    Text(extensionLabelText(selected?.props()?.opt("title")), fontSize = 18.sp, lineHeight = 26.sp,
                        modifier = Modifier.weight(1f).semantics { heading() })
                }
                HorizontalDivider(color = PaletteTheme.separator)
            } else searchHeader()
            if (root.props().optBoolean("isLoading")) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (detailOnly) detail(Modifier.weight(1f).fillMaxWidth()) else Row(Modifier.weight(1f).fillMaxWidth()) {
                val listModifier = Modifier.weight(if (panes) .42f else 1f).fillMaxHeight().testTag("extension-list")
                if (rows.isEmpty()) empty(listModifier) else LazyColumn(state = state.scroll, modifier = listModifier,
                    contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    itemsIndexed(rows, key = { _, row -> row.optString("id") }) { index, row ->
                        val section = sections[row.optString("id")]
                        val starts = section !== rows.getOrNull(index - 1)?.let { sections[it.optString("id")] }
                        val hasDetail = enabled && row.props().optJSONObject("detail") != null
                        key(ownerKey, root.optString("id"), row.props().opt("title")) {
                            Column(Modifier.fillMaxWidth()) {
                                if (starts && section != null) ListSectionHeader(section)
                                ListRow(row, row === selected, hasDetail && !panes, images, if (panes) 0.dp else rowWidth,
                                    Modifier.testTag("extension-row-$index")) {
                                    if (select(row) && hasDetail && !panes) {
                                        state.detailRowId = row.optString("id")
                                        focus.clearFocus(); keyboard?.hide()
                                    }
                                }
                            }
                        }
                    }
                    if (root.props().optJSONObject("pagination")?.optBoolean("hasMore") == true) item(key = "extension-list-more") {
                        TextButton(onClick = loadMore, enabled = !root.props().optBoolean("isLoading"), modifier = Modifier.heightIn(min = 48.dp).testTag("extension-list-more")) {
                            Text(tr(R.string.load_more), fontSize = 13.sp)
                        }
                    }
                }
                if (panes) {
                    VerticalDivider(Modifier.fillMaxHeight(), color = PaletteTheme.separator)
                    detail(Modifier.weight(.58f).fillMaxHeight().testTag("extension-list-detail-pane"))
                }
            }
        }
    }
}

@Composable
private fun ListSectionHeader(section: JSONObject) {
    val title = extensionLabelText(section.props().opt("title")); val subtitle = extensionLabelText(section.props().opt("subtitle"))
    if (title.isBlank() && subtitle.isBlank()) Spacer(Modifier.height(8.dp))
    else Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 10.dp, bottom = 6.dp).semantics(mergeDescendants = true) { heading() },
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, color = PaletteTheme.secondary, fontSize = 12.sp, lineHeight = 17.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
        if (subtitle.isNotBlank()) Text(subtitle, color = PaletteTheme.tertiary, fontSize = 12.sp, lineHeight = 17.sp)
    }
}

@Composable
private fun Modifier.explained(label: Any?): Modifier = extensionTooltip(label)?.let { tooltip ->
    extensionTooltip(tooltip, touch = null).semantics { contentDescription = spokenWithTooltip(extensionLabelText(label), tooltip) }
} ?: this

@Composable
private fun ListRow(row: JSONObject, chosen: Boolean, opensDetail: Boolean, images: ExtensionDetailImages, width: androidx.compose.ui.unit.Dp,
                    modifier: Modifier, select: () -> Unit) {
    val props = row.props()
    val accessories = rowAccessories(row)
    // Beside the title only while both keep a readable width.
    val beside = accessories.isNotEmpty() && width >= 520.dp * LocalDensity.current.fontScale
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(9.dp))
        .background(if (chosen) PaletteTheme.ink.copy(alpha = .12f) else PaletteTheme.control)
        .extensionTooltip(hover = null, touch = rowTooltips(props, accessories)).semantics { selected = chosen }.clickable(onClick = select).padding(horizontal = 14.dp, vertical = 12.dp).then(modifier),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        props.opt("icon")?.takeIf { it != JSONObject.NULL }?.let {
            val tooltip = extensionTooltip(it)
            NativeDetailIcon(it, images, Modifier.extensionTooltip(tooltip, touch = null).clearAndSetSemantics { if (tooltip != null) contentDescription = tooltip })
        }
        Column(Modifier.weight(1f)) {
            Text(extensionLabelText(props.opt("title")), fontSize = 14.sp, lineHeight = 21.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.explained(props.opt("title")))
            val subtitle = extensionLabelText(props.opt("subtitle"))
            if (subtitle.isNotBlank()) Text(subtitle, color = PaletteTheme.secondary, fontSize = 12.sp, lineHeight = 18.sp, modifier = Modifier.explained(props.opt("subtitle")))
            if (accessories.isNotEmpty() && !beside) RowAccessories(accessories, images, Modifier.padding(top = 4.dp))
        }
        if (beside) RowAccessories(accessories, images, Modifier.widthIn(max = width * .45f))
        if (opensDetail) Glyph("arrow", PaletteTheme.secondary, 16)
    }
}
