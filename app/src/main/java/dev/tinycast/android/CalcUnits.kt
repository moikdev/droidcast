package dev.tinycast.android

import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt

// Units, their dimensions and conversions. Ported from Tinycast's CalcUnits, UnitCategory, CalcDimension, CalcUnitExpression, CalcMixedUnits and
// CalcPixelDensity (AGPL-3.0).

/** Powers of length, mass, time, data, electric current, pixels, amount of substance, temperature and money. */
internal data class CalcDimension(private val powers: List<Double>) {
    fun times(other: CalcDimension, scale: Double = 1.0) = CalcDimension(powers.zip(other.powers) { a, b -> a + b * scale })
    // Adding zero turns -0.0, which is not equal to 0.0 here, back into 0.0.
    fun raised(power: Double) = CalcDimension(powers.map { it * power + 0.0 })
    val time get() = powers[2]
    val temperature get() = powers[7]
    val money get() = powers[8]
    companion object {
        fun of(vararg powers: Double) = CalcDimension(List(9) { powers.getOrElse(it) { 0.0 } })
        val NONE = of()
    }
}

internal enum class UnitKind(vararg powers: Double) {
    LENGTH(1.0), WEIGHT(0.0, 1.0), TEMPERATURE, TIME(0.0, 0.0, 1.0), AREA(2.0), VOLUME(3.0), DIGITAL_STORAGE(0.0, 0.0, 0.0, 1.0), ANGLE,
    SPEED(1.0, 0.0, -1.0), PRESSURE(-1.0, 1.0, -2.0), DATA_RATE(0.0, 0.0, -1.0, 1.0), ACCELERATION(1.0, 0.0, -2.0), FORCE(1.0, 1.0, -2.0),
    ENERGY(2.0, 1.0, -2.0), POWER(2.0, 1.0, -3.0), FREQUENCY(0.0, 0.0, -1.0), ELECTRIC_CURRENT(0.0, 0.0, 0.0, 0.0, 1.0),
    VOLTAGE(2.0, 1.0, -3.0, 0.0, -1.0), RESISTANCE(2.0, 1.0, -3.0, 0.0, -2.0), ELECTRIC_CHARGE(0.0, 0.0, 1.0, 0.0, 1.0), VOLUME_FLOW(3.0, 0.0, -1.0),
    CAPACITANCE(-2.0, -1.0, 4.0, 0.0, 2.0), INDUCTANCE(2.0, 1.0, -2.0, 0.0, -2.0), CONDUCTANCE(-2.0, -1.0, 3.0, 0.0, 2.0),
    MAGNETIC_FLUX(2.0, 1.0, -2.0, 0.0, -1.0), MAGNETIC_FLUX_DENSITY(0.0, 1.0, -2.0, 0.0, -1.0), TORQUE(2.0, 1.0, -2.0),
    SUBSTANCE(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0), FUEL_ECONOMY(-2.0), FUEL_CONSUMPTION(2.0), PIXELS(0.0, 0.0, 0.0, 0.0, 0.0, 1.0),
    PIXEL_AREA(0.0, 0.0, 0.0, 0.0, 0.0, 2.0), PIXEL_DENSITY(-1.0, 0.0, 0.0, 0.0, 0.0, 1.0), CURRENCY(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0), COMPOUND;
    val dimension = if (powers.isEmpty()) null else CalcDimension.of(*powers)
}

/** One [factor] base units, after adding [offset], which only temperatures have. [price] is the currency in it. */
internal class CalcUnit(val symbol: String, val name: String, val kind: UnitKind, val factor: Double, val offset: Double = 0.0, val dimension: CalcDimension? = kind.dimension, val price: CalcPrice? = null) {
    /** A workday is eight hours of work, so it measures hours. A calendar week does not hold 21 of them. */
    val isWorkday get() = symbol == "workdays"
    fun fits(other: CalcUnit) = if (kind != UnitKind.COMPOUND && kind == other.kind) true else dimension != null && dimension == other.dimension
}

