package dev.tinycast.android

import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.*

/**
 * A color typed as CSS text, held as sRGB so every notation derives from one source.
 * Ported from Tinycast's ColorValue.swift, ColorSpaces.swift and ColorFormat.swift (AGPL-3.0).
 */
internal data class ColorValue(val red: Double, val green: Double, val blue: Double, val alpha: Double = 1.0) {
    /** Notations carry 8 bits of alpha, so anything that rounds to opaque is opaque. */
    val hasAlpha get() = byte(alpha) < 255
    val argb get() = (byte(alpha) shl 24) or (byte(red) shl 16) or (byte(green) shl 8) or byte(blue)
    val hex get() = (listOf(red, green, blue) + if (hasAlpha) listOf(alpha) else emptyList()).joinToString("", "#") { "%02X".format(java.util.Locale.US, byte(it)) }

    /** Hex first: it is what the card shows and Enter copies. */
    val formats: List<String> get() {
        val (hue, saturation, lightness) = hsl()
        val (l, c, h) = oklch()
        val hsl = "hsl(${number(hue, 1)}deg, ${number(saturation * 100, 1)}%, ${number(lightness * 100, 1)}%"
        return listOfNotNull(hex, hex.take(7).takeIf { hasAlpha }, "rgba(${byte(red)}, ${byte(green)}, ${byte(blue)}, ${number(alpha, 3)})",
            "$hsl)", "$hsl, ${number(alpha, 3)})".takeIf { hasAlpha },
            "oklch(${number(l * 100, 1)}% ${number(c, 3)} ${number(h, 1)}deg${if (hasAlpha) " / ${number(alpha, 3)}" else ""})")
    }

    private fun hsl(): Triple<Double, Double, Double> {
        val high = maxOf(red, green, blue); val chroma = high - minOf(red, green, blue)
        val lightness = high - chroma / 2
        // Rounding can leave a trace of chroma on white, where the divisor is zero.
        val span = 1 - abs(2 * lightness - 1)
        if (chroma <= 0 || span <= 0) return Triple(0.0, 0.0, lightness)
        val hue = 60 * when (high) { red -> (green - blue) / chroma; green -> (blue - red) / chroma + 2; else -> (red - green) / chroma + 4 }
        return Triple((hue + 360) % 360, min(chroma / span, 1.0), lightness)
    }

    private fun oklch(): Triple<Double, Double, Double> {
        fun linear(v: Double) = if (v <= .04045) v / 12.92 else ((v + .055) / 1.055).pow(2.4)
        val r = linear(red); val g = linear(green); val b = linear(blue)
        val long = cbrt(.4122215 * r + .5363325 * g + .0514460 * b)
        val medium = cbrt(.2119035 * r + .6806995 * g + .1073970 * b)
        val short = cbrt(.0883025 * r + .2817188 * g + .6299787 * b)
        val x = 1.9779985 * long - 2.4285922 * medium + .4505937 * short
        val y = .0259040 * long + .7827718 * medium - .8086758 * short
        // A gray has no hue; atan2 over two rounding errors would still name one.
        val hue = if (abs(x) <= 1e-6 && abs(y) <= 1e-6) 0.0 else (Math.toDegrees(atan2(y, x)) + 360) % 360
        return Triple(.2104543 * long + .7936178 * medium - .0040720 * short, hypot(x, y), hue)
    }

