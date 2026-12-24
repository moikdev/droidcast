package dev.tinycast.android

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.pow

// How numbers are written and rewritten. Ported from Tinycast's CalcFormatter, CalcNumberBase, CalcNumberForm and CalcRounding (AGPL-3.0).

/** The same in every language, so an answer can always be typed back. */
internal object CalcFormat {
    /** The largest range in which every whole number is exact. */
    const val EXACT = 9007199254740992.0

    /** Ten significant digits, with thousands separators. */
    fun display(value: Double) = grouped(copy(value))

    fun copy(value: Double): String {
        if (value == Math.rint(value) && abs(value) <= EXACT) return value.toLong().toString()
        // As C's %.10g, which Java does not have.
        val rounded = BigDecimal(value).round(MathContext(10, RoundingMode.HALF_EVEN)).stripTrailingZeros()
        val exponent = rounded.precision() - rounded.scale() - 1
        if (exponent in -4..9) return rounded.toPlainString()
        return "${mantissa(rounded)}e${if (exponent < 0) '-' else '+'}${abs(exponent).toString().padStart(2, '0')}"
    }
    /** `1.234567e6`. */
    fun scientific(value: Double): String {
        if (value == 0.0) return "0e0"
        val rounded = BigDecimal(value).round(MathContext(10, RoundingMode.HALF_EVEN)).stripTrailingZeros()
        return "${mantissa(rounded)}e${rounded.precision() - rounded.scale() - 1}"
    }
    private fun mantissa(value: BigDecimal) = value.movePointRight(value.scale() - value.precision() + 1).toPlainString()

    fun grouped(text: String): String {
        if ('e' in text) return text
        val sign = if (text.startsWith('-')) "-" else ""
        val whole = text.removePrefix("-").substringBefore('.')
        return sign + whole.reversed().chunked(3).joinToString(",").reversed() + text.substring(sign.length + whole.length)
    }

    /** `8,700` seconds are `2 hr 25 min`. Weeks are the largest step, because a month has no fixed length. */
    fun timespan(seconds: Double): String {
        var rest = Math.rint(abs(seconds))
        if (rest == 0.0) return display(seconds) + " s"
        val parts = listOf(604800 to "wk", 86400 to "day", 3600 to "hr", 60 to "min", 1 to "s").mapNotNull { (step, name) ->
            val count = floor(rest / step)
            rest -= count * step
            if (count > 0) "${display(count)} $name" else null
        }
        return (if (seconds < 0) "-" else "") + parts.joinToString(" ")
    }

    /** `5 feet 7.5 inches`. */
    fun feetAndInches(feet: Double): String {
        var whole = floor(abs(feet))
        var inches = display((abs(feet) - whole) * 12)
        // Ten digits can round 11.99999999999 inches up to a foot.
        if (inches == "12") { whole++; inches = "0" }
        return (if (feet < 0) "-" else "") + (if (whole == 0.0) "" else "${display(whole)} ${if (whole == 1.0) "foot" else "feet"} ") + "$inches ${if (inches == "1") "inch" else "inches"}"
    }
}

/** `255 to hex`, `0xff to decimal`, `35 to base 36`. */
internal object CalcBases {
    private val bases = mapOf("bin" to 2, "binary" to 2, "oct" to 8, "octal" to 8, "dec" to 10, "decimal" to 10, "hex" to 16, "hexadecimal" to 16)
    fun name(base: Int) = when (base) { 2 -> "Binary"; 8 -> "Octal"; 10 -> "Decimal"; 16 -> "Hexadecimal"; else -> "Base $base" }

    fun evaluate(tokens: CalcTokens): CalcAnswer? {
        val named = bases[tokens.lastOrNull().name]
        val connector = tokens.size - if (named == null) 3 else 2
        if (connector < 1 || !tokens[connector].isConnector || (named == null && tokens[connector + 1].name != "base")) return null
        val base = named ?: tokens.last().amount?.takeIf { it == floor(it) && it in 2.0..36.0 }?.toInt() ?: return null
        val source = tokens.take(connector)
        val literal = source.singleOrNull() as? CalcToken.Radix
        if (literal != null) return write(literal.value, base, name(literal.base))
        // Every digit counts here, so nothing that was rounded on the way is written.
        val parser = CalcParser(source)
        val value = parser.parse()?.takeIf { it.unit == null && !it.isTruth && parser.exact }?.plain ?: return null
        if (value != floor(value) || abs(value) > CalcFormat.EXACT) return null
        return write(abs(value).toULong(), base, "Decimal", if (value < 0) "-" else "")
    }

