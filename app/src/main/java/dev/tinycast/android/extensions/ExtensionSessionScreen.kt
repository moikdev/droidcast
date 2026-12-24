package dev.tinycast.android.extensions

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import dev.tinycast.android.MainActivity
import dev.tinycast.android.PaletteStore
import dev.tinycast.android.PasteIntoApp
import dev.tinycast.android.PasteResult
import dev.tinycast.android.PasteTarget
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/** Lets one launched command move the palette, and only while that command is still the one on screen. */
internal class ExtensionSessionScreen(private val store: PaletteStore, private val lists: Map<String, ExtensionListState>,
                                      private val grids: Map<String, ExtensionGridState>,
                                      private val activity: MainActivity?, private val close: () -> Unit) : ExtensionScreen {
    private val epoch = store.extensions.launchEpoch
    private fun current() = store.dialog == "extension-run" && !store.backupBusy && store.extensions.launchEpoch == epoch

    override fun openPreferences() {
        check(current()) { "This command screen is no longer current" }
        store.extensionSetupFromRun = true
        store.dialog = "extension-setup"
    }
    override fun clearSearch(root: JSONObject?): String? {
        if (!current() || root == null) return null
        lists[root.optString("id")]?.apply { search = TextFieldValue(""); echo.sent(""); selected = 0; detailRowId = null }
        grids[root.optString("id")]?.apply { search = TextFieldValue(""); echo.sent("") }
        return root.handle("onSearchTextChange")
    }
    override fun popToRoot(clearSearch: Boolean, message: String?) {
        if (!current()) return
        store.extensionReturnTo = null
        close()
        if (clearSearch) store.search("")
        store.message = message
    }
    override suspend fun pasteTarget(): PasteTarget? {
        if (!current() || activity == null || store.openedByLink || !PasteIntoApp.active(activity)) return null
        val target = store.pasteTarget ?: return null
        // Leaving the palette, even for a moment, replaces the target.
        return target.takeIf { it.app.await() != null && store.pasteTarget === it }
    }
    override suspend fun paste(target: PasteTarget, label: String, text: String, finished: suspend () -> Unit): PasteResult {
        val palette = checkNotNull(activity) { "This command screen is no longer current" }
        palette.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label, text))
        // Closing the palette can end the command before it hears how the paste went. But opened from selected text,
        // the palette is part of the other app's task, and stepping back would take that app along.
        if (palette.isTaskRoot) palette.moveTaskToBack(true) else palette.finish()
        val result = CompletableDeferred<PasteResult>()
        PasteIntoApp.start(palette.applicationContext, target.window) { result.complete(it) }
        palette.lifecycleScope.launch {
            result.await()
            // Nobody can answer a question the command asks from here on.
            withTimeoutOrNull(3000) { finished() }
            // The palette may have been opened again in the meantime. Then only this command is over.
            if (palette.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) popToRoot(false, null) else palette.finish()
        }
        return result.await()
    }
    override fun tell(message: String) { store.message = message }
}
