package dev.tinycast.android

/** An answer with the two labels its card shows; [copy] leaves out thousands separators and notes such as "(tomorrow)". */
internal data class CalcAnswer(val result: String, val source: String, val target: String, val copy: String = result) {
    companion object {
        /** Stops the engine: the query is understood, and adds or converts amounts of different kinds. */
        val MISMATCH = CalcAnswer("", "", "")

        /** For answers written in several parts, such as `1,653 wk 3 day`. */
        fun parts(result: String, source: String, target: String) = CalcAnswer(result, source, target, result.replace(",", ""))

        fun of(number: Double, target: String, suffix: String = ""): CalcAnswer? =
            if (number.isFinite()) CalcAnswer(CalcFormat.display(number) + suffix, "Expression", target, CalcFormat.copy(number) + suffix) else null

        /** CSS lengths are copied without a space, as `24px`. */
        fun of(value: CalcValue, target: String? = null): CalcAnswer? {
            val unit = value.unit ?: return of(value.plain, target ?: "Result")
            return of(value.amount, target ?: unit.name, " " + unit.symbol)?.let { if (unit.kind == UnitKind.PIXELS) it.copy(copy = it.copy.replace(" ", "")) else it }
        }
    }
}

/**
 * Everything the calculator answers without a clock. Ported from Tinycast's CalcEngine (AGPL-3.0).
 *
 * What is only a number, one amount or a few words stays a search, unless [explicit]: the query began with `=`.
 * [typed] is the query with its quoted text untouched. [moment] answers brackets that hold dates.
 */
internal class CalcEngine(private val explicit: Boolean, private val typed: String, private val moment: (String) -> CalcAnswer? = { null }) {
    /** Where the last query tokenized has a multiplication. */
    var multiplications: List<Int> = emptyList(); private set
    /** The answer is about quoted text. */
    var readsText = false; private set

    fun evaluate(query: String): CalcAnswer? =
        answer(query) ?: CalcNumberWords.digits(query)?.let { answer(it) }?.also { multiplications = emptyList() }

    private fun answer(query: String): CalcAnswer? {
        if (explicit) itself(query)?.let { return it }
        if (query.any { it == '"' || it == '“' || it == '”' }) CalcText.evaluate(query, typed)?.let { readsText = true; return it }
        val answer = solve(query, 0)
        val reader = CalcTokenizer(query)
        val tokens = reader.read()
        multiplications = if (tokens == null) emptyList() else reader.multiplications
        return if (answer == null || (!explicit && tokens != null && isSearch(tokens))) null else answer
    }

    private fun solve(query: String, depth: Int): CalcAnswer? {
        CalcScience.molarMass(query)?.let { return it }
        if (depth < 3) CalcScience.evaluate(query) { solve(it, depth + 1) }?.let { return it }
        val tokens = CalcTokenizer.read(pace.replace(query) { (it.groupValues[1].toDouble() + it.groupValues[2].toDouble() / 60).toString() })
        var answer = tokens?.takeIf { it.isNotEmpty() }?.let { solve(CalcQuestion.conversion(it) ?: it) }
        if (answer === CalcAnswer.MISMATCH) answer = minutes(tokens!!)?.let(::solve)
        return if (answer === CalcAnswer.MISMATCH) null else answer ?: brackets(query, depth)
    }

    /** `1h 30m + 45m`: meters cannot be added to hours, so the `m` was for minutes, unless it has a power or is divided by a time, as in `10 m / 2 s + 5 s` and `10 m * s^-1 + 5 s`. Tinycast leaves these out. */
    private fun minutes(tokens: CalcTokens): CalcTokens? {
        fun isTime(token: CalcToken) = CalcUnits.byName[token.name]?.kind == UnitKind.TIME
        val meters = tokens.indices.any { at ->
            if (tokens[at].name != "m") return@any false
            var open = 0
            val term = tokens.drop(at + 1).takeWhile {
                if (it == sign(CalcOp.OPEN)) open++
                if (it == sign(CalcOp.CLOSE)) open--
                open > 0 || (it != sign(CalcOp.ADD) && it != sign(CalcOp.SUBTRACT))
            }
            term.firstOrNull() == sign(CalcOp.POWER) || term.indices.any { isTime(term[it]) && (sign(CalcOp.DIVIDE) in term.take(it) || term.getOrNull(it + 1) == sign(CalcOp.POWER)) }
        }
        return if (meters || tokens.none(::isTime)) null else tokens.map { if (it.name == "m") word("min") else it }
    }

    private fun solve(tokens: CalcTokens): CalcAnswer? {
        CalcSplit.evaluate(tokens)?.let { return it }
        partial(tokens)?.let { return it }
        val only = tokens.singleOrNull()
        if (only is CalcToken.Radix) return CalcAnswer(CalcFormat.grouped(only.value.toString()), CalcBases.name(only.base), "Decimal", only.value.toString())
        return CalcBases.evaluate(tokens) ?: CalcNumberForm.evaluate(tokens) ?: CalcQuantity.evaluate(tokens) ?: lone(tokens) ?: CalcPercent.evaluate(tokens) ?: CalcRounding.evaluate(tokens)
            ?: CalcFinance.evaluate(tokens) ?: CalcGrowth.evaluate(tokens) ?: CalcSpokenMath.evaluate(tokens) ?: CalcStatistics.evaluate(tokens) ?: CalcRatePhrases.evaluate(tokens)
            ?: CalcSubstance.evaluate(tokens) ?: CalcPixelDensity.evaluate(tokens) ?: CalcPitch.evaluate(tokens)
    }

