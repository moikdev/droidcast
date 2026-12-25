package dev.tinycast.android

import android.os.Build
import android.view.View
import androidx.compose.foundation.layout.size
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private class SearchKeyboardLifetime { var active = true }
private class KeyboardRetry { var job: Job? = null; var withdrawing = false }

private const val STALL_MS = 1500L
private const val WITHDRAW_MS = 100L

/**
 * For a search field whose keyboard waits for a tap. TalkBack, Switch Access and Voice Access click the field
 * without touching it, so [open] has to run for that click too.
 */
internal fun Modifier.onSearchFieldClick(open: () -> Unit) = semantics { onClick { open(); true } }

/** Whether the keyboard is open right now. Back and its own button close it without telling the search field. */
internal fun View.showsKeyboard() = ViewCompat.getRootWindowInsets(this)?.isVisible(WindowInsetsCompat.Type.ime()) == true

/** Set an explicit visibility state without replacing the editor's text or focus. */
@Composable
internal fun SearchKeyboardButton(
    imeVisible: Boolean,
    owner: Any,
    tag: String,
    focus: FocusRequester,
    focused: Boolean,
    current: () -> Boolean,
    requested: (Boolean) -> Unit
) {
    val view = LocalView.current
    val keyboard = LocalSoftwareKeyboardController.current
    // A callback from an earlier mode stays obsolete even after visible/hidden
    // returns to its former value within the same search owner.
    val lifetime = remember(owner, imeVisible) { SearchKeyboardLifetime() }
    val scope = rememberCoroutineScope()
    val retry = remember { KeyboardRetry() }
    val editing by rememberUpdatedState(focused && current())
    DisposableEffect(lifetime) { onDispose {
        lifetime.active = false
        // A keyboard that arrives just as it is withdrawn still has to be asked back.
        if (!retry.withdrawing) retry.job?.cancel()
    } }
    DisposableEffect(owner) { onDispose { retry.job?.cancel() } }
    LaunchedEffect(editing) { if (!editing) retry.job?.cancel() }
    // A menu can open after the last frame, so the owner is asked again and not only the composed state.
    fun hidden() = editing && current() && view.hasWindowFocus() &&
        ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.ime()) == false
    val activate: () -> Boolean = {
        val insets = ViewCompat.getRootWindowInsets(view)
        if (lifetime.active && view.hasWindowFocus() && current() &&
            insets != null && insets.isVisible(WindowInsetsCompat.Type.ime()) == imeVisible) {
            val show = !imeVisible
            requested(show)
            val controller = ViewCompat.getWindowInsetsController(view)
            if (show && retry.job?.isActive == true) {
                // Asking again now would only disturb the request that is already running.
            } else if (show) {
                focus.requestFocus()
                keyboard?.show()
                controller?.show(WindowInsetsCompat.Type.ime())
                // Android can accept this request and never show the keyboard, and it ignores repeats
                // while the first is pending. Withdraw it once and ask again. Before Android 11 a floating
                // keyboard is reported as hidden, so a retry there could close one that is in use.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) retry.job = scope.launch {
                    delay(STALL_MS)
                    if (!lifetime.active || !hidden()) return@launch
                    retry.withdrawing = true
                    try {
                        controller?.hide(WindowInsetsCompat.Type.ime())
                        delay(WITHDRAW_MS)
                        if (!hidden()) return@launch
                        keyboard?.show()
                        controller?.show(WindowInsetsCompat.Type.ime())
                    } finally { retry.withdrawing = false }
                    delay(STALL_MS)
                }
            } else {
                retry.job?.cancel()
                keyboard?.hide()
                controller?.hide(WindowInsetsCompat.Type.ime())
            }
            true
        } else false
    }
    // Publish the same owned action for accessibility. Foundation's default
    // click semantics forwards through a mutable node to its latest callback;
    // a retained action must instead keep this visibility/owner snapshot.
    IconButton(onClick = { activate() }, modifier = Modifier.size(48.dp).testTag(tag).clearAndSetSemantics {
        role = Role.Button
        contentDescription = if (imeVisible) tr(R.string.launcher_hide_on_screen_keyboard) else tr(R.string.launcher_show_on_screen_keyboard)
        onClick { activate() }
    }) {
        Glyph(if (imeVisible) "keyboard-hide" else "keyboard", PaletteTheme.tertiary, 20)
    }
}
