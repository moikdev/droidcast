package dev.tinycast.android

import java.math.BigInteger

/** Percentages in words and number bases. Adapted from Tinycast's CalcPercent and CalcNumberBase (AGPL-3.0-or-later, Copyright (C) 2026 Abue Ammar). */
internal object CalcPhrases {
    private const val PERCENT = "(.+?) ?%"
    private val percentWord = Regex(" ?\\b(?:percent|per cent)\\b")
    private val applied = Regex("$PERCENT (?:(tip) )?(of|off of|off|on) (.+)")
    private val share = Regex("(.+) (?:as|is what)(?: a)? % of (.+)")
    private val asked = Regex("what % (?:is (.+) of (.+)|of (.+) is (.+))")
    private val whole = Regex("(.+) is $PERCENT of what")
    private val change = Regex("% (?:change|increase|decrease) from (.+) to (.+)")
    private val fraction = Regex("(.+) (?:as|to)(?: a)? %")
    private val radix = Regex("(.+) (?:to|in|as) (hex|hexadecimal|binary|octal|decimal|base (\\d{1,2}))")
    private val literal = Regex("\\b0(?:x([0-9a-f]+)|b([01]+)|o([0-7]+))\\b")

    /** Tinycast's limit for a written number, 2^53. A computed one has to stay below it, where every whole number is exact. */
    private const val EXACT = 9007199254740992L

    fun evaluate(typed: String): CalcAnswer? {
        val raw = typed.replace('÷', '/').replace('−', '-')
        return base(raw) ?: percent(raw.replace(percentWord, "%").replace("a% of", "a % of").replace(Regex("\\b(as|to|what)( a)?%"), "$1$2 %"))
    }

    private fun percent(text: String): CalcAnswer? {
        if (text.any { it in "+-*/" } && '%' in text) Calculator.value(text)?.let { return number(it, "Result") }
        whole.matchEntire(text)?.destructured?.let { (part, rate) -> return number(value(part) / (value(rate) / 100), "Whole") }
        share.matchEntire(text)?.destructured?.let { (part, all) -> return rate(value(part) / value(all), "Percentage") }
        asked.matchEntire(text)?.destructured?.let { (part, all, otherAll, otherPart) ->
            return rate(value(part.ifEmpty { otherPart }) / value(all.ifEmpty { otherAll }), "Percentage")
        }
        change.matchEntire(text)?.destructured?.let { (from, to) -> return rate((value(to) - value(from)) / value(from), "Percent change") }
        fraction.matchEntire(text)?.let { return rate(value(it.groupValues[1]), "Percentage") }
        val (rate, tip, word, amount) = applied.matchEntire(text)?.destructured ?: return null
        // `450 + 20% of 200` adds 40, so `of` keeps the precedence of a product.
        if (word == "of" && tip.isEmpty()) return number(value(text.replace("% of ", "% * ")), "Result")
        val whole = Calculator.value(amount, percent = false) ?: return null
        val part = whole * value(rate) / 100
        return when {
            tip.isNotEmpty() -> if (word.startsWith("off")) null else number(part, "Tip")
            word == "on" -> number(whole + part, "Increased")
            else -> number(whole - part, "Discounted")
        }
    }

    private fun base(text: String): CalcAnswer? {
        val (source, target, digits) = radix.matchEntire(text)?.destructured ?: return null
        var from = "Decimal"
        val expression = literal.replace(source) { match ->
            val (hex, binary, octal) = match.destructured
            from = if (hex.isNotEmpty()) "Hexadecimal" else if (binary.isNotEmpty()) "Binary" else "Octal"
            BigInteger(hex + binary + octal, if (hex.isNotEmpty()) 16 else if (binary.isNotEmpty()) 2 else 8).toString()
        }
        val written = expression.toLongOrNull()?.also { if (it !in -EXACT..EXACT) return null }
        val value = value(expression)
        if (written == null && (value != Math.rint(value) || kotlin.math.abs(value) >= EXACT)) return null
        val base = when (target.first()) { 'h' -> 16; 'o' -> 8; 'd' -> 10; else -> if (target == "binary") 2 else digits.toInt() }
        if (base !in Character.MIN_RADIX..Character.MAX_RADIX) return null
        val prefix = when (base) { 16 -> "0x"; 8 -> "0o"; 2 -> "0b"; else -> "" }
        val name = when (base) { 16 -> "Hexadecimal"; 8 -> "Octal"; 2 -> "Binary"; 10 -> "Decimal"; else -> "Base $base" }
        val number = written ?: value.toLong()
        return CalcAnswer((if (number < 0) "-" else "") + prefix + kotlin.math.abs(number).toString(base).uppercase(), from, name)
    }

    /** NaN carries an unreadable operand through the arithmetic to [number], which then answers nothing. */
    private fun value(text: String): Double = Calculator.value(text) ?: Double.NaN
    private fun number(value: Double, label: String) = if (value.isFinite()) CalcAnswer(Calculator.format(value), "Expression", label) else null
    private fun rate(value: Double, label: String) = if (value.isFinite()) CalcAnswer(Calculator.format(value * 100) + "%", "Expression", label) else null
}