    private fun write(value: ULong, base: Int, source: String, sign: String = ""): CalcAnswer {
        val prefix = when (base) { 2 -> "0b"; 8 -> "0o"; 16 -> "0x"; else -> "" }
        val digits = value.toString(base).uppercase(Locale.ROOT)
        return CalcAnswer(sign + prefix + if (base == 10) CalcFormat.grouped(digits) else digits, source, name(base), copy = sign + prefix + digits)
    }
}

/** An answer in another notation: `1234567 to sci`, `51.4772° to dms`, `5400 s to hms`. */
internal object CalcNumberForm {
    private val forms = listOf("scientific notation", "sci not", "scientific", "sci", "dms", "hms", "laptime", "lap time", "multiplier", "multiple", "plain number", "number", "num")
        .map { it to calcTokens(it) }

    fun evaluate(tokens: CalcTokens): CalcAnswer? {
        val (form, words) = forms.find { (_, words) -> tokens.size > words.size + 1 && tokens.takeLast(words.size) == words && tokens[tokens.size - words.size - 1].isConnector } ?: return null
        val value = CalcParser.value(tokens.dropLast(words.size + 1)) ?: return null
        val seconds = if (value.unit?.kind == UnitKind.TIME) value.amount * value.unit.factor else null
        return when (form) {
            "dms" -> {
                val degrees = if (value.unit == null) value.plain else if (value.unit.kind == UnitKind.ANGLE) CalcUnits.convert(value.amount, value.unit, CalcUnits.byName.getValue("deg")) else null
                degrees?.let { CalcAnswer.parts(sixtieths(it, "° ", "′ ", "″"), "Expression", "Degrees, minutes, seconds") }
            }
            "hms" -> seconds?.let { CalcAnswer.parts(sixtieths(it / 3600, "h ", "m ", "s"), "Expression", "Hours, minutes, seconds") }
            "laptime", "lap time" -> seconds?.takeIf { it in 0.0..1e12 }?.let { CalcAnswer(lapTime(it), "Expression", "Lap time") }
            else -> if (value.unit != null) null else when (form) {
                "multiplier", "multiple" -> CalcAnswer.of(value.plain, "Multiplier", "x")
                "plain number", "number", "num" -> CalcAnswer.of(value.plain, "Result")
                else -> CalcAnswer(CalcFormat.scientific(value.plain), "Expression", "Scientific")
            }
        }
    }

    private fun lapTime(seconds: Double): String {
        val milliseconds = Math.round(seconds * 1000)
        val whole = milliseconds / 1000
        return String.format(Locale.ROOT, "%02d:%02d:%02d.%03d", whole / 3600, whole / 60 % 60, whole % 60, milliseconds % 1000).trimEnd('0').removeSuffix(".").padEnd(8, '0')
    }

    /** A whole unit, its sixtieths and theirs, the last with two decimals. */
    private fun sixtieths(value: Double, vararg marks: String): String {
        val hundredths = Math.rint(abs(value) * 360_000)
        val whole = floor(hundredths / 360_000)
        val minutes = floor((hundredths - whole * 360_000) / 6000)
        val seconds = (hundredths - whole * 360_000 - minutes * 6000) / 100
        return (if (value < 0 && hundredths > 0) "-" else "") + listOf(whole, minutes, seconds).withIndex().joinToString("") { (i, part) -> CalcFormat.display(part) + marks[i] }
    }
}

/** `1/3 to 2 dp`, `47 rounded to nearest 5`, `0.75 as fraction`. */
internal object CalcRounding {
    private val keywords = setOf("round", "rounded", "nearest", "dp", "decimal", "decimals", "digit", "digits", "places", "fraction", "frac", "improper", "mixed")
    private val places = listOf("dp", "digit", "digits", "decimal", "decimals", "places", "decimal places", "decimal place", "decimal point", "decimal points").map(::calcTokens)
    private val steps = mapOf("ten" to 10.0, "hundred" to 100.0, "thousand" to 1000.0, "million" to 1e6, "half" to .5, "third" to 1.0 / 3, "quarter" to .25,
        "tenth" to .1, "hundredth" to .01, "thousandth" to .001)

    fun evaluate(tokens: CalcTokens): CalcAnswer? = if (tokens.none { it.name in keywords }) null else fraction(tokens) ?: rounded(tokens)

