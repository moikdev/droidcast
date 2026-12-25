package dev.tinycast.android

import java.text.Normalizer
import java.util.Locale

// The calculator's words and signs. Ported from Tinycast's CalcToken, CalcOperator, CalcTokenizer and CalcQuestion (AGPL-3.0).

internal enum class CalcOp(val text: String, val power: Int? = null) {
    ADD("+", 10), SUBTRACT("-", 10), MULTIPLY("*", 20), DIVIDE("/", 20), POWER("^", 30), FACTORIAL("!"), PERCENT("%"), OPEN("("), CLOSE(")"),
    AND("&", 7), OR("|", 5), NOT("~"), XOR("⊻", 6), SHIFT_LEFT("<<", 8), SHIFT_RIGHT(">>", 8),
    EQUAL("==", 2), NOT_EQUAL("≠", 2), LESS("<", 2), GREATER(">", 2), LESS_EQUAL("≤", 2), GREATER_EQUAL("≥", 2);
    val compares get() = power == 2
}

internal sealed interface CalcToken {
    /** [compact] marks shorthand such as `10k`, `1e5` and `2 million`; [rounded] a whole number with more digits than a Double holds; [listed] one such as `100,200` or `5,10,100`, which could be a list. */
    data class Number(val value: Double, val compact: Boolean = false, val rounded: Boolean = false, val listed: Boolean = false) : CalcToken
    /** `0xff`, kept exact for converting between bases. */
    data class Radix(val value: ULong, val base: Int) : CalcToken
    /** [money] is the currency a word or sign such as `$` names. */
    data class Word(val name: String, val money: CalcUnit? = null) : CalcToken
    data class Sign(val op: CalcOp) : CalcToken
    data object Arrow : CalcToken
    data object Comma : CalcToken
}

internal typealias CalcTokens = List<CalcToken>

/**
 * `_ % off _`: a word or sign stands for itself, `_` for one or more tokens. [scales] marks a phrase whose answer grows with its last amount,
 * so that `20% off 50 * 2` is the same however it is read.
 */
internal class CalcPattern(text: String, private val scales: Boolean = false) {
    private val parts = text.split(' ').map { part -> if (part == "_") null else calcTokens(part).single() }

    /**
     * What each `_` holds, or null unless all of [tokens] match.
     *
     * `5 choose 2 + 1` could be 11 or 10, and `5 + 20% off 50` could take 20 or 25 percent off, so a sum beside the phrase does not match without
     * brackets. [begins] is false when words before the first `_` were already read.
     */
    fun match(tokens: CalcTokens, begins: Boolean = true): List<CalcTokens>? {
        val found = mutableListOf<CalcTokens>()
        var at = 0
        for ((index, part) in parts.withIndex()) {
            if (part != null) {
                if (tokens.getOrNull(at++) != part) return null
                continue
            }
            val next = parts.getOrNull(index + 1)
            var end = at + 1
            if (index == parts.lastIndex) end = tokens.size else while (end < tokens.size && tokens[end] != next) end++
            if (end <= at || end > tokens.size) return null
            found += tokens.subList(at, end)
            at = end
            val amount = found.last()
            if (if (next == sign(CalcOp.PERCENT)) amount.isSum() && !amount.isFraction()
                else (begins && index == 0 && next.name !in wide && amount.isSum()) || (index > 0 && index == parts.lastIndex && amount.isSum(scales))) return null
        }
        return found.takeIf { at == tokens.size }
    }
}

internal fun patterns(vararg text: String, scales: Boolean = false) = text.map { CalcPattern(it, scales) }
internal fun List<CalcPattern>.match(tokens: CalcTokens) = firstNotNullOfOrNull { it.match(tokens) }

