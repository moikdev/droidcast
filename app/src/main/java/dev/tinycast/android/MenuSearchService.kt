package dev.tinycast.android

import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.*

/**
 * The only part of Droidcast that can read another app's screen. It is separate from the keyboard
 * service, asks for no events, and does nothing until [MenuSearch] is run by the user. [SystemActions] also
 * uses it to lock the screen and open the power menu, which read nothing.
 */
class MenuSearchService : AccessibilityService() {
    // PasteIntoApp borrows this service too, behind its own switch. It needs no events either.
    override fun onServiceConnected() = MenuSearch.connected(this)
    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit
    override fun onUnbind(intent: Intent?): Boolean { MenuSearch.disconnected(this); return super.onUnbind(intent) }
    override fun onDestroy() { MenuSearch.disconnected(this); super.onDestroy() }
}

private class NodeElement(val node: AccessibilityNodeInfo) : ScreenElement {
    // A read-only text field is not "editable" to Android but still holds what someone typed.
    override val isPrivate get() = node.isPassword || node.isEditable ||
        node.className?.let { it.endsWith("EditText") || it.endsWith("AutoCompleteTextView") } == true
    override val isVisible get() = node.isVisibleToUser
    override val isEnabled get() = node.isEnabled
    override val isClickable get() = node.isClickable && AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK in node.actionList
    override val isLongClickable get() = node.isLongClickable && AccessibilityNodeInfo.AccessibilityAction.ACTION_LONG_CLICK in node.actionList
    @Suppress("DEPRECATION") override val checked get() = if (node.isCheckable) node.isChecked else null
    override val type get() = "${node.className}#${node.viewIdResourceName}"
    override val label get() = node.contentDescription?.takeIf(CharSequence::isNotBlank) ?: node.text?.takeIf(CharSequence::isNotBlank)
        ?: if (Build.VERSION.SDK_INT >= 28) node.tooltipText else null
    // Android's own actions use small numbers or the framework's 0x01 resource package.
    override val customActions get() = node.actionList.filter { it.id ushr 24 > 1 }.map { it.id to it.label }
    override val childCount get() = node.childCount
    override fun child(index: Int) = node.getChild(index)?.let(::NodeElement)
    override fun refresh() = node.refresh()
}

internal sealed interface MenuSearchState {
    data object Idle : MenuSearchState
    data object Working : MenuSearchState
    class Ready(val app: String, val packageName: String, val windowId: Int, val actions: List<MenuAction>, val truncated: Boolean) : MenuSearchState
    class Message(private val heading: KeptText, private val detail: KeptText) : MenuSearchState { val title get() = heading.text; val text get() = detail.text }
}

/**
 * Owns the one reading that may exist. Android hides a covered window from accessibility services, so the
 * palette steps aside, the app that was behind it is read or activated, and the palette comes back if
 * there is something to show. Everything here runs on the main thread except calls into the other app.
 */
internal object MenuSearch {
    const val COMMAND = "menu-search"
    const val SHOW = "dev.droidcast.SHOW_MENU_SEARCH"
    var lifetime = 120_000L; @androidx.annotation.VisibleForTesting set
    private const val ANSWER_MILLIS = 3000L
    /** No new reading starts after this, so a large screen cannot keep the palette away for ten full readings. */
    private const val RETRY_MILLIS = 3000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    var service by mutableStateOf<MenuSearchService?>(null); private set
    var state by mutableStateOf<MenuSearchState>(MenuSearchState.Idle); private set
    private var work: Job? = null
    private var expiry: Job? = null
    private var aside = false

    fun connected(value: MenuSearchService) { service = value }
    fun disconnected(value: MenuSearchService) { if (service === value) { service = null; forget() } }
    /** The palette is back in front, so from now on closing it drops the list. */
    fun returned() { aside = false }
    fun paletteStopped() { if (!aside) forget() }
    fun forget() {
        work?.cancel(); expiry?.cancel(); aside = false
        state = MenuSearchState.Idle
    }

    fun read(palette: Activity) = stepAside(palette) { service ->
        val window = windowInFront(service) ?: return@stepAside noApp
        val app = appName(service, window.packageName)
        var reading: ScreenReading? = null
        val retryUntil = SystemClock.uptimeMillis() + RETRY_MILLIS
        for (attempt in 0 until 10) {
            // An app that has just come back to the front may still be filling its screen.
            if (attempt > 0) { if (SystemClock.uptimeMillis() >= retryUntil) break; delay(100) }
            reading = scan(service, window.id) ?: return@stepAside MenuSearchState.Message(KeptText(R.string.mcp_did_not_answer, app), KeptText(R.string.mcp_it_may_be_busy_try_again_in_a_moment))
            if (reading.found.isNotEmpty()) break
        }
        val actions = reading!!.found.map { it.first }
        if (actions.isEmpty()) MenuSearchState.Message(KeptText(R.string.mcp_no_actions_found_in, app), if (reading.truncated) KeptText(R.string.mcp_nothing_labelled_in_the_part_read)
            else KeptText(R.string.mcp_nothing_on_this_screen_is_labelled_as_a))
        else MenuSearchState.Ready(app, window.packageName, window.id, actions, reading.truncated)
    }

