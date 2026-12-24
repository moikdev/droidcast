package dev.tinycast.android

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import dev.tinycast.android.extensions.*
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class AppearanceTest {
    @After fun restore() { Appearance.mode = AppearanceMode.DARK; Appearance.systemDark = true }

    private fun contrast(ink: Color, fill: Color): Double {
        val (dark, light) = listOf(ink.compositeOver(fill).luminance(), fill.luminance()).sorted()
        return (light + .05) / (dark + .05)
    }
    private fun requireContrast(name: String, ink: Color, fill: Color, least: Double) {
        assertEquals("$name must sit on an opaque fill", 1f, fill.alpha, 0f)
        val measured = contrast(ink, fill)
        assertTrue("$name is ${"%.2f".format(measured)}:1, needs $least:1", measured >= least)
    }
    /** Every opaque surface text is drawn on, alone and under a chip or the selected row. */
    private fun fills(colors: PaletteColors): Map<String, Color> {
        val bases = colors.panel.mapIndexed { index, color -> "panel $index" to color } + listOf("surface" to colors.surface,
            "settings" to colors.settingsBackground, "sidebar" to colors.settingsSidebar,
            "card" to colors.ink.copy(alpha = .025f).compositeOver(colors.settingsBackground))
        return bases.flatMap { (name, base) -> listOf(name to base, "$name + chip" to colors.control.compositeOver(base),
            "$name + selection" to colors.selection.compositeOver(base)) }.toMap()
    }

    @Test fun lightTextMeetsAaOnEverySurface() {
        val colors = LightColors
        for ((name, fill) in fills(colors)) {
            requireContrast("ink on $name", colors.ink, fill, 4.5)
            requireContrast("secondary on $name", colors.secondary, fill, 4.5)
            requireContrast("tertiary on $name", colors.tertiary, fill, 4.5)
            requireContrast("accent on $name", colors.accent, fill, 4.5)
        }
        // A keyword chip on the selected launcher row.
        for ((index, panel) in colors.panel.withIndex()) requireContrast("secondary on selected chip $index", colors.secondary,
            colors.control.compositeOver(colors.selection.compositeOver(panel)), 4.5)
        requireContrast("primary button label", colors.background, colors.ink, 4.5)
        requireContrast("delete button label", colors.background, colors.destructive, 4.5)
        Appearance.mode = AppearanceMode.LIGHT
        for (fill in listOf(colors.surface, colors.settingsBackground)) requireContrast("error", PaletteTheme.materialColors().error, fill, 4.5)
    }

    @Test fun lightControlEdgesAndIconsMeetAa() {
        val colors = LightColors
        for ((name, fill) in fills(colors).filterKeys { '+' !in it }) {
            requireContrast("outline on $name", colors.outline, fill, 3.0)
            requireContrast("field outline on $name", colors.fieldOutline, fill, 3.0)
        }
        requireContrast("delete button", colors.destructive, colors.surface, 3.0)
        Appearance.mode = AppearanceMode.LIGHT
        val tile = colors.ink.copy(alpha = .06f).compositeOver(colors.ink.copy(alpha = .08f).compositeOver(colors.settingsBackground))
        for (kind in Kind.entries) requireContrast("$kind icon", kindTint(kind), tile, 3.0)
    }

    @Test fun lightRaycastColorsStayReadableAsTextAndTags() {
        Appearance.mode = AppearanceMode.LIGHT
        for (name in listOf("blue", "green", "red", "yellow", "orange", "purple", "magenta", "secondary-text")) {
            val tint = metadataTint("raycast-$name")
            requireContrast(name, tint, LightColors.surface, 4.5)
            if (name != "secondary-text") requireContrast("$name tag", tint, tint.copy(alpha = .15f).compositeOver(LightColors.surface), 4.5)
        }
    }

    @Test fun darkKeepsTheShippedColors() {
        assertEquals(PaletteTheme.ink, DarkColors.ink)
        fun white(alpha: Float) = Color.White.copy(alpha = alpha)
        val shipped = listOf(Color(0xFF111111) to PaletteTheme.background, Color(0xFF202020) to PaletteTheme.surface,
            Color.White to PaletteTheme.ink, white(.60f) to PaletteTheme.secondary, white(.40f) to PaletteTheme.tertiary,
            white(.10f) to PaletteTheme.selection, white(.05f) to PaletteTheme.hover, white(.10f) to PaletteTheme.control,
            white(.20f) to PaletteTheme.border, white(.10f) to PaletteTheme.separator, white(.20f) to PaletteTheme.outline,
            white(.12f) to PaletteTheme.fieldOutline, Color(0xFF7EA9FF) to PaletteTheme.accent, Color(0xFFEBABAA) to PaletteTheme.destructive,
            Color(0xFF18181B) to PaletteTheme.settingsBackground, Color(0xFF222225) to PaletteTheme.settingsSidebar,
            Color(0xff3b82f6) to metadataTint("raycast-blue"), Color(0xFF88ADDB) to kindTint(Kind.APP))
        shipped.forEachIndexed { index, (before, now) -> assertEquals("token $index", before.toArgb(), now.toArgb()) }
        assertEquals(listOf(0xFF292929, 0xFF141414, 0xFF242424).map { Color(it) }, PaletteTheme.panel)
    }

    @Test fun modeResolvesAgainstTheSystemAndUnknownValuesStayDark() {
        for (value in listOf(null, "", "Light", "sepia", 1, true)) assertEquals(AppearanceMode.DARK, AppearanceMode.of(value))
        for (mode in AppearanceMode.entries) assertEquals(mode, AppearanceMode.of(mode.id))
        for (systemDark in listOf(true, false)) {
            Appearance.systemDark = systemDark
            Appearance.mode = AppearanceMode.SYSTEM; assertEquals(systemDark, Appearance.dark)
            Appearance.mode = AppearanceMode.LIGHT; assertFalse(Appearance.dark); assertEquals(LightColors.surface, PaletteTheme.surface)
            Appearance.mode = AppearanceMode.DARK; assertTrue(Appearance.dark); assertEquals(DarkColors.surface, PaletteTheme.surface)
        }
    }

    @Test fun extensionVariantsFollowTheAppearanceAndFallBackToTheOnlySide() {
        val icon = JSONObject("""{"source":{"light":"day.png","dark":"night.png"},"tintColor":{"light":"#111111","dark":"#eeeeee"}}""")
        val color = JSONObject("""{"color":{"light":"#111111","dark":"#eeeeee"}}""")
        assertEquals(GridVisual.Image("night.png"), gridVisual(icon)); assertEquals(GridVisual.Swatch("#eeeeee"), gridVisual(color))
        assertEquals("#eeeeee", metadataIconSignature(icon).tint)
        Appearance.mode = AppearanceMode.LIGHT
        assertEquals(GridVisual.Image("day.png"), gridVisual(icon)); assertEquals(GridVisual.Swatch("#111111"), gridVisual(color))
        assertEquals("#111111", metadataIconSignature(icon).tint)
        assertEquals("night.png", themedVariant(JSONObject("""{"light":null,"dark":"night.png"}""")))
        assertNull(themedVariant(JSONObject()))
        assertEquals(GridVisual.Unsupported(), gridVisual(JSONObject("""{"source":{}}""")))
        assertEquals(GridVisual.Swatch(""), gridVisual(JSONObject("""{"color":{}}""")))
    }
}
