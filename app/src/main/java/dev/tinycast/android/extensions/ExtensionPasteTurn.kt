package dev.tinycast.android.extensions

import android.os.SystemClock

/**
 * An Enter or a tap on one of the command's own actions lets it paste once without a question. Droidcast cannot see
 * which code asks to paste, so like a browser's user activation the turn is short, and a slower command has to ask.
 */
internal class ExtensionPasteTurn(private val now: () -> Long = SystemClock::uptimeMillis) {
    private var given: Long? = null

    fun give() { given = now() }
    fun take(): Boolean = given.also { given = null }.let { it != null && now() - it <= MILLIS }

    companion object { const val MILLIS = 5000L }
}
