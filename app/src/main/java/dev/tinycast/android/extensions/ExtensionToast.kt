package dev.tinycast.android.extensions

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.tinycast.android.Glyph
import dev.tinycast.android.PaletteFooter
import dev.tinycast.android.PaletteTheme
import dev.tinycast.android.R
import dev.tinycast.android.tr
import org.json.JSONObject

/** The toast a command is showing. A new object replaces it on every update, so an old button cannot run a new action. */
internal class ExtensionToast(val id: Int, val style: String, val title: String, val message: String, val actions: List<Action>) {
    class Action(val title: String, val token: String)
    private val shownAt = System.nanoTime()
    /** Text that a new render should not wipe: work still going on, or a result there was no time to read. */
    val lasting get() = text.takeIf { actions.isEmpty() && (style == "animated" || System.nanoTime() - shownAt < 5_000_000_000) }.orEmpty()
    val text get() = listOf(title, message).filter { it.isNotEmpty() }.joinToString(" · ")

    companion object {
        fun parse(id: Int, options: JSONObject?): ExtensionToast {
            fun text(source: JSONObject?, name: String, limit: Int) = (source?.opt(name) as? String)?.trim()?.take(limit).orEmpty()
            return ExtensionToast(id, text(options, "style", 20).lowercase(), text(options, "title", 300), text(options, "message", 1000),
                listOf("primaryAction", "secondaryAction").mapNotNull { name ->
                    val action = options?.optJSONObject(name)
                    val title = text(action, "title", 80); val token = action?.opt("token") as? String
                    if (title.isEmpty() || token.isNullOrEmpty() || token.length > 100) null else Action(title, token)
                })
        }
    }
}

/** A toast with buttons. A toast without them stays a line of text in the command's footer. */
@Composable
internal fun ExtensionToastBar(toast: ExtensionToast?, act: (ExtensionToast, ExtensionToast.Action) -> Unit) {
    if (toast == null || toast.actions.isEmpty()) return
    Box(Modifier.testTag("extension-toast")) {
        HorizontalDivider(color = PaletteTheme.separator)
        PaletteFooter(metadata = { modifier ->
            // The state belongs to what TalkBack announces, and failure has its own shape as well as its color.
            Row(modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (toast.style == "animated") CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                else if (toast.style == "failure") Box(Modifier.semantics { contentDescription = tr(R.string.extensions_failed) }) { Glyph("close", MaterialTheme.colorScheme.error, 14) }
                else Box(Modifier.size(8.dp).background(PaletteTheme.tint(0xFF6BCB8B, 0xFF166534), CircleShape).semantics { contentDescription = tr(R.string.done) })
                Column(Modifier.weight(1f)) {
                    Text(toast.title, fontSize = 13.sp, lineHeight = 18.sp, color = PaletteTheme.ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (toast.message.isNotEmpty()) Text(toast.message, fontSize = 12.sp, lineHeight = 16.sp, color = PaletteTheme.secondary, maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
            }
        }) {
            @OptIn(ExperimentalLayoutApi::class)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End)) {
                toast.actions.forEachIndexed { index, action ->
                    // A press that began on another button must not run this one when it ends.
                    key(toast.id, index, action.title) {
                        TextButton({ act(toast, action) }, Modifier.heightIn(min = 48.dp).testTag("extension-toast-action-$index")) {
                            Text(action.title, fontSize = 13.sp, lineHeight = 18.sp, color = if (index == 0) PaletteTheme.ink else PaletteTheme.secondary)
                        }
                    }
                }
            }
        }
    }
}