/** Words that take all before them: `5 + 10 as % of 50`. */
private val wide = setOf("is", "as", "to", "in")
/** Whether an operator outside brackets joins two amounts. With [scaling], one that only scales does not count, nor does a percentage added at the end. */
internal fun CalcTokens.isSum(scaling: Boolean = false): Boolean {
    var open = 0
    for ((index, token) in withIndex()) {
        if (token == sign(CalcOp.OPEN)) open++
        if (token == sign(CalcOp.CLOSE)) open--
        val op = (token as? CalcToken.Sign)?.op
        if (open != 0 || index == 0 || index == lastIndex || !(op?.power != null || token.name == "of" || token.name == "mod" || token.name == "xor")) continue
        // The minus of `2^-1`, a power, and the `/` of `km/h` belong to one amount.
        if (op == CalcOp.POWER || (this[index - 1] as? CalcToken.Sign)?.op?.power != null || (this[index + 1].unit != null && this.getOrNull(index + 2) !is CalcToken.Number)) continue
        if (scaling && (op == CalcOp.MULTIPLY || op == CalcOp.DIVIDE || token.name == "of")) continue
        if (scaling && index == size - 3 && (op == CalcOp.ADD || op == CalcOp.SUBTRACT) && last() == sign(CalcOp.PERCENT)) continue
        return true
    }
    return false
}
/** `1/2`, written as one amount. */
internal fun CalcTokens.isFraction() = size == 3 && this[1] == sign(CalcOp.DIVIDE) && this[0] is CalcToken.Number && (this[0].amount ?: 0.0) < (this[2].amount ?: 0.0)

/** Tokens spelled out in code: `( max *` is an opening bracket, a word and a multiplication. */
internal fun calcTokens(text: String): CalcTokens = text.split(' ').map { part -> CalcOp.entries.find { it.text == part }?.let(CalcToken::Sign) ?: CalcToken.Word(part) }
internal fun word(name: String, money: CalcUnit? = null) = CalcToken.Word(name, money)
internal fun sign(op: CalcOp) = CalcToken.Sign(op)
internal fun bracketed(tokens: CalcTokens): CalcTokens = listOf(sign(CalcOp.OPEN)) + tokens + sign(CalcOp.CLOSE)
/** `(a) op (b)`, so that units survive or cancel exactly as typed. */
internal fun combined(a: CalcTokens, op: CalcOp, b: CalcTokens): CalcTokens = bracketed(a) + sign(op) + bracketed(b)
internal val CalcToken?.name get() = (this as? CalcToken.Word)?.name
internal val CalcToken?.unit get() = (this as? CalcToken.Word)?.let { it.money ?: CalcUnits.byName[it.name] }
internal val CalcToken?.price get() = (this as? CalcToken.Word)?.money?.price
internal val CalcToken?.amount get() = (this as? CalcToken.Number)?.value
internal val CalcToken?.isConnector get() = this == CalcToken.Arrow || name in connectors
private val connectors = setOf("to", "in", "as")

/** [money] knows the currencies. A word that is a unit too, such as `pounds`, is one unless [moneyFirst]. */
internal class CalcTokenizer(private val text: String, private val money: CalcMoney? = null, private val moneyFirst: Boolean = false) {
    /** Where a sign or `x` was read as a multiplication, for writing it as × on the card. */
    val multiplications = mutableListOf<Int>()
    private val tokens = mutableListOf<CalcToken>()
    private var at = 0
    /** Where the numbers and commas that were last looked at together end. */
    private var runEnd = 0
    /** Whether a word was read as a unit that names a currency too. */
    var sharesNames = false; private set

    /** Null on any character that cannot be calculator input. */
    fun read(): CalcTokens? {
        // For each open bracket, whether `1,234` in it is one number.
        val grouping = ArrayDeque<Boolean>()
        while (at < text.length) {
            val c = text[at]
            if (blank(c)) { at++; continue }
            if (radix()) continue
            if (radixTooLong()) return null
            if (digit(c) || (c == '.' && digit(peek(1)))) { if (number(grouping.lastOrNull() ?: true)) continue else return null }
            if ((c == 'x' || c == 'X') && isTimes()) { multiply(1); continue }
            if (c.isLetter() || c == '°') { words(); continue }
            currency(c.toString())?.let { tokens += word(c.toString(), it); at++; continue }
            val mark = lengthMark(c)
            if (mark != null && at > 0 && digit(text[at - 1])) { tokens += word(mark); at++; continue }
            val pair = pairs[text.substring(at, minOf(at + 2, text.length))]
            if (pair != null) { tokens += pair; at += 2; continue }
            when (c) {
                '%' -> tokens += if (isRemainder()) word("mod") else sign(CalcOp.PERCENT)
                '(' -> { grouping.addLast(!CalcMath.takesNumbers(tokens.lastOrNull().name) || spacedCommas()); tokens += sign(CalcOp.OPEN) }
                ')' -> { grouping.removeLastOrNull(); tokens += sign(CalcOp.CLOSE) }
                '*', '×' -> { multiply(1); continue }
                '·' -> tokens += sign(CalcOp.MULTIPLY)
                '/', '÷' -> tokens += sign(CalcOp.DIVIDE)
                '-', '−' -> tokens += sign(CalcOp.SUBTRACT)
                ',' -> tokens += CalcToken.Comma
                '→' -> tokens += CalcToken.Arrow
                // `2+2=` is still being typed.
                '=' -> if (at != text.lastIndex) return null
                else -> tokens += sign(singles[c] ?: return null)
            }
            at++
        }
        return tokens
    }

