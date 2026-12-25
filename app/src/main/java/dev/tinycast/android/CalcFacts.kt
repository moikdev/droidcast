package dev.tinycast.android

import java.util.Locale
import kotlin.math.log2
import kotlin.math.pow

// Answers from a fact rather than a sum. Ported from Tinycast's CalcScience, CalcSubstance, CalcPitch and CalcText (AGPL-3.0).

/** Physical constants, by themselves or inside a calculation, and molar masses. */
internal object CalcScience {
    private val constants = """
        speed of light=299792458 m/s
        light speed=299792458 m/s
        speed of sound=343 m/s
        standard gravity=9.80665 m/s2
        gravity=9.80665 m/s2
        gravitational constant=6.6743e-11 m³/(kg·s²)
        planck constant=6.62607015e-34 J*s
        planck's constant=6.62607015e-34 J*s
        boltzmann constant=1.380649e-23 J/K
        avogadro constant=6.02214076e23 /mol
        avogadro number=6.02214076e23
        avogadro's number=6.02214076e23
        gas constant=8.314462618 J/(mol·K)
        elementary charge=1.602176634e-19 coulomb
        electron mass=9.1093837015e-31 kg
        proton mass=1.67262192369e-27 kg
        neutron mass=1.67492749804e-27 kg
        earth mass=5.9722e24 kg
        mass of earth=5.9722e24 kg
        earth radius=6371 km
        radius of earth=6371 km
        solar mass=1.98847e30 kg
        mass of the sun=1.98847e30 kg
        absolute zero=-273.15 °C
    """.trimIndent().lines().associate { it.substringBefore('=') to it.substringAfter('=') }
    private val named = Regex("(?<!\\p{L})(?:" + constants.keys.joinToString("|") + ")(?!\\p{L})", RegexOption.IGNORE_CASE)

    /** [solve] answers the query again with the constant written as a number. */
    fun evaluate(query: String, solve: (String) -> CalcAnswer?): CalcAnswer? {
        val found = named.find(query) ?: return null
        val literal = constants.getValue(found.value.lowercase(Locale.ROOT))
        val name = found.value.lowercase(Locale.ROOT).replaceFirstChar(Char::uppercase)
        val rest = query.removeRange(found.range).trim()
        if (rest.equals("the", ignoreCase = true) && name == "Gravity") return null
        if (rest.isNotEmpty() && !rest.equals("the", ignoreCase = true)) return solve(query.replaceRange(found.range, "($literal)"))?.copy(source = name, expression = null)
        val number = literal.substringBefore(' ').toDouble()
        val unit = literal.substring(literal.substringBefore(' ').length)
        return CalcAnswer(CalcFormat.display(number) + unit, name, "Value", CalcFormat.copy(number) + unit)
    }

    private val molar = Regex("(?:molar mass(?: of)?|molecular (?:weight|mass) of) (?<lead>.+)|(?<tail>.+) molar mass", RegexOption.IGNORE_CASE)
    private val weights = ("H 1.008 He 4.0026 Li 6.94 Be 9.0122 B 10.81 C 12.011 N 14.007 O 15.999 F 18.998 Ne 20.18 Na 22.99 Mg 24.305 Al 26.982 Si 28.085 P 30.974 S 32.06 " +
        "Cl 35.45 Ar 39.95 K 39.098 Ca 40.078 Sc 44.956 Ti 47.867 V 50.942 Cr 51.996 Mn 54.938 Fe 55.845 Co 58.933 Ni 58.693 Cu 63.546 Zn 65.38 Ga 69.723 Ge 72.63 As 74.922 " +
        "Se 78.971 Br 79.904 Kr 83.798 Rb 85.468 Sr 87.62 Y 88.906 Zr 91.224 Nb 92.906 Mo 95.95 Tc 98 Ru 101.07 Rh 102.91 Pd 106.42 Ag 107.87 Cd 112.41 In 114.82 Sn 118.71 " +
        "Sb 121.76 Te 127.6 I 126.9 Xe 131.29 Cs 132.91 Ba 137.33 La 138.91 Ce 140.12 Pr 140.91 Nd 144.24 Pm 145 Sm 150.36 Eu 151.96 Gd 157.25 Tb 158.93 Dy 162.5 Ho 164.93 " +
        "Er 167.26 Tm 168.93 Yb 173.05 Lu 174.97 Hf 178.49 Ta 180.95 W 183.84 Re 186.21 Os 190.23 Ir 192.22 Pt 195.08 Au 196.97 Hg 200.59 Tl 204.38 Pb 207.2 Bi 208.98 Po 209 " +
        "At 210 Rn 222 Fr 223 Ra 226 Ac 227 Th 232.04 Pa 231.04 U 238.03 Np 237 Pu 244 Am 243 Cm 247 Bk 247 Cf 251 Es 252 Fm 257 Md 258 No 259 Lr 266")
        .split(' ').chunked(2).associate { (symbol, weight) -> symbol to weight.toDouble() }

