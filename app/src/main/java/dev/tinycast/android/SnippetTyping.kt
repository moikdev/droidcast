package dev.tinycast.android

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.InputMethod
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.SharedPreferences
import android.graphics.PixelFormat
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.text.Spanned
import android.text.style.CharacterStyle
import android.text.style.ParagraphStyle
import android.text.style.SuggestionSpan
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import androidx.annotation.RequiresApi
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.json.JSONArray

/**
 * Replaces a snippet's keyword with its text when the keyword is typed in another app. Off until the user turns it on
 * here and approves [SnippetTypingService] in Android. Neither value is in a backup or in the settings file.
 */
internal object SnippetTyping {
    private const val ON = "expandTypedKeywords"
    private const val EXCLUDED = "expandTypedKeywordsExcept"
    var service by mutableStateOf<SnippetTypingService?>(null); private set
    private var on by mutableStateOf<Boolean?>(null)
    private var without by mutableStateOf<Set<String>?>(null)

    private fun preferences(context: Context): SharedPreferences = context.getSharedPreferences("palette", Context.MODE_PRIVATE)
    fun enabled(context: Context) = on ?: preferences(context).getBoolean(ON, false)
    /** Turning it off also withdraws Android's approval, so nothing typed reaches Droidcast any more. */
    fun enable(context: Context, value: Boolean) {
        PalettePreferences.write(preferences(context), ON, value); on = value
        if (!value) service?.disableSelf()
    }
    /** Packages of the apps the user left out. */
    fun excluded(context: Context): Set<String> = without ?: preferences(context).getStringSet(EXCLUDED, emptySet())!!.toSet()
    fun exclude(context: Context, app: String, value: Boolean) {
        val next = excluded(context).let { if (value) it + app else it - app }
        PalettePreferences.write(preferences(context), EXCLUDED, next); without = next
    }
    fun watches(context: Context, app: String?) = enabled(context) && app != null && app != context.packageName && app !in excluded(context)

    fun connected(value: SnippetTypingService) { service = value }
    fun disconnected(value: SnippetTypingService) { if (service === value) service = null }
}

/**
 * Looks at the text next to the cursor while the user types, and puts a snippet in place of its keyword.
 *
 * On Android 13 and later it uses the accessibility input method, which reads and edits only around the cursor and keeps
 * the field's undo history. Before that it hears of text changes and can only set the text of a whole field, so it leaves
 * fields alone where that would lose something. Calls into the other app can block, so they run on a thread of their own.
 */
internal class SnippetWatch(private val service: AccessibilityService) {
    /** What the keyboard reported last: the selected range, and the word it still holds. */
    class Selection(val start: Int, val end: Int, val composingStart: Int = -1, val composingEnd: Int = -1)
    /** One stay in one text field. */
    private class Field(val connection: InputMethod.AccessibilityInputConnection)
    /** [composing] characters before the cursor still belong to the keyboard. Web pages do not say where in the field the text starts. */
    private class Look(val near: NearCursor, val composing: Int, val knowsPlace: Boolean)
    private class Library(val snippets: List<SavedItem>, val keywords: SnippetKeywords)

