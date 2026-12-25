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
    class Message(val title: String, val text: String) : MenuSearchState
}

/**
 * Owns the one reading that may exist. Android hides a covered window from accessibility services, so the
 * palette steps aside, the app that was behind it is read or activated, and the palette comes back if
 * there is something to show. Everything here runs on the main thread except calls into the other app.
 */
internal object MenuSearch {
    const val COMMAND = "menu-search"
    const val PARTLY_READ = "This screen is large, so only part of it was read."
    const val SHOW = "dev.droidcast.SHOW_MENU_SEARCH"
    var lifetime = 120_000L; @androidx.annotation.VisibleForTesting set
    private const val ANSWER_MILLIS = 3000L
    /** No new reading starts after this, so a large screen cannot keep the palette away for ten full readings. */
    private const val RETRY_MILLIS = 3000L
    private const val NOTHING_DONE = "Droidcast did not press anything."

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
            reading = scan(service, window.id) ?: return@stepAside MenuSearchState.Message("$app did not answer", "It may be busy. Try again in a moment.")
            if (reading.found.isNotEmpty()) break
        }
        val actions = reading!!.found.map { it.first }
        if (actions.isEmpty()) MenuSearchState.Message("No actions found in $app", if (reading.truncated) "$PARTLY_READ Nothing in that part is labelled as a button or control."
            else "Nothing on this screen is labelled as a button or control. Some apps, such as games, do not share this with Android.")
        else MenuSearchState.Ready(app, window.packageName, window.id, actions, reading.truncated)
    }

    fun activate(palette: Activity, action: MenuAction) {
        val from = state as? MenuSearchState.Ready ?: return
        stepAside(palette) { service ->
            val window = windowInFront(service)
            if (window?.packageName != from.packageName) return@stepAside MenuSearchState.Message("${from.app} is no longer in front", "It was closed or another app took its place. $NOTHING_DONE")
            if (window.id != from.windowId) return@stepAside MenuSearchState.Message("${from.app} opened or closed a window", "The list was for a different window. $NOTHING_DONE")
            val retryUntil = SystemClock.uptimeMillis() + RETRY_MILLIS
            for (attempt in 0 until 10) {
                if (attempt > 0) { if (SystemClock.uptimeMillis() >= retryUntil) break; delay(100) }
                val reading = scan(service, window.id) ?: return@stepAside MenuSearchState.Message("${from.app} did not answer", "It may be busy. $NOTHING_DONE")
                val element = reading.found.firstOrNull { it.first == action }?.second ?: continue
                val stillThere = callWithLimit { MenuReader.stillOffers(element, action) }
                    ?: return@stepAside MenuSearchState.Message("${from.app} did not answer", "It may be busy. $NOTHING_DONE")
                if (!stillThere) continue
                val done = callWithLimit {
                    (element as NodeElement).node.performAction(when (action.kind) {
                        MenuActionKind.TAP -> AccessibilityNodeInfo.ACTION_CLICK
                        MenuActionKind.HOLD -> AccessibilityNodeInfo.ACTION_LONG_CLICK
                        MenuActionKind.CUSTOM -> action.customId
                    })
                } ?: return@stepAside MenuSearchState.Message("${from.app} did not answer", "The action may not have finished. Check the app before you try again.")
                return@stepAside if (done) null else MenuSearchState.Message("${from.app} did not confirm the action", "It may not have run. Check the app before you try again.")
            }
            MenuSearchState.Message("This control changed or is gone", "${from.app} is showing something different now. $NOTHING_DONE")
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
                state = MenuSearchState.Message("This list expired", "Droidcast forgets what it read after 2 minutes.")
            }
            try { service.startActivity(Intent(service, MainActivity::class.java).setAction(SHOW).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)) }
            catch (_: Exception) { forget() }
        }
    }

    private class Front(val id: Int, val packageName: String)
    private val noApp = MenuSearchState.Message("No app behind Droidcast", "Open an app, then open Droidcast over it.")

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
    }.getOrDefault("This app")
}