    private fun peek(ahead: Int) = text.getOrElse(at + ahead) { ' ' }
    private fun multiply(length: Int) { multiplications += at; tokens += sign(CalcOp.MULTIPLY); at += length }
    private fun skipBlanks(from: Int): Int { var i = from; while (i < text.length && blank(text[i])) i++; return i }
    private fun lettersFrom(from: Int): Int { var i = from; while (i < text.length && text[i].isLetter()) i++; return i }
    private fun digitsFrom(from: Int): Int { var i = from; while (i < text.length && digit(text[i])) i++; return i }

    private fun radix(): Boolean {
        if (text[at] != '0') return false
        val base = when (peek(1)) { 'x', 'X' -> 16; 'b', 'B' -> 2; 'o', 'O' -> 8; else -> return false }
        var end = at + 2
        while (end < text.length && Character.digit(text[end], 16) >= 0) end++
        tokens += CalcToken.Radix(text.substring(at + 2, end).toULongOrNull(base) ?: return false, base)
        at = end
        return true
    }

    /** Not zero times the digits. */
    private fun radixTooLong(): Boolean = text[at] == '0' && longRadix.matchesAt(text, at)

    /** `sum(1,000, 2,000)`: with a space after the commas that part a list, the others group thousands. In `pow(2,100)` the comma parts. */
    private fun spacedCommas(): Boolean {
        var open = 0
        for (i in at + 1 until text.length) when (text[i]) {
            '(' -> open++
            ')' -> if (open-- == 0) return false
            ',' -> if (open == 0 && blank(text.getOrElse(i + 1) { 'x' })) return true
        }
        return false
    }

