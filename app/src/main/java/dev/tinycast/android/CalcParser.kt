package dev.tinycast.android

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt

// Arithmetic on numbers and quantities. Ported from Tinycast's CalcExpressionParser, CalcMath, CalcValue and CalcQuantity (AGPL-3.0).

/** [fuelRatio] marks `24.5 l / 350 km`, which has the dimension of an area. */
internal data class CalcValue(val amount: Double, val unit: CalcUnit? = null, val isPercent: Boolean = false, val isTruth: Boolean = false, val fuelRatio: Boolean = false) {
    val plain get() = if (isPercent) amount / 100 else amount
    /** Neither a unit, a percentage nor a truth. */
    val isNumber get() = unit == null && !isPercent && !isTruth
}

internal object CalcMath {
    private val single: Map<String, (Double) -> Double> = mapOf(
        "sqrt" to ::sqrt, "cbrt" to Math::cbrt, "exp" to Math::exp, "log" to Math::log10, "ln" to { kotlin.math.ln(it) }, "log2" to { kotlin.math.log2(it) },
        "sin" to ::sine, "cos" to ::cosine, "tan" to { sine(it) / cosine(it) }, "cot" to { cosine(it) / sine(it) }, "sec" to { 1 / cosine(it) }, "csc" to { 1 / sine(it) },
        "asin" to Math::asin, "acos" to Math::acos, "atan" to Math::atan, "arcsin" to Math::asin, "arccos" to Math::acos, "arctan" to Math::atan,
        "sinh" to Math::sinh, "cosh" to Math::cosh, "tanh" to Math::tanh, "asinh" to { kotlin.math.asinh(it) }, "acosh" to { kotlin.math.acosh(it) }, "atanh" to { kotlin.math.atanh(it) },
        "abs" to { abs(it) }, "floor" to { Math.floor(settled(it)) }, "ceil" to { Math.ceil(settled(it)) }, "round" to ::round, "trunc" to { kotlin.math.truncate(settled(it)) }, "sign" to { kotlin.math.sign(it) })
    val constants = mapOf("pi" to PI, "π" to PI, "e" to Math.E, "tau" to 2 * PI, "τ" to 2 * PI, "phi" to (1 + sqrt(5.0)) / 2, "half" to .5)
    /** Of an angle, these read its size rather than its number: `sin 30°`. */
    val ofAngles = setOf("sin", "cos", "tan", "cot", "sec", "csc")
    val keepUnit = setOf("abs", "floor", "ceil", "round", "trunc")
    /** Lists whose answer has the unit of the first value. */
    val measuring = setOf("hypot", "round", "min", "max", "sum", "avg", "mean", "average", "median", "stddev", "stdev")
    private val lists = measuring + setOf("log", "gcd", "lcm", "atan2", "pow", "root", "fmod", "count")
    fun takesList(name: String?) = name in lists
    fun function(name: String?) = single[name]
    fun isFunction(name: String?) = name in single || name in lists
    /** `sec(0)` and `min(3, 5)` are functions, `5 sec` and `5 min` units. */
    fun isCall(tokens: CalcTokens, at: Int) = isFunction(tokens.getOrNull(at).name) && tokens.getOrNull(at + 1) == sign(CalcOp.OPEN)
    /** Whether the numbers of a list may be written without spaces, as in `max(5,100)`. Nobody rounds to 234 places. */
    fun takesNumbers(name: String?) = name in lists && name != "round"

    /** Halves go away from zero. */
    fun round(value: Double): Double = settled(value).let { if (it == Math.rint(it)) it else if (it < 0) -Math.floor(-it + .5) else Math.floor(it + .5) }
    /** The whole or half number that [value] misses only by binary rounding: `1.005 * 100` is 100.49999999999999 in a double, and `0.29 * 100` 28.999999999999996. */
    fun settled(value: Double): Double = (Math.rint(value * 2) / 2).let { if (it.isFinite() && abs(value - it) <= 2 * Math.ulp(value)) it else value }