    private enum class Way(val apply: (Double) -> Double) {
        UP({ Math.ceil(CalcMath.settled(it)) }), DOWN({ floor(CalcMath.settled(it)) }), NEAREST(CalcMath::round)
    }
    private fun way(token: CalcToken?) = when (token.name) { "up" -> Way.UP; "down" -> Way.DOWN; else -> null }

    private fun rounded(tokens: CalcTokens): CalcAnswer? {
        val leads = tokens[0].name == "round"
        var way = if (leads) way(tokens.getOrNull(1)) else null
        var rest = tokens.drop((if (leads) 1 else 0) + (if (way != null) 1 else 0))
        val end = rest.indexOfFirst { it.name == "rounded" || it.name == "to" || (leads && way(it) != null) }
        val value = if (end < 1) null else CalcParser.value(rest.take(end))
        if (value == null || value.isPercent) return null
        rest = rest.drop(end)
        val named = rest[0].name == "rounded"
        if (named) rest = rest.drop(1)
        way(rest.firstOrNull())?.let { if (way != null) return null; way = it; rest = rest.drop(1) }
        val amount = if (rest.isEmpty()) {
            if (way == null && !named) return null
            (way ?: Way.NEAREST).apply(value.amount)
        } else {
            if (rest[0].name != "to") return null
            target(rest.drop(1), way)?.invoke(value.amount) ?: return null
        }
        return CalcAnswer.of(value.copy(amount = amount), "Rounded")
    }

    /** `nearest 5`, `next 10`, `nearest 8th`, `2 dp`; a bare `10` is a step only after `up` or `down`. */
    private fun target(tokens: CalcTokens, given: Way?): ((Double) -> Double)? {
        fun step(size: Double?, way: Way?): ((Double) -> Double)? = if (size == null || size <= 0) null else { amount -> (way ?: Way.NEAREST).apply(amount / size) * size }
        val target = if (tokens.firstOrNull().name == "the") tokens.drop(1) else tokens
        val implied = when (target.firstOrNull().name) { "nearest" -> given; "next" -> Way.UP; "last" -> Way.DOWN; else -> {
            if (given != null && !target.isSum()) CalcParser.scalar(target)?.let { return step(it, given) }
            val digits = target.firstOrNull().amount?.takeIf { it == floor(it) && it in 0.0..15.0 && target.drop(1) in places } ?: return null
            val scale = 10.0.pow(digits)
            return { amount -> (given ?: Way.NEAREST).apply(amount * scale) / scale }
        } }
        if (given != null && given != implied) return null
        val size = target.drop(1)
        steps[size.singleOrNull().name]?.let { return step(it, implied) }
        val part = size.firstOrNull().amount
        if (size.size == 2 && part != null && part >= 2 && size[1].name in setOf("st", "nd", "rd", "th")) return step(1 / part, implied)
        return step(size.takeUnless { it.isSum() && !it.isFraction() }?.let(CalcParser::scalar), implied)
    }

    private fun targets(vararg phrases: String) = listOf("as", "to", "in").flatMap { connector -> phrases.map { CalcPattern("_ $connector $it") } }
    private val fractions = targets("fraction", "a fraction", "frac", "improper", "improper fraction", "an improper fraction")
    private val mixed = targets("mixed", "mixed number", "a mixed number", "mixed fraction", "a mixed fraction")

    private fun fraction(tokens: CalcTokens): CalcAnswer? {
        val mixes = tokens.any { it.name == "mixed" }
        val value = (if (mixes) mixed else fractions).match(tokens)?.let { CalcParser.scalar(it[0]) } ?: return null
        val (top, bottom) = simplest(abs(value))?.takeIf { it.first > 0 || value == 0.0 } ?: return null
        val text = if (bottom == 1L) "$top" else if (mixes && top > bottom) "${top / bottom} ${top % bottom}/$bottom" else "$top/$bottom"
        return CalcAnswer((if (value < 0) "-" else "") + text, "Expression", "Fraction")
    }

    /** The first continued fraction within a billionth, if its denominator is still readable. */
    private fun simplest(value: Double): Pair<Long, Long>? {
        if (value >= 1e9) return null
        var before = 0.0 to 1.0
        var current = 1.0 to 0.0
        var rest = value
        repeat(32) {
            val whole = floor(rest)
            val next = whole * current.first + before.first to whole * current.second + before.second
            before = current
            current = next
            if (current.second > 10_000) return null
            if (abs(current.first / current.second - value) <= 1e-9 * maxOf(1.0, value)) return current.first.toLong() to current.second.toLong()
            rest = 1 / (rest - whole)
            if (!rest.isFinite()) return null
        }
        return null
    }
}
