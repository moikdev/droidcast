package dev.tinycast.android

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.Locale

/**
 * The separators someone writes numbers with. The calculator itself only reads and writes English: `1,234.5`.
 * Adapted from Tinycast's CalcNumberFormat (AGPL-3.0). A [grouping] of null writes no groups, and [first] and [next] are the digits in the last group and in those before it.
 */
internal data class CalcNumberFormat private constructor(private val decimal: Char, private val grouping: Char?, private val first: Int = 3, private val next: Int = 3) {
    private val comma get() = decimal == ','
    /** Separators that also mean feet, or that are folded with other blanks, get a [GROUP] of their own first. */
    private val alike = when (grouping) { null -> null; in apostrophes -> apostrophes; in blanks -> blanks; else -> null }
    private val apart = alike?.let { Regex("(?<!\\d)\\d{1,3}(?:[$it]\\d{3})+(?!\\d)") }
    private val run = (if (alike == null) grouping else GROUP).let { group ->
        val point = Regex.escape(decimal.toString())
        Regex("(?:(?<!\\d)$point(?=\\d))?\\d+(?:[$decimal${group ?: ""}]\\d+)*(?:$point$)?")
    }

    fun marked(text: String): String = if (apart == null) text else apart.replace(text) { number -> number.value.map { if (it.isDigit()) it else GROUP }.joinToString("") }
    fun unmarked(text: String): String = if (grouping == null) text else text.replace(GROUP, grouping)

    /** [text] as English writes it and where each of its characters was, or null when a number in it can be read in more than one way. */
    fun canonical(text: String): Pair<String, IntArray>? {
        if (!comma && grouping == ',') return text to IntArray(text.length + 1) { it }
        val read = StringBuilder()
        val places = mutableListOf<Int>()
        fun put(from: Int, characters: String) = characters.forEach { read.append(it); places += from }
        fun copy(until: Int, from: Int) = (from until until).forEach { at ->
            // With a comma in numbers, a semicolon parts the arguments, as in spreadsheets.
            if (comma && text[at] == ';') put(at, ", ") else put(at, text[at].toString())
        }
        var at = 0
        for (match in run.findAll(text)) {
            val range = match.range
            copy(range.first, at)
            at = range.last + 1
            val clock = text.getOrNull(range.first - 1) == ':' || text.getOrNull(at) == ':'
            val plain = clock || (dayAndMonth.matches(match.value) && dateWord.containsMatchIn(text.substring(0, range.first)))
            val parts = if (plain) emptyList() else match.value.split(decimal)
            val groups = parts.firstOrNull().orEmpty().split(if (alike == null) grouping ?: GROUP else GROUP)
            when {
                // `00:18:00.123`, and `29.10` after `until`.
                plain -> copy(at, range.first)
                // `19.2.27` is a date, whichever of its dots are decimal points here.
                parts.size > 2 -> if (comma) return null else copy(at, range.first)
                parts.size == 2 && !parts[1].all { it.isDigit() } -> return null
                groups.size > 1 && (groups[0].length !in 1..3 || groups.drop(1).any { it.length != 3 }) ->
                    if (grouping == '.' && parts.size == 1 && groups.size > 2) copy(at, range.first) else return null
                else -> range.forEach { if (text[it].isDigit()) put(it, text[it].toString()) else if (text[it] == decimal) put(it, ".") }
            }
        }
        copy(text.length, at)
        return read.toString() to (places + text.length).toIntArray()
    }

    /** The numbers of an English [text] in this format. Dates and times stay as they are. */
    fun localized(text: String): String = if (this == ENGLISH) text else answered.replace(text) { match ->
        val whole = match.value.substringBefore('.')
        val digits = whole.replace(",", "")
        val point = if ('.' in match.value) decimal + match.value.substringAfter('.') else ""
        if (',' !in whole || grouping == null) digits + point else {
            val last = digits.takeLast(first)
            (digits.dropLast(last.length).reversed().chunked(next).map { it.reversed() }.reversed() + last).filter(String::isNotEmpty).joinToString(grouping.toString()) + point
        }
    }

    companion object {
        val ENGLISH = CalcNumberFormat('.', ',')
        private const val GROUP = '\uE000'
        private const val apostrophes = "'’"
        private const val blanks = "\u00A0\u202F\u2009"
        private val dayAndMonth = Regex("\\d{1,2}\\.\\d{1,2}\\.?")
        private val dateWord = Regex("(?<!\\p{L})(?:until|till?|since)\\s*$", RegexOption.IGNORE_CASE)
        private val answered = Regex("(?<![\\d:.,])\\d+(?:,\\d{3})*(?:\\.\\d+)?(?![\\d:.])")

        /** Null for a decimal separator that sums cannot be read with, such as the Arabic one. Groups of other widths than three can only be read back with English separators. */
        fun of(decimal: Char, grouping: Char?, first: Int = 3, next: Int = first): CalcNumberFormat? {
            if (decimal != '.' && decimal != ',') return null
            val group = grouping?.takeIf { it != decimal && (it in ".," || it in apostrophes || it in blanks) }
            return if (decimal == '.' && group == ',' && first in 1..3 && next in 1..3) CalcNumberFormat(decimal, group, first, next) else CalcNumberFormat(decimal, group)
        }

        /** How [locale] writes numbers. Android knows the groups of India, which Java's own formats leave out. */
        fun of(locale: Locale): CalcNumberFormat {
            val format = android.icu.text.NumberFormat.getInstance(locale) as? android.icu.text.DecimalFormat ?: return ENGLISH
            val symbols = format.decimalFormatSymbols
            return of(symbols.decimalSeparator, symbols.groupingSeparator.takeIf { format.isGroupingUsed }, format.groupingSize, format.secondaryGroupingSize.takeIf { it > 0 } ?: format.groupingSize) ?: ENGLISH
        }
    }
}

/** The number format of the device's region, unless the setting asks for the [english] one. [Appearance.follow] loads it. */
internal object NumberStyle {
    const val EXAMPLE = "1,234.5"
    private const val KEY = "englishNumbers"
    var english by mutableStateOf(false); private set
    private var known: Pair<Locale, CalcNumberFormat>? = null
    val system: CalcNumberFormat get() {
        val locale = Languages.device.first()
        return (known?.takeIf { it.first == locale } ?: (locale to CalcNumberFormat.of(locale)).also { known = it }).second
    }
    val current get() = if (english) CalcNumberFormat.ENGLISH else system

    fun load(preferences: SharedPreferences) { english = preferences.all[KEY] == true }
    fun choose(context: Context, english: Boolean) {
        this.english = english
        PalettePreferences.write(context.getSharedPreferences("palette", Context.MODE_PRIVATE), KEY, english)
    }
}
