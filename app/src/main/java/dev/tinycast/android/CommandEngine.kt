package dev.tinycast.android

import java.math.BigDecimal
import java.math.MathContext
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale
import kotlin.math.*

enum class Kind(val label: String) {
    APP("Applications"), COMMAND("Commands"), NOTE("Notes"), LINK("Quicklinks"), CLIP("Saved clips"), SNIPPET("Snippets"), FILE("Files"), CALC("Calculator"), EXTENSION("Extensions")
}

data class Command(
    val id: String,
    val title: String,
    val subtitle: String,
    val kind: Kind = Kind.COMMAND,
    val icon: String = "command",
    val keywords: String = "",
    val payload: String = "",
    val alias: String = "",
    val mimeType: String? = null,
    /** A snippet's own trigger word: found like an alias, but user text rather than a palette alias. */
    val keyword: String = "",
    /** What a calculator card writes under the question and the answer. */
    val badges: Pair<String, String>? = null
) {
    val trigger: String get() = alias.ifBlank { keyword }
}

object CommandSearch {
    fun score(query: String, text: String): Int {
        val q = query.trim().lowercase(Locale.ROOT)
        val t = text.lowercase(Locale.ROOT)
        if (q.isEmpty()) return 0
        if (q == t) return 1200
        if (t.startsWith(q)) return 950 - (t.length - q.length).coerceAtMost(200)
        val at = t.indexOf(q)
        if (at >= 0) return 700 - at.coerceAtMost(200)
        // Spacing differs between people and keyboards: "quick link" and "quicklink".
        val joined = joinedAt(q, t)
        if (joined >= 0) return 499 - joined.coerceAtMost(149)
        var cursor = 0
        var gaps = 0
        for (c in q) {
            val next = t.indexOf(c, cursor)
            if (next < 0) return -1
            gaps += next - cursor
            cursor = next + 1
        }
        return 300 - gaps.coerceAtMost(250)
    }

    /**
     * Where [t] contains [q] when spaces are ignored in both, or -1. It must begin at the start of a word:
     * "tea" is not in "Create a note". Queries made of single letters are initials, not split words.
     * Knuth-Morris-Pratt keeps this linear, because notes and saved clips are searched whole.
     */
    private fun joinedAt(q: String, t: String): Int {
        val split = q.any(Char::isWhitespace)
        if (!split && t.none(Char::isWhitespace)) return -1
        if (split && onlyInitials(q)) return -1
        val word = q.filterNot(Char::isWhitespace)
        if (word.length > t.length) return -1
        val fallback = IntArray(word.length)
        var matched = 0
        for (i in 1 until word.length) {
            while (matched > 0 && word[i] != word[matched]) matched = fallback[matched - 1]
            if (word[i] == word[matched]) matched++
            fallback[i] = matched
        }
        // Where each of the last word.length letters stood in t, to know where a match began.
        val places = IntArray(word.length)
        var seen = 0
        matched = 0
        for (i in t.indices) {
            if (t[i].isWhitespace()) continue
            places[seen++ % word.length] = i
            while (matched > 0 && t[i] != word[matched]) matched = fallback[matched - 1]
            if (t[i] == word[matched]) matched++
            if (matched == word.length) {
                val start = places[seen % word.length]
                if (startsWord(t, start)) return start
                matched = fallback[matched - 1]
            }
        }
        return -1
    }

    private fun startsWord(text: String, at: Int): Boolean {
        if (at == 0) return true
        val before = text.codePointBefore(at)
        return !Character.isLetterOrDigit(before) && !isMark(before)
    }

    private fun onlyInitials(query: String): Boolean {
        var letters = 0
        var at = 0
        while (at < query.length) {
            val point = query.codePointAt(at)
            if (Character.isWhitespace(point) || Character.isSpaceChar(point)) letters = 0
            else if (!isMark(point) && ++letters > 1) return false
            at += Character.charCount(point)
        }
        return true
    }

    private fun isMark(point: Int) = when (Character.getType(point).toByte()) {
        Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK, Character.ENCLOSING_MARK -> true
        else -> false
    }

    fun find(commands: List<Command>, query: String, pins: Set<String>, usage: Map<String, Int>): List<Command> {
        val q = query.trim()
        return commands.mapNotNull { command ->
            val aliasScore = if (q.isNotEmpty() && (q.equals(command.alias, true) || q.equals(command.keyword, true))) 1500 else -1
            val titleScore = score(q, command.title)
            val keywordScore = score(q, command.keywords).let { if (it < 0) -1 else it / 2 }
            val value = maxOf(aliasScore, titleScore, keywordScore)
            if (value < 0) null else command to (value + (if (command.id in pins) 100 else 0) + (usage[command.id] ?: 0).coerceAtMost(40))
        }.sortedByDescending { it.second }.map { it.first }
    }
}