    /** π cannot be written exactly, so `sin(pi)` comes out as 1.2e-16 rather than 0, and `tan(90°)` as 1.6e16 rather than undefined. */
    private fun sine(angle: Double) = zeroed(Math.sin(angle), angle)
    private fun cosine(angle: Double) = zeroed(Math.cos(angle), angle)
    private fun zeroed(value: Double, angle: Double) = if (abs(value) < minOf(Math.ulp(angle), 1e-9)) 0.0 else value

    /** [a] + [b], where what is left of `0.1 + 0.2 - 0.3` is only binary rounding and counts as nothing. An amount [converted] from another unit was rounded more often. */
    fun sum(a: Double, b: Double, converted: Boolean = false): Double = (a + b).let {
        val size = maxOf(abs(a), abs(b))
        if (if (converted) abs(it) < 4e-15 * size else abs(it) < 1e-9 && abs(it) < 5e-16 * size) 0.0 else it
    }

    /** 170 is the last factorial a double can hold. */
    fun factorial(value: Double): Double? = if (value == Math.rint(value) && value in 0.0..170.0) (2..value.toInt()).fold(1.0) { product, next -> product * next } else null

    fun ofList(name: String, values: List<Double>): Double? {
        val mean by lazy { values.sumOf { it / values.size } }
        val first = values[0]
        val result = when (name) {
            "min" -> values.min()
            "max" -> values.max()
            "sum" -> values.sum()
            "avg", "mean", "average" -> mean
            "median" -> values.sorted().let { (it[(it.size - 1) / 2] + it[it.size / 2]) / 2 }
            "count" -> values.size.toDouble()
            // As in spreadsheets, a typed list is a sample rather than the whole population.
            "stddev", "stdev" -> if (values.size < 2) null else sqrt(values.sumOf { (it - mean) * (it - mean) } / (values.size - 1))
            "hypot" -> values.fold(0.0, Math::hypot)
            "gcd", "lcm" -> values.map { whole(it) ?: return null }.fold(if (name == "gcd") 0L else 1L) { all, next ->
                val divisor = divisor(all, abs(next))
                if (name == "gcd") divisor else if (divisor == 0L) 0L else try { Math.multiplyExact(all / divisor, abs(next)) } catch (_: ArithmeticException) { return null }
            }.toDouble().takeIf { it < CalcFormat.EXACT }
            else -> if (values.size == 1) single[name]?.invoke(first) else if (values.size != 2) null else ofTwo(name, first, values[1])
        }
        return result?.takeIf(Double::isFinite)
    }

    private fun ofTwo(name: String, a: Double, b: Double): Double? = when (name) {
        "round" -> if (b != Math.rint(b) || abs(b) > 308) null else (a * 10.0.pow(b)).let { if (it.isFinite()) round(it) / 10.0.pow(b) else a }
        "log" -> if (b <= 0) null else kotlin.math.ln(a) / kotlin.math.ln(b)
        "atan2" -> Math.atan2(a, b)
        "pow" -> a.pow(b)
        // An odd root keeps the sign.
        "root" -> if (b == 0.0) null else if (a < 0 && b == Math.rint(b) && b % 2 != 0.0) -(-a).pow(1 / b) else a.pow(1 / b)
        "fmod" -> a % b
        else -> null
    }

    tailrec fun divisor(a: Long, b: Long): Long = if (b == 0L) a else divisor(b, a % b)
    private fun whole(value: Double) = value.toLong().takeIf { it.toDouble() == value && abs(value) < CalcFormat.EXACT }

    fun bitwise(op: CalcOp, left: Double, right: Double = 0.0): Double? {
        val a = whole(left) ?: return null
        val b = whole(right) ?: return null
        val shifts = b in 0..63
        val result = when (op) {
            CalcOp.AND -> a and b
            CalcOp.OR -> a or b
            CalcOp.XOR -> a xor b
            CalcOp.NOT -> a.inv()
            CalcOp.SHIFT_LEFT -> (a shl b.toInt()).takeIf { shifts && it shr b.toInt() == a }
            CalcOp.SHIFT_RIGHT -> (a shr b.toInt()).takeIf { shifts }
            else -> null
        }
        return result?.toDouble()?.takeIf { abs(it) < CalcFormat.EXACT }
    }
}