    private val main = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("snippet-keywords").apply { start() }
    private val worker = Handler(thread.looper)
    private val preferences = service.getSharedPreferences("palette", Context.MODE_PRIVATE)
    @Volatile private var library = Library(emptyList(), SnippetKeywords(emptyList()))
    @Volatile private var field: Field? = null
    @Volatile private var selection = Selection(-1, -1)
    @Volatile private var stopped = false
    /** Used by one thread only: the worker on Android 13 and later, the main thread before that. */
    private val run = TypedRun()
    private val runner = if (Build.VERSION.SDK_INT >= 33) worker else main
    private val pause = Runnable { run.pause() }
    private val load = Runnable { library = items("snippets").let { Library(it, SnippetKeywords(it)) } }
    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key == "snippets") { worker.removeCallbacks(load); worker.post(load) }
    }

    init { preferences.registerOnSharedPreferenceChangeListener(preferenceListener); worker.post(load) }

    fun stop() {
        stopped = true; field = null
        preferences.unregisterOnSharedPreferenceChangeListener(preferenceListener)
        main.removeCallbacks(pause); thread.quit()
    }

    private fun items(key: String): List<SavedItem> = runCatching {
        val array = JSONArray(preferences.getString(key, "[]"))
        List(array.length()) { array.getJSONObject(it).run { SavedItem(getString("id"), getString("title"), getString("body"), optString("alias")) } }
    }.getOrDefault(emptyList())

    /** The snippet's text, or null when it needs an answer, a selection or clipboard text that is not there. */
    private fun expand(id: String): TemplateEngine.Result? {
        val snippets = library.snippets
        val item = snippets.firstOrNull { it.id == id } ?: return null
        val session = SnippetSession(item, snippets, SnippetSession.capture(service, items("clips"), ::clipboard))
        if (session.asksForInput) return null
        return (session.expansion as? SnippetExpansion.Ready)?.result?.takeIf { it.text.length in 1..MAX_TEXT }
    }

    // --- Android 13 and later ---------------------------------------------------------------------------------------

    @RequiresApi(33) fun started(info: EditorInfo, connection: InputMethod.AccessibilityInputConnection?) {
        // A field without a type, as in a terminal, takes keys and has no text to replace.
        val watched = connection != null && SnippetTyping.watches(service, info.packageName) &&
            info.inputType != InputType.TYPE_NULL && !PasteIntoApp.isPasswordType(info.inputType)
        field = if (watched) Field(connection!!) else null
        worker.post { run.forget() }
        moved(Selection(info.initialSelStart, info.initialSelEnd))
    }
    fun finished() { field = null; worker.post { run.forget() } }
    @RequiresApi(33) fun moved(to: Selection) {
        selection = to
        if (field == null) return
        worker.removeCallbacks(look); worker.post(look)
    }

    private val look = Runnable { if (Build.VERSION.SDK_INT >= 33) field?.let(::look) }
    @RequiresApi(33) private fun look(field: Field) {
        val selection = selection
        if (selection.start != selection.end) return run.selected(minOf(selection.start, selection.end))
        val seen = read(field) ?: return
        restartPause()
        val match = run.look(seen.near, library.keywords) ?: return
        replace(field, seen, match)
    }

    private fun restartPause() { runner.removeCallbacks(pause); runner.postDelayed(pause, PAUSE_MILLIS) }

    /** Null when the field does not answer, or has moved on since the keyboard's last report. Then another report follows. */
    @RequiresApi(33) private fun read(field: Field): Look? {
        val selection = selection
        val text = field.connection.getSurroundingText(NearCursor.BEFORE, NearCursor.AFTER, 0) ?: return null
        val at = text.selectionStart
        if (at != text.selectionEnd || at !in 0..text.text.length) return null
        val near = NearCursor.of(text.text, at)
        val cursor = if (text.offset >= 0) text.offset + at else if (at < NearCursor.BEFORE) at else selection.end
        if (selection.end >= 0 && selection.end != cursor) return null
        if (selection.composingStart !in 0 until selection.composingEnd) return Look(near.copy(cursor = cursor), 0, text.offset >= 0)
        val length = cursor - selection.composingStart
        val word = selection.composingEnd == cursor && length <= near.before.length &&
            service.inputLanguage()?.let { !convertsText(near.before.takeLast(length), it) } == true
        return Look(near.copy(cursor = cursor, composing = if (word) NearCursor.Composing.WORD else NearCursor.Composing.CONVERTING), length, text.offset >= 0)
    }

    @RequiresApi(33) private fun replace(field: Field, seen: Look, match: SnippetKeywords.Match) {
        val result = expand(match.id) ?: return
        val now = read(field)
        // Working out the text can take a moment, and the user may have typed on, moved or left.
        if (stopped || this.field !== field || !SnippetTyping.enabled(service) || now == null || now.near.copy(composing = seen.near.composing) != seen.near ||
            now.near.composing == NearCursor.Composing.CONVERTING) return
        val connection = field.connection
        val start = now.near.cursor - match.length
        /** Selecting is safer, since a key that arrives in between is then kept. It needs the place in the field. */
        fun take(before: Int, after: Int) = if (now.knowsPlace) connection.setSelection(start, start + before + after) else connection.deleteSurroundingText(before, after)
        // Ends the word the keyboard holds, which a commit would replace instead of the keyword.
        if (now.composing > 0) connection.commitText(now.near.before.takeLast(now.composing), 1, null)
        take(match.length, 0)
        // In two parts, because moving the cursor afterwards mixes up the undo steps of some fields.
        val cursor = result.cursor ?: result.text.length
        if (cursor > 0) connection.commitText(result.text.substring(0, cursor), 1, null)
        if (cursor < result.text.length) connection.commitText(result.text.substring(cursor), 0, null)
        val got = inserted(connection, now.near.before.dropLast(match.length), now.near.after, result.text.length)
        if (got != null && isCutShort(result.text, got.first + got.second)) {
            take(got.first.length, got.second.length)
            connection.commitText(now.near.before.takeLast(match.length), 1, null)
        }
        run.forget()
        read(field)?.let { run.restart(it.near) }
    }

    /** What now stands between [before] and [after], up to the cursor and behind it. Null when that cannot be told. */
    @RequiresApi(33) private fun inserted(connection: InputMethod.AccessibilityInputConnection, before: String, after: String, length: Int): Pair<String, String>? {
        val text = connection.getSurroundingText(before.length + length, length + NearCursor.AFTER, 0) ?: return null
        val at = text.selectionStart
        if (at != text.selectionEnd || at !in 0..text.text.length) return null
        val head = text.text.substring(0, at); val tail = text.text.substring(at)
        val from = head.indexOf(before)
        // Less than was asked for is all there is, up to the end of the field.
        val to = if (after.length < NearCursor.AFTER) (tail.length - after.length).takeIf { it >= 0 && tail.endsWith(after) } ?: -1 else tail.indexOf(after)
        return if (from < 0 || to < 0) null else head.substring(from + before.length) to tail.substring(0, to)
    }

    // --- Before Android 13 ------------------------------------------------------------------------------------------

    /** While a keyword is being replaced: the text of its field, with the keys typed after it. */
    @Volatile private var typedOn: String? = null
    private var replacement: Runnable? = null

    fun textChanged(event: AccessibilityEvent) {
        if (event.isPassword || !SnippetTyping.watches(service, event.packageName?.toString())) return
        val text = event.text.firstOrNull() ?: return
        val old = event.beforeText ?: return
        val then = event.fromIndex + event.removedCount
        val cursor = event.fromIndex + event.addedCount
        if (event.fromIndex < 0 || then !in 0..old.length || cursor !in 0..text.length) return
        val whole = text.toString()
        if (event.removedCount == 0 && old.toString() == typedOn) typedOn = whole
        replacement?.let(worker::removeCallbacks); replacement = null
        restartPause()
        val match = run.changed(NearCursor.of(old, then), NearCursor.of(text, cursor), library.keywords) ?: return
        @Suppress("DEPRECATION") val copy = AccessibilityEvent.obtain(event)
        replacement = Runnable {
            typedOn = whole
            val done = replaceNode(copy, whole, cursor, match)
            typedOn = null
            main.post { if (done) run.forget(); if (typedOn == null) replacement = null }
        }.also { worker.postDelayed(it, SETTLE_MILLIS) }
    }

    private fun replaceNode(event: AccessibilityEvent, whole: String, cursor: Int, match: SnippetKeywords.Match): Boolean {
        // Nothing tells whether the keyboard is converting a word here, only that it is a keyboard that does.
        if (service.inputLanguage()?.let { convertsText("", it) } != false) return false
        val result = expand(match.id) ?: return false
        if (stopped || !SnippetTyping.enabled(service)) return false
        return event.source?.let { FieldNode.replace(it, whole, cursor, match.length, result) { typedOn } } == true
    }

    // --- The clipboard ----------------------------------------------------------------------------------------------

    /**
     * Android 10 and later show the clipboard only to the app in front. An accessibility service may hold an invisible
     * window of one pixel in front for that moment. The keyboard and the field stay connected meanwhile.
     */
    private fun clipboard(): ClipData? {
        val clipboard = service.getSystemService(ClipboardManager::class.java)
        if (Build.VERSION.SDK_INT < 29) return clipboard.primaryClip
        if (Build.VERSION.SDK_INT < 33) return null
        var clip: ClipData? = null
        val typed = ArrayList<KeyEvent>()
        val read = CountDownLatch(1); val gone = CountDownLatch(1)
        val windows = service.getSystemService(WindowManager::class.java)
        val view = object : View(service) {
            override fun onWindowFocusChanged(focused: Boolean) { if (focused) { clip = runCatching { clipboard.primaryClip }.getOrNull(); read.countDown() } }
            override fun dispatchKeyEvent(event: KeyEvent): Boolean { typed += KeyEvent(event); return true }
        }
        main.post {
            if (stopped) read.countDown()
            else runCatching { windows.addView(view, WindowManager.LayoutParams(1, 1, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE, PixelFormat.TRANSLUCENT)) }.onFailure { read.countDown() }
        }
        read.await(CLIPBOARD_MILLIS, TimeUnit.MILLISECONDS)
        main.post { runCatching { windows.removeViewImmediate(view) }; gone.countDown() }
        gone.await()
        // Keys pressed meanwhile belong to the app. If there were any, the text is no longer what it was.
        field?.connection?.let { connection -> typed.forEach(connection::sendKeyEvent) }
        return clip.takeIf { typed.none { it.action == KeyEvent.ACTION_DOWN } }
    }

    private companion object {
        /** As in Tinycast: what was typed before a pause is not kept to complete a keyword. */
        const val PAUSE_MILLIS = 15_000L
        /** Before Android 13 a key typed while the text is being set can be lost, so this waits for a gap between two keys. */
        const val SETTLE_MILLIS = 100L
        const val CLIPBOARD_MILLIS = 1000L
        /** Longer text would not fit in one message to the other app. */
        const val MAX_TEXT = 100_000
    }
}

