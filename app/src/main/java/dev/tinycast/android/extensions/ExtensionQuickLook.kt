package dev.tinycast.android.extensions

import android.net.Uri
import android.provider.DocumentsContract
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import dev.tinycast.android.Command
import dev.tinycast.android.FilePreview
import dev.tinycast.android.Glyph
import dev.tinycast.android.Kind
import dev.tinycast.android.KeyChord
import dev.tinycast.android.PaletteTheme
import dev.tinycast.android.R
import dev.tinycast.android.ScaledDialog
import dev.tinycast.android.asChord
import dev.tinycast.android.ofWindow
import dev.tinycast.android.tr
import java.io.File
import java.io.FileNotFoundException
import java.net.URI
import org.json.JSONObject

/** The file an item offers for Quick Look. */
internal data class ExtensionQuickLook(val path: String, val name: String)

internal fun isQuickLook(action: JSONObject?) = action?.props()?.opt("__androidQuickLook") == true
internal fun extensionQuickLook(item: JSONObject?): ExtensionQuickLook? {
    val value = item?.props()?.opt("quickLook") as? JSONObject ?: return null
    val path = (value.opt("path") as? String)?.takeIf { it.isNotBlank() && it.length <= 4096 } ?: return null
    return ExtensionQuickLook(path, (value.opt("name") as? String).orEmpty().ifBlank { path.trimEnd('/').substringAfterLast('/') })
}
/** An extension's home folder is its own data folder. Anything it could not read itself is refused. */
internal fun quickLookDocument(filesDir: File, extensionId: String, path: String): String {
    val home = File(filesDir, "extension-data/$extensionId").path
    return ExtensionFiles.documentId(filesDir, extensionId, when {
        path.startsWith("file:") -> requireNotNull(URI(path.replace(" ", "%20")).path)
        path == "~" || path.startsWith("~/") -> home + path.drop(1)
        else -> path
    })
}

@Composable
internal fun ExtensionQuickLookDialog(file: ExtensionQuickLook?, extensionId: String, toggle: KeyChord?, close: () -> Unit) {
    val context = LocalContext.current
    val focus = remember { FocusRequester() }
    val tooltips = LocalExtensionTooltips.current
    LaunchedEffect(Unit) { tooltips?.clear() }
    val (document, problem) = remember(file, extensionId) {
        if (file == null) null to R.string.extensions_this_item_has_no_file_to_preview
        else try { quickLookDocument(context.filesDir, extensionId, file.path) to null }
            catch (_: FileNotFoundException) { null to R.string.extensions_this_file_does_not_exist_2 }
            catch (_: Exception) { null to R.string.extensions_extensions_can_only_show_files_in_their_own }
    }
    ScaledDialog(close, DialogProperties(usePlatformDefaultWidth = false)) {
        FormPickerBackdrop()
        LaunchedEffect(Unit) { withFrameNanos { }; runCatching { focus.requestFocus() } }
        val height = LocalConfiguration.current.screenHeightDp.dp.ofWindow() * .85f
        Surface(Modifier.padding(horizontal = 12.dp).widthIn(max = 640.dp).fillMaxWidth().then(if (document != null) Modifier.height(height) else Modifier.heightIn(max = height))
            .onPreviewKeyEvent { event ->
                val key = event.nativeKeyEvent
                val closes = key.keyCode == android.view.KeyEvent.KEYCODE_ESCAPE || (toggle != null && key.asChord() == toggle)
                if (closes && key.action == android.view.KeyEvent.ACTION_DOWN && key.repeatCount == 0) close()
                closes
            }.testTag("extension-quick-look"), shape = MaterialTheme.shapes.extraLarge, color = PaletteTheme.surface) {
            Column {
                Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(file?.name ?: tr(R.string.extensions_quick_look), color = PaletteTheme.ink, fontSize = 18.sp, lineHeight = 26.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).semantics { heading() }.testTag("extension-quick-look-name"))
                    val button = if (document == null) Modifier.focusRequester(focus) else Modifier
                    IconButton(onClick = close, modifier = button.size(48.dp).testTag("extension-quick-look-close").semantics { contentDescription = tr(R.string.extensions_close_preview) }) { Glyph("close", PaletteTheme.ink, 20) }
                }
                HorizontalDivider(color = PaletteTheme.separator)
                if (document == null) Text(problem?.let { tr(it) }.orEmpty(), color = PaletteTheme.secondary, fontSize = 14.sp, lineHeight = 21.sp,
                    modifier = Modifier.padding(20.dp).testTag("extension-quick-look-problem"))
                else Box(Modifier.weight(1f).fillMaxWidth()) {
                    val command = remember(document) { Command("extension-quick-look:$document", file!!.name, "", Kind.FILE,
                        payload = DocumentsContract.buildDocumentUri(context.packageName + ".extension-files", document).toString()) }
                    FilePreview(null, command, full = true, focusable = Modifier.focusRequester(focus))
                }
            }
        }
    }
}
