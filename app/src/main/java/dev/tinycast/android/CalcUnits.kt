package dev.tinycast.android

import java.math.BigDecimal
import java.math.MathContext
import java.util.Locale

/** Unit names and sums the short conversion table lacks. Factors and names adapted from Tinycast's CalcUnitCatalog (AGPL-3.0-or-later, Copyright (C) 2026 Abue Ammar). */
internal object CalcUnits {
    private class Named(val symbol: String, val label: String, val dimension: String, val factor: BigDecimal, val origin: BigDecimal)
    private class Term(val amount: BigDecimal, val unit: Named, val leads: Boolean = true)

    /** symbol | label | factor | names. Symbols Droidcast already had keep their spelling, so an answer can be reused. */
    private val table = """
        length
        nm|Nanometers|1e-9|nanometer nanometers nanometre nanometres
        µm|Micrometers|1e-6|um μm micron microns micrometer micrometers micrometre micrometres
        mm|Millimeters|.001|millimeter millimeters millimetre millimetres
        cm|Centimeters|.01|centimeter centimeters centimetre centimetres
        m|Meters|1|meter meters metre metres
        km|Kilometers|1000|kilometer kilometers kilometre kilometres
        in|Inches|.0254|inch inches
        ft|Feet|.3048|foot feet
        yd|Yards|.9144|yard yards
        mi|Miles|1609.344|mile miles
        nmi|Nautical miles|1852|nauticalmile nauticalmiles
        ly|Light years|9460730472580800|lightyear lightyears
        mass
        mg|Milligrams|.001|milligram milligrams
        g|Grams|1|gram grams
        kg|Kilograms|1000|kilogram kilograms kilo kilos
        t|Tonnes|1e6|ton tons tonne tonnes
        oz|Ounces|28.349523125|ounce ounces
        lb|Pounds|453.59237|lbs pound pounds
        st|Stone|6350.29318|stone
        time
        ns|Nanoseconds|1e-9|nanosecond nanoseconds
        µs|Microseconds|1e-6|us μs microsecond microseconds
        ms|Milliseconds|.001|millisecond milliseconds
        s|Seconds|1|sec secs second seconds
        min|Minutes|60|mins minute minutes
        h|Hours|3600|hr hrs hour hours
        workday|Workdays of 8 hours|28800|workdays
        day|Days|86400|days
        week|Weeks|604800|wk weeks
        mo|Months|2629746|month months
        yr|Years|31556952|year years
        temperature
        c|Celsius|9|celsius centigrade
        f|Fahrenheit|5|fahrenheit
        k|Kelvin|9|kelvin
        data
        bit|Bits|.125|bits
        b|Bytes|1|byte bytes
        kb|Kilobytes|1e3|kilobyte kilobytes
        mb|Megabytes|1e6|megabyte megabytes
        gb|Gigabytes|1e9|gigabyte gigabytes
        tb|Terabytes|1e12|terabyte terabytes
        pb|Petabytes|1e15|petabyte petabytes
        kib|Kibibytes|1024|kibibyte kibibytes
        mib|Mebibytes|1048576|mebibyte mebibytes
        gib|Gibibytes|1073741824|gibibyte gibibytes
        tib|Tebibytes|1099511627776|tebibyte tebibytes
        data rate
        kbps|Kilobits per second|1e3|
        Mbps|Megabits per second|1e6|mbps Mb/s mb/s
        Gbps|Gigabits per second|1e9|gbps Gb/s gb/s
        MB/s|Megabytes per second|8e6|MBps
        GB/s|Gigabytes per second|8e9|GBps
        area
        mm²|Square millimeters|1e-6|mm2
        cm²|Square centimeters|1e-4|cm2
        m²|Square meters|1|m2 sqm
        km²|Square kilometers|1e6|km2
        in²|Square inches|.00064516|in2
        ft²|Square feet|.09290304|ft2 sqft
        yd²|Square yards|.83612736|yd2
        mi²|Square miles|2589988.110336|mi2
        acre|Acres|4046.8564224|acres
        ha|Hectares|1e4|hectare hectares
        volume
        mL|Milliliters|1e-6|ml milliliter milliliters millilitre millilitres
        cL|Centiliters|1e-5|cl
        dL|Deciliters|1e-4|dl
        L|Liters|.001|l liter liters litre litres
        cm³|Cubic centimeters|1e-6|cm3 cc
        m³|Cubic meters|1|m3
        in³|Cubic inches|.000016387064|in3
        ft³|Cubic feet|.028316846592|ft3
        tsp|US teaspoons|.00000492892159375|teaspoon teaspoons
        tbsp|US tablespoons|.00001478676478125|tablespoon tablespoons
        fl oz|US fluid ounces|.0000295735295625|floz
        cup|US cups|.0002365882365|cups
        pt|US pints|.000473176473|pint pints
        qt|US quarts|.000946352946|quart quarts
        gal|US gallons|.003785411784|gallon gallons
        speed
        m/s|Meters per second|1|mps
        km/h|Kilometers per hour|.2777777777777777777777777777777778|kmh kph
        mph|Miles per hour|.44704|mi/h
        ft/s|Feet per second|.3048|fps
        kn|Knots|.5144444444444444444444444444444444|knot knots
        angle
        deg|Degrees|1|° degree degrees
        rad|Radians|57.29577951308232087679815481410517|radian radians
        turn|Turns|360|turns
        pressure
        Pa|Pascals|1|pa pascal pascals
        kPa|Kilopascals|1000|kpa
        bar|Bar|1e5|bars
        psi|Pounds per square inch|6894.757293168|
        atm|Atmospheres|101325|atmosphere atmospheres
        mmHg|Millimeters of mercury|133.322387415|mmhg
        energy
        J|Joules|1|j joule joules
        kJ|Kilojoules|1000|kj kilojoule kilojoules
        cal|Calories|4.184|calorie calories
        kcal|Kilocalories|4184|kilocalorie kilocalories
        Wh|Watt hours|3600|wh
        kWh|Kilowatt hours|3.6e6|kwh
        BTU|British thermal units|1055.05585262|btu
        power
        W|Watts|1|w watt watts
        kW|Kilowatts|1000|kw kilowatt kilowatts
        hp|Horsepower|745.6998715822702|horsepower
    """.trimIndent()

