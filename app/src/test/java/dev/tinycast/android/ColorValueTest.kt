package dev.tinycast.android

import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test

/** Inputs and expected notations follow Tinycast's ClipboardTests+Colors.swift. */
class ColorValueTest {
    private fun assertColor(text: String, red: Double, green: Double, blue: Double, alpha: Double = 1.0) {
        val color = ColorValue.parse(text) ?: throw AssertionError("Not a color: $text")
        listOf(color.red to red, color.green to green, color.blue to blue, color.alpha to alpha).forEach { (actual, expected) ->
            assertTrue("$text: $color", abs(actual - expected) < 1.0 / 255)
        }
    }
    @Test fun readsEveryNotation() {
        assertColor("#FF5733", 1.0, 87 / 255.0, 51 / 255.0)
        assertColor("#645075", 100 / 255.0, 80 / 255.0, 117 / 255.0)
        assertColor("#0f0", 0.0, 1.0, 0.0)
        assertColor("#0f08", 0.0, 1.0, 0.0, 136 / 255.0)
        assertColor("rgb(255, 87, 51)", 1.0, 87 / 255.0, 51 / 255.0)
        assertColor("rgb(0 255 0 / 0.5)", 0.0, 1.0, 0.0, .5)
        assertColor("RGBA(100%,0%,0%,50%)", 1.0, 0.0, 0.0, .5)
        assertColor("hsl(120, 100%, 50%)", 0.0, 1.0, 0.0)
        assertColor("hsl(10.6deg 100% 60%)", 1.0, 87 / 255.0, 51 / 255.0)
        assertColor("hsl(-120, 100%, 50%)", 0.0, 0.0, 1.0)
        assertColor("oklch(62.7955% 0.257683 29.2338)", 1.0, 0.0, 0.0)
        assertColor("oklch(0.627955 64.42% 29.2338deg / 0.5)", 1.0, 0.0, 0.0, .5)
        assertColor("oklch(50% -0.1 20)", 99 / 255.0, 99 / 255.0, 99 / 255.0)
        assertColor("rgb(999, -5, 0)", 1.0, 0.0, 0.0)
        for (black in listOf("oklch(0% 0.4 30)", "oklch(-10% 0.3 30)")) assertColor(black, 0.0, 0.0, 0.0)
        for (white in listOf("oklch(100% 0.4 30)", "oklch(68 0.21 33.7)")) assertColor(white, 1.0, 1.0, 1.0)
        assertColor("rgb(255,\n87,\n51)", 1.0, 87 / 255.0, 51 / 255.0)
    }
    @Test fun writesEveryNotation() {
        assertEquals(listOf("#FF5733", "rgba(255, 87, 51, 1)", "hsl(10.6deg, 100%, 60%)", "oklch(68% 0.21 33.7deg)"), ColorValue.parse("ff5733")!!.formats)
        assertEquals(listOf("#FF573380", "#FF5733", "rgba(255, 87, 51, 0.5)", "hsl(10.6deg, 100%, 60%)", "hsl(10.6deg, 100%, 60%, 0.5)", "oklch(68% 0.21 33.7deg / 0.5)"),
            ColorValue.parse("rgba(255, 87, 51, 0.5)")!!.formats)
        assertEquals("oklch(89.8% 0 0deg)", ColorValue.parse("#ddd")!!.formats.last())
        assertFalse(ColorValue.parse("#000000FF")!!.hasAlpha)
        assertEquals(0x800000FF.toInt(), ColorValue.parse("#0000ff80")!!.argb)
    }
    @Test fun everyNotationExceptOklchReadsBackAsTheSameColor() {
        for (red in 0..255 step 17) for (green in 0..255 step 29) for (blue in 0..255 step 43) for (alpha in listOf(255, 128)) {
            val color = ColorValue(red / 255.0, green / 255.0, blue / 255.0, alpha / 255.0)
            color.formats.dropLast(1).forEach { text ->
                val back = ColorValue.parse(text) ?: throw AssertionError(text)
                assertTrue("$color $text", maxOf(abs(back.red - color.red), abs(back.green - color.green), abs(back.blue - color.blue)) < 1.0 / 255)
            }
        }
    }
    @Test fun wordsCodesAndMalformedColorsAreNotColors() {
        listOf("", "#", "red", "facade", "decade", "abcdef", "645075", "000000", "abc", "12345", "FF573380", "#12345", "#GGGGGG", "FF 733", "#FF5733 more",
            "rgb", "rgb()", "rgb(1, 2)", "rgb(1, 2, 3", "rgb(1,2,3,4,5)", "rgb(255,,87,51)", "rgb(255,87,51,)", "rgb(255, 87, 51 / 0.5)", "rgb(0 255 / 0.5)",
            "rgb(/0.5)", "rgb(0 255 0 0)", "rgb(0 255 0 / 0.5 / 1)", "rgb(nan, 0, 0)", "rgb(1e2, 0, 0)", "rgb(0x10, 0, 0)", "rgb(+255, 0, 0)", "rgb(1f, 0, 0)",
            "hsl(120, 100, 50)", "hsl(inf, 100%, 50%)", "cmyk(0, 1, 1, 0)", "#" + "f".repeat(96), " ".repeat(5000) + "#fff", "#\uff46\uff46\uff46"
        ).forEach { assertNull(it, ColorValue.parse(it)) }
    }
}
