package dev.tinycast.android.extensions

import androidx.compose.ui.text.input.TextFieldValue
import dev.tinycast.android.PaletteStore
import org.json.JSONObject

/** Lets one launched command move the palette, and only while that command is still the one on screen. */
internal class ExtensionSessionScreen(private val store: PaletteStore, private val lists: Map<String, ExtensionListState>,
                                      private val grids: Map<String, ExtensionGridState>, private val close: () -> Unit) : ExtensionScreen {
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
    override fun tell(message: String) { store.message = message }
}