    private fun number(grouped: Boolean): Boolean {
        // `5-1/2 in` is five and a half inches to a carpenter, and `20/4/2 m` divides twice.
        val fraction = unitFraction()
        val follows = at > 0 && (text[at - 1] in "/^" || (text[at - 1] == '-' && at > 1 && digit(text[at - 2])))
        // The `as` of `31/2/8 as percent` is no ampere second.
        if (follows && fraction != null && !text.startsWith("as ", skipBlanks(fraction.second), ignoreCase = true)) return false
        fraction?.takeUnless { follows }?.let { (value, end) -> tokens += CalcToken.Number(value); at = end; return true }
        val digits = StringBuilder()
        var listed = false
        // The last comma of `3,4,100` and of `1,000,2,100` parts numbers or groups thousands.
        if (grouped && at >= runEnd && mixed(at)) return false
        // `1,5` is a list or a decimal in another language, never fifteen.
        // `log(1,000)` holds one number, because nobody writes a second one as 000, and a logarithm's base rarely has three digits.
        thousands.matchAt(text, at)?.takeIf { grouped || ((",0" in it.value || tokens.getOrNull(tokens.size - 2).name == "log") && inBrackets(it.range)) }?.let {
            listed = ",0" !in it.value && (it.value.indexOf(',') == 3 || it.value.substringBeforeLast(',').substringAfterLast(',', "").length == 2)
            digits.append(it.value.replace(",", ""))
            at = it.range.last + 1
        }
        // `sum(1,000,2,000)` and `sum(1,234,5, 6)` can be read in more than one way.
        if (digits.isEmpty() && at > 1 && text[at - 1] == ',' && digit(text[at - 2]) && ((text[at] == '0' && digit(peek(1))) || (grouped && digitsFrom(at) == at + 3))) return false
        while (at < text.length) {
            val c = text[at]
            if (digit(c) || (c == '.' && '.' !in digits)) digits.append(c) else break
            at++
        }
        // Only an exponent that touches its number: `2 e` is 2 × e.
        var compact = false
        var scaled = false
        if (peek(0) == 'e' || peek(0) == 'E') {
            val start = at + if (peek(1) == '+' || peek(1) == '-') 2 else 1
            val end = digitsFrom(start)
            if (end > start) { digits.append(text, at, end); at = end; compact = true }
        }
        var value = digits.toString().toDouble()
        // `1e-999` is not zero.
        if (value == 0.0 && digits.takeWhile { it != 'e' && it != 'E' }.any { it in '1'..'9' }) return false
        val large = if (tokens.lastOrNull().price != null) moneyScale.matchAt(text, at)?.value else null
        if (large == null && isMillions()) return false
        if (large != null) { value *= magnitudes.getValue(moneyScales.getValue(large[0].lowercaseChar())); compact = true; scaled = true; at += large.length }
        else if ((peek(0) == 'k' || peek(0) == 'K') && isThousands()) { value *= 1000; compact = true; scaled = true; at++ } else {
            val start = skipBlanks(at)
            val end = lettersFrom(start)
            val scale = magnitudes[text.substring(start, end).lowercase(Locale.ROOT)]
            if (scale != null && !numeric(text.getOrElse(end) { ' ' })) { value *= scale; compact = true; scaled = true; at = end }
        }
        tokens += CalcToken.Number(value, compact, rounded = !scaled && digits.length > 15 && value.isFinite() && value != 0.0 && (value >= CalcFormat.EXACT || '.' !in digits) && java.math.BigDecimal(value).compareTo(java.math.BigDecimal(digits.toString())) != 0, listed = listed)
        return value.isFinite()
    }

    /** Whether the digits and commas from [from] hold thousands, but are not one number. */
    private fun mixed(from: Int): Boolean {
        val run = numbers.matchAt(text, from)?.value ?: return false
        runEnd = from + run.length
        if (',' !in run || !pair.containsMatchIn(run)) return false
        // `1e2,2,100` and `0x10,2,100` begin before the run.
        return (from > 1 && text[from - 1] == ',' && text[from - 2].isLetterOrDigit()) || thousands.matchAt(run, 0)?.let { it.value.length == run.length || run[it.value.length] == '.' && ',' !in run.substring(it.value.length) } != true
    }

    /** Whether nothing but [range] is in its brackets. */
    private fun inBrackets(range: IntRange): Boolean {
        var before = range.first - 1
        while (before >= 0 && blank(text[before])) before--
        val end = if (text.getOrNull(range.last + 1) == '.') digitsFrom(range.last + 2) else range.last + 1
        return text.getOrNull(before) == '(' && text.getOrNull(skipBlanks(end)) == ')'
    }

    /** `5k` is five thousand, but `5kg` is a weight and `300k to c` a temperature. */
    private fun isThousands(): Boolean {
        if (temperatureTarget.containsMatchIn(text.substring(at + 1))) return false
        // `400kxof` is 400,000 francs and `10krw` ten won.
        val name = text.substring(at, lettersFrom(at))
        return !peek(1).isLetter() || (currency(name.drop(1)) != null && currency(name) == null && CalcUnits.named(name) == null)
    }
    /** `24k gold` is a purity, not 24,000 ounces. */
    private fun currency(name: String): CalcUnit? =
        if (money == null) null else Currencies.find(name)?.takeUnless { name.equals("gold", ignoreCase = true) && karats.containsMatchIn(text) }?.let(money::unit)

    /** `1.5M * 2` and `1.5m + 500k` are far more often millions than meters, `B` billions and `T` trillions. Converting them, or hours beside them, says which. */
    private fun isMillions(): Boolean = millions.matchesAt(text, at) && (peek(0).isUpperCase() || thousandth.containsMatchIn(text)) && !converts.containsMatchIn(text)