internal object CalcUnits {
    val byName: Map<String, CalcUnit> by lazy {
        buildMap {
            var kind = UnitKind.LENGTH
            for (line in CALC_UNIT_TABLE.trim().lines()) {
                val fields = line.split('|')
                if (fields.size == 1) { kind = UnitKind.valueOf(line); continue }
                val unit = CalcUnit(fields[0], fields[1], kind, fields[2].toDouble(), fields.getOrNull(4)?.toDouble() ?: 0.0)
                for (name in fields[3].split(',')) put(name, unit)
            }
            for ((prefix, label, factor) in listOf(Triple("p", "Pico", 1e-12), Triple("n", "Nano", 1e-9), Triple("µ", "Micro", 1e-6), Triple("m", "Milli", 1e-3),
                Triple("c", "Centi", 1e-2), Triple("d", "Deci", 1e-1), Triple("k", "Kilo", 1e3), Triple("M", "Mega", 1e6), Triple("G", "Giga", 1e9),
                Triple("T", "Tera", 1e12), Triple("P", "Peta", 1e15))) {
                for (key in listOf("m", "g", "s", "hz", "n", "j", "w", "pa")) {
                    val base = getValue(key)
                    val noun = (label + base.name).lowercase(Locale.ROOT)
                    val unit = CalcUnit(prefix + base.symbol, noun.replaceFirstChar(Char::uppercase), base.kind, base.factor * factor)
                    for (name in listOf(unit.symbol, noun, noun.removeSuffix("s")) + if (prefix == "µ") listOf("u" + base.symbol, "μ" + base.symbol) else emptyList()) putIfAbsent(name, unit)
                }
            }
            for ((prefix, label, factor) in listOf(Triple("", "", 1.0), Triple("k", "Kilo", 1e3), Triple("M", "Mega", 1e6), Triple("G", "Giga", 1e9), Triple("T", "Tera", 1e12),
                Triple("Ki", "Kibi", 1024.0), Triple("Mi", "Mebi", 1048576.0), Triple("Gi", "Gibi", 1073741824.0), Triple("Ti", "Tebi", 1099511627776.0))) {
                put("${prefix}B/s", CalcUnit("${prefix}B/s", "${label}bytes per second".replaceFirstChar(Char::uppercase), UnitKind.DATA_RATE, factor))
                if (prefix.isEmpty()) continue
                put("${prefix}bit", CalcUnit("${prefix}bit", "${label}bits", UnitKind.DIGITAL_STORAGE, factor / 8))
                // `Mb` are megabits, as in `Mb/s`. `kb` is far more often kilobytes.
                put(prefix.replaceFirstChar(Char::uppercase) + "b", getValue("${prefix}bit"))
                if (prefix.length == 1) put("${prefix.uppercase()}B/S", getValue("${prefix}B/s"))
                put("${prefix}bit/s", CalcUnit("${prefix}bit/s", "${label}bits per second", UnitKind.DATA_RATE, factor / 8))
            }
            put("KB/s", getValue("kB/s"))
        }
    }

    /** `MW` and `mw` differ only by case, so the typed spelling is tried first. */
    fun named(name: String): CalcUnit? = byName[name] ?: byName[name.lowercase(Locale.ROOT)]

    /** The unit an answer is given in when none was asked for. */
    val base: Map<CalcDimension?, CalcUnit> by lazy {
        "m kg s m2 m3 b m/s pa bps m/s2 n j w hz a v ohm as m3/s px px2 ppi farad henry siemens wb tesla mol".split(' ').map(byName::getValue).associateBy { it.kind.dimension }
    }

    /** Null when the answer is too large, or so small that it would read as zero. */
    fun convert(amount: Double, from: CalcUnit, to: CalcUnit): Double? {
        meet(from, to)
        if (from.kind == UnitKind.CURRENCY && to.kind == UnitKind.CURRENCY) return from.price!!.convert(amount, to.price!!).takeIf { it.isFinite() && (it != 0.0 || amount == 0.0) }
        if ((from.isWorkday && !to.isWorkday && to.factor >= 86400) || (to.isWorkday && !from.isWorkday && from.factor >= 86400)) return null
        // `-459.67 f to k` is zero, without the last binary digits of 255.37.
        if (from.offset != to.offset) return (amount * from.factor + from.offset - to.offset).let { if (abs(it) < 1e-12) 0.0 else it / to.factor }.takeIf(Double::isFinite)
        val direct = amount * from.factor / to.factor
        if (direct.isFinite() && (direct != 0.0 || amount == 0.0)) return direct
        return (amount * (from.factor / to.factor)).takeIf { it.isFinite() && it != 0.0 }
    }

    /** Two amounts of money together need their rate. */
    fun meet(a: CalcUnit, b: CalcUnit) { if (a.price != null && b.price != null) a.price.meet(b.price) }

