package dev.tinycast.android

import androidx.compose.ui.unit.*
import org.junit.Assert.*
import org.junit.Test

class InterfaceSizeTest {
    /** Like Android 14 at a large font: big text grows less than small text. */
    private object Curved : Density {
        override val density = 2f
        override val fontScale = 2f
        override fun TextUnit.toDp(): Dp = if (value > 20f) (value * 1.5f).dp else (value * 2f).dp
        override fun Dp.toSp(): TextUnit = if (value > 40f) (value / 1.5f).sp else (value / 2f).sp
    }

    @Test fun sizesMatchTinycastAndAnythingElseIsDefault() {
        assertEquals(listOf("standard" to 1f, "large" to 1.1f, "larger" to 1.2f), InterfaceSize.entries.map { it.id to it.scale })
        for (size in InterfaceSize.entries) assertSame(size, InterfaceSize.of(size.id))
        for (bad in listOf(null, "", "Large", "huge", 2, true)) assertSame(InterfaceSize.STANDARD, InterfaceSize.of(bad))
    }

    @Test fun scalingMultipliesTheSystemFontSizeAndKeepsItsCurve() {
        for (scale in listOf(1.1f, 1.2f)) with(ScaledDensity(Curved, scale)) {
            assertEquals("Layouts still see the system font size", 2f, fontScale, 0f)
            for (length in listOf(1f, 48f, 750f)) assertEquals(length * 2f * scale, length.dp.toPx(), .01f)
            for (size in listOf(11f, 20f, 30f)) {
                val system = with(Curved) { size.sp.toPx() }
                assertEquals("$size sp", system * scale, size.sp.toPx(), .01f)
                assertEquals("$size sp back from pixels", size, size.sp.toPx().toSp().value, .01f)
            }
        }
    }
}