internal class CalcParser(private val tokens: CalcTokens) {
    private var at = 0
    /** How deep the brackets and signs still being read are nested, so that no query can overflow the stack. */
    private var depth = 0
    var operations = 0; private set
    var units = 0; private set
    /** Set when amounts of different kinds are combined or converted. There is no answer, however else the query could be read. */
    var mismatch = false; private set
    /** Unset when a whole number may have lost its last digits, as doubles do from 2^53 on. */
    var exact = true; private set

    fun parse(): CalcValue? {
        val value = sum(0)?.takeIf { at == tokens.size && it.plain.isFinite() } ?: return null
        return cancelled(value).also { if (it !== value) operations++ }
    }

    /** `10 km / m` has units on both sides that cancel, and is the number 10,000 in a sum. */
    private fun cancelled(value: CalcValue): CalcValue =
        if (value.unit?.kind == UnitKind.COMPOUND && value.unit.dimension == CalcDimension.NONE) CalcValue(value.plain * value.unit.factor) else value

    private fun op(index: Int = at) = (tokens.getOrNull(index) as? CalcToken.Sign)?.op
    private fun name(index: Int = at) = tokens.getOrNull(index).name
    private fun fail(): CalcValue? { mismatch = true; return null }

    private class Binary(val op: CalcOp, val power: Int, val right: Int = power + 1, val written: Boolean = true)

    private fun sum(power: Int): CalcValue? {
        if (depth >= DEPTH) return null
        depth++
        try {
            var left = operand()?.takeIf { it.plain.isFinite() } ?: return null
            while (true) {
                val target = if (CONVERSION >= power) midConversion() else null
                if (target != null) {
                    at = target.second
                    operations++
                    left = converted(left, target.first) ?: return null
                    continue
                }
                val next = binary(left)?.takeIf { it.power >= power } ?: return left
                if (next.written) at++
                operations++
                val right = sum(next.right) ?: return null
                left = apply(next, cancelled(left), cancelled(right))?.takeIf { it.plain.isFinite() } ?: return null
                if (abs(left.plain) >= CalcFormat.EXACT) exact = false
            }
        } finally { depth-- }
    }

    /** `10 km to mi / 2`. A target that ends the query converts everything before it, and is left to [CalcQuantity]. */
    private fun midConversion(): Pair<CalcUnit, Int>? {
        if (!tokens.getOrNull(at).isConnector) return null
        return CalcUnitExpression.prefix(tokens, at + 1)?.takeIf { op(it.second)?.power != null }
    }

    private fun binary(left: CalcValue): Binary? {
        val op = op()
        if (op?.power != null) return Binary(op, op.power, if (op == CalcOp.POWER) op.power else op.power + 1)
        when (name()) {
            "mod" -> return Binary(CalcOp.PERCENT, 20)
            "power" -> return Binary(CalcOp.POWER, 30, 30)
            "xor" -> return Binary(CalcOp.XOR, 6)
            "of" -> return Binary(CalcOp.MULTIPLY, 20)
        }
        val begins = op == CalcOp.OPEN || name() in CalcMath.constants || CalcMath.isFunction(name()) || (name() in roots && name(at + 1) == "root")
        if (begins) return Binary(CalcOp.MULTIPLY, 20, written = false)
        // `5 ft 3 in`.
        return if (left.unit != null && (tokens.getOrNull(at) is CalcToken.Number || tokens.getOrNull(at) is CalcToken.Radix)) Binary(CalcOp.ADD, 40, written = false) else null
    }

