package dev.tinycast.android

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.InputMethod
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import android.view.inputmethod.EditorInfo
import androidx.annotation.RequiresApi

/**
 * The only part of Droidcast that sees what is typed in another app. It is separate from the keyboard and app
 * actions services, so that allowing one of those never shares typed text. It does nothing until [SnippetTyping]
 * is also turned on in Settings, and turning that off turns this service off.
 */
class SnippetTypingService : AccessibilityService() {
    private var watch: SnippetWatch? = null
    /** Android may ask for the input method before it says that the service is connected. */
    private fun watch() = watch ?: SnippetWatch(this).also { watch = it }

    override fun onServiceConnected() { watch(); SnippetTyping.connected(this) }
    override fun onInterrupt() = Unit
    override fun onUnbind(intent: Intent?): Boolean { stop(); return super.onUnbind(intent) }
    override fun onDestroy() { stop(); super.onDestroy() }
    private fun stop() { SnippetTyping.disconnected(this); watch?.stop(); watch = null }

    /** Only before Android 13: from then on the service asks for no events. */
    override fun onAccessibilityEvent(event: AccessibilityEvent?) { if (event?.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED) watch?.textChanged(event) }

    @RequiresApi(33) override fun onCreateInputMethod(): InputMethod = object : InputMethod(this) {
        override fun onStartInput(info: EditorInfo, restarting: Boolean) { watch().started(info, currentInputConnection) }
        override fun onFinishInput() { watch?.finished() }
        override fun onUpdateSelection(oldStart: Int, oldEnd: Int, start: Int, end: Int, composingStart: Int, composingEnd: Int) {
            watch?.moved(SnippetWatch.Selection(start, end, composingStart, composingEnd))
        }
    }
}
