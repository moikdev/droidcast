package dev.tinycast.android

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow

// Sums asked in words. Ported from Tinycast's CalcPercent, CalcSpokenMath, CalcStatistics, CalcFinance, CalcGrowth, CalcRatePhrases and CalcSplit
// (AGPL-3.0).

/** `a` as a part of `b`. The parser divides, so units that fit cancel: 500 m of 2 km is a quarter. */
private fun ratio(a: CalcTokens, b: CalcTokens): Double? = CalcParser.scalar(combined(a, CalcOp.DIVIDE, b))
private fun percent(value: Double, label: String) = CalcAnswer.of(value, label, "%")

/** `20% off 500`, `50 as % of 200`, `30 is 20% of what`. */
internal object CalcPercent {
    /** What a percentage makes of the amount it is taken from. [amountFirst] is for `30 is 20% of what`. */
    private class Change(val label: String, val amountFirst: Boolean, vararg text: String, val factor: (Double) -> Double) { val patterns = patterns(*text, scales = true) }
    private class Share(val label: String, vararg text: String, val percentage: (List<CalcTokens>) -> Double?) { val patterns = patterns(*text) }

    private val changes = listOf(
        Change("Tip", false, "_ % tip on _", "_ % tip of _") { it / 100 },
        Change("Total", false, "_ % of what is _") { 100 / it },
        Change("Total", false, "_ % off what is _") { 1 / (1 - it / 100) },
        Change("Total", false, "_ % on what is _") { 1 / (1 + it / 100) },
        Change("Discounted", false, "_ % off of _", "take _ % off _", "_ % off _") { 1 - it / 100 },
        Change("Result", false, "_ % of _", "_ % from _") { it / 100 },
        Change("Increased", false, "_ % on _", "_ % increase from _", "_ % increase on _", "_ % increase of _") { 1 + it / 100 },
        Change("Decreased", false, "_ % decrease from _", "_ % decrease on _", "_ % decrease of _") { 1 - it / 100 },
        Change("Total", true, "_ is _ % of what") { 100 / it },
        Change("Total", true, "_ is _ % off what") { 1 / (1 - it / 100) },
        Change("Total", true, "_ is _ % on what") { 1 / (1 + it / 100) },
        // The tax already in a price.
        Change("Tax", false, "_ % tax in _", "_ % vat in _", "_ % gst in _") { it / (100 + it) })

    private fun share(part: CalcTokens, whole: CalcTokens) = ratio(part, whole)?.let { it * 100 }
    private fun growth(from: CalcTokens, to: CalcTokens) = share(to, from)?.let { it - 100 }
    private val shares = listOf(
        Share("Percent change", "_ is what % off _", "_ as discount off _", "_ is what discount off _") { (a, b) -> share(a, b)?.let { 100 - it } },
        Share("Percent change", "_ is what % on _") { (a, b) -> growth(b, a) },
        Share("Percent change", "_ to _ is what %", "_ to _ as %", "% change from _ to _", "% increase from _ to _", "% decrease from _ to _", "what % change is _ to _") { (a, b) -> growth(a, b) },
        Share("Percentage", "_ is what % with _", "_ as % with _") { (a, b) -> share(a, combined(a, CalcOp.ADD, b)) },
        // `15 as % after adding 3` grew from 12.
        Share("Percent change", "_ as % after adding _", "_ is what % after adding _", "_ as % after _", "_ is what % after _") { (total, added) -> share(added, combined(total, CalcOp.SUBTRACT, added)) },
        Share("Percentage", "_ as % of _", "_ as a % of _", "_ is what % of _", "what % is _ of _", "_ is % of _", "_ is what % _", "_ as % _", "_ out of _") { (a, b) -> share(a, b) },
        Share("Percentage", "what % of _ is _") { (all, part) -> share(part, all) },
        Share("Percentage", "_ as %", "_ as a %", "_ is what %") { (a) -> CalcParser.scalar(a)?.let { it * 100 } })

