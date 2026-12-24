package dev.tinycast.android.extensions

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.tinycast.android.BoxWithConstraints
import dev.tinycast.android.PaletteTheme
import dev.tinycast.android.R
import dev.tinycast.android.tr
import org.json.JSONObject

/** An override is hidden during initial loading, but can describe a filtered empty result. */
internal fun extensionEmptyView(root: JSONObject?, visibleCount: Int, query: String): JSONObject? {
    if (root == null || visibleCount != 0 || (root.props().optBoolean("isLoading") && query.isEmpty())) return null
    val type = root.optString("type")
    if (type !in listOf("List", "Grid")) return null
    return root.nodes("$type.EmptyView").firstOrNull()
}

/** Item, visible empty-view, then root actions; hidden empty views never supply callbacks. */
internal fun extensionActionScope(root: JSONObject?, selected: JSONObject?, visibleCount: Int, query: String): ExtensionActionScope {
    if (root == null) return ExtensionActionScope("", "", emptyList())
    val rootId = root.optString("id")
    fun scope(owner: String, node: JSONObject) = ExtensionActionScope(rootId, owner, node.actions(), node.actionPanel(), extensionQuickLook(selected))
    selected?.let { scope("item:${it.optString("id")}", it) }?.takeIf { it.entries.isNotEmpty() }?.let { return it }
    if (selected == null) extensionEmptyView(root, visibleCount, query)?.let { empty ->
        scope("empty:${empty.optString("id")}", empty).takeIf { it.entries.isNotEmpty() }?.let { return it }
    }
    return scope("root", root)
}

@Composable
internal fun NativeExtensionEmptyView(node: JSONObject?, initialLoading: Boolean, images: ExtensionDetailImages,
                                     tag: String, modifier: Modifier = Modifier) {
    val title = (node?.props()?.opt("title") as? String)?.takeIf { it.isNotBlank() }
        ?: if (initialLoading) tr(R.string.loading) else tr(R.string.extensions_no_results)
    val description = (node?.props()?.opt("description") as? String)?.takeIf { it.isNotBlank() }
    val icon = node?.props()?.opt("icon")?.takeUnless { it == JSONObject.NULL }
    key(node?.optString("id"), title, description, initialLoading) {
        val scroll = rememberScrollState()
        BoxWithConstraints(modifier.clipToBounds()) {
            Column(Modifier.fillMaxWidth().verticalScroll(scroll).heightIn(min = maxHeight).padding(24.dp)
                .testTag("$tag-scroll"), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)) {
                if (icon != null) NativeDetailIcon(icon, images, Modifier.testTag("$tag-icon"), 64.dp, tr(R.string.extensions_extension_icon))
                Text(title, color = PaletteTheme.ink, fontSize = 16.sp, lineHeight = 24.sp,
                    textAlign = TextAlign.Center, modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth().testTag("$tag-title"))
                if (description != null) Text(description, color = PaletteTheme.secondary, fontSize = 13.sp, lineHeight = 20.sp,
                    textAlign = TextAlign.Center, modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth().testTag("$tag-description"))
            }
        }
    }
}