    fun molarMass(query: String): CalcAnswer? {
        val match = molar.matchEntire(query) ?: return null
        val formula = (match.groups[1] ?: match.groups[2])!!.value.trim()
        val grams = if (formula.length <= 64) mass(formula) else null
        return grams?.let { CalcAnswer.of(Math.rint(it * 1000) / 1000, "Molar mass", " g/mol") }?.copy(source = formula)
    }

    private fun mass(formula: String): Double? {
        // Without capitals a digit is needed, or `water` would read as W·At·Er.
        val written = if (formula.any(Char::isUpperCase)) formula else if (formula.any { it in '0'..'9' }) capitalized(formula) ?: return null else return null
        return written.split('·', '*', '•', '.').sumOf { part ->
            val count = part.takeWhile { it in '0'..'9' }
            val reader = Formula(part.drop(count.length))
            val mass = reader.group(0)
            if (mass == null || !reader.atEnd) return null
            mass * if (count.isEmpty()) 1.0 else count.toDouble()
        }
    }

    private class Formula(private val text: String) {
        private var at = 0
        val atEnd get() = at == text.length
        fun group(depth: Int): Double? {
            if (depth == 8) return null
            var total = 0.0
            while (!atEnd) {
                val c = text[at]
                val part = if (c == '(' || c == '[') {
                    at++
                    group(depth + 1)?.takeIf { text.getOrNull(at) == if (c == '(') ')' else ']' }?.also { at++ } ?: return null
                } else if (c.isUpperCase()) {
                    val symbol = text.substring(at, if (text.getOrNull(at + 1)?.isLowerCase() == true) at + 2 else at + 1)
                    at += symbol.length
                    weights[symbol] ?: return null
                } else if (depth > 0 && (c == ')' || c == ']')) break else return null
                val start = at
                while (!atEnd && text[at] in '0'..'9') at++
                total += part * if (at == start) 1 else text.substring(start, at).toIntOrNull()?.takeIf { it <= 1_000_000 } ?: return null
            }
            return total.takeIf { it > 0 }
        }
    }

    /** `h2so4` as H2SO4. Letters that spell two formulas, such as `co`, give null. */
    private fun capitalized(formula: String): String? {
        val runs = Regex("\\p{L}+").findAll(formula).toList().map { spelled(it.value) ?: return null }.iterator()
        return formula.replace(Regex("\\p{L}+")) { runs.next() }
    }
    private fun spelled(letters: String): String? {
        // Up to two readings of what is left from each letter on.
        val readings = MutableList(letters.length + 1) { listOf("") }
        for (start in letters.indices.reversed()) readings[start] = (1..minOf(2, letters.length - start)).flatMap { length ->
            val symbol = letters.substring(start, start + length).replaceFirstChar(Char::uppercase)
            if (symbol in weights) readings[start + length].map { symbol + it } else emptyList()
        }.take(2)
        return readings[0].singleOrNull()
    }
}