    /** `if 30 is 20% what is 50%`. */
    private val threeAmount = patterns("_ is _ % what is _ %")
    private val threeAmountTurned = patterns("_ % is _ what is _ %")
    private val threePercent = patterns("_ is _ % what is _")
    private val threePercentTurned = patterns("_ % is _ what is _")
    private val ratioOf = CalcPattern("ratio of _ to _")
    private val taxes = setOf("tax", "vat", "gst")
    /** Words after a percentage that mean something by themselves, unlike `discount` in `20% discount off 100`. */
    private val kept = taxes + setOf("tip", "of", "on", "off", "is", "what", "with", "change", "increase", "decrease", "after")

    fun evaluate(typed: CalcTokens): CalcAnswer? {
        val tokens = uncommented(typed)
        change(tokens)?.let { return CalcAnswer.of(it.first, it.second) }
        three(tokens)?.let { return it }
        // `100 + 10% tax`.
        if (tokens.last().name in taxes && tokens.getOrNull(tokens.size - 2) == sign(CalcOp.PERCENT)) CalcParser.value(tokens.dropLast(1))?.takeIf { !it.isPercent }?.let { return CalcAnswer.of(it, "Total") }
        for (share in shares) for (pattern in share.patterns) {
            val value = pattern.match(tokens)?.let(share.percentage) ?: continue
            if (value.isFinite()) return percent(value, share.label)
        }
        return ratioOf(tokens)
    }

    /** The unrounded amount of a discount, tip or markup, for [CalcSplit]. */
    fun amount(tokens: CalcTokens): CalcValue? = change(uncommented(tokens))?.first

    private fun change(tokens: CalcTokens): Pair<CalcValue, String>? {
        if (sign(CalcOp.PERCENT) !in tokens) return null
        for (change in changes) for (pattern in change.patterns) {
            val (first, second) = pattern.match(tokens) ?: continue
            val amount = CalcParser.value(if (change.amountFirst) first else second)?.takeIf { !it.isPercent } ?: continue
            val rate = CalcParser.scalar(if (change.amountFirst) second else first) ?: continue
            return amount.copy(amount = amount.amount * change.factor(rate)) to change.label
        }
        return null
    }

    private fun uncommented(typed: CalcTokens): CalcTokens {
        val tokens = if (word("sales") in typed) typed.filterIndexed { index, token -> token.name != "sales" || typed.getOrNull(index + 1).name != "tax" } else typed
        val at = tokens.indexOf(sign(CalcOp.PERCENT)) + 1
        val name = tokens.getOrNull(at).name
        val relation = tokens.getOrNull(at + 1).name
        if (at == 0 || name == null || CalcUnits.byName.containsKey(name) || relation !in setOf("of", "on", "off", "in")) return tokens
        // `20% on 50` adds, but `20% discount on 50` and `5% commission on 50` do not.
        if (relation == "on" && name != "markup" && name !in taxes) return tokens
        return if (name in kept && !(name in taxes && relation != "in")) tokens else tokens.filterIndexed { index, _ -> index != at }
    }

    private fun three(tokens: CalcTokens): CalcAnswer? {
        val words = tokens.filterIndexed { index, token -> token != CalcToken.Comma && !(index == 0 && token.name == "if") }
        val amount = threeAmount.match(words) ?: threeAmountTurned.match(words)?.let { (rate, known, asked) -> listOf(known, rate, asked) }
        if (amount != null) {
            val value = CalcParser.value(amount[0])?.takeIf { !it.isPercent } ?: return null
            return CalcAnswer.of(value.copy(amount = value.amount * (CalcParser.scalar(amount[2]) ?: return null) / (CalcParser.scalar(amount[1]) ?: return null)), "Proportion")
        }
        val (known, rate, asked) = threePercent.match(words) ?: threePercentTurned.match(words)?.let { (rate, known, asked) -> listOf(known, rate, asked) } ?: return null
        return percent((ratio(asked, known) ?: return null) * (CalcParser.scalar(rate) ?: return null), "Percentage")
    }