    /** `1/2 cup` and `5 3/4 in`, but only before a unit, so `5/2 - 1/2` keeps dividing. */
    private fun unitFraction(): Pair<Double, Int>? {
        val first = integer(at) ?: return null
        val next = skipBlanks(first.second)
        val (numerator, slash) = if (next == first.second) first else integer(next) ?: return null
        if (text.getOrNull(slash) != '/') return null
        val (denominator, end) = integer(slash + 1) ?: return null
        if (denominator == 0.0 || !namesUnit(end) || (next == first.second && connects(end))) return null
        return (if (next == first.second) 0.0 else first.first) + numerator / denominator to end
    }
    private fun integer(from: Int): Pair<Double, Int>? {
        val end = digitsFrom(from)
        return if (end - from !in 1..15 || text.getOrNull(end) == '.') null else text.substring(from, end).toDouble() to end
    }
    private fun namesUnit(from: Int): Boolean {
        if (text.getOrNull(from)?.let(::lengthMark) != null) return true
        val start = skipBlanks(from)
        var end = start
        while (end < text.length && (text[end].isLetter() || (end > start && numeric(text[end])))) end++
        return end > start && (CalcUnits.named(text.substring(start, end)) != null || twoWordUnit(start, end) != null)
    }

    /** The `in` of `10 / 2/5 in hex` is no inch, and the `as` of `10 / 2/5 as %` no ampere second. */
    private fun connects(from: Int): Boolean {
        val word = following("in", from) ?: following("as", from) ?: return false
        val next = skipBlanks(word)
        return text.getOrNull(next) == '%' || (next < text.length && text[next].isLetter() && text.substring(next, lettersFrom(next)).lowercase(Locale.ROOT) !in afterUnit)
    }

    /** `3x4`, `3 x 4` and `2xpi`, but not the `x` of `12x` or `5 xor 3`. */
    private fun isTimes(): Boolean {
        if (at == 0 || text[at - 1].isLetter() || !(endsOperand(tokens.lastOrNull()) || followsInches())) return false
        // `100xrp`.
        if (text.substring(at, lettersFrom(at)).let { it.equals("xor", ignoreCase = true) || currency(it) != null }) return false
        val next = skipBlanks(at + 1)
        // `1 hour at 2x speed`.
        if (text.substring(next).trimEnd().equals("speed", ignoreCase = true)) return false
        return if (next == text.length) blank(text[at - 1]) else text[next] !in ")!%^/,=*×÷−→"
    }

    /** `12 % 5`, `12 % (3 + 2)` and `12 % 5 % 2` are remainders; `12% 5` and `12 % 5%` are percentages. */
    private fun isRemainder(): Boolean {
        val last = tokens.lastOrNull()
        if (at == 0 || !blank(text[at - 1]) || !(last is CalcToken.Number || last is CalcToken.Radix || last == sign(CalcOp.CLOSE) || last == sign(CalcOp.FACTORIAL) || last.name in CalcMath.constants)) return false
        val end = divisorEnd(skipBlanks(at + 1)) ?: return false
        val next = skipBlanks(end)
        return text.getOrNull(next) != '%' || (next > end && divisorEnd(skipBlanks(next + 1)) != null)
    }

    /** Where the number, constant, bracket or function that may follow a remainder's `%` ends. */
    private fun divisorEnd(from: Int): Int? {
        val start = if (text.getOrNull(from) == '-' || text.getOrNull(from) == '−') from + 1 else from
        val letters = lettersFrom(start)
        val name = text.substring(start, letters).lowercase(Locale.ROOT)
        if (name in CalcMath.constants && !digit(text.getOrElse(letters) { ' ' })) return letters
        val bracket = skipBlanks(letters)
        var end = if (CalcMath.isFunction(name) && text.getOrNull(bracket) == '(') bracket else start
        if (text.getOrNull(end) == '(') {
            var open = 0
            do { when (text[end++]) { '(' -> open++; ')' -> open-- } } while (open > 0 && end < text.length)
        } else if (!digit(text.getOrElse(end) { ' ' })) return null
        return maxOf(end, numbers.matchAt(text, end)?.let { found -> exponent.matchAt(text, found.range.last + 1)?.range?.last ?: found.range.last }?.plus(1) ?: end)
    }

