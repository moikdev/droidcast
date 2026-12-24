package dev.tinycast.android

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.job
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.util.Locale

/**
 * An answer as it was when it was copied or used. [answer] is the text shown and [copy] is the exact value
 * put on the clipboard. Both are kept as text and never worked out again.
 */
data class SavedCalculation(val question: String, val answer: String, val copy: String, val savedAt: Long, val pinned: Boolean = false) {
    /** "= 5" is how a bare number is asked, so [question] keeps the sign and this leaves it out. */
    val asked: String get() = question.trim().removePrefix("=").trimStart()
    val calculation: String get() = "$asked = $copy"
    val key: String get() = "${asked.length}:${answer.length}:$asked$answer$copy"
    /** Folded once and not on every typed key. Search words hold no line breaks, so none can match across two fields. */
    internal val searched by lazy(LazyThreadSafetyMode.NONE) { listOf(question, answer, copy).joinToString("\n", transform = CalculationRules::fold) }
}

/** What is saved, how much, and in which form. The behavior follows Tinycast's CalculatorHistory (AGPL-3.0). */
internal object CalculationRules {
    const val MAX_RECENT = 200
    const val MAX_PINNED = 100
    const val MAX_QUESTION = 512
    const val MAX_ANSWER = 2048
    private const val LAST_MOMENT = 253402300799999 // The end of year 9999, the last one ISO text writes with four digits.
    private val fields = setOf("question", "answer", "copy", "savedAt", "pinned")

    fun valid(item: SavedCalculation) = item.asked.isNotBlank() && item.answer.isNotBlank() && item.copy.isNotBlank() &&
        item.question.length <= MAX_QUESTION && item.answer.length <= MAX_ANSWER && item.copy.length <= MAX_ANSWER && item.savedAt in 0..LAST_MOMENT

    private fun bounded(items: List<SavedCalculation>): List<SavedCalculation> {
        var recent = 0
        return items.filter { it.pinned || recent++ < MAX_RECENT }
    }

    /** Newest first. The same question with another answer is another entry, so an old answer is never replaced. */
    fun record(items: List<SavedCalculation>, item: SavedCalculation): List<SavedCalculation> {
        if (!valid(item)) return items
        val previous = items.firstOrNull { it.key == item.key }
        return bounded(listOf(item.copy(pinned = previous?.pinned == true)) + items.filterNot { it.key == item.key })
    }

    fun fold(text: String) = text.lowercase(Locale.ROOT).filterNot(Char::isWhitespace).replace('×', 'x').replace('*', 'x')

    /** Pinned entries first. Every typed word must appear somewhere in the question or the answer. */
    fun search(items: List<SavedCalculation>, query: String): List<SavedCalculation> {
        // Searched on every typed key, so a large paste must not hold up the screen.
        if (query.length > MAX_QUESTION) return emptyList()
        val words = query.split(Regex("\\s+")).map(::fold).filter(String::isNotEmpty).distinct()
        return items.filter { item -> words.all { it in item.searched } }.sortedByDescending { it.pinned }
    }

    fun encode(items: List<SavedCalculation>) = JSONArray().also { array ->
        items.forEach { array.put(JSONObject().put("question", it.question).put("answer", it.answer).put("copy", it.copy)
            .put("savedAt", Instant.ofEpochMilli(it.savedAt).toString()).put("pinned", if (it.pinned) 1 else 0)) }
    }

    private fun decode(item: JSONObject): SavedCalculation {
        require(item.keys().asSequence().toSet() == fields) { "Unexpected or missing calculator history fields" }
        fun text(key: String) = requireNotNull(item.get(key) as? String) { "Invalid calculator history $key" }
        val pinned = item.get("pinned")
        require(pinned == 0 || pinned == 1) { "Invalid calculator history pin" }
        val savedAt = runCatching { Instant.parse(text("savedAt")).toEpochMilli() }.getOrNull()
        return SavedCalculation(text("question"), text("answer"), text("copy"), requireNotNull(savedAt) { "Invalid calculator history date" }, pinned == 1)
            .also { require(valid(it)) { "Invalid calculator history entry" } }
    }