    /** An amount spelled as answers are, such as `= 100 cm`, stays as it is, so that an answer put back in the search bar can be worked on. */
    private fun itself(query: String): CalcAnswer? {
        val tokens = CalcTokenizer.read(query)?.takeIf { it.size > 1 } ?: return null
        val unit = CalcUnits.byName[tokens.last().name] ?: return null
        return CalcParser.scalar(tokens.dropLast(1))?.let { CalcAnswer.of(CalcValue(it, unit)) }?.takeIf { it.copy == query }?.copy(source = unit.name)
    }

    /** `= 5ft` is in meters, and `= day s` a day in seconds. */
    private fun lone(tokens: CalcTokens): CalcAnswer? {
        if (!explicit) return null
        // Brackets keep an amount as it is.
        if (tokens.last() == sign(CalcOp.CLOSE)) return CalcParser.value(tokens)?.let { CalcAnswer.of(it) }
        val to = CalcUnits.byName[tokens.last().name] ?: return CalcParser.value(tokens)?.takeIf { it.unit != null }?.let { CalcAnswer.of(it) }
        val from = CalcUnits.byName[tokens[0].name]
        if (tokens.size == 2 && from != null) return if (from.kind == to.kind) CalcUnits.convert(1.0, from, to)?.let { CalcAnswer.of(CalcValue(it, to)) }?.copy(source = from.name) else null
        val amount = CalcParser.scalar(tokens.dropLast(1)) ?: return null
        val companion = CalcUnits.companion(to) ?: return CalcAnswer.of(CalcValue(amount, to))
        val value = CalcUnits.convert(amount, to, companion) ?: return null
        return if (to.symbol == "m") CalcAnswer.parts(CalcFormat.feetAndInches(value), to.name, companion.name) else CalcAnswer.of(CalcValue(value, companion))?.copy(source = to.name)
    }

    /** `10kg + 500g +`: the finished part keeps its answer while the rest is typed. */
    private fun partial(tokens: CalcTokens): CalcAnswer? {
        val op = (tokens.last() as? CalcToken.Sign)?.op
        if (op?.power == null || op.compares || tokens.size < 2) return null
        val finished = tokens.dropLast(1)
        return (if (explicit) CalcParser.value(finished)?.let { CalcAnswer.of(it) } else null) ?: solve(finished)
    }

    /** Answers the phrases in brackets first: `(20% off 50) + 5`. */
    private fun brackets(query: String, depth: Int): CalcAnswer? {
        if (depth == 3) return null
        var text = query
        var from = 0
        while (true) {
            val close = text.indexOf(')', from)
            if (close < 0) break
            val open = text.lastIndexOf('(', close)
            val inner = if (open < 0) "" else text.substring(open + 1, close)
            from = close + 1
            val tokens = CalcTokenizer.read(inner)
            if (inner.isBlank() || (tokens != null && tokens.size < 3)) continue
            val copy = (moment(inner) ?: solve(inner, depth + 1))?.copy?.takeIf { CalcTokenizer.read(it)?.let(CalcParser::value) != null } ?: continue
            text = text.replaceRange(open, close + 1, "($copy)")
            from = open + copy.length + 2
        }
        if (text == query) return null
        return CalcTokenizer.read(text)?.let(CalcParser::value)?.let { CalcAnswer.of(it) } ?: solve(text, depth + 1)
    }

    /** What reads as a sum but is far more often looked for: `(12)`, `5 km`, `2 of 3`, `round 2`, `pi e`, `12+`. */
    private fun isSearch(tokens: CalcTokens): Boolean {
        // An unfinished sum has an answer once something was already worked out.
        if ((tokens.last() as? CalcToken.Sign)?.op?.power != null) return isSearch(tokens.dropLast(1))
        val values = tokens.filter { it != sign(CalcOp.OPEN) && it != sign(CalcOp.CLOSE) }
        if (values.size <= 1) return values.firstOrNull().let { it !is CalcToken.Radix && it.name != "pi" && it.name != "e" }
        // Only names of numbers and units: `day in hours` converts, but `pi e` and `day to day` are words.
        if (values.all { it.isConnector || it.name in CalcMath.constants || CalcUnits.byName.containsKey(it.name) }) return values.none { it.isConnector } || values.first() == values.last()
        if (values.size == 3 && values[1].name == "of" && values[0] is CalcToken.Number && values[2] is CalcToken.Number) return true
        return values.size == 2 && tokens.size == 2 && values[1] is CalcToken.Number && values[0].name in spokenFunctions
    }

    private companion object {
        /** `3:45 min/km`. */
        val pace = Regex("(?<![\\d:])(\\d{1,2}):([0-5]\\d)(?=\\s*min\\s*/)")
        val spokenFunctions = setOf("round", "floor", "sign", "sec", "log", "abs", "exp", "trunc", "ceil", "tan")
    }
}
