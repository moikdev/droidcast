package dev.tinycast.android

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

internal class PaletteColors(
    val background: Color, val surface: Color, val panel: List<Color>, val ink: Color, val secondary: Color, val tertiary: Color,
    val selection: Color, val hover: Color, val control: Color, val border: Color, val separator: Color,
    val outline: Color, val fieldOutline: Color, val accent: Color, val destructive: Color,
    val settingsBackground: Color, val settingsSidebar: Color
)

// Adapted from Tinycast Theme.swift; provenance is in third_party/tinycast-palette.
internal val DarkColors = PaletteColors(
    background = Color(0xFF111111), surface = Color(0xFF202020),
    panel = listOf(Color(0xFF292929), Color(0xFF141414), Color(0xFF242424)),
    ink = Color.White, secondary = Color.White.copy(alpha = .60f), tertiary = Color.White.copy(alpha = .40f),
    selection = Color.White.copy(alpha = .10f), hover = Color.White.copy(alpha = .05f), control = Color.White.copy(alpha = .10f),
    border = Color.White.copy(alpha = .20f), separator = Color.White.copy(alpha = .10f),
    outline = Color.White.copy(alpha = .20f), fieldOutline = Color.White.copy(alpha = .12f),
    accent = Color(0xFF7EA9FF), destructive = Color(0xFFEBABAA),
    settingsBackground = Color(0xFF18181B), settingsSidebar = Color(0xFF222225)
)

// Tinycast's light ramp, except tertiary: its .42 is 3:1 and Droidcast sets small text in it.
// Outlines are stronger than borders because an empty field has no other visible edge.
internal val LightColors = PaletteColors(
    background = Color.White, surface = Color(0xFFFAFAFA),
    panel = listOf(Color.White, Color(0xFFF2F2F3), Color(0xFFFAFAFA)),
    ink = Color.Black, secondary = Color.Black.copy(alpha = .60f), tertiary = Color.Black.copy(alpha = .57f),
    selection = Color.Black.copy(alpha = .09f), hover = Color.Black.copy(alpha = .045f), control = Color.Black.copy(alpha = .08f),
    border = Color.Black.copy(alpha = .18f), separator = Color.Black.copy(alpha = .12f),
    outline = Color.Black.copy(alpha = .47f), fieldOutline = Color.Black.copy(alpha = .47f),
    accent = Color(0xFF1B4FB5), destructive = Color(0xFFB3261E),
    settingsBackground = Color(0xFFF5F5F7), settingsSidebar = Color(0xFFEBEBEE)
)

/** Colors follow [Appearance]. Read them where they are drawn: a stored copy keeps the old appearance. */
object PaletteTheme {
    private val colors get() = if (Appearance.dark) DarkColors else LightColors
    val background get() = colors.background
    val surface get() = colors.surface
    /** Top left to bottom right of the launcher panel. */
    val panel get() = colors.panel
    val ink get() = colors.ink
    val secondary get() = colors.secondary
    val tertiary get() = colors.tertiary
    val selection get() = colors.selection
    val hover get() = colors.hover
    val control get() = colors.control
    val border get() = colors.border
    val separator get() = colors.separator
    /** The edge of a button, chip or form field. */
    val outline get() = colors.outline
    /** The edge of a Settings text field, fainter in Dark. */
    val fieldOutline get() = colors.fieldOutline
    val accent get() = colors.accent
    /** Fill for a button that deletes; its label is [background]. */
    val destructive get() = colors.destructive
    val settingsBackground get() = colors.settingsBackground
    val settingsSidebar get() = colors.settingsSidebar
    val width = 750.dp
    val height = 475.dp
    val radius = 26.dp
    val rowRadius = 10.dp
    val icon = 26.dp
    val header = 56.dp
    val footer = 52.dp
    val row = 44.dp

    /** A one-off tint that needs a darker shade to stay readable on a light surface. */
    fun tint(dark: Long, light: Long) = Color(if (Appearance.dark) dark else light)

    /** Material colors for Droidcast's own screens. */
    fun materialColors(background: Color = this.background): ColorScheme =
        if (Appearance.dark) darkColorScheme(primary = ink, onPrimary = this.background, background = background, onBackground = ink,
            surface = surface, onSurface = ink, secondary = secondary, outline = outline, surfaceContainer = surface)
        else lightColorScheme(primary = ink, onPrimary = this.background, background = background, onBackground = ink,
            surface = surface, onSurface = ink, secondary = secondary, outline = outline, surfaceContainer = surface)
}