data class Calculation(val expression: String, val result: String, val explanation: String, val copy: String = result, val badges: Pair<String, String>? = null)

object Calculator {
    private data class UnitDef(val dimension: String, val factor: Double, val origin: Double = 0.0)
    private val units = mapOf(
        "mm" to UnitDef("length", .001), "cm" to UnitDef("length", .01), "m" to UnitDef("length", 1.0),
        "km" to UnitDef("length", 1000.0), "in" to UnitDef("length", .0254), "ft" to UnitDef("length", .3048), "mi" to UnitDef("length", 1609.344),
        "g" to UnitDef("mass", 1.0), "kg" to UnitDef("mass", 1000.0), "lb" to UnitDef("mass", 453.59237), "oz" to UnitDef("mass", 28.349523125),
        "ms" to UnitDef("time", .001), "s" to UnitDef("time", 1.0), "min" to UnitDef("time", 60.0), "h" to UnitDef("time", 3600.0), "day" to UnitDef("time", 86400.0),
        "b" to UnitDef("data", 1.0), "kb" to UnitDef("data", 1000.0), "mb" to UnitDef("data", 1e6), "gb" to UnitDef("data", 1e9),
        "kib" to UnitDef("data", 1024.0), "mib" to UnitDef("data", 1048576.0), "gib" to UnitDef("data", 1073741824.0),
        // All three origins denote freezing water. Integer scales keep the 5:9 ratio exact.
        "c" to UnitDef("temperature", 9.0), "f" to UnitDef("temperature", 5.0, 32.0), "k" to UnitDef("temperature", 9.0, 273.15)
    )
    private const val EXPONENT = "(?:e[+-]?\\d+)?"
    private val numericLiteral = Regex("(?:\\d+(?:\\.\\d*)?|\\.\\d+)$EXPONENT")
    private const val QUANTITY_NUMBER = "-?\\d+(?:\\.\\d+)?$EXPONENT"
    private val conversionPattern = Regex("^($QUANTITY_NUMBER)\\s*([a-z°]+)\\s+(?:to|in)\\s+([a-z°]+)$")
    private val quantityPattern = Regex("^($QUANTITY_NUMBER)\\s+([a-z]+)$")

    private fun parseAmount(text: String): Double {
        val amount = text.toDouble()
        require(amount.isFinite())
        require(amount != 0.0 || text.substringBefore('e').none { it in '1'..'9' })
        return amount
    }

    private val smallPrecision = MathContext(11, java.math.RoundingMode.HALF_EVEN)

    fun format(value: Double): String = when {
        value == 0.0 -> "0"
        abs(value) < 1e-10 -> {
            val rounded = BigDecimal.valueOf(value).round(smallPrecision).stripTrailingZeros()
            // A rounded mantissa can cross into the ordinary decimal range.
            if (abs(rounded.toDouble()) >= 1e-10) rounded.toPlainString() else rounded.toString()
        }
        else -> DecimalFormat("0.##########", DecimalFormatSymbols(Locale.US)).format(value)
    }

    fun evaluate(input: String): Calculation? = calculate(input, requireIntent = false)

    // Root search remains a search for ordinary numbers. Explicit calculator
    // mode, operations, functions, constants and conversions express intent.
    // Without a clock there are no dates, times or worded forms.
    fun evaluateSearch(input: String, clock: CalcClock? = null): Calculation? =
        if (clock == null) calculate(input, requireIntent = true) else CalcForms.evaluate(input, clock) { calculate(input, requireIntent = true) }

    /** One operand of a worded form, at full precision. An amount to take a percentage of cannot itself be one. */
    internal fun value(text: String, percent: Boolean = true): Double? = runCatching {
        val parser = Parser(text)
        parser.parse().also { require(percent || !parser.isPercent) }
    }.getOrNull()?.takeIf(Double::isFinite)