    private fun words() {
        val start = at
        // `pix2`, `2xpixpi`: x may follow a constant when an operand follows the x.
        constantTimes.matchAt(text, at)?.let { tokens += word(it.value.dropLast(1).lowercase(Locale.ROOT)); at = it.range.last; multiply(1); return }
        while (at < text.length && (text[at].isLetter() || combining(text[at]) || text[at] in "°²³" || digit(text[at]))) at++
        // `1h30min` is two amounts, while the `m2` of `5m2` is one unit.
        if (tokens.lastOrNull() is CalcToken.Number && text.substring(start, lettersFrom(start)).lowercase(Locale.ROOT) in hours) at = lettersFrom(start)
        // `usd1k`.
        val letters = lettersFrom(start)
        if (letters < at && digit(text[letters]) && currency(text.substring(start, letters)) != null && CalcUnits.named(text.substring(start, at)) == null) at = letters
        val typed = text.substring(start, at)
        val lower = typed.lowercase(Locale.ROOT)
        if ((endsOperand(tokens.lastOrNull()) || (followsInches() && lower !in connects)) && !numeric(peek(0)) && spokenSign(lower)) return
        if (tokens.isEmpty() && (lower == "percent" || lower == "percentage")) { tokens += sign(CalcOp.PERCENT); return }
        val root = when (lower) { "squared" -> "square"; "cubed" -> "cube"; else -> null }
        if (root != null && following("root", at) != null) { tokens += word(root); return }
        val unit = twoWordUnit(start, at)
        if (unit != null) { tokens += word(unit.first); at = unit.second; return }
        // `3 min (2)` are minutes, and `3 min(2)` asks for the smallest.
        if (lower in spacedUnits && tokens.lastOrNull() is CalcToken.Number && blank(peek(0)) && peek(skipBlanks(at) - at) == '(') { tokens += word(spacedUnits.getValue(lower)); return }
        val name = superscripts(typed).let { if (CalcUnits.byName.containsKey(it)) it else it.lowercase(Locale.ROOT) }
        val currency = currency(Normalizer.normalize(name, Normalizer.Form.NFC))
        val isUnit = CalcUnits.byName.containsKey(name)
        if (isUnit && currency != null) sharesNames = true
        tokens += word(name, currency.takeIf { moneyFirst || !isUnit })
    }
    /** The `in` of `5 in plus 3 in`. */
    private fun followsInches() = tokens.lastOrNull().name == "in" && tokens.getOrNull(tokens.size - 2) is CalcToken.Number

    /** `plus`, `divided by`, `to the power of` and the rest of a sum read aloud. */
    private fun spokenSign(word: String): Boolean {
        fun put(vararg read: CalcToken, end: Int = at) = true.also { tokens += read; at = end }
        return when (word) {
            "per" -> following("cent", at)?.let { put(sign(CalcOp.PERCENT), end = it) } ?: put(sign(CalcOp.DIVIDE))
            "percent", "percentage" -> put(sign(CalcOp.PERCENT))
            "exponent" -> put(sign(CalcOp.POWER))
            "raised" -> following("to", at)?.let { put(sign(CalcOp.POWER), end = following("the power of", it) ?: it) } ?: false
            "plus" -> put(sign(CalcOp.ADD))
            "minus" -> put(sign(CalcOp.SUBTRACT))
            "times" -> put(sign(CalcOp.MULTIPLY))
            "squared" -> put(sign(CalcOp.POWER), CalcToken.Number(2.0))
            "cubed" -> put(sign(CalcOp.POWER), CalcToken.Number(3.0))
            "divided" -> following("by", at)?.let { put(sign(CalcOp.DIVIDE), end = it) } ?: false
            "multiplied" -> following("by", at)?.let { put(sign(CalcOp.MULTIPLY), end = it) } ?: false
            "to" -> (following("the power of", at) ?: following("the", at)?.takeIf { it < text.length && blank(text[it]) && digit(text.getOrElse(skipBlanks(it)) { ' ' }) })
                ?.let { put(sign(CalcOp.POWER), end = it) } ?: false
            else -> false
        }
    }