    private fun ratioOf(tokens: CalcTokens): CalcAnswer? {
        val (a, b) = ratioOf.match(tokens)?.map { part -> CalcParser.scalar(part)?.takeIf { it == floor(it) && abs(it) <= 1e15 }?.toLong() ?: return null } ?: return null
        val divisor = CalcMath.divisor(abs(a), abs(b)).takeIf { it > 0 } ?: return null
        return CalcAnswer.parts("${CalcFormat.display((a / divisor).toDouble())} : ${CalcFormat.display((b / divisor).toDouble())}", "Expression", "Ratio")
    }
}

/** `is 97 prime`, `5 choose 3`, `6 is to 600 as 8 is to what`. */
internal object CalcSpokenMath {
    private val keywords = setOf("remainder", "prime", "clamp", "root", "to", "choose", "combination", "combinations", "permutation", "permutations", "logarithm", "log", "what", "multiplier")

    fun evaluate(tokens: CalcTokens): CalcAnswer? =
        if (tokens.none { it.name in keywords }) null
        else remainder(tokens) ?: prime(tokens) ?: clamp(tokens) ?: root(tokens) ?: proportion(tokens) ?: arrangements(tokens) ?: logarithm(tokens) ?: multiplier(tokens)

    private val remainder = CalcPattern("remainder of _ / _")
    private fun remainder(tokens: CalcTokens): CalcAnswer? {
        val (a, b) = remainder.match(tokens)?.map { CalcParser.scalar(it) ?: return null } ?: return null
        return CalcAnswer.of(a % b, "Remainder")
    }

    private val primes = patterns("is _ a prime number", "is _ a prime", "is _ prime", "is prime _")
    private fun prime(tokens: CalcTokens): CalcAnswer? {
        val value = primes.match(tokens)?.let { CalcParser.scalar(it[0]) }?.takeIf { it == floor(it) && it in 0.0..CalcFormat.EXACT } ?: return null
        return CalcAnswer(value.toLong().toBigInteger().isProbablePrime(100).toString(), "Expression", "Prime number")
    }

    private val clamps = patterns("clamp _ between _ and _", "clamp _ from _ to _")
    private fun clamp(tokens: CalcTokens): CalcAnswer? {
        if (tokens[0].name != "clamp") return null
        val (value, low, high) = clamps.match(tokens) ?: tokens.drop(1).takeIf { it.size == 3 && it.all { token -> token is CalcToken.Number } }?.map(::listOf) ?: return null
        val comma = listOf(CalcToken.Comma)
        if ((CalcParser.value(combined(high, CalcOp.SUBTRACT, low))?.amount ?: return null) < 0) return null
        return CalcParser.value(listOf(word("max")) + bracketed(low + comma + word("min") + bracketed(value + comma + high)))?.let { CalcAnswer.of(it, "Clamped") }
    }

    /** `5 root of 100`. The parser reads `root 5 of 100`. */
    private val root = CalcPattern("_ root of _")
    private fun root(tokens: CalcTokens): CalcAnswer? {
        val (degree, value) = root.match(tokens)?.map { CalcParser.scalar(it) ?: return null } ?: return null
        return if (degree < 2 || degree != floor(degree)) null else CalcMath.ofList("root", listOf(value, degree))?.let { CalcAnswer.of(it, "Root") }
    }

    private val third = patterns("_ is to _ as what is to _", "_ to _ as what to _", "_ to _ is what to _")
    private val fourth = patterns("_ is to _ as _ is to what", "_ to _ as _ to what", "_ to _ is _ to what")
    private fun proportion(tokens: CalcTokens): CalcAnswer? {
        val product = third.match(tokens)?.let { (a, b, d) -> combined(combined(a, CalcOp.MULTIPLY, d), CalcOp.DIVIDE, b) }
            ?: fourth.match(tokens)?.let { (a, b, c) -> combined(combined(b, CalcOp.MULTIPLY, c), CalcOp.DIVIDE, a) } ?: return null
        return CalcParser.value(product)?.let { CalcAnswer.of(it, "Proportion") }
    }

