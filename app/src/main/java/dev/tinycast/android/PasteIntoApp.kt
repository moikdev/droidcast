package dev.tinycast.android

import androidx.annotation.StringRes
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.SystemClock
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.TextView
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*

/** How a paste ended. Every ending except [PASTED] leaves the text on the clipboard and says so. */
internal enum class PasteResult(@StringRes private val id: Int?) {
    PASTED(null),
    OTHER_WINDOW(R.string.commands_copied_the_app_behind_droidcast_changed_so),
    NO_FIELD(R.string.commands_copied_no_text_field_was_selected_in_the_app),
    PASSWORD(R.string.commands_copied_droidcast_does_not_paste_into),
    REFUSED(R.string.commands_copied_this_field_did_not_accept_the_paste),
    NO_ANSWER(R.string.commands_copied_the_app_did_not_answer_so_check_it),
    SERVICE_OFF(R.string.commands_copied_droidcast_app_actions_was_turned_off);

    val notice get() = id?.let { tr(it) }
    val said get() = id?.let { KeptText(it) }
}

/** The window the palette opened over, and the name of its app for a question about it. Droidcast's own windows have none. */
internal class PasteTarget(val window: Int, val app: Deferred<String?>)

/**
 * Puts a chosen snippet, clip or emoji into the app the palette opened over. Like Tinycast's `Paster`, it
 * writes the clipboard first and pastes only into the target captured when the palette opened. It borrows
 * [MenuSearchService], but only after its own switch is turned on.
 */
internal object PasteIntoApp {
    const val COPY = "copy-item"
    private const val KEY = "pasteIntoApps"
    private const val WAIT_MILLIS = 2000L
    /** A web page can need a moment to list its fields after its window is focused again. */
    private const val FIELD_WAIT_MILLIS = 600L
    private const val NOTICE_MILLIS = 4000
    const val MAX_NODES = 2000

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var chosen by mutableStateOf<Boolean?>(null)
    private var work: Job? = null

    private fun preferences(context: Context): SharedPreferences = context.getSharedPreferences("palette", Context.MODE_PRIVATE)
    fun enabled(context: Context) = chosen ?: preferences(context).getBoolean(KEY, false)
    fun enable(context: Context, on: Boolean) { PalettePreferences.write(preferences(context), KEY, on); chosen = on }
    /** The switch and Android's approval. With either missing, the palette copies as it always did. */
    fun active(context: Context) = enabled(context) && MenuSearch.service != null
    fun handles(context: Context, command: Command) = (command.kind == Kind.SNIPPET || command.kind == Kind.CLIP && command.mimeType == null) && active(context)
    fun copyCommand(command: Command) = Command(COPY, "Copy", "", payload = command.id)

    /** The window the palette is opening over. Only its number and its app's name are kept. */
    fun windowInFront(context: Context): PasteTarget? {
        if (!active(context)) return null
        val windows = runCatching { MenuSearch.service?.windows }.getOrNull().orEmpty().filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        // Quick Settings holds focus while its tile opens the palette. One app window is still unambiguous.
        val window = windows.firstOrNull { it.isFocused } ?: windows.singleOrNull() ?: return null
        // Asked now, because Android hides the window from the service once the palette covers it.
        return PasteTarget(window.id, scope.async { MenuSearch.callWithLimit { appName(context, window) } })
    }

    private fun appName(context: Context, window: AccessibilityWindowInfo): String? {
        val owner = window.root?.packageName?.toString()?.takeIf { it != context.packageName } ?: return null
        return runCatching { context.packageManager.run { getApplicationLabel(getApplicationInfo(owner, 0)).toString() } }.getOrDefault(owner)
    }

    /** Call after the text is on the clipboard and the palette is closing. */
    fun start(context: Context, windowId: Int, ended: (PasteResult) -> Unit = {}) {
        work?.cancel()
        work = scope.launch { val result = deliver(windowId); ended(result); result.notice?.let { tell(context, it) } }
    }

    private suspend fun deliver(windowId: Int): PasteResult {
        var deadline = SystemClock.uptimeMillis() + WAIT_MILLIS
        var last = PasteResult.OTHER_WINDOW
        while (SystemClock.uptimeMillis() < deadline) {
            val service = MenuSearch.service ?: return PasteResult.SERVICE_OFF
            // The attempt goes on in the background after the limit, so it must not paste once this has ended.
            val wanted = AtomicBoolean(true)
            val result = try { MenuSearch.callWithLimit { attempt(service, windowId, wanted) } } finally { wanted.set(false) }
            if (result == null) return PasteResult.NO_ANSWER
            if (result == PasteResult.NO_FIELD && last != result) deadline = minOf(deadline, SystemClock.uptimeMillis() + FIELD_WAIT_MILLIS)
            last = result
            if (last != PasteResult.OTHER_WINDOW && last != PasteResult.NO_FIELD) return last
            delay(50)
        }
        return last
    }