    /** Where [phrase] ends if it comes next. */
    private fun following(phrase: String, from: Int): Int? = phrase.split(' ').fold(from as Int?) { end, word ->
        end?.let(::skipBlanks)?.let { start -> lettersFrom(start).takeIf { text.substring(start, it).equals(word, ignoreCase = true) } }
    }

    /** `km/h` and `fl oz` are one name, but only when the table has it, so `6/2(1+2)` keeps dividing. */
    private fun twoWordUnit(from: Int, until: Int): Pair<String, Int>? {
        val between = text.getOrNull(until) ?: return null
        if (between != '/' && !blank(between)) return null
        val start = skipBlanks(until + 1)
        var end = start
        while (end < text.length && (text[end].isLetter() || numeric(text[end]))) end++
        // In `m/s^2` only the seconds are squared.
        if (end == start || (between == '/' && skipBlanks(end).let { text.startsWith("^", it) || text.startsWith("**", it) })) return null
        val name = superscripts(text.substring(from, until) + (if (between == '/') "/" else " ") + text.substring(start, end))
        return listOf(name, name.lowercase(Locale.ROOT)).find(CalcUnits.byName::containsKey)?.let { it to end }
    }

    private fun endsOperand(token: CalcToken?) = when (token) {
        is CalcToken.Number, is CalcToken.Radix -> true
        is CalcToken.Sign -> token.op == CalcOp.CLOSE || token.op == CalcOp.FACTORIAL || token.op == CalcOp.PERCENT
        is CalcToken.Word -> token.name !in opening
        else -> false
    }

    companion object {
        fun read(text: String, money: CalcMoney? = null): CalcTokens? = CalcTokenizer(text, money).read()
        fun superscripts(text: String) = text.replace('²', '2').replace('³', '3')
        private val karats = Regex("\\d ?k ?gold\\b|\\bgold ?[\\d.,]+k\\b", RegexOption.IGNORE_CASE)
        /** After a currency these are never meters, bytes or tonnes: `$2M`, `€1.5bn`. */
        private val moneyScale = Regex("(?:m|bn?|tn?)(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)
        private val moneyScales = mapOf('m' to "million", 'b' to "billion", 't' to "trillion")
        /** After `5 in`, these go on with a conversion. */
        private val connects = setOf("to", "percent", "percentage")
        private val hours = setOf("h", "hr", "hrs")
        /** `1,234,567`, and `12,34,567` as in India. */
        private val afterUnit = "to in as per of and plus minus times x over at divided multiplied squared cubed mod for".split(' ').toSet()
        private val spacedUnits = mapOf("min" to "minute", "sec" to "second")
        private val longRadix = Regex("0(?:[xX]0*[1-9a-fA-F][\\da-fA-F]{16,}|[bB]0*1[01]{64,}|[oO]0*[1-7][0-7]{21,})")
        /** Numbers and the commas that touch them on both sides. */
        private val numbers = Regex("\\.?\\d[\\d.]*(?:,\\d[\\d.]*)*")
        private val pair = Regex("(?<![\\d.])[1-9]\\d{0,2},\\d{3}(?!\\d)")
        private val exponent = Regex("[eE][+-]?\\d+|[kK](?!\\p{L})")
        private val thousands = Regex("[1-9](?:\\d{0,2}(?:,\\d{3})+|\\d?(?:,\\d{2})+,\\d{3})(?![\\d]|,\\d)")
        private val opening = setOf("to", "in", "of", "mod", "power", "and")
        private val magnitudes = mapOf("thousand" to 1e3, "million" to 1e6, "billion" to 1e9, "trillion" to 1e12, "quadrillion" to 1e15)
        private val millions = Regex("[mbt](?![\\p{L}\\p{N}²³^]|\\s*/\\s*\\p{L})", RegexOption.IGNORE_CASE)
        private val thousandth = Regex("\\d[kK](?!\\p{L})")
        private val converts = Regex("\\bhow (?:many|much)\\b|(?:\\b(?:to|in|as)|->|→)\\s*\\p{L}|\\d ?h(?:rs?|ours?)?(?![a-z])", RegexOption.IGNORE_CASE)
        private val temperatureTarget = Regex("^\\s*(?:to|in|->|→)\\s*(?:[°º]?[cf]|k|kelvins?|celsius|centigrade|fahrenheit)\\s*$", RegexOption.IGNORE_CASE)
        private val constantTimes = Regex("(?:pi|e)x(?=\\.?\\d|\\(|pi(?:x|\\P{L}|$))", RegexOption.IGNORE_CASE)
        private val pairs = mapOf("**" to sign(CalcOp.POWER), "->" to CalcToken.Arrow, "<<" to sign(CalcOp.SHIFT_LEFT), ">>" to sign(CalcOp.SHIFT_RIGHT),
            "==" to sign(CalcOp.EQUAL), "!=" to sign(CalcOp.NOT_EQUAL), "<=" to sign(CalcOp.LESS_EQUAL), ">=" to sign(CalcOp.GREATER_EQUAL))
        private val singles = CalcOp.entries.filter { it.text.length == 1 }.associateBy { it.text[0] }
        private fun digit(c: Char) = c in '0'..'9'
        private fun blank(c: Char) = c.isWhitespace() || c == '\u00a0' || c == '\u202f'
        private fun numeric(c: Char) = when (Character.getType(c).toByte()) { Character.DECIMAL_DIGIT_NUMBER, Character.LETTER_NUMBER, Character.OTHER_NUMBER -> true; else -> false }
        private fun combining(c: Char) = when (Character.getType(c).toByte()) { Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK -> true; else -> false }
        private fun lengthMark(c: Char) = when (c) { '"', '″', '”' -> "inch"; '\'', '′', '’' -> "ft"; else -> null }
    }
}

/** Questions asked in words, reduced to what they ask: `how many feet in a mile` is `1 mile to feet`. */
internal object CalcQuestion {
    private val asked = patterns("_ is what in _", "_ is what as _", "_ is how many _", "_ is how much in _")
    private val rateWords = setOf("exchange", "rate", "for", "of", "from")