    private val chosenFirst = patterns("_ combinations of _", "_ combination of _")
    private val chosen = patterns("_ choose _", "_ combination _")
    private val orderedFirst = patterns("_ permutations of _", "_ permutation of _")
    private val ordered = CalcPattern("_ permutation _")
    private fun arrangements(tokens: CalcTokens): CalcAnswer? {
        val combinations = chosenFirst.match(tokens)?.reversed() ?: chosen.match(tokens)
        val (n, k) = (combinations ?: orderedFirst.match(tokens)?.reversed() ?: ordered.match(tokens))?.map { CalcParser.scalar(it) ?: return null } ?: return null
        if (n != floor(n) || k != floor(k) || k < 0 || n < k || n > 1e15) return null
        val steps = if (combinations != null) minOf(k, n - k) else k
        var result = 1.0
        var step = 0.0
        // At most about a thousand steps: a longer product no longer fits a double.
        while (step < steps) {
            result *= n - step
            if (combinations != null) result /= step + 1
            if (!result.isFinite()) return null
            step++
        }
        return CalcAnswer.of(if (combinations != null) Math.rint(result) else result, if (combinations != null) "Combinations" else "Permutations")
    }

    private val ofValue = patterns("logarithm of _ to base _", "logarithm of _ with base _", "logarithm of _ base _", "logarithm _ base _", "_ is _ ^ what", "_ is _ to what power")
    private val ofBase = patterns("logarithm base _ of _", "log base _ of _", "logarithm _ of _", "_ to what power is _", "_ to what ^ is _", "_ with what power is _", "_ with what ^ is _")
    private fun logarithm(tokens: CalcTokens): CalcAnswer? {
        val (value, base) = (ofValue.match(tokens) ?: ofBase.match(tokens)?.reversed())?.map { CalcParser.scalar(it) ?: return null } ?: return null
        return CalcMath.ofList("log", listOf(value, base))?.let { CalcAnswer.of(it, "Logarithm") }
    }

    private val multipliers = listOf<Pair<List<CalcPattern>, (Double) -> Double>>(
        multiplierPatterns("_ LEAD of _") to { it }, multiplierPatterns("_ LEAD on _") to { it - 1 }, multiplierPatterns("_ LEAD off _") to { 1 - it }, multiplierPatterns("_ to _ LEAD") to { 1 / it })
    private fun multiplierPatterns(text: String) = listOf("as multiplier", "as a multiplier", "is what multiplier").map { CalcPattern(text.replace("LEAD", it)) }
    private fun multiplier(tokens: CalcTokens): CalcAnswer? {
        if (word("multiplier") !in tokens) return null
        val (parts, adjust) = multipliers.firstNotNullOfOrNull { (patterns, adjust) -> patterns.match(tokens)?.let { it to adjust } } ?: return null
        return ratio(parts[0], parts[1])?.let { CalcAnswer.of(adjust(it), "Multiplier", "x") }
    }
}

/** `average of 10, 20 and 30`, `median of 3 km, 1 km, 2 km`. */
internal object CalcStatistics {
    private class Named(val words: CalcTokens, val function: String, val label: String)
    private val names = listOf("average" to "Average", "sum" to "Sum", "min" to "Minimum", "max" to "Maximum", "median" to "Median", "count" to "Count", "stddev" to "Standard deviation", "gcd" to "Result", "lcm" to "Result")
        .zip(listOf("average of|avg of|mean of|midpoint between|midpoint of|halfway between", "sum of|total of", "min of|smaller of|lesser of", "max of|larger of|greater of", "median of", "count of",
            "standard deviation of|std dev of|stddev of", "gcd of|gcf of|greatest common divisor of|greatest common factor of", "lcm of|lowest common multiple of|least common multiple of"))
        .flatMap { (function, phrases) -> phrases.split('|').map { Named(calcTokens(it), function.first, function.second) } }