/** Cooking by weight and volume: `1 cup of flour in grams`, `density of honey`. */
internal object CalcSubstance {
    /** Grams in a US cup, from USDA FoodData Central's household measures. */
    private val cups = ("water 236.5882365,milk 244,buttermilk 245,heavy cream 238,cream 238,sour cream 230,yogurt 245,yoghurt 245,cream cheese 232,flour 125,all purpose flour 125," +
        "bread flour 137,whole wheat flour 120,sugar 200,granulated sugar 200,white sugar 200,brown sugar 220,powdered sugar 120,icing sugar 120,butter 227,honey 339,maple syrup 315," +
        "molasses 337,corn syrup 328,oil 218,vegetable oil 218,olive oil 216,coconut oil 218,shortening 205,lard 205,salt 292,baking soda 220.8,baking powder 220.8,cocoa 86," +
        "cocoa powder 86,cornstarch 128,oats 81,rolled oats 81,rice 185,white rice 185,brown rice 190,quinoa 170,lentils 192,peanut butter 258,chocolate chips 168,raisins 145,almonds 143," +
        "walnuts 117,shredded cheese 113,parmesan 100,mayonnaise 220,ketchup 240").split(',').associate { it.substringBeforeLast(' ') to it.substringAfterLast(' ').toDouble() }
    private const val CUP = .0002365882365
    private val words = cups.keys.flatMap { it.split(' ') }.toSet()

    /** The longest ingredient [tokens] end with, and how many words it has. */
    private fun ingredient(tokens: CalcTokens): Pair<String, Int>? = (3 downTo 1).firstNotNullOfOrNull { length ->
        tokens.takeLast(length).joinToString(" ") { it.name.orEmpty() }.takeIf { tokens.size >= length && it in cups }?.let { it to length }
    }
    private fun label(name: String) = name.replaceFirstChar(Char::uppercase)

    fun evaluate(tokens: CalcTokens): CalcAnswer? {
        if (tokens.none { it.name in words }) return null
        val asked = if (tokens.size > 2 && tokens[0].name == "density" && tokens[1].name == "of") tokens.drop(2) else if (tokens.last().name == "density") tokens.dropLast(1) else null
        if (asked != null) return ingredient(asked)?.takeIf { it.second == asked.size }?.let { (name, _) -> CalcAnswer("${CalcFormat.display(cups.getValue(name) / CUP / 1e6)} g/cm³", label(name), "Density") }
        if (tokens.size < 4 || !tokens[tokens.size - 2].isConnector) return null
        val target = CalcUnits.byName[tokens.last().name] ?: return null
        val (name, length) = ingredient(tokens.dropLast(2)) ?: return null
        val amount = CalcParser.value(tokens.dropLast(2 + length).let { if (it.lastOrNull().name == "of") it.dropLast(1) else it }) ?: return null
        val source = amount.unit ?: return null
        val kilograms = cups.getValue(name) / 1000 / CUP
        val output = if (source.kind == target.kind) CalcUnits.convert(amount.amount, source, target) ?: return null
            else if (source.kind == UnitKind.VOLUME && target.kind == UnitKind.WEIGHT) amount.amount * source.factor * kilograms / target.factor
            else if (source.kind == UnitKind.WEIGHT && target.kind == UnitKind.VOLUME) amount.amount * source.factor / kilograms / target.factor else return null
        return CalcAnswer.of(CalcValue(output, target))?.copy(source = label(name))
    }
}

/** Notes tuned to A4 at 440 Hz: `440 hz to pitch` is A4, `c4 to hz` 261.6 Hz. */
internal object CalcPitch {
    private val notes = listOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")
    private val note = Regex("([a-g])(b?)(-?\\d)")