    private fun apply(binary: Binary, left: CalcValue, right: CalcValue): CalcValue? {
        if (left.isTruth || right.isTruth) return null
        val op = binary.op
        return when (op) {
            CalcOp.ADD, CalcOp.SUBTRACT -> add(if (op == CalcOp.ADD) 1 else -1, left, right, binary.written)
            CalcOp.MULTIPLY -> if (left.unit != null && right.unit != null) combine(left, right, false) else CalcValue(left.plain * right.plain, left.unit ?: right.unit)
            CalcOp.DIVIDE -> divide(left, right)
            CalcOp.POWER -> if (right.unit == null) power(left, right.plain) else null
            else -> if (op.compares) {
                val other = comparable(right, left) ?: return null
                val order = CalcMath.sum(left.plain, -other, left.unit !== right.unit).compareTo(0.0)
                val holds = when (op) {
                    CalcOp.EQUAL -> order == 0; CalcOp.NOT_EQUAL -> order != 0; CalcOp.LESS -> order < 0
                    CalcOp.GREATER -> order > 0; CalcOp.LESS_EQUAL -> order <= 0; else -> order >= 0
                }
                CalcValue(if (holds) 1.0 else 0.0, isTruth = true)
            } else if (left.unit != null || right.unit != null) null
            else if (op == CalcOp.PERCENT) CalcValue(left.plain % right.plain) else CalcMath.bitwise(op, left.plain, right.plain)?.let { CalcValue(it) }
        }
    }

    private fun add(sign: Int, left: CalcValue, right: CalcValue, written: Boolean): CalcValue? {
        // A percentage is of everything before it: `450 + 20%` is 540.
        if (right.isPercent) return CalcValue(left.plain * (1 + sign * right.amount / 100), left.unit)
        val a = left.unit
        val b = right.unit
        if (a == null || b == null) return if (written) CalcValue(CalcMath.sum(left.plain, sign * right.plain), a ?: b) else null
        if (!a.fits(b) || (a.kind == UnitKind.TEMPERATURE && a.symbol != b.symbol)) return fail()
        // `5 ft 3 in` is one amount, written largest unit first and answered in it. A sum is answered in its last unit.
        if (written) return CalcUnits.convert(left.amount, a, b)?.let { CalcValue(CalcMath.sum(it, sign * right.amount, a !== b), b) }
        return if (b.factor >= a.factor || b.price != null) null else CalcUnits.convert(right.amount, b, a)?.let { CalcValue(left.amount + it, a) }
    }

    private fun divide(left: CalcValue, right: CalcValue): CalcValue? {
        if (right.plain == 0.0) return null
        val a = left.unit
        val b = right.unit ?: return CalcValue(left.plain / right.plain, a)
        if (a == null) {
            // `100/4 usd` is a quarter of the money, which CalcEngine tries next.
            if (b.kind == UnitKind.CURRENCY) return null
            val unit = CalcUnitExpression.power(b, -1.0) ?: return null
            return derived(left.plain / (right.plain * b.factor), CalcUnits.base[unit.dimension] ?: unit)
        }
        if (!a.fits(b)) return combine(left, right, true)?.copy(fuelRatio = setOf(a.kind, b.kind) == setOf(UnitKind.VOLUME, UnitKind.LENGTH))
        return if (a.kind == UnitKind.TEMPERATURE) fail() else if (CalcUnits.convert(1.0, b, a) == null) null else CalcValue(left.amount * a.factor / (right.amount * b.factor))
    }

    private fun combine(left: CalcValue, right: CalcValue, dividing: Boolean): CalcValue? {
        val a = left.unit!!
        val b = right.unit!!
        val dimension = CalcUnitExpression.dimension(a, b, dividing) ?: return fail()
        CalcUnits.meet(a, b)
        val x = left.plain * a.factor
        val y = right.plain * b.factor
        val amount = if (dividing) x / y else x * y
        if (dimension == CalcDimension.NONE) return CalcValue(amount)
        if (dimension == UnitKind.CURRENCY.dimension) return derived(amount, (a.price ?: b.price)!!.unit)
        return derived(amount, (if (dividing) null else CalcUnits.product(a, b)) ?: CalcUnits.base[dimension] ?: CalcUnitExpression.combine(a, b, dividing) ?: return fail())
    }

