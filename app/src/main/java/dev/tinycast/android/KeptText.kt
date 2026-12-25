package dev.tinycast.android

import android.annotation.SuppressLint
import android.content.res.Resources
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * A text for people that is made now and read later, such as a failure or the note under a saved reply. It holds which
 * texts to show and their values, not the words, so it follows a change of language. [english] is for a reader that is
 * not a person: a model, or an extension's code. A value can be another [KeptText].
 */
internal class KeptText private constructor(private val lines: List<Line>) {
    /** An [id] of 0 is a line that has no translation, such as a provider's own message. */
    private data class Line(val id: Int, val plural: Boolean, val values: List<Any?>)

    constructor(@StringRes id: Int, vararg values: Any?) : this(listOf(Line(id, false, values.asList())))

    val text get() = text(Languages.shown)
    val english get() = text(Languages.inEnglish)
    private fun text(words: Words): String = lines.joinToString("\n") { line ->
        val values = line.values.map { if (it is KeptText) it.text(words) else it }.toTypedArray()
        when {
            line.id == 0 -> values.single().toString()
            line.plural -> words.count(line.id, values.first() as Int).filled(values)
            else -> words.text(line.id).filled(values)
        }
    }

    override fun equals(other: Any?) = other is KeptText && lines == other.lines
    override fun hashCode() = lines.hashCode()
    override fun toString() = english

    /** The lines of [more] go below. */
    operator fun plus(more: KeptText?) = if (more == null) this else KeptText(lines + more.lines)

    /** For storage. The English words are only a fallback for a later version that no longer has a text. */
    fun encode(resources: Resources): String = json(resources).toString()
    private fun json(resources: Resources): JSONArray = JSONArray(lines.map { line ->
        if (line.id == 0) line.values.single() else JSONObject().put("text", resources.getResourceName(line.id).substringAfter(':'))
            .put("values", JSONArray(line.values.map { if (it is KeptText) it.json(resources) else it })).put("english", KeptText(listOf(line)).english)
    })

    companion object {
        /** The form of [id] for [count], which is value 1. */
        fun count(@PluralsRes id: Int, count: Int, vararg values: Any?) = KeptText(listOf(Line(id, true, listOf(count, *values))))
        /** Words that are shown as they are. */
        fun raw(text: String) = KeptText(listOf(Line(0, false, listOf(text))))

        /** Reads what [encode] wrote. Anything else is text from before Droidcast had languages. */
        fun decode(stored: String, resources: Resources): KeptText = try { read(JSONArray(stored), resources) } catch (_: JSONException) { raw(stored) }
        private fun read(lines: JSONArray, resources: Resources): KeptText = KeptText((0 until lines.length()).flatMap { index ->
            val line = lines.get(index) as? JSONObject ?: return@flatMap raw(lines.getString(index)).lines
            val name = line.getString("text"); val values = line.getJSONArray("values")
            @SuppressLint("DiscouragedApi") // An ID can change with every build, so a stored text is found by its name.
            val id = resources.getIdentifier(name, null, resources.getResourcePackageName(R.string.language_tag))
            val found = Line(id, name.startsWith("plurals/"), (0 until values.length()).map { at -> values.get(at).let { if (it is JSONArray) read(it, resources) else it } })
            if (id != 0 && runCatching { KeptText(listOf(found)).text }.isSuccess) listOf(found) else raw(line.getString("english")).lines
        })
    }
}

/** A failure with words that Droidcast wrote for people. */
internal interface Said { val said: KeptText }

/** Why something failed, for people. A failure that Droidcast wrote for them follows the language. */
internal fun Throwable.said(): KeptText? = (this as? Said)?.said ?: message?.let(KeptText::raw)