    /** `60 mph * 2 h` is miles and `100 W * 10 h` watt hours, rather than meters and joules. */
    fun product(a: CalcUnit, b: CalcUnit): CalcUnit? {
        val (rate, time) = if (a.kind == UnitKind.TIME) b to a else a to b
        if (time.kind != UnitKind.TIME) return null
        val symbol = CalcTokenizer.superscripts(rate.symbol)
        val counted = when (symbol) { "mph" -> "mi"; "kn" -> "nmi"; else -> symbol.substringBefore('/') }
        if (counted != symbol) named(counted)?.takeIf { it.dimension != null && it.dimension == rate.dimension?.times(UnitKind.TIME.dimension!!) }?.let { return it }
        return if (time.factor < 60) null else when (rate.kind) {
            UnitKind.POWER -> byName[if (rate.factor >= 1000) "kwh" else "wh"]
            UnitKind.ELECTRIC_CURRENT -> byName[if (rate.factor <= .001) "mah" else "ah"]
            else -> null
        }
    }

    /** `30 mpg to l/100km` and `10 km/h to min/km` turn the amount over. Area shares fuel's dimension, so fuel goes by name. */
    fun turnsOver(from: CalcUnit, to: CalcUnit, fuelRatio: Boolean = false): Boolean {
        val a = from.dimension ?: return false
        val b = to.dimension ?: return false
        if (to.kind.isFuel && (from.kind.isFuel || fuelRatio)) return a.times(b) == CalcDimension.NONE
        return (a == UnitKind.SPEED.dimension || b == UnitKind.SPEED.dimension) && a.times(b) == CalcDimension.NONE
    }
    private val UnitKind.isFuel get() = this == UnitKind.FUEL_ECONOMY || this == UnitKind.FUEL_CONSUMPTION
    fun turnedOver(amount: Double, from: CalcUnit, to: CalcUnit): Double? = (1 / (amount * from.factor) / to.factor).takeIf(Double::isFinite)

    /** A nautical mile is an arcminute of latitude: `4° in nmi`. */
    fun alongLatitude(amount: Double, from: CalcUnit, to: CalcUnit): Double? {
        val metersPerRadian = 1852 * 10800 / PI
        return if (from.kind == UnitKind.ANGLE && to.symbol == "nmi") amount * from.factor * metersPerRadian / to.factor
        else if (from.symbol == "nmi" && to.kind == UnitKind.ANGLE) amount * from.factor / metersPerRadian / to.factor else null
    }

    /** What `= 5 ft` converts to. */
    fun companion(unit: CalcUnit): CalcUnit? = companions[unit.symbol]?.let(byName::get)
    private val companions by lazy {
        ("mm=in|cm=in|m=ft|km=mi|dm=cm|in=cm|ft=m|yd=m|mi=km|mg=g|g=oz|kg=lb|oz=g|lb=kg|°C=f|°F=c|K=c|ms=s|s=ms|min=s|hr=min|day=hr|week=day|mo=day|" +
        "yr=day|workdays=hr|mm²=in2|cm²=in2|m²=ft2|km²=mi2|in²=cm2|ft²=m2|yd²=m2|mi²=km2|acre=m2|ha=acre|dm²=cm2|mL=floz|L=gal|cup=ml|tbsp=ml|tsp=ml|" +
        "gal=l|qt=l|pt=ml|fl oz=ml|cL=ml|dL=ml|mm³=ml|cm³=ml|dm³=l|m³=l|in³=ml|ft³=l|yd³=l|L/s=l/min|L/min=l/h|L/h=l/min|m³/s=l/s|m³/h=l/min|" +
        "gal/min=l/min|mpg=km/l|km/L=mpg|bit=b|B=bit|kB=kib|MB=mib|GB=gib|TB=tib|PB=tb|KiB=kb|MiB=mb|GiB=gb|TiB=tb|deg=rad|rad=deg|grad=deg|turn=deg|" +
        "arcmin=deg|arcsec=deg|km/h=mph|mph=kmh|m/s=kmh|kn=kmh|ft/s=mph|bar=psi|psi=bar|atm=psi|mbar=psi|kPa=psi|hPa=psi|mmHg=psi|Torr=psi|Mbps=kbps|" +
        "Gbps=mbps|Kbps=bps|bps=kbps|Tbps=gbps|Bps=bps|kBps=kbps|MBps=mbps|GBps=gbps|TBps=tbps|Wh=kwh|mWh=wh|kWh=wh|MWh=kwh|W=kw|mW=w|kW=w|MW=kw|A=ma|" +
        "mA=a|µA=ma|MA=a|V=mv|mV=v|kV=v|MV=kv|Ω=kohm|mΩ=ohm|kΩ=ohm|MΩ=kohm|As=ah|Ah=mah|mAh=ah|MAh=ah|px=rem|rem=px|em=px|ppi=px/cm|px/cm=ppi|" +
        "px/mm=ppi|px/m=ppi")
            .split('|').associate { it.substringBefore('=') to it.substringAfter('=') }
    }
}