    fun evaluate(tokens: CalcTokens): CalcAnswer? {
        val name = names.find { tokens.size > it.words.size && tokens.subList(0, it.words.size) == it.words } ?: return null
        val typed = tokens.drop(name.words.size)
        // `average of 10 km and 20 km in miles` converts the average.
        val target = CalcQuantity.target(typed)?.takeIf { it.second != null || CalcMixedUnits.pair(it.third) != null }?.first ?: typed.size
        val list = typed.take(target)
        var open = 0
        // As the function call, so a list keeps its unit as `sum(…)` does.
        val items = list.map { token ->
            if (token == sign(CalcOp.OPEN)) open++
            if (token == sign(CalcOp.CLOSE)) open--
            if (open == 0 && token.name == "and") CalcToken.Comma else token
        }.let { all -> all.filterIndexed { index, token -> token != CalcToken.Comma || list[index].name != "and" || all.getOrNull(index - 1) != CalcToken.Comma } }
        if (CalcToken.Comma !in items) return null
        // `average of 3 and 4 + 1` could add 1 to the average, unlike `sum of 2*3, 4*5`.
        val end = items.indices.lastOrNull { at -> items[at] == CalcToken.Comma && items.take(at).let { it.count(sign(CalcOp.OPEN)::equals) == it.count(sign(CalcOp.CLOSE)::equals) } } ?: return null
        if (items.drop(end + 1).isSum() && !items.take(end).isSum()) return null
        val function = listOf(word(name.function)) + bracketed(items)
        if (target < typed.size) return CalcQuantity.evaluate(function + typed.drop(target))?.let { if (it === CalcAnswer.MISMATCH) it else it.copy(source = name.label, expression = null) }
        return CalcParser.value(function)?.let { CalcAnswer.of(it, name.label) }
    }
}

/** `1000 after 3 years at 7%`, `monthly payment on 20000 over 5 years at 6%`. */
internal object CalcFinance {
    private enum class Ask { VALUE, INTEREST, PRESENT, PAYMENT, LOAN_INTEREST }
    /** [months] is how many months one payment or its interest covers, and 0 the whole loan. */
    private class Question(text: String, val ask: Ask, val label: String, val months: Int = 0) { val words = calcTokens(text) }
    private val questions = buildList {
        add(Question("interest on", Ask.INTEREST, "Interest"))
        add(Question("present value of", Ask.PRESENT, "Present value"))
        add(Question("interest repayment on", Ask.LOAN_INTEREST, "Total interest"))
        for ((lead, label, months) in listOf(Triple("monthly", "Monthly", 1), Triple("annual", "Annual", 12), Triple("yearly", "Annual", 12), Triple("total", "Total", 0))) {
            for (noun in listOf("payment", "payments", "repayment", "repayments")) add(Question("$lead $noun on", Ask.PAYMENT, "$label payment", months))
            for (noun in listOf("interest", "interest repayment")) add(Question("$lead $noun on", Ask.LOAN_INTEREST, "$label interest", months))
        }
    }
    private val periods = mapOf("daily" to 365, "weekly" to 52, "monthly" to 12, "quarterly" to 4, "yearly" to 1, "annually" to 1, "annual" to 1, "annualized" to 1)
    private val termFirst = CalcPattern("_ for _ at _ %")
    private val rateFirst = CalcPattern("_ at _ % for _")
    private val required = CalcPattern("investment required for _ at _ %")
    private val returned = CalcPattern("_ invested _ returned")
    private val returnedAfter = patterns("_ return on _ invested _ returned after _", "_ return on _ that grew to _ after _")

    fun evaluate(tokens: CalcTokens): CalcAnswer? = invested(tokens) ?: if (word("at") !in tokens || sign(CalcOp.PERCENT) !in tokens) null else capital(tokens) ?: terms(tokens)

