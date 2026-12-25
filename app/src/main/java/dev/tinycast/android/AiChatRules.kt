package dev.tinycast.android

import android.content.SharedPreferences
import android.icu.text.MeasureFormat
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** "7 days" in the shown language, from Android's own data. */
private fun span(count: Int, unit: MeasureUnit) = MeasureFormat.getInstance(Languages.locale, MeasureFormat.FormatWidth.WIDE).format(Measure(count, unit))

/** How long a chat that isn't pinned is kept. Tinycast's times. */
internal enum class AiKeep(val id: String, private val days: Int?) {
    WEEK("7", 7), MONTH("30", 30), QUARTER("90", 90), FOREVER("forever", null);

    val label get() = when (this) { FOREVER -> tr(R.string.chats_forever); QUARTER -> span(3, MeasureUnit.MONTH); else -> span(days!!, MeasureUnit.DAY) }
    /** A chat whose last message is from before this is too old. Null when every chat is kept. */
    fun cutoff(now: Long): Long? = days?.let { now - it * 86_400_000L }
    companion object { fun of(id: String?) = entries.firstOrNull { it.id == id } ?: FOREVER }
}

internal enum class AiOpensTo(val id: String) {
    RECENT("recent"), NEW("new");
    val label get() = tr(if (this == RECENT) R.string.chats_the_last_chat else R.string.chats_a_new_chat)
    companion object { fun of(id: String?) = entries.firstOrNull { it.id == id } ?: RECENT }
}

internal enum class AiNewAfter(val id: String, val minutes: Int?) {
    TWO("2", 2), FIVE("5", 5), TEN("10", 10), THIRTY("30", 30), NEVER("never", null);
    val label get() = minutes?.let { span(it, MeasureUnit.MINUTE) } ?: tr(R.string.chats_never)
    companion object { fun of(id: String?) = entries.firstOrNull { it.id == id } ?: FIVE }
}

/** How chats open, how long they stay, and whether replies offer answers. Kept with the provider, so removing it puts these back. */
internal class AiChatRules(private val prefs: SharedPreferences) {
    private var values by mutableStateOf(read())
    var suggests get() = values.suggests; set(value) = write(values.copy(suggests = value))
    var opensTo get() = values.opensTo; set(value) = write(values.copy(opensTo = value))
    var newAfter get() = values.newAfter; set(value) = write(values.copy(newAfter = value))
    var keep get() = values.keep; set(value) = write(values.copy(keep = value))

    fun startsNew(updated: Long) = startsNew(opensTo, newAfter, updated, System.currentTimeMillis())

    /** For when the preferences are cleared. */
    fun reset() { values = Values() }
    private fun read() = Values(prefs.getBoolean("suggests", true), AiOpensTo.of(prefs.getString("opensTo", null)), AiNewAfter.of(prefs.getString("newAfter", null)), AiKeep.of(prefs.getString("keep", null)))
    private fun write(next: Values) {
        values = next
        prefs.edit().putBoolean("suggests", next.suggests).putString("opensTo", next.opensTo.id).putString("newAfter", next.newAfter.id).putString("keep", next.keep.id).apply()
    }
    private data class Values(val suggests: Boolean = true, val opensTo: AiOpensTo = AiOpensTo.RECENT, val newAfter: AiNewAfter = AiNewAfter.FIVE, val keep: AiKeep = AiKeep.FOREVER)

    companion object {
        /** Whether opening AI chat starts a new one instead of going back to a chat whose last message is from [updated]. A clock that was set back counts as a long time. */
        fun startsNew(opensTo: AiOpensTo, newAfter: AiNewAfter, updated: Long, now: Long) = opensTo == AiOpensTo.NEW || newAfter.minutes?.let { now - updated !in 0 until it * 60_000L } == true
    }
}