/** Units written as a sum: `kg·m/s²`. */
internal object CalcUnitExpression {
    fun parse(tokens: CalcTokens): CalcUnit? = prefix(tokens, 0)?.takeIf { it.second == tokens.size }?.first
    /** The unit starting at [from], and where it ends. */
    fun prefix(tokens: CalcTokens, from: Int): Pair<CalcUnit, Int>? = Reader(tokens, from).run { product()?.let { it to at } }
    fun factor(tokens: CalcTokens, from: Int): Pair<CalcUnit, Int>? = Reader(tokens, from).run { factor()?.let { it to at } }

    fun combine(a: CalcUnit, b: CalcUnit, dividing: Boolean): CalcUnit? {
        if (a.price != null && b.price != null) return null
        val dimension = dimension(a, b, dividing) ?: return null
        val right = if (dividing && b.symbol.any { it in "/·" }) "(${b.symbol})" else b.symbol
        return compound(a.symbol + (if (dividing) "/" else "·") + right, if (dividing) a.factor / b.factor else a.factor * b.factor, dimension, a.price ?: b.price)
    }

    /** Null when the two do not combine. A temperature has no dimension of its own, because degrees do not add up, but kelvins do in `J/K`. */
    fun dimension(a: CalcUnit, b: CalcUnit, dividing: Boolean): CalcDimension? {
        fun CalcUnit.beside(other: CalcUnit) = dimension ?: kelvin.takeIf { symbol == "K" && other.dimension != null && (other.dimension.temperature != 0.0 || other.kind == if (dividing) UnitKind.ENERGY else UnitKind.SUBSTANCE) }
        return (a.dimension ?: if (dividing) return null else a.beside(b) ?: return null).times(b.beside(a) ?: return null, if (dividing) -1.0 else 1.0).takeIf { abs(it.money) <= 1 }
    }
    private val kelvin = CalcDimension.of(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0)

    fun power(unit: CalcUnit, exponent: Double): CalcUnit? {
        val symbol = if (unit.symbol.any { it in "/·" }) "(${unit.symbol})" else unit.symbol
        val suffix = when (exponent) { 2.0 -> "²"; 3.0 -> "³"; else -> "^" + CalcFormat.copy(exponent) }
        CalcUnits.byName[CalcTokenizer.superscripts(symbol + suffix)]?.let { return it }
        return compound(symbol + suffix, unit.factor.pow(exponent), (unit.dimension ?: return null).raised(exponent).takeIf { abs(it.money) <= 1 } ?: return null, unit.price)
    }

    private fun compound(symbol: String, factor: Double, dimension: CalcDimension, price: CalcPrice?) =
        if (factor.isFinite() && factor > 0) CalcUnit(symbol, "Compound units", UnitKind.COMPOUND, factor, dimension = dimension, price = price) else null

    /** [unit] with its currency exchanged for [to]: `USD/gal` as `GBP/gal`. */
    fun priced(unit: CalcUnit, to: CalcPrice): CalcUnit? = if (unit.kind == UnitKind.CURRENCY) to.unit else
        compound(unit.symbol.replaceFirst(unit.price!!.unit.symbol, to.unit.symbol), unit.factor / unit.price.unit.factor * to.unit.factor, unit.dimension!!, to)

    private class Reader(private val tokens: CalcTokens, var at: Int) {
        private val op get() = (tokens.getOrNull(at) as? CalcToken.Sign)?.op

        fun product(): CalcUnit? {
            var left = factor() ?: return null
            while (op == CalcOp.MULTIPLY || op == CalcOp.DIVIDE) {
                val before = at
                val dividing = op == CalcOp.DIVIDE
                at++
                left = factor()?.let { combine(left, it, dividing) } ?: run { at = before; return left }
            }
            return left
        }

        fun factor(): CalcUnit? {
            val unit = if (op == CalcOp.OPEN) { at++; product()?.takeIf { op == CalcOp.CLOSE } } else if (CalcMath.isCall(tokens, at)) null else tokens.getOrNull(at).unit
            at++
            if (unit == null || op != CalcOp.POWER) return unit
            at++
            val bracket = op == CalcOp.OPEN
            if (bracket) at++
            val sign = if (op == CalcOp.SUBTRACT) -1 else 1
            if (op == CalcOp.SUBTRACT || op == CalcOp.ADD) at++
            val exponent = tokens.getOrNull(at++).amount?.takeIf { it <= 16 } ?: return null
            if (bracket) { if (op != CalcOp.CLOSE) return null; at++ }
            return power(unit, exponent * sign)
        }
    }
}