    private fun derived(amount: Double, unit: CalcUnit): CalcValue = CalcValue(amount / unit.factor, unit)

    private fun power(value: CalcValue, exponent: Double): CalcValue? {
        val unit = value.unit ?: return CalcValue(value.plain.pow(exponent))
        val dimension = unit.dimension?.raised(exponent)?.takeIf { it.money == 0.0 || it.money == 1.0 } ?: return null
        val amount = (value.amount * unit.factor).pow(exponent)
        return if (dimension == CalcDimension.NONE) CalcValue(amount) else (CalcUnits.base[dimension] ?: CalcUnitExpression.power(unit, exponent))?.let { derived(amount, it) }
    }

    /** An odd root keeps the sign: the cube root of -8 m³ is -2 m. */
    private fun root(value: CalcValue, degree: Double): CalcValue? =
        if (degree % 2 != 1.0 || value.plain >= 0) power(value, 1 / degree) else power(value.copy(amount = -value.amount), 1 / degree)?.let { it.copy(amount = -it.amount) }

    /** A number, bracket or function, with the unit, `%` and `!` written after it. */
    private fun operand(): CalcValue? {
        var value = prefix() ?: return null
        while (true) {
            val op = op()
            val unit = if (CalcMath.isCall(tokens, at)) null else tokens.getOrNull(at).unit
            when {
                unit != null -> {
                    if (!value.isNumber) return value
                    // The exponent belongs to the unit: `5 m^2` is five square meters, and `(5 m)^2` twenty-five.
                    val (read, end) = CalcUnitExpression.factor(tokens, at) ?: if (op(at + 1) == CalcOp.POWER) return null else unit to at + 1
                    value = value.copy(unit = read)
                    units++
                    at = end
                }
                (op == CalcOp.MULTIPLY || op == CalcOp.DIVIDE) && value.unit != null && name(at + 1) != null -> {
                    val (factor, end) = CalcUnitExpression.factor(tokens, at + 1) ?: return value
                    if (tokens.getOrNull(end) is CalcToken.Number) return value
                    value = value.copy(unit = CalcUnitExpression.combine(value.unit!!, factor, op == CalcOp.DIVIDE) ?: return value)
                    units++
                    at = end
                }
                op == CalcOp.PERCENT -> { if (!value.isNumber) return null; value = value.copy(isPercent = true); at++ }
                op == CalcOp.FACTORIAL -> { if (!value.isNumber) return null; value = CalcValue(CalcMath.factorial(value.amount) ?: return null); at++ }
                else -> return value
            }
        }
    }

    private fun prefix(): CalcValue? {
        when (val token = tokens.getOrNull(at)) {
            is CalcToken.Number -> { at++; exact = exact && !token.rounded; return CalcValue(token.value) }
            is CalcToken.Radix -> { at++; exact = exact && token.value <= CalcFormat.EXACT.toULong(); return CalcValue(token.value.toDouble()) }
            is CalcToken.Sign -> return when (token.op) {
                CalcOp.OPEN -> grouped()
                CalcOp.ADD -> { at++; sum(UNARY)?.takeIf { !it.isTruth } }
                CalcOp.SUBTRACT -> { at++; sum(UNARY)?.takeIf { !it.isTruth }?.let { it.copy(amount = -it.amount) } }
                CalcOp.NOT -> { at++; sum(UNARY)?.takeIf { it.unit == null && !it.isTruth }?.let { CalcMath.bitwise(CalcOp.NOT, it.plain) }?.let { CalcValue(it) } }
                else -> null
            }
            is CalcToken.Word -> return priced(token) ?: named(token.name)
            else -> return null
        }
    }