    private fun calculate(input: String, requireIntent: Boolean): Calculation? = runCatching {
        val source = input.trim()
        val expression = source.removePrefix("=").trimStart()
        val text = expression.lowercase(Locale.ROOT)
        require(text.isNotBlank() && text.length <= 256)
        val conversion = conversionPattern.matchEntire(text)
        val quantity = if (source.startsWith('=')) quantityPattern.matchEntire(text) else null
        if (conversion != null) {
            val (literal, sourceUnit, targetUnit) = conversion.destructured
            val to = targetUnit.removePrefix("°")
            val sourceDef = units.getValue(sourceUnit.removePrefix("°"))
            val targetDef = units.getValue(to)
            require(sourceDef.dimension == targetDef.dimension)
            val value = if (parseAmount(literal) == 0.0) BigDecimal.ZERO else BigDecimal(literal)
            val scaled = (value - sourceDef.origin.toBigDecimal()) * sourceDef.factor.toBigDecimal()
            val divisor = targetDef.factor.toBigDecimal()
            val numerator = scaled + targetDef.origin.toBigDecimal() * divisor
            val converted = numerator.divide(divisor, MathContext.DECIMAL128).toDouble()
            require(converted.isFinite() && (converted != 0.0 || numerator.signum() == 0))
            Calculation(input, "${format(converted)} $to", "Unit conversion · computed on device")
        } else if (quantity != null) {
            val (number, unit) = quantity.destructured
            val amount = parseAmount(number)
            require(unit in units)
            Calculation(source, "${format(amount)} $unit", "Quantity · computed on device")
        } else {
            val parser = Parser(text.replace('÷', '/').replace('−', '-'))
            val value = parser.parse()
            require(value.isFinite())
            require(!requireIntent || source.startsWith('=') || parser.hasOperation || text in listOf("pi", "e"))
            val prefix = source.dropLast(expression.length)
            Calculation(prefix + parser.displayExpression(expression), format(value), "Calculation · computed on device")
        }
    }.getOrNull()

    private class Parser(private val text: String) {
        private var pos = 0
        var hasOperation = false; private set
        /** Whether the last value read is still a percentage: `450 + 20%` adds a fifth of 450, `450 + 20% * 2` adds 0.4. As in Tinycast. */
        var isPercent = false; private set
        private val multiplicationPositions = mutableSetOf<Int>()
        fun displayExpression(original: String): String = original.mapIndexed { index, c ->
            if (index in multiplicationPositions) '×' else c
        }.joinToString("").replace(Regex("\\s*×\\s*"), " × ")
        private fun spaces() { while (pos < text.length && text[pos].isWhitespace()) pos++ }
        private fun take(c: Char): Boolean { spaces(); return if (pos < text.length && text[pos] == c) { pos++; true } else false }
        private fun operation(c: Char): Boolean = take(c).also { if (it) hasOperation = true }
        private fun multiplication(): Boolean {
            spaces()
            if (pos >= text.length || text[pos] !in "*x×") return false
            multiplicationPositions += pos++
            hasOperation = true
            return true
        }
        private fun constant(name: String): Boolean {
            if (!text.startsWith(name, pos)) return false
            val end = pos + name.length
            // x can directly follow a known constant, as in pix2 or ex2.
            // Other letters belong to an identifier; unknown identifiers and
            // any invalid remainder still fail the complete parse.
            if (end < text.length && text[end].isLetter() && text[end] != 'x') return false
            pos = end
            return true
        }
        fun parse(): Double { val v = sum(); spaces(); require(pos == text.length); return v }
        private fun sum(): Double {
            var v = product()
            while (true) {
                val sign = if (operation('+')) 1 else if (operation('-')) -1 else return v
                val right = product()
                v = if (isPercent) v * (1 + sign * right) else v + sign * right
                isPercent = false
            }
        }
        private fun product(): Double {
            var v = unary()
            while (true) {
                v = when { multiplication() -> v * unary(); operation('/') -> { val d = unary(); require(d != 0.0); v / d }; else -> return v }
                isPercent = false
            }
        }
        private fun unary(): Double = when { operation('+') -> unary(); operation('-') -> (-unary()).also { isPercent = false }; else -> power() }
        private fun power(): Double {
            var v = atom()
            while (operation('%')) { require(!isPercent); v /= 100; isPercent = true }
            if (operation('^')) { v = v.pow(unary()); isPercent = false }
            return v
        }
        private fun atom(): Double {
            isPercent = false
            if (take('(')) { val v = sum(); require(take(')')); return v }
            spaces()
            if (constant("pi")) return PI
            if (constant("e")) return E
            val start = pos
            if (pos < text.length && text[pos].isLetter()) {
                while (pos < text.length && text[pos].isLetter()) pos++
                val name = text.substring(start, pos)
                require(take('(')); hasOperation = true; val v = sum(); require(take(')')); isPercent = false
                return when (name) { "sqrt" -> sqrt(v); "abs" -> abs(v); "sin" -> sin(v); "cos" -> cos(v); "tan" -> tan(v); "ln" -> ln(v); "log" -> log10(v); "round" -> round(v); else -> error("Unknown function") }
            }
            val number = requireNotNull(numericLiteral.matchAt(text, pos))
            pos = number.range.last + 1
            return parseAmount(number.value)
        }
    }
}