    private fun terms(typed: CalcTokens): CalcAnswer? {
        var tokens = typed
        val question = questions.find { tokens.size > it.words.size && tokens.subList(0, it.words.size) == it.words }
        if (question != null) tokens = tokens.drop(question.words.size)
        var perYear: Double? = null
        val compounding = tokens.getOrNull(tokens.size - 2).name
        // `compounding monthly` is how often interest is added.
        if (compounding == "compounding" || compounding == "compounded") {
            perYear = periods[tokens.last().name]?.toDouble() ?: return null
            tokens = tokens.dropLast(2)
        }
        tokens = tokens.map { if (it.name == "after" || it.name == "over") word("for") else it }
        val (principal, term, percentage) = termFirst.match(tokens, question == null) ?: rateFirst.match(tokens, question == null)?.let { (a, rate, term) -> listOf(a, term, rate) } ?: return null
        val amount = CalcParser.value(principal)?.takeIf { !it.isPercent } ?: return null
        val years = years(term)?.takeIf { it > 0 && it <= 1000 } ?: return null
        val rate = (CalcParser.scalar(percentage) ?: return null) / 100
        val growth = (perYear ?: 1.0).let { (1 + rate / it).pow(it * years) }
        val months = years * 12
        // A loan charges a twelfth of the yearly rate each month, unless the question says how often interest is added.
        val charged = if (perYear == null) rate / 12 else (1 + rate / perYear).pow(perYear / 12) - 1
        val monthly = if (rate == 0.0) 1 / months else charged / (1 - (1 + charged).pow(-months))
        val covered = question?.months?.toDouble()?.takeIf { it > 0 } ?: months
        val factor = when (question?.ask ?: Ask.VALUE) {
            Ask.VALUE -> growth
            Ask.INTEREST -> growth - 1
            Ask.PRESENT -> 1 / growth
            Ask.PAYMENT -> monthly * covered
            // What the payments add to the loan, spread as the payments are.
            Ask.LOAN_INTEREST -> (monthly * months - 1) * covered / months
        }
        return CalcAnswer.of(amount.copy(amount = amount.amount * factor), question?.label ?: "Future value")
    }

    private fun invested(typed: CalcTokens): CalcAnswer? {
        if (word("invested") !in typed && word("grew") !in typed) return null
        val tokens = listOf(calcTokens("as a %"), calcTokens("as %")).fold(typed) { rest, end -> if (rest.size > end.size && rest.takeLast(end.size) == end) rest.dropLast(end.size) else rest }
        returned.match(tokens)?.let { (paid, got) -> return ratio(got, paid)?.let { percent((it - 1) * 100, "Return") } }
        val (often, paid, got, term) = returnedAfter.match(tokens.map { if (it.name == "over") word("after") else it }) ?: return null
        val gain = ratio(got, paid)?.takeIf { it > 0 } ?: return null
        val count = (years(term)?.takeIf { it > 0 } ?: return null) * (periods[often.singleOrNull().name] ?: return null)
        return percent((gain.pow(1 / count) - 1) * 100, "Return")
    }

    /** What pays `50000/year` for ever. */
    private fun capital(tokens: CalcTokens): CalcAnswer? {
        val (rate, percentage) = required.match(tokens) ?: return null
        // `50000 at 5%` does not say how often it is paid.
        if ((CalcParser.value(rate)?.unit?.dimension?.time ?: 0.0) >= 0) return null
        val yearly = CalcParser.value(combined(rate, CalcOp.MULTIPLY, listOf(word("yr"))))?.takeIf { !it.isPercent } ?: return null
        val share = CalcParser.scalar(percentage)?.takeIf { it > 0 } ?: return null
        return CalcAnswer.of(yearly.copy(amount = yearly.amount / (share / 100)), "Investment")
    }

    private fun years(tokens: CalcTokens): Double? = CalcParser.value(tokens)?.takeIf { it.unit?.kind == UnitKind.TIME }?.let { CalcUnits.convert(it.amount, it.unit!!, CalcUnits.byName.getValue("yr")) }
}

/** `20 after 5 years at 5% every year`, `time from 20 to 30 at 5% every year`. */
internal object CalcGrowth {
    private val signs = mapOf<String, (Double) -> Double>("" to { it }, "growth " to { abs(it) }, "decay " to { -abs(it) })
    private val after = signs.map { (word, sign) -> CalcPattern("_ after _ at _ % ${word}every _") to sign }
    private val reaching = signs.map { (word, sign) -> CalcPattern("_ from _ to _ at _ % ${word}every _") to sign }
    private val steadily = CalcPattern("_ from _ to _ at _ every _")
    private val growthOver = CalcPattern("_ every _ from _ to _ over _")