    /** Null when [tokens] ask nothing. */
    fun conversion(tokens: CalcTokens): CalcTokens? = when (tokens.firstOrNull().name.takeIf { tokens.size >= 3 }) {
        "convert" -> tokens.drop(1).map { if (it == word("into")) word("to") else it }.takeIf { rest -> rest.any { it.isConnector } || rest.last().price != null }
        "exchange", "rate" -> tokens.dropWhile { it.name in rateWords }.takeIf { it.firstOrNull().price != null }
        "how" -> if (tokens[1].name != "many" && tokens[1].name != "much") null else
            unitIn(tokens.drop(2).filter { it.name != "are" && it.name != "is" }.map { if (it == sign(CalcOp.DIVIDE)) word("in") else it })
        else -> unitIn(tokens) ?: asked.match(tokens)?.let { (amount, unit) -> amount + word("to") + unit }
    }

    /** `feet in a mile`, `cm in 5 inches`: the amount comes after the unit asked about. */
    private fun unitIn(tokens: CalcTokens): CalcTokens? {
        // `feet in mile` asks for 5,280, as `feet in a mile` does.
        val units = tokens.mapNotNull { it.unit }
        if (tokens.size == 3 && tokens[1].name == "in" && units.size == 3 && units[0].kind == units[2].kind && units[0].kind != UnitKind.TEMPERATURE && units[0].kind != UnitKind.CURRENCY && units[0].factor < units[2].factor)
            return listOf(CalcToken.Number(1.0), tokens[2], word("to"), tokens[0])
        if (tokens.size < 4 || tokens[1].name != "in" || tokens[0].unit == null) return null
        val first = tokens[2]
        val source = when {
            first.name in setOf("a", "an", "one") -> listOf(CalcToken.Number(1.0)) + tokens.drop(3)
            first is CalcToken.Number || first == sign(CalcOp.OPEN) || (first.price != null && tokens[3] is CalcToken.Number) -> tokens.drop(2)
            else -> return null
        }
        return source + word("to") + tokens[0]
    }
}