    fun activate(palette: Activity, action: MenuAction) {
        val from = state as? MenuSearchState.Ready ?: return
        stepAside(palette) { service ->
            val window = windowInFront(service)
            if (window?.packageName != from.packageName) return@stepAside MenuSearchState.Message(KeptText(R.string.mcp_is_no_longer_in_front, from.app), KeptText(R.string.mcp_it_was_closed_or_another_app_took_its_place))
            if (window.id != from.windowId) return@stepAside MenuSearchState.Message(KeptText(R.string.mcp_opened_or_closed_a_window, from.app), KeptText(R.string.mcp_the_list_was_for_a_different_window))
            val retryUntil = SystemClock.uptimeMillis() + RETRY_MILLIS
            for (attempt in 0 until 10) {
                if (attempt > 0) { if (SystemClock.uptimeMillis() >= retryUntil) break; delay(100) }
                val reading = scan(service, window.id) ?: return@stepAside MenuSearchState.Message(KeptText(R.string.mcp_did_not_answer, from.app), KeptText(R.string.mcp_it_may_be_busy_droidcast_did_not_press))
                val element = reading.found.firstOrNull { it.first == action }?.second ?: continue
                val stillThere = callWithLimit { MenuReader.stillOffers(element, action) }
                    ?: return@stepAside MenuSearchState.Message(KeptText(R.string.mcp_did_not_answer, from.app), KeptText(R.string.mcp_it_may_be_busy_droidcast_did_not_press))
                if (!stillThere) continue
                val done = callWithLimit {
                    (element as NodeElement).node.performAction(when (action.kind) {
                        MenuActionKind.TAP -> AccessibilityNodeInfo.ACTION_CLICK
                        MenuActionKind.HOLD -> AccessibilityNodeInfo.ACTION_LONG_CLICK
                        MenuActionKind.CUSTOM -> action.customId
                    })
                } ?: return@stepAside MenuSearchState.Message(KeptText(R.string.mcp_did_not_answer, from.app), KeptText(R.string.mcp_the_action_may_not_have_finished_check_the))
                return@stepAside if (done) null else MenuSearchState.Message(KeptText(R.string.mcp_did_not_confirm_the_action, from.app), KeptText(R.string.mcp_it_may_not_have_run_check_the_app_before_you))
            }
            MenuSearchState.Message(KeptText(R.string.mcp_this_control_changed_or_is_gone), KeptText(R.string.mcp_is_showing_something_different_now_droidcast, from.app))
        }
    }

    /** Runs [work] with the palette out of the way. Null means it is finished and the palette can close. */
    private fun stepAside(palette: Activity, work: suspend (MenuSearchService) -> MenuSearchState?) {
        val service = service ?: return
        forget()
        state = MenuSearchState.Working
        aside = true
        palette.moveTaskToBack(true)
        this.work = scope.launch {
            val result = work(service)
            if (result == null) { forget(); palette.finish(); return@launch }
            state = result
            if (result is MenuSearchState.Ready) expiry = scope.launch {
                delay(lifetime)
                state = MenuSearchState.Message(KeptText(R.string.mcp_this_list_expired), KeptText(R.string.mcp_droidcast_forgets_what_it_read_after_2))
            }
            try { service.startActivity(Intent(service, MainActivity::class.java).setAction(SHOW).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)) }
            catch (_: Exception) { forget() }
        }
    }

    private class Front(val id: Int, val packageName: String)
    private val noApp = MenuSearchState.Message(KeptText(R.string.mcp_no_app_behind_droidcast), KeptText(R.string.mcp_open_an_app_then_open_droidcast_over_it))

    /** Waits for the palette to be gone and another app's window to have focus. Null for Home and for Droidcast itself. */
    private suspend fun windowInFront(service: MenuSearchService): Front? {
        val home = service.packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)?.activityInfo?.packageName
        val deadline = SystemClock.uptimeMillis() + ANSWER_MILLIS
        while (SystemClock.uptimeMillis() < deadline) {
            val remaining = (deadline - SystemClock.uptimeMillis()).coerceAtLeast(1L)
            val front = callWithLimit(remaining) {
                service.windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isFocused }
                    ?.let { window -> window.root?.packageName?.let { Front(window.id, it.toString()) } }
            }
            if (front != null && front.packageName != service.packageName) return front.takeIf { it.packageName != home }
            delay(50)
        }
        return null
    }

    /** Null when the app does not answer in time. Runs detached so a stalled Binder call cannot block the timeout. */
    suspend fun <T> callWithLimit(limitMillis: Long = ANSWER_MILLIS, block: () -> T): T? {
        val deferred = scope.async(Dispatchers.IO) { runCatching(block).getOrNull() }
        return withTimeoutOrNull(limitMillis) { deferred.await() }
    }

    /** Null when the app does not answer in time. A late answer is discarded. */
    private suspend fun scan(service: MenuSearchService, windowId: Int): ScreenReading? = callWithLimit {
        if (Build.VERSION.SDK_INT >= 33) service.clearCache()
        service.windows.firstOrNull { it.id == windowId }?.root?.let { MenuReader(SystemClock::uptimeMillis).read(NodeElement(it)) }
    }

    private fun appName(service: MenuSearchService, packageName: String): String = runCatching {
        service.packageManager.run { getApplicationLabel(getApplicationInfo(packageName, 0)).toString() }
    }.getOrElse { tr(R.string.mcp_this_app) }
}