/** An amount in two units of one kind: `1.75 m to feet and inches`. */
internal object CalcMixedUnits {
    /** The larger unit first, or null when [target] is not two such units. */
    fun pair(target: String): Pair<CalcUnit, CalcUnit>? {
        val names = target.split(' ').filter { it != "and" && it != "&" }
        if (names.size != 2) return null
        val (a, b) = names.map { CalcUnits.named(it) ?: return null }
        if (a.kind != b.kind || a.factor == b.factor || a.kind == UnitKind.TEMPERATURE) return null
        return if (a.factor > b.factor) a to b else b to a
    }

    fun format(amount: Double, from: CalcUnit, larger: CalcUnit, smaller: CalcUnit): String? {
        // 0.3048 / 0.0254 is 12.000000000000002 in a double.
        val ratio = (larger.factor / smaller.factor).let { if (abs(it - Math.rint(it)) < it * 1e-12) Math.rint(it) else it }
        var total = abs(amount) * from.factor / smaller.factor
        // Workdays have no days and weeks.
        if (!total.isFinite() || CalcUnits.convert(amount, from, larger) == null || CalcUnits.convert(1.0, larger, smaller) == null) return null
        // To the second, so that 90 minutes in days and hours are 1.5 hours and not 2.
        if (from.kind == UnitKind.TIME) total = minOf(1.0, smaller.factor).let { step -> (Math.rint(total * smaller.factor / step) * step / smaller.factor).takeIf { it > 0 } ?: total }
        var whole = kotlin.math.floor(total / ratio)
        var rest = total - whole * ratio
        if (whole > 0 && rest < ratio * 1e-10) rest = 0.0
        // Writing the rest with ten digits can round it up to a whole larger unit: 11.9999999999 in is a foot.
        if (CalcFormat.copy(rest).toDouble() >= ratio) { whole++; rest = 0.0 }
        val parts = listOfNotNull(if (whole > 0) "${CalcFormat.display(whole)} ${larger.symbol}" else null,
            if (rest > 0 || whole == 0.0) "${CalcFormat.display(rest)} ${smaller.symbol}" else null)
        return (if (amount < 0 && (whole > 0 || rest > 0)) "-" else "") + parts.joinToString(" ")
    }
}

/** Pixels against physical size: `3000 px to inches at 300 ppi`, `ppi of 27 inch display at 3840x2160`. */
internal object CalcPixelDensity {
    private val density = patterns("ppi of _ at _ * _", "density of _ at _ * _")
    private val screens = setOf("display", "screen", "monitor", "device")

    fun evaluate(tokens: CalcTokens): CalcAnswer? {
        val at = tokens.indexOfLast { it.name == "at" || it.name == "with" }
        return if (at < 1) null else converted(tokens, at) ?: ofScreen(tokens)
    }

    private fun converted(tokens: CalcTokens, at: Int): CalcAnswer? {
        val connector = at - 2
        if (connector < 1 || !tokens[connector].isConnector) return null
        val density = tokens.drop(at + 1)
        if (CalcParser.value(density)?.unit?.kind != UnitKind.PIXEL_DENSITY) return null
        val source = tokens.take(connector)
        val op = when (CalcParser.value(source)?.unit?.kind) { UnitKind.PIXELS -> CalcOp.DIVIDE; UnitKind.LENGTH -> CalcOp.MULTIPLY; else -> return null }
        return CalcQuantity.evaluate(combined(source, op, density) + tokens.subList(connector, at))
    }

    private fun ofScreen(tokens: CalcTokens): CalcAnswer? {
        val (size, across, down) = density.match(tokens) ?: return null
        val diagonal = CalcParser.value(if (size.last().name in screens) size.dropLast(1) else size) ?: return null
        val inch = CalcUnits.byName.getValue("in")
        val inches = if (diagonal.unit == null) diagonal.amount else if (diagonal.unit.kind == UnitKind.LENGTH) diagonal.amount * diagonal.unit.factor / inch.factor else return null
        val width = CalcParser.scalar(across) ?: return null
        val height = CalcParser.scalar(down) ?: return null
        return if (inches <= 0) null else CalcAnswer.of(CalcValue(sqrt(width * width + height * height) / inches, CalcUnits.byName.getValue("ppi")))
    }
}
