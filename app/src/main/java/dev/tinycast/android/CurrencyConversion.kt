package dev.tinycast.android

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.time.LocalDate
import java.util.Locale
import kotlin.math.abs

/** An amount with two currencies, such as `100 usd in eur`, `€20 to idr` or `100 usd eur`. Reads no rates and no clock. */
internal data class CurrencyConversion(val amount: Double, val from: Currency, val to: Currency) {
    val expression get() = "${written(amount)} ${from.code} to ${to.code}"
    /** The rate tables this needs. Dollars are the base of both, and a coin never needs the table of the other. */
    val feeds: Set<RateFeed> = if (from.priceCode == to.priceCode) emptySet() else
        setOf(from, to).filter { it.code != "USD" }.map { it.feed }.toSet()

    data class Answer(val value: Double, val date: LocalDate?)

    /** Null when a table does not price one side, or the result is out of range. */
    fun convert(quotes: (RateFeed) -> Map<String, Quote>?): Answer? {
        val used = mutableListOf<Quote>()
        fun perDollar(currency: Currency): Double? {
            if (feeds.isEmpty()) return currency.perBitcoin ?: 1.0
            if (currency.code == "USD") return 1.0
            val quote = quotes(currency.feed)?.get(currency.priceCode) ?: return null
            used += quote
            return quote.perDollar * (currency.perBitcoin ?: 1.0)
        }
        val value = amount / (perDollar(from) ?: return null) * (perDollar(to) ?: return null) + 0.0 // Turns -0 into 0.
        return Answer(value, used.minOfOrNull { it.date }).takeIf { value.isFinite() && (value != 0.0 || amount == 0.0) }
    }

    companion object {
        /** `0,500` is no group of thousands: whoever writes it means a half. */
        private const val NUMBER = "-?(?:[1-9]\\d{0,2}(?:,\\d{3})+|\\d+)?(?:\\.\\d+)?"
        private const val WORD = "[^\\s\\d.,+*/×÷−()^%=<>-]+"
        private val connected = Regex("(.+?)(?:\\s+(?:to|in|as)\\s+|\\s*(?:->|→)\\s*)($WORD)")
        private val adjacent = Regex("(.+?)\\s+($WORD)")
        private val signFirst = Regex("($WORD)\\s*($NUMBER)(k|m|bn?|tn?)?")
        private val amountFirst = Regex("($NUMBER)\\s*($WORD)")
        private val scaled = Regex("($NUMBER)(?:(k)|\\s*(thousand|million|billion|trillion)\\s)\\s*($WORD)")
        private val arithmetic = Regex("([\\d\\s.()+*/×÷−^%x-]+?)\\s*($WORD)")
        private val question = Regex("^(?:what is|what's|what’s|whats|how much is|convert)\\s+")
        private val scales = mapOf("k" to 1e3, "thousand" to 1e3, "m" to 1e6, "million" to 1e6, "b" to 1e9, "bn" to 1e9, "billion" to 1e9,
            "t" to 1e12, "tn" to 1e12, "trillion" to 1e12)

        /** Signs several currencies are written with, and the names of those currencies. */
        private val sharedSigns = listOf('$' to "Dollar", '$' to "Peso", '£' to "Pound", '¥' to "Yuan")

        fun parse(input: String): CurrencyConversion? {
            if (input.length > 256) return null
            val text = input.trim().removePrefix("=").trim().lowercase(Locale.ROOT).replace(question, "").trimEnd('?', '=', ' ')
            connected.matchEntire(text)?.destructured?.let { (left, target) ->
                val to = Currencies.find(target) ?: return null
                // `all in all` is no question about the Albanian lek.
                val (amount, from) = source(left) ?: Currencies.find(left)?.takeIf { it != to }?.let { 1.0 to it } ?: return null
                return CurrencyConversion(amount, from, to)
            }
            // Without a connector the amount is required, because codes double as words: `try all` is a search.
            adjacent.matchEntire(text)?.destructured?.let { (left, target) ->
                val to = Currencies.find(target) ?: return null
                // `$100 cad` is an amount in Canadian dollars, not US dollars to convert. The Philippine peso has its own sign.
                if (to.code != "PHP" && sharedSigns.any { (sign, noun) -> sign in left && noun in to.name }) return null
                val (amount, from) = source(left) ?: return null
                return CurrencyConversion(amount, from, to)
            }
            return null
        }

        private fun source(text: String): Pair<Double, Currency>? {
            // `24k gold` is a purity and not 24,000 ounces.
            fun amount(number: String, name: String, scale: String = "") = if (name == "gold" && scale == "k") null else
                number.replace(",", "").toDoubleOrNull()?.times(scales[scale] ?: 1.0)?.takeIf(Double::isFinite)
            signFirst.matchEntire(text)?.destructured?.let { (word, number, scale) ->
                return (amount(number, word, scale) ?: return null) to (Currencies.find(word) ?: return null)
            }
            scaled.matchEntire(text)?.destructured?.let { (number, k, word, name) ->
                Currencies.find(name)?.let { return (amount(number, name, k + word) ?: return null) to it }
            }
            amountFirst.matchEntire(text)?.destructured?.let { (number, name) ->
                return (amount(number, name) ?: return null) to (Currencies.find(name) ?: return null)
            }
            val (expression, name) = arithmetic.matchEntire(text)?.destructured ?: return null
            val currency = Currencies.find(name) ?: return null
            if (expression.trimEnd().last() in "+-−*/×÷^x") return null // unfinished sum
            return (worked(expression) ?: return null) to currency
        }

        /** The calculator decides what the sum means. Its answer has ten digits, which would drop cents from a large amount. */
        private fun worked(expression: String): Double? {
            val shown = Calculator.evaluate(expression)?.copy?.toDoubleOrNull() ?: return null
            val exact = runCatching { CalcTokenizer.read(expression)?.let(CalcParser::scalar) }.getOrNull() ?: return shown
            return if (abs(exact - shown) <= abs(shown) * 1e-8) exact else shown
        }

        /** The amount with its cents and in plain digits, so the question can be asked again as it is shown. */
        private fun written(amount: Double): String {
            val digits = BigDecimal(amount.toString()).let { if (abs(amount) < 1e15) it.round(MathContext(15)) else it }.stripTrailingZeros().toPlainString()
            return if (digits.length <= 40) digits else Calculator.format(amount)
        }

        /** Two decimals, or four significant digits below 1, where cents alone would make 1 INR 0.01 USD. Coins keep all eight of theirs. Plain digits up to forty, so it pastes as a number. */
        fun format(value: Double, currency: Currency, grouped: Boolean): String {
            val magnitude = abs(value)
            val number = if (magnitude >= 1e40) Calculator.format(value) else if (magnitude == 0.0 || magnitude >= if (currency.isCoin) 1e-5 else 1.0) {
                val pattern = (if (grouped) "#,##0.00" else "0.00") + if (currency.isCoin) "######" else ""
                DecimalFormat(pattern, DecimalFormatSymbols(Locale.US)).apply { roundingMode = RoundingMode.HALF_EVEN }.format(value)
            } else BigDecimal(value).round(MathContext(4)).stripTrailingZeros().let { it.setScale(maxOf(it.scale(), 2)) }.let { if (magnitude < 1e-12) it.toString() else it.toPlainString() }
            return "$number ${currency.code}"
        }
    }
}