    /** `$20`, `usd 20` and `€-5`. */
    private fun priced(token: CalcToken.Word): CalcValue? {
        val negative = op(at + 1) == CalcOp.SUBTRACT && !token.name[0].isLetter()
        val number = tokens.getOrNull(at + if (negative) 2 else 1) as? CalcToken.Number
        if (token.money == null || number == null) return null
        at += if (negative) 3 else 2
        units++
        exact = exact && !number.rounded
        return CalcValue(if (negative) -number.value else number.value, token.money)
    }

    private fun named(name: String): CalcValue? {
        val degree = tokens.getOrNull(at + 1).amount
        if (name in roots && name(at + 1) == "root") {
            at += if (name(at + 2) == "of") 3 else 2
            operations++
            return argument()?.let { root(it, if (name == "square") 2.0 else 3.0) }
        }
        if (name == "root" && degree != null && name(at + 2) == "of") {
            at += 3
            operations++
            return if (degree < 2 || degree != Math.rint(degree)) null else argument()?.let { root(it, degree) }
        }
        CalcMath.constants[name]?.let { at++; return CalcValue(it) }
        if (CalcMath.takesList(name) && op(at + 1) == CalcOp.OPEN) return list(name)
        val function = CalcMath.function(name)
        if (function != null) {
            at++
            operations++
            val value = argument(name in CalcMath.ofAngles) ?: return null
            if (name == "log" && name() == "base") {
                at++
                val base = argument()?.takeIf { it.unit == null && value.unit == null } ?: return null
                return CalcMath.ofList("log", listOf(value.plain, base.plain))?.let { CalcValue(it) }
            }
            return when {
                value.unit == null -> CalcValue(function(value.plain))
                value.unit.kind == UnitKind.ANGLE && name in CalcMath.ofAngles -> CalcValue(function(value.amount * value.unit.factor))
                name == "sqrt" -> power(value, .5)
                name == "cbrt" -> root(value, 3.0)
                name in CalcMath.keepUnit -> CalcValue(function(value.amount), value.unit)
                else -> null
            }
        }
        // `100 / s`.
        if (op(at - 1) != CalcOp.DIVIDE) return null
        return CalcUnits.byName[name]?.let { at++; units++; CalcValue(1.0, it) }
    }

    /** Without brackets, a function takes the powers and constants written after it: `ln e^2` and `cos 2pi`, and of an [angle] also `sin pi/2`. */
    private fun argument(angle: Boolean = false): CalcValue? {
        if (depth >= DEPTH) return null
        depth++
        try {
            if (op() == CalcOp.OPEN) {
                // `sqrt(16) m` is four meters: what is written after the brackets is not in them. Only the angle of `sin(30) deg` is.
                val value = grouped()?.takeIf { !it.isTruth }?.let(::cancelled) ?: return null
                val unit = CalcUnits.byName[name()]?.takeIf { angle && value.isNumber && it.kind == UnitKind.ANGLE } ?: return value
                at++
                units++
                return value.copy(unit = unit)
            }
            var value = cancelled(sum(POWER)?.takeIf { !it.isTruth } ?: return null)
            while (name() in CalcMath.constants) {
                val constant = sum(POWER) ?: return null
                if (value.unit != null && constant.unit != null) return null
                value = CalcValue(value.plain * constant.plain, value.unit ?: constant.unit)
            }
            if (angle && op() == CalcOp.DIVIDE && name(at - 1) in circles) {
                at++
                value = CalcValue(value.plain / ((sum(POWER) ?: return null).takeIf { it.isNumber && it.amount != 0.0 } ?: return null).amount, value.unit)
            }
            return value
        } finally { depth-- }
    }