    /** Unpinning can leave more than [MAX_RECENT] unpinned entries until the next answer is saved, so only the total is checked. */
    fun decodeBackup(array: JSONArray): List<SavedCalculation> {
        require(array.length() <= MAX_RECENT + MAX_PINNED) { "Too many calculator history entries" }
        val items = (0 until array.length()).map { decode(array.getJSONObject(it)) }
        require(items.count { it.pinned } <= MAX_PINNED) { "Too many pinned answers" }
        require(items.distinctBy { it.key }.size == items.size) { "Duplicate calculator history entries" }
        return items
    }

    /** Local storage: one damaged entry must not hide the others. */
    fun load(raw: String?): List<SavedCalculation> {
        val array = runCatching { JSONArray(raw ?: "[]") }.getOrNull() ?: return emptyList()
        return (0 until array.length()).mapNotNull { runCatching { decode(array.getJSONObject(it)) }.getOrNull() }
            .distinctBy { it.key }.take(MAX_RECENT + MAX_PINNED)
    }

    /** [count] receives how many entries are added, already present, and dropped. */
    fun restore(current: List<SavedCalculation>, incoming: List<SavedCalculation>, policy: RestorePolicy, count: (Int, Int, Int) -> Unit): List<SavedCalculation> {
        if (policy == RestorePolicy.REPLACE) { count(incoming.size, 0, current.size); return incoming }
        val known = current.mapTo(hashSetOf()) { it.key }
        val fresh = incoming.filter { it.key !in known }
        if (fresh.isEmpty()) { count(0, incoming.size, 0); return current }
        val all = (current + fresh).sortedByDescending { it.savedAt }
        require(all.count { it.pinned } <= MAX_PINNED) { "Merge would exceed $MAX_PINNED pinned answers; replace this category or unpin some first" }
        val next = bounded(all)
        val kept = next.mapTo(hashSetOf()) { it.key }
        count(fresh.count { it.key in kept }, incoming.size - fresh.size, current.count { it.key !in kept })
        return next
    }
}

class CalculatorHistory(context: Context, scope: CoroutineScope) {
    internal companion object {
        const val ITEMS = "calcHistory"
        const val ENABLED = "calcHistoryOn"
    }
    private val prefs = context.getSharedPreferences("palette", Context.MODE_PRIVATE)
    var entries by mutableStateOf(CalculationRules.load(prefs.getString(ITEMS, null))); private set
    var enabled by mutableStateOf(prefs.getBoolean(ENABLED, true)); private set
    // Held here so they survive rotation.
    var query by mutableStateOf(""); private set
    var selected by mutableIntStateOf(0)
    val results by derivedStateOf { CalculationRules.search(entries, query) }

    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key == ITEMS) {
            val active = current()?.key
            entries = CalculationRules.load(prefs.getString(ITEMS, null))
            selected = results.indexOfFirst { it.key == active }.takeIf { it >= 0 } ?: selected.coerceIn(0, results.lastIndex.coerceAtLeast(0))
        }
        if (key == null || key == ENABLED) enabled = prefs.getBoolean(ENABLED, true)
    }
    init {
        prefs.registerOnSharedPreferenceChangeListener(listener)
        scope.coroutineContext.job.invokeOnCompletion { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    fun current(): SavedCalculation? = results.getOrNull(selected.coerceIn(0, results.lastIndex.coerceAtLeast(0)))
    fun search(value: String) { if (value != query) { query = value; selected = 0 } }
    fun open() { query = ""; selected = 0 }

    /** Called only when an answer is copied or used. */
    fun record(command: Command) {
        if (!enabled || command.kind != Kind.CALC) return
        write(CalculationRules.record(entries, SavedCalculation(command.subtitle.trim(), command.title, command.payload, System.currentTimeMillis())))
    }
    /** False when there is no room for another pin. */
    fun togglePin(item: SavedCalculation): Boolean {
        if (!item.pinned && entries.count { it.pinned } >= CalculationRules.MAX_PINNED) return false
        write(entries.map { if (it.key == item.key) it.copy(pinned = !item.pinned) else it })
        return true
    }
    fun delete(item: SavedCalculation) = write(entries.filterNot { it.key == item.key })
    fun clear() = write(emptyList())
    fun turnOn(on: Boolean) = PalettePreferences.write(prefs, ENABLED, on)
    private fun write(items: List<SavedCalculation>) {
        if (items != entries) PalettePreferences.write(prefs, ITEMS, CalculationRules.encode(items).toString())
    }
}
