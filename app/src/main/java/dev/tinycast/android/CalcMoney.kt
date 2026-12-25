package dev.tinycast.android

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.time.LocalDate
import java.util.Locale
import kotlin.math.abs

/** The rate tables an answer used, the oldest [date] of its rates, and the first two currencies that have no rate between them yet. */
internal data class CalcRates(val feeds: Set<RateFeed>, val date: LocalDate?, val missing: Pair<String, String>?)

/**
 * Currencies as units of the calculator, for one query. It notes which currencies were converted, because only those need rates:
 * `$10 + $5` answers without any.
 */
internal class CalcMoney(private val quotes: Map<RateFeed, Map<String, Quote>> = emptyMap(), val region: Currency? = null) {
    private val units = mutableMapOf<String, CalcUnit>()
    /** The pairs converted so far. A reading that led nowhere puts back what was here before it. */
    var converted: Set<Pair<Currency, Currency>> = emptySet()

    fun unit(currency: Currency): CalcUnit = units.getOrPut(currency.code) {
        // Without a rate the query is still read the same way, so any number no answer depends on will do.
        val perDollar = quote(currency)?.perDollar ?: if (currency.code == "USD") 1.0 else 1.017 + currency.priceCode.hashCode().mod(9973) / 1e4
        CalcPrice(currency, perDollar * (currency.perBitcoin ?: 1.0), this).unit
    }
    private fun quote(currency: Currency) = quotes[currency.feed]?.get(currency.priceCode)
    private fun unpriced(currency: Currency) = currency.code != "USD" && quote(currency) == null
    /** Whether the rates are there and leave out [currency]. */
    fun lacks(currency: Currency) = unpriced(currency) && currency.feed in quotes

    /** Null when no rate was needed. */
    fun rates(): CalcRates? {
        if (converted.isEmpty()) return null
        val used = converted.flatMap { it.toList() }.filter { it.code != "USD" }
        return CalcRates(used.map { it.feed }.toSet(), used.mapNotNull { quote(it)?.date }.minOrNull(),
            converted.firstOrNull { (from, to) -> unpriced(from) || unpriced(to) }?.let { (from, to) -> from.code to to.code })
    }

    companion object {
        /** Signs several currencies are written with, and the names of those currencies. */
        private val sharedSigns = listOf("$" to "Dollar", "$" to "Peso", "£" to "Pound", "¥" to "Yuan")
        /** `$100 cad` is an amount in Canadian dollars, not US dollars to convert. The Philippine peso has its own sign. */
        fun sharesSign(tokens: CalcTokens, currency: Currency) = currency.code != "PHP" && sharedSigns.any { (sign, noun) -> noun in currency.name && tokens.any { it.name == sign } }

        /**
         * Codes and names that are far more often looked for as something else: `php 8`, `top 10`, `5 try`, `crc 32`.
         * They are money beside another currency, after `to` or `in`, and in a query that begins with `=`.
         */
        private val everyday = ("all amd avalanche bam bnb bob bolivar bolivars bsd btn cad colon colons cop cordoba cordobas crc cup cve dash dot dram drams eos etc eth gel gold imp " +
            "kina lak leone leones loti mad mark marks mdl mop mur neo pen php polygon pula rand real reals ripple ron rub sdg shiba silver sol sos stellar tala tether top tron try won")
            .split(' ').toSet()
        /** Whether [token] is a currency only when something else in the query says so. A name counts after its amount, and before it only a code does: `euro 2024`. */
        fun isWord(token: CalcToken, next: CalcToken?): Boolean {
            val name = token.name ?: return false
            val currency = token.price?.currency ?: return false
            return currency.shown(name) != Written.SIGN && (name in everyday || (next is CalcToken.Number && (currency.shown(name) == Written.NAME || currency.isCoin)))
        }
        private enum class Written { SIGN, CODE, NAME }
        private fun Currency.shown(name: String) = if (!name[0].isLetter()) Written.SIGN else if (name.equals(code, ignoreCase = true)) Written.CODE else Written.NAME

        /** The amount with its cents and in plain digits, so the question can be asked again as it is shown. */
        fun written(amount: Double): String {
            val digits = BigDecimal(amount.toString()).let { if (abs(amount) < 1e15) it.round(MathContext(15)) else it }.stripTrailingZeros().toPlainString()
            return if (digits.length <= 40) digits else CalcFormat.copy(amount)
        }

        /** Two decimals, or four significant digits below 1, where cents alone would make 1 INR 0.01 USD. Coins keep all eight of theirs. Plain digits up to forty, so it pastes as a number. */
        fun format(value: Double, currency: Currency, grouped: Boolean): String {
            val magnitude = abs(value)
            val number = if (magnitude >= 1e40) CalcFormat.copy(value) else if (magnitude == 0.0 || magnitude >= if (currency.isCoin) 1e-5 else 1.0) {
                val pattern = (if (grouped) "#,##0.00" else "0.00") + if (currency.isCoin) "######" else ""
                DecimalFormat(pattern, DecimalFormatSymbols(Locale.US)).apply { roundingMode = RoundingMode.HALF_EVEN }.format(value + 0.0) // Turns -0 into 0.
            } else BigDecimal(value).round(MathContext(4)).stripTrailingZeros().let { it.setScale(maxOf(it.scale(), 2)) }.let { if (magnitude < 1e-12) it.toString().lowercase(Locale.ROOT) else it.toPlainString() }
            return "$number ${currency.code}"
        }
    }
}

/** What a unit with a currency in it is worth: `USD`, `USD/hr`. */
internal class CalcPrice(val currency: Currency, private val perDollar: Double, private val money: CalcMoney) {
    /** One of the currency by itself. */
    val unit = CalcUnit(currency.code, currency.name, UnitKind.CURRENCY, 1 / perDollar, price = this)

    fun meet(other: CalcPrice) { if (currency.priceCode != other.currency.priceCode) money.converted += currency to other.currency }
    fun convert(amount: Double, to: CalcPrice): Double =
        if (currency.priceCode == to.currency.priceCode) amount / (currency.perBitcoin ?: 1.0) * (to.currency.perBitcoin ?: 1.0) else amount / perDollar * to.perDollar
}