    private fun list(name: String): CalcValue? {
        at += 2
        val values = mutableListOf<CalcValue>()
        val numbers = mutableListOf<CalcToken.Number>()
        do {
            val end = end(CalcToken.Comma) ?: return null
            (tokens.subList(at, end).let { if (it.firstOrNull() == sign(CalcOp.SUBTRACT) || it.firstOrNull() == sign(CalcOp.ADD)) it.drop(1) else it }.singleOrNull() as? CalcToken.Number)?.let(numbers::add)
            values += scope(end)?.takeIf { !it.isTruth }?.let(::cancelled) ?: return null
            at = end + 1
        } while (tokens[at - 1] == CalcToken.Comma)
        // `average of 100,200 and 300` holds two numbers or three.
        if (numbers.any { it.listed } && numbers.any { !it.listed && it.value < 1000 }) return null
        operations++
        val measures = name in CalcMath.measuring
        val amounts = values.mapIndexed { index, value ->
            if (measures && !(name == "round" && index == 1)) comparable(value, values[0]) ?: return null
            else if (value.unit == null) value.plain else return null
        }
        return CalcMath.ofList(name, amounts)?.let { CalcValue(it, if (measures) values[0].unit else null) }
    }

    private fun grouped(): CalcValue? {
        at++
        val end = end(null) ?: return null
        return scope(end).also { at = end + 1 }
    }

    /** What is in brackets converts by itself: `(20 km to mi) * 30`. A lone unit there is one of it. */
    private fun scope(end: Int): CalcValue? {
        val inner = tokens.subList(at, end)
        val target = CalcQuantity.target(inner)
        val source = if (target == null) inner else inner.take(target.first)
        val lone = if (source.firstOrNull() is CalcToken.Word) CalcUnitExpression.parse(source) else null
        val value = if (lone != null) { units++; CalcValue(1.0, lone) } else {
            // The brackets around it end what a nested parser may read, but its depth and findings count here.
            val parser = CalcParser(source)
            parser.depth = depth + 1
            val read = if (parser.depth > DEPTH) null else parser.sum(0)?.takeIf { parser.at == source.size }
            operations += parser.operations
            units += parser.units
            mismatch = mismatch || parser.mismatch
            exact = exact && parser.exact
            read
        }
        if (value == null || target == null) return value
        operations++
        return converted(value, target.second ?: return null)
    }

    /** Where the bracket being read closes, or before that the first [stop]. */
    private fun end(stop: CalcToken?): Int? {
        var open = 0
        for (index in at until tokens.size) when (tokens[index]) {
            sign(CalcOp.OPEN) -> open++
            sign(CalcOp.CLOSE) -> if (open-- == 0) return index
            stop -> if (open == 0) return index
            else -> {}
        }
        return null
    }

    private fun comparable(value: CalcValue, reference: CalcValue): Double? {
        val to = reference.unit
        val from = value.unit
        if (to == null && from == null) return value.plain
        if (to == null || from == null || !to.fits(from)) { mismatch = true; return null }
        return CalcUnits.convert(value.plain, from, to)
    }

    fun converted(value: CalcValue, to: CalcUnit): CalcValue? {
        val from = value.unit ?: return null
        val amount = if (from.fits(to)) CalcUnits.convert(value.amount, from, to)
            else if (CalcUnits.turnsOver(from, to, value.fuelRatio)) CalcUnits.turnedOver(value.amount, from, to)
            else CalcUnits.alongLatitude(value.amount, from, to) ?: return fail()
        return amount?.let { CalcValue(it, to) }
    }

    companion object {
        /** `2 * 5 km in mi` converts the product, `5 ft 3 in in cm` the height. */
        private const val CONVERSION = 15
        private const val UNARY = 25
        private const val POWER = 30
        private val circles = setOf("pi", "π", "tau", "τ")
        private const val DEPTH = 64
        private val roots = setOf("square", "cube")

        fun value(tokens: CalcTokens): CalcValue? = CalcParser(tokens).parse()?.takeIf { !it.isTruth }
        fun scalar(tokens: CalcTokens): Double? = value(tokens)?.takeIf { it.unit == null }?.plain
    }
}

/** A whole query read as arithmetic, with the unit it is converted to: `5 ft 3 in to cm`. */
internal object CalcQuantity {
    private val onlySelf = listOf(UnitKind.TORQUE, UnitKind.FUEL_CONSUMPTION)