/** Edits a field through its accessibility node, which can only set the text as a whole. */
internal object FieldNode {
    private const val MAX_FIELD = 100_000
    private const val WAIT_MILLIS = 500L
    private const val REPORT_MILLIS = 50L

    /**
     * Leaves the field as it is when it changed meanwhile, or when setting its text would lose formatting or the cursor.
     * A key can arrive while the text is being set. [typedOn] is what the field held before that, with such a key.
     */
    fun replace(node: AccessibilityNodeInfo, whole: String, cursor: Int, length: Int, result: TemplateEngine.Result, typedOn: () -> String? = { null }): Boolean {
        if (!node.refresh() || !node.isEditable || !node.isFocused || node.isPassword || PasteIntoApp.isPasswordType(node.inputType)) return false
        val text = node.text
        // A formatted web editor lists its parts as children. An old WebView does not say where the cursor is.
        if (text?.toString() != whole || node.textSelectionStart != cursor || node.textSelectionEnd != cursor || node.childCount > 0 || isFormatted(text)) return false
        val start = cursor - length
        val wanted = whole.replaceRange(start, cursor, result.text)
        if (wanted.length > MAX_FIELD || !set(node, wanted)) return false
        val until = SystemClock.uptimeMillis() + WAIT_MILLIS
        // A web page takes the text over a little later.
        while (node.refresh() && node.text?.toString() == whole && SystemClock.uptimeMillis() < until) SystemClock.sleep(10)
        val got = node.text?.toString() ?: return false
        if (got == whole) return false
        if (isCutShort(wanted, got)) { set(node, whole); select(node, cursor); return false }
        val at = start + (result.cursor ?: result.text.length)
        val head = wanted.substring(0, at); val tail = wanted.substring(at)
        select(node, at)
        // The cursor is at the end until it is put in its place, so a key typed in between lands there.
        node.refresh()
        val misplaced = if (tail.isEmpty()) "" else between(node.text, wanted, "").orEmpty()
        // Android reports a key typed right before the text was set a little later.
        SystemClock.sleep(REPORT_MILLIS)
        val lost = between(typedOn(), whole.substring(0, cursor), whole.substring(cursor)).orEmpty()
        if (misplaced.isEmpty() && lost.isEmpty()) return true
        node.refresh()
        val typed = lost + if (misplaced.isEmpty()) between(node.text, head, tail) ?: return true else between(node.text, wanted, "") ?: return true
        if (set(node, head + typed + tail)) select(node, at + typed.length)
        return true
    }

    private fun between(text: CharSequence?, head: String, tail: String): String? =
        text?.toString()?.takeIf { it.length >= head.length + tail.length && it.startsWith(head) && it.endsWith(tail) }?.let { it.substring(head.length, it.length - tail.length) }

    /** Pictures and an app's own formatting cannot be seen from here, except for the character that stands for a picture. */
    private fun isFormatted(text: CharSequence): Boolean = '\uFFFC' in text || text is Spanned &&
        (text.getSpans(0, text.length, ParagraphStyle::class.java).isNotEmpty() || text.getSpans(0, text.length, CharacterStyle::class.java)
            .any { it !is SuggestionSpan && text.getSpanFlags(it) and Spanned.SPAN_COMPOSING == 0 })

    private fun set(node: AccessibilityNodeInfo, text: String) = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,
        Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) })
    /** Not when the cursor is there already, since a key may be moving it on. */
    private fun select(node: AccessibilityNodeInfo, at: Int) = node.refresh() && node.textSelectionStart == at && node.textSelectionEnd == at || node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, at); putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, at)
    })
}