    private val units: Map<String, Named> by lazy {
        buildMap {
            var dimension = ""
            for (line in table.lines()) {
                val fields = line.split('|')
                if (fields.size == 1) { dimension = line; continue }
                val origin = when (fields[0]) { "f" -> "32"; "k" -> "273.15"; else -> "0" }
                val unit = Named(fields[0], fields[1], dimension, BigDecimal(fields[2]), BigDecimal(origin))
                for (name in fields[3].split(' ') + fields[0]) if (name.isNotEmpty()) put(name, unit)
            }
        }
    }
    /** `MB/s` and `mbps` differ only by case, so the typed spelling is tried first. */
    private fun unit(name: String): Named? = units[name] ?: name.lowercase(Locale.ROOT).let { units[it] ?: units[it.removePrefix("°")] }

    private val spelled = listOf("square millimeters?|sq mm" to "mm2", "square centimeters?|sq cm" to "cm2", "square (?:meters?|metres?)|sq m" to "m2",
        "square (?:kilometers?|kilometres?)|sq km" to "km2", "square (?:inch|inches)|sq in" to "in2", "square (?:foot|feet)|sq ft" to "ft2",
        "square yards?|sq yd" to "yd2", "square miles?|sq mi" to "mi2", "cubic (?:meters?|metres?)" to "m3", "cubic (?:centimeters?|centimetres?)" to "cm3",
        "cubic (?:foot|feet)|cu ft" to "ft3", "cubic (?:inch|inches)|cu in" to "in3", "fluid ounces?|fl oz" to "floz", "nautical miles?" to "nmi", "light years?" to "ly",
        "miles per hour" to "mph", "(?:kilometers?|kilometres?) per hour|km/hr" to "kmh", "(?:meters?|metres?) per second" to "mps",
        "(?:business|working|work) days?" to "workdays").map { (words, name) -> Regex("\\b(?:$words)\\b", RegexOption.IGNORE_CASE) to name }
    private const val NAME = "[\\p{L}°][\\p{L}°²³]*(?:/\\p{L}+)?(?:[23](?![\\d\\p{L}]))?"
    private const val NUMBER = "\\d{1,18}(?:\\.\\d{1,18})?|\\.\\d{1,18}"
    private val feetAndInches = Regex("(\\d+)['′] ?(\\d+(?:\\.\\d+)?)[\"″]")
    private val conversion = Regex("(.+) (?:to|in|into|as) ($NAME)", RegexOption.IGNORE_CASE)
    private val counted = Regex("(?:how many )?($NAME) (?:are )?in (an?|$NUMBER) ?($NAME)", RegexOption.IGNORE_CASE)
    private val term = Regex("\\s*([+-])?\\s*(?:($NUMBER) ?% ?(?:[*x×]|of) ?)?($NUMBER) ?($NAME)", RegexOption.IGNORE_CASE)
    private val percentage = Regex("\\s*([-+*x×/])\\s*($NUMBER) ?%", RegexOption.IGNORE_CASE)
    private val marked = Regex("^($NUMBER) ?% (off of|off|on) (.+)", RegexOption.IGNORE_CASE)