    fun evaluate(tokens: CalcTokens): CalcAnswer? = if (word("every") !in tokens) null else compounded(tokens) ?: timeTo(tokens) ?: rate(tokens)

    private fun <T> matched(shapes: List<Pair<CalcPattern, T>>, tokens: CalcTokens) = shapes.firstNotNullOfOrNull { (pattern, sign) -> pattern.match(tokens)?.let { it to sign } }

    private fun compounded(tokens: CalcTokens): CalcAnswer? {
        val (parts, sign) = matched(after, tokens) ?: return null
        val start = CalcParser.value(parts[0])?.takeIf { !it.isPercent } ?: return null
        val periods = ratio(parts[1], parts[3])?.takeIf { it >= 0 } ?: return null
        val rate = sign((CalcParser.scalar(parts[2]) ?: return null) / 100)
        return CalcAnswer.of(start.copy(amount = start.amount * (1 + rate).pow(periods)), "Future value")
    }

    /** [unit] is `time`, or the unit the time is wanted in. */
    private fun timeTo(tokens: CalcTokens): CalcAnswer? {
        val compounding = matched(reaching, tokens)
        val (unit, from, to, step, every) = compounding?.first ?: steadily.match(tokens) ?: return null
        val periods = if (compounding == null) ratio(combined(to, CalcOp.SUBTRACT, from), step) else {
            val rate = compounding.second((CalcParser.scalar(step) ?: return null) / 100)
            if (rate <= -1 || rate == 0.0) return null
            ln(ratio(to, from) ?: return null) / ln(1 + rate)
        }
        val period = CalcParser.value(bracketed(every))?.takeIf { it.unit?.kind == UnitKind.TIME } ?: return null
        val wanted = CalcUnits.byName[unit.singleOrNull().name]
        if (unit != listOf(word("time")) && wanted?.kind != UnitKind.TIME) return null
        // Also false for NaN, when a value would never be reached.
        if (periods == null || !(periods >= 0)) return null
        val time = period.amount * periods
        return CalcAnswer.of(if (wanted == null) CalcValue(time, period.unit) else CalcValue(CalcUnits.convert(time, period.unit!!, wanted) ?: return null, wanted), "Duration")
    }

    private fun rate(tokens: CalcTokens): CalcAnswer? {
        val (lead, every, from, to, over) = growthOver.match(tokens) ?: return null
        val direction = when (lead.singleOrNull().name) { "growth" -> 1; "decay" -> -1; else -> return null }
        val change = ratio(to, from)?.takeIf { it > 0 } ?: return null
        val periods = ratio(over, every)?.takeIf { it > 0 } ?: return null
        return percent(direction * (change.pow(1 / periods) - 1) * 100, "Growth rate")
    }
}

/** `60 km/h for 30 min`, `download 20 GB at 10 MB/s`, `1 hour at 1.5x`. */
internal object CalcRatePhrases {
    private val lasting = CalcPattern("_ for _")
    private val sent = CalcPattern("_ at _")
    private val verbs = setOf("download", "downloading", "upload", "uploading", "transfer", "transferring", "send", "sending")
    private val perOther = patterns("_ is what / _", "_ is how much / _", "_ as / _")
    private val saved = listOf("time saved for", "time saved on", "time saved").map(::calcTokens)

    private val CalcValue.isTime get() = unit?.kind == UnitKind.TIME
    private val CalcValue.isRate get() = (unit?.dimension?.time ?: 0.0) < 0

    fun evaluate(tokens: CalcTokens): CalcAnswer? = transfer(tokens) ?: playback(tokens) ?: perUnit(tokens) ?: accrued(tokens)

    private fun accrued(tokens: CalcTokens): CalcAnswer? {
        val (rate, time) = lasting.match(tokens) ?: return null
        if (CalcParser.value(rate)?.isRate != true || CalcParser.value(time)?.isTime != true) return null
        return CalcParser.value(combined(rate, CalcOp.MULTIPLY, time))?.let { CalcAnswer.of(it, "Total") }
    }