    companion object {
        private val hexText = Regex("#(?:[0-9a-f]{3,4}|[0-9a-f]{6}|[0-9a-f]{8})")
        /** Without `#` only six digits mixing letters and numbers count: `645075` may be a code and `facade` is a word. */
        private val bareHex = Regex("(?=.*[0-9])(?=.*[a-f])[0-9a-f]{6}")
        private val function = Regex("(rgba?|hsla?|oklch)\\(([^()]*)\\)")
        private val decimal = Regex("-?(?:\\d+\\.?\\d*|\\.\\d+)")

        fun parse(input: String): ColorValue? {
            if (input.length > 256) return null
            val text = input.trim().lowercase(java.util.Locale.ROOT)
            if (text.length > 64) return null
            if (hexText.matches(text) || bareHex.matches(text)) return hex(text.removePrefix("#"))
            val (name, body) = function.matchEntire(text)?.destructured ?: return null
            val parts = arguments(body) ?: return null
            val alpha = if (parts.size == 4) channel(parts[3], 1.0) ?: return null else 1.0
            return when (name) {
                "rgb", "rgba" -> srgb(channel(parts[0], 255.0) ?: return null, channel(parts[1], 255.0) ?: return null, channel(parts[2], 255.0) ?: return null, alpha)
                "oklch" -> oklch(channel(parts[0], 1.0) ?: return null, (channel(parts[1], 1.0) ?: return null).coerceAtLeast(0.0) * if (parts[1].endsWith('%')) .4 else 1.0, angle(parts[2]) ?: return null, alpha)
                else -> hsl(angle(parts[0]) ?: return null, percent(parts[1]) ?: return null, percent(parts[2]) ?: return null, alpha)
            }
        }

        private fun hex(digits: String): ColorValue {
            val full = if (digits.length <= 4) digits.map { "$it$it" }.joinToString("") else digits
            val c = full.chunked(2).map { it.toInt(16) / 255.0 }
            return ColorValue(c[0], c[1], c[2], c.getOrElse(3) { 1.0 })
        }
        /** Commas, or spaces with alpha behind a slash; never a mix. */
        private fun arguments(body: String): List<String>? {
            if (',' in body) return body.split(',').map(String::trim).takeIf { it.size in 3..4 }
            val sides = body.split('/').map { side -> side.split(Regex("\\s+")).filter(String::isNotEmpty) }
            return sides.flatten().takeIf { sides[0].size == 3 && (sides.size == 1 || (sides.size == 2 && sides[1].size == 1)) }
        }
        private fun plain(text: String) = text.takeIf(decimal::matches)?.toDoubleOrNull()?.takeIf(Double::isFinite)
        private fun percent(text: String) = if (text.endsWith('%')) plain(text.dropLast(1))?.div(100) else null
        private fun channel(text: String, scale: Double) = if (text.endsWith('%')) percent(text) else plain(text)?.div(scale)
        private fun angle(text: String) = plain(text.removeSuffix("deg"))?.let { ((it % 360) + 360) % 360 }

        private fun srgb(red: Double, green: Double, blue: Double, alpha: Double) =
            ColorValue(red.coerceIn(0.0, 1.0), green.coerceIn(0.0, 1.0), blue.coerceIn(0.0, 1.0), alpha.coerceIn(0.0, 1.0))
        private fun hsl(hue: Double, saturation: Double, lightness: Double, alpha: Double): ColorValue {
            val s = saturation.coerceIn(0.0, 1.0); val l = lightness.coerceIn(0.0, 1.0)
            fun component(n: Int): Double { val k = (n + hue / 30) % 12; return l - s * min(l, 1 - l) * minOf(k - 3, 9 - k, 1.0).coerceAtLeast(-1.0) }
            return srgb(component(0), component(8), component(4), alpha)
        }
        private fun oklch(lightness: Double, chroma: Double, hue: Double, alpha: Double): ColorValue? {
            // CSS: no light is black and full light is white, whatever the chroma.
            if (lightness <= 0 || lightness >= 1) return lightness.coerceIn(0.0, 1.0).let { srgb(it, it, it, alpha) }
            val a = chroma * cos(Math.toRadians(hue)); val b = chroma * sin(Math.toRadians(hue))
            val long = (lightness + .3963377774 * a + .2158037573 * b).pow(3)
            val medium = (lightness - .1055613458 * a - .0638541728 * b).pow(3)
            val short = (lightness - .0894841775 * a - 1.2914855480 * b).pow(3)
            fun gamma(v: Double) = if (v <= .0031308) v * 12.92 else 1.055 * v.pow(1 / 2.4) - .055
            val channels = listOf(4.0767416621 * long - 3.3077115913 * medium + .2309699292 * short,
                -1.2684380046 * long + 2.6097574011 * medium - .3413193965 * short,
                -.0041960863 * long - .7034186147 * medium + 1.7076147010 * short).map(::gamma)
            return if (channels.all(Double::isFinite)) srgb(channels[0], channels[1], channels[2], alpha) else null
        }
        private fun byte(value: Double) = (value * 255).roundToInt()
        private fun number(value: Double, places: Int) = BigDecimal(value).setScale(places, RoundingMode.HALF_UP).stripTrailingZeros()
            .let { if (it.signum() == 0) "0" else it.toPlainString() }
    }
}