    fun evaluate(tokens: CalcTokens): CalcAnswer? {
        if (tokens.size < 3 || !tokens[tokens.size - 2].isConnector) return null
        val source = tokens.dropLast(2)
        val target = tokens.last().name
        if (target == "pitch" || target == "note") {
            val value = CalcParser.value(source)?.takeIf { it.unit?.kind == UnitKind.FREQUENCY } ?: return null
            val midi = Math.rint(69 + 12 * log2(value.amount * value.unit!!.factor / 440))
            return if (midi in 0.0..127.0) CalcAnswer("${notes[midi.toInt() % 12]}${midi.toInt() / 12 - 1}", "Expression", "Pitch") else null
        }
        val unit = CalcUnits.byName[target]?.takeIf { it.kind == UnitKind.FREQUENCY } ?: return null
        val (letter, flat, octave) = note.matchEntire(source.singleOrNull().name ?: return null)?.destructured ?: return null
        val midi = (octave.toInt() + 1) * 12 + notes.indexOf(letter.uppercase()) - flat.length
        return if (midi in 0..127) CalcAnswer.of(CalcValue(440 * 2.0.pow((midi - 69) / 12.0) / unit.factor, unit)) else null
    }
}

/** Questions about quoted text: `length of "hello"`, `"hello" to uppercase`, `first 3 characters of "hello"`. */
internal object CalcText {
    private val quoted = Regex("^([^\"“”]*)[\"“”](.*)[\"“”]([^\"“”]*)$", RegexOption.DOT_MATCHES_ALL)
    private val part = Regex("(first|last) (\\d{1,4}) (characters?|chars?|letters|words?)")
    private val blanks = Regex("[\\s\\p{Z}]+")

    /** Asks with [query] about the text exactly as it stands in [typed]. */
    fun evaluate(query: String, typed: String): CalcAnswer? {
        val (before, _, after) = quoted.matchEntire(query)?.destructured ?: return null
        val text = quoted.matchEntire(typed)?.groupValues?.get(2) ?: return null
        var ask = before.trim().lowercase(Locale.ROOT).replace(blanks, " ").removeSuffix(" of").removeSuffix(" in")
        val tail = after.trim().lowercase(Locale.ROOT).replace(blanks, " ")
        if (tail.isNotEmpty()) {
            if (ask.isNotEmpty() || tail.substringBefore(' ') !in setOf("to", "in", "as")) return null
            ask = tail.substringAfter(' ', "")
        }
        val words = text.trim().split(blanks).filter(String::isNotEmpty)
        fun count(value: Int, label: String) = CalcAnswer.of(value.toDouble(), label)?.copy(source = "Text")
        val answer = when (ask) {
            "length", "len", "count", "character count", "characters", "chars", "letters", "count characters" -> return count(characters(text).size, "Characters")
            "word count", "words", "count words" -> return count(words.size, "Words")
            "uppercase", "upper case", "upper", "caps" -> text.uppercase(Locale.ROOT)
            "lowercase", "lower case", "lower" -> text.lowercase(Locale.ROOT)
            "capitalize", "capitalized", "title case" -> Regex("\\p{L}[\\p{L}\\p{M}'’]*").replace(text) { it.value.lowercase(Locale.ROOT).replaceFirstChar(Char::uppercase) }
            "reverse", "reversed" -> characters(text).asReversed().joinToString("")
            "trim", "trimmed" -> text.trim()
            else -> {
                val (end, count, unit) = part.matchEntire(ask)?.destructured ?: return null
                val pieces = if (unit.startsWith("word")) words else characters(text)
                (if (end == "first") pieces.take(count.toInt()) else pieces.takeLast(count.toInt())).joinToString(if (unit.startsWith("word")) " " else "")
            }
        }
        return if (answer.isEmpty()) null else CalcAnswer(answer, "Text", "Result")
    }

    /** As a reader counts them, so an emoji with a skin tone is one. */
    private fun characters(text: String): List<String> {
        val breaks = java.text.BreakIterator.getCharacterInstance(Locale.ROOT).apply { setText(text) }
        return generateSequence(breaks.first() to breaks.next()) { (_, end) -> end to breaks.next() }.takeWhile { it.second != java.text.BreakIterator.DONE }.map { text.substring(it.first, it.second) }.toList()
    }
}