    fun evaluate(raw: String): CalcAnswer? {
        val text = spelled.fold(raw.replace(feetAndInches, "$1 ft $2 in")) { value, (words, name) -> value.replace(words, name) }
        counted.matchEntire(text)?.destructured?.let { (to, amount, from) ->
            val target = unit(to); val source = unit(from)
            if (target != null && source != null) return convert(listOf(Term(amount.toBigDecimalOrNull() ?: BigDecimal.ONE, source)), target)
        }
        val match = conversion.matchEntire(text)
        val terms = terms(match?.groupValues?.get(1) ?: text, converts = match != null) ?: return null
        if (match == null) {
            // A lone quantity such as `5 km` is a search. The last amount written after `+` or `-` names the answer's unit.
            return if (terms.size > 1 || '%' in text) convert(terms, terms.last { it.leads }.unit) else null
        }
        val name = match.groupValues[2]
        if (name.lowercase(Locale.ROOT) in setOf("timespan", "duration")) {
            if (terms[0].unit.dimension != "time" || terms.any { it.unit.symbol == "workday" }) return null
            val seconds = terms.sumOf { it.amount * it.unit.factor }
            if (seconds.abs() >= BigDecimal(1L shl 53)) return null
            return CalcAnswer(CalcDates.timespan(seconds.toDouble()), terms[0].unit.label, "Duration")
        }
        return convert(terms, unit(name) ?: return null)
    }

    /** `5 ft 3 in + 2 m - 10%`: amounts of one kind, or null. */
    private fun terms(raw: String, converts: Boolean): List<Term>? {
        val text = marked.replace(raw) { "${it.groupValues[3]} ${if (it.groupValues[2].equals("on", ignoreCase = true)) "+" else "-"} ${it.groupValues[1]}%" }
        // Beside another time unit, `m` is minutes rather than meters.
        val timed = term.findAll(text).any { unit(it.groupValues[4])?.dimension == "time" }
        val terms = mutableListOf<Term>()
        var negative = false
        var share = BigDecimal.ONE
        var last = ' '
        var at = 0
        while (at < text.length) {
            val percent = percentage.matchAt(text, at)
            if (percent != null) {
                val (operator, number) = percent.destructured
                val rate = BigDecimal(number).movePointLeft(2)
                // Added or subtracted, a percentage is of everything before it. Multiplied or divided, only of the amount beside it.
                val whole = operator in "+-"
                if (terms.isEmpty() || (!whole && last in "+-")) return null
                val factor = when (operator) { "+" -> BigDecimal.ONE + rate; "-" -> BigDecimal.ONE - rate; "/" -> BigDecimal.ONE.divide(rate, MathContext.DECIMAL128); else -> rate }
                for (i in (if (whole) 0 else terms.indexOfLast { it.leads })..terms.lastIndex) terms[i] = terms[i].run { Term(amount * factor, unit, leads) }
                last = operator[0]
                at = percent.range.last + 1
                continue
            }
            val next = term.matchAt(text, at) ?: return null
            val (sign, part, amount, name) = next.destructured
            // `5k` is five thousand to a reader; `5 k` and `300k to celsius` can be kelvin.
            if (!converts && name.equals("k", ignoreCase = true) && next.value.endsWith(amount + name)) return null
            val unit = unit(if (timed && name.equals("m", ignoreCase = true)) "min" else name) ?: return null
            val leads = sign.isNotEmpty() || terms.isEmpty()
            if (leads) { negative = sign == "-"; share = if (part.isEmpty()) BigDecimal.ONE else BigDecimal(part).movePointLeft(2) }
            // `5 ft 3 in` is one amount, written largest unit first. In `3 in 5 cm` the `in` is a word.
            else if (last != ' ' || part.isNotEmpty() || unit.factor >= terms.last().unit.factor || terms.last().unit.symbol == "in") return null
            terms += Term((BigDecimal(amount) * share).let { if (negative) it.negate() else it }, unit, leads)
            last = ' '
            at = next.range.last + 1
        }
        val dimension = terms.firstOrNull()?.unit?.dimension
        return terms.takeIf { dimension != null && terms.all { it.unit.dimension == dimension } && (terms.size == 1 || dimension != "temperature") }
    }

    private fun convert(terms: List<Term>, target: Named): CalcAnswer? {
        if (terms[0].unit.dimension != target.dimension) return null
        // A workday is eight hours of work, so it measures hours. A calendar week does not hold 21 of them.
        val units = terms.map { it.unit } + target
        if (units.any { it.symbol == "workday" } && units.any { it.dimension == "time" && it.factor >= BigDecimal(86400) }) return null
        val base = terms.sumOf { (it.amount - it.unit.origin) * it.unit.factor } + target.origin * target.factor
        val value = base.divide(target.factor, MathContext.DECIMAL128).toDouble()
        return CalcAnswer("${Calculator.format(value)} ${target.symbol}", terms[0].unit.label, target.label)
    }
}