    private fun transfer(tokens: CalcTokens): CalcAnswer? {
        if (tokens[0].name !in verbs) return null
        val (size, rate) = sent.match(tokens.drop(1), begins = false) ?: return null
        val time = CalcParser.value(combined(size, CalcOp.DIVIDE, rate))?.takeIf { it.isTime && it.amount >= 0 } ?: return null
        return CalcAnswer.parts(CalcFormat.timespan(time.amount * time.unit!!.factor), "Expression", "Duration")
    }

    private fun playback(tokens: CalcTokens): CalcAnswer? {
        val at = tokens.indexOfLast { it.name == "at" }
        val rest = tokens.drop(at + 1).let { if (it.lastOrNull().name == "speed") it.dropLast(1) else it }
        if (at < 1 || rest.size != 2 || !(rest[1].name == "x" || rest[1] == sign(CalcOp.MULTIPLY))) return null
        val speed = rest[0].amount?.takeIf { it > 0 } ?: return null
        val lead = saved.find { tokens.take(at).size > it.size && tokens.subList(0, it.size) == it }
        val time = CalcParser.value(tokens.subList(lead?.size ?: 0, at))?.takeIf { it.isTime } ?: return null
        return CalcAnswer.of(time.copy(amount = time.amount * if (lead != null) 1 - 1 / speed else 1 / speed), if (lead != null) "Time saved" else "Duration")
    }

    private fun perUnit(tokens: CalcTokens): CalcAnswer? {
        val (rate, per) = perOther.match(tokens) ?: return null
        val unit = CalcUnits.byName[per.singleOrNull().name]?.takeIf { it.kind == UnitKind.TIME } ?: return null
        if (CalcParser.value(rate)?.isRate != true) return null
        val answer = CalcParser.value(combined(rate, CalcOp.MULTIPLY, per))?.let { CalcAnswer.of(it) } ?: return null
        return CalcAnswer("${answer.result}/${unit.symbol}", "Expression", "Rate", "${answer.copy}/${unit.symbol}")
    }
}

/** `85 + 20% split 3`, `split 120 between 4`, `120 / 4 people`. */
internal object CalcSplit {
    private val joiners = setOf("between", "among", "by", "into", "in")
    private val people = setOf("people", "persons", "person", "ways", "way", "guests", "friends", "diners")

    fun evaluate(typed: CalcTokens): CalcAnswer? {
        val counted = typed.last().name in people
        val tokens = if (counted) typed.dropLast(1) else typed
        val count = tokens.lastOrNull().amount?.takeIf { it == floor(it) && it in 1.0..10_000.0 } ?: return null
        val rest = tokens.dropLast(1)
        val amount = if (rest.firstOrNull().name == "split" && rest.last().name in joiners) rest.subList(1, rest.lastIndex)
            else if (rest.lastOrNull().name in joiners && rest.getOrNull(rest.size - 2).name == "split") rest.dropLast(2)
            else if (rest.lastOrNull().name in setOf("split", "between", "among") || (counted && rest.lastOrNull() == sign(CalcOp.DIVIDE))) rest.dropLast(1)
            else return null
        // `5 + 120 / 4 people` divides only the 120.
        if (amount.isEmpty() || (rest.last() == sign(CalcOp.DIVIDE) && amount.isSum(scaling = true))) return null
        CalcPercent.amount(amount)?.let { return CalcAnswer.of(it.copy(amount = it.amount / count), "Per person") }
        // The division comes before any conversion and rounding.
        val end = CalcQuantity.target(amount)?.first ?: amount.size
        val tokensEach = combined(amount.take(end), CalcOp.DIVIDE, listOf(CalcToken.Number(count))) + amount.drop(end)
        return CalcQuantity.evaluate(tokensEach)?.let { if (it === CalcAnswer.MISMATCH) it else it.copy(target = "Per person", expression = null) }
    }
}