    /** Null when it is not arithmetic, and [CalcAnswer.MISMATCH] when it adds or converts amounts of different kinds. */
    fun evaluate(tokens: CalcTokens): CalcAnswer? {
        val (connector, unit, name) = target(tokens) ?: Triple(tokens.size, null, null)
        val parser = CalcParser(tokens.take(connector))
        // `mi to km` is one mile.
        val lone = if (name != null && connector == 1) tokens[0].unit?.let { CalcValue(1.0, it) } else null
        val value = lone ?: parser.parse()
        val source = if (parser.operations == 0 && parser.units <= 1) value?.unit?.name else null
        val answer = when {
            value == null -> null
            value.isTruth -> (value.amount != 0.0).toString().takeIf { name == null }?.let { CalcAnswer(it, "Expression", "Boolean") }
            name == null -> if (parser.operations == 0 && value.unit != null && parser.units < 2) null else CalcAnswer.of(value)
            // Joules and newton meters share a dimension, as acres and liters per kilometer do, but one is no name for the other.
            unit != null && source != null && value.unit != null && onlySelf.any { (value.unit.kind == it) != (unit.kind == it) } && UnitKind.FUEL_ECONOMY !in setOf(value.unit.kind, unit.kind) -> CalcAnswer.MISMATCH
            unit != null -> convert(value, unit, parser, source, tokens.count { it.price != null } == 2)
            value.unit == null -> null
            name == "timespan" || name == "duration" -> if (value.unit.kind != UnitKind.TIME || value.unit.isWorkday) null else CalcAnswer.parts(CalcFormat.timespan(value.amount * value.unit.factor), source ?: "Expression", "Timespan")
            else -> CalcMixedUnits.pair(name)?.let { (larger, smaller) ->
                if (value.unit.kind != larger.kind) null else CalcMixedUnits.format(value.amount, value.unit, larger, smaller)
                    ?.let { CalcAnswer.parts(it, source ?: "Expression", if (larger.kind == UnitKind.TIME) "Timespan" else "${larger.name} and ${smaller.name.replaceFirstChar(Char::lowercase)}") }
            }
        }
        return if (parser.mismatch) CalcAnswer.MISMATCH else answer
    }

    /** One amount of money is asked for in the same words however it was typed: `100 USD to EUR`. */
    fun convert(value: CalcValue, to: CalcUnit, parser: CalcParser = CalcParser(emptyList()), source: String? = value.unit!!.name, plain: Boolean = true): CalcAnswer? {
        val answer = parser.converted(value, to)?.let { CalcAnswer.of(it) } ?: return null
        val from = value.unit!!
        return answer.copy(source = source ?: answer.source, expression = if (!plain || from.kind != UnitKind.CURRENCY || to.kind != UnitKind.CURRENCY) null
            else "${CalcMoney.written(value.amount)} ${from.symbol} to ${to.symbol}")
    }

    /** The last `to` or `in` outside brackets that names a target: where it is, the unit, and what was typed when it is not one unit. */
    fun target(tokens: CalcTokens): Triple<Int, CalcUnit?, String>? {
        var open = 0
        for (index in tokens.indices.reversed()) {
            val token = tokens[index]
            if (token == sign(CalcOp.OPEN)) open--
            if (token == sign(CalcOp.CLOSE)) open++
            if (open != 0 || !token.isConnector || index == tokens.lastIndex) continue
            val rest = tokens.drop(index + 1)
            CalcUnitExpression.parse(rest)?.let { return Triple(index, it, "") }
            val name = if (rest.size <= 3 && rest.all { it is CalcToken.Word || it == sign(CalcOp.AND) }) rest.joinToString(" ") { it.name ?: "&" } else continue
            if (rest.size == 1 || CalcMixedUnits.pair(name) != null) return Triple(index, null, name)
        }
        return null
    }
}