    private fun attempt(service: MenuSearchService, windowId: Int, wanted: AtomicBoolean): PasteResult {
        if (Build.VERSION.SDK_INT >= 33) service.clearCache()
        val window = service.windows.firstOrNull { it.id == windowId && it.isFocused } ?: return PasteResult.OTHER_WINDOW
        val field = window.root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.let { focusedField(it, wanted) }?.takeIf { it.refresh() }
        return when {
            field == null || !field.isFocused || !field.isEditable || !field.isEnabled -> PasteResult.NO_FIELD
            field.isPassword || isPasswordType(field.inputType) -> PasteResult.PASSWORD
            !wanted.getAndSet(false) -> PasteResult.NO_ANSWER
            field.performAction(AccessibilityNodeInfo.ACTION_PASTE) -> PasteResult.PASTED
            else -> PasteResult.REFUSED
        }
    }

    /**
     * Android reports a focused web page as one view, so its focused field has to be looked for inside it.
     * Chrome calls that view a FrameLayout, but like other views with their own node tree it says it is not focused.
     */
    private fun focusedField(focused: AccessibilityNodeInfo, wanted: AtomicBoolean): AccessibilityNodeInfo? {
        if (focused.isEditable || (focused.isFocused && focused.className?.endsWith("WebView") != true)) return focused
        return firstInTree(focused, wanted::get, { it.isFocused && it.isEditable }, { it.childCount }) { node, index -> node.getChild(index) }
    }

    /** Breadth first. Each child is a call to the app and one list on a page can have many thousands, so the limit counts children, not lists. */
    fun <T : Any> firstInTree(root: T, wanted: () -> Boolean, matches: (T) -> Boolean, count: (T) -> Int, child: (T, Int) -> T?): T? {
        val queue = ArrayDeque(listOf(root))
        var left = MAX_NODES
        while (true) {
            val node = queue.removeFirstOrNull() ?: return null
            if (matches(node)) return node
            for (index in 0 until minOf(count(node), left)) {
                if (!wanted()) return null
                left--
                child(node, index)?.let(queue::add)
            }
        }
    }

    /** A password shown as plain text no longer reports itself as a password, but keeps its input type. */
    fun isPasswordType(inputType: Int) = when (inputType and (InputType.TYPE_MASK_CLASS or InputType.TYPE_MASK_VARIATION)) {
        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
        InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD -> true
        else -> false
    }

    /**
     * Android 13 and later drop a toast from an app that is not in front and may not post notifications,
     * so the service shows the notice in its own small window. It takes no focus and no touches.
     */
    private suspend fun tell(context: Context, text: String) {
        val service = MenuSearch.service ?: return Toast.makeText(context, text, Toast.LENGTH_LONG).show()
        fun dp(value: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), service.resources.displayMetrics).toInt()
        val view = TextView(service).apply {
            this.text = text
            textSize = 14f
            setTextColor(Color.WHITE)
            setPadding(dp(18), dp(12), dp(18), dp(12))
            maxWidth = minOf(dp(480), service.resources.displayMetrics.widthPixels - dp(32))
            background = GradientDrawable().apply { setColor(0xFF292929.toInt()); cornerRadius = dp(14).toFloat(); setStroke(dp(1), 0x33FFFFFF) }
        }
        val place = WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE, PixelFormat.TRANSLUCENT)
        // The bottom of the screen belongs to the keyboard and to Android's own preview of the copied text.
        place.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        place.y = dp(72)
        place.title = tr(R.string.commands_droidcast_notice)
        val windows = service.getSystemService(WindowManager::class.java)
        val accessibility = service.getSystemService(AccessibilityManager::class.java)
        try {
            windows.addView(view, place)
            // Announced the way Android announces a toast.
            @Suppress("DEPRECATION") val event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED)
            event.className = Toast::class.java.name; event.packageName = service.packageName; event.text.add(text)
            if (accessibility.isEnabled) accessibility.sendAccessibilityEvent(event)
            delay(if (Build.VERSION.SDK_INT >= 29) accessibility.getRecommendedTimeoutMillis(NOTICE_MILLIS, AccessibilityManager.FLAG_CONTENT_TEXT).toLong() else NOTICE_MILLIS.toLong())
        } catch (_: WindowManager.BadTokenException) {
            // The service was turned off just now.
            Toast.makeText(context, text, Toast.LENGTH_LONG).show()
        } finally { runCatching { windows.removeViewImmediate(view) } }
    }
}
