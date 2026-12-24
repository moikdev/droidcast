package dev.tinycast.android

import androidx.annotation.StringRes
import android.content.Context
import androidx.compose.foundation.layout.BoxWithConstraintsScope
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.FontScaling
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/** How large the palette and what floats with it are drawn. Values are Tinycast's InterfaceSize.swift. */
internal enum class InterfaceSize(val id: String, @StringRes private val title: Int, val scale: Float) {
    STANDARD("standard", R.string.default_text, 1f), LARGE("large", R.string.settings_large, 1.1f), LARGER("larger", R.string.settings_larger, 1.2f);

    val label get() = tr(title)
    companion object {
        const val KEY = "interfaceSize"
        /** One choice for every window in the process. [Appearance.follow] loads it. */
        var current by mutableStateOf(STANDARD)
        fun of(id: Any?) = entries.firstOrNull { it.id == id } ?: STANDARD
        fun choose(context: Context, value: InterfaceSize) {
            current = value
            PalettePreferences.write(context.getSharedPreferences("palette", Context.MODE_PRIVATE), KEY, value.id)
        }
    }
}

/** Font scaling stays the system's: `Density(Float, Float)` would replace Android 14's curve for large fonts with a straight line. */
internal data class ScaledDensity(private val window: Density, private val scale: Float) : Density, FontScaling by window {
    override val density get() = window.density * scale
}

/** The density before scaling. Null where nothing is scaled, as in Settings. */
private val LocalWindowDensity = staticCompositionLocalOf<Density?> { null }

/** Draws [content] at the interface size. A Dialog or Popup resets the density, so its content needs this again. */
@Composable
internal fun InterfaceScale(scale: Float = InterfaceSize.current.scale, content: @Composable () -> Unit) {
    val window = LocalWindowDensity.current ?: LocalDensity.current
    val density = remember(window, scale) { if (scale == 1f) window else ScaledDensity(window, scale) }
    CompositionLocalProvider(LocalWindowDensity provides window, LocalDensity provides density, content = content)
}

/** A length that belongs to the window, such as its height or a layout breakpoint, in the scaled units around it. */
@Composable
internal fun Dp.ofWindow(): Dp = LocalDensity.current.density.let { this * ((LocalWindowDensity.current?.density ?: it) / it) }

/** Follows the screen it opens from, so a dialog keeps its size in Settings and grows in the palette. */
@Composable
internal fun ScaledDialog(onDismissRequest: () -> Unit, properties: DialogProperties,
                          scale: Float = if (LocalWindowDensity.current == null) 1f else InterfaceSize.current.scale,
                          content: @Composable () -> Unit) = Dialog(onDismissRequest, properties) { InterfaceScale(scale, content) }

/**
 * Use this instead of Compose's own, which keeps the old maxWidth and maxHeight when only the density changes:
 * an open palette would then lay itself out for the previous interface size. Same-package calls resolve here.
 */
@Composable
internal fun BoxWithConstraints(modifier: Modifier = Modifier, contentAlignment: Alignment = Alignment.TopStart,
                                content: @Composable BoxWithConstraintsScope.() -> Unit) {
    androidx.compose.foundation.layout.BoxWithConstraints(modifier, contentAlignment) {
        val density = LocalDensity.current
        val scope = remember(this, constraints, density) { MeasuredScope(this, density) }
        scope.content()
    }
}

private class MeasuredScope(scope: BoxWithConstraintsScope, density: Density) : BoxWithConstraintsScope by scope {
    override val minWidth = with(density) { constraints.minWidth.toDp() }
    override val minHeight = with(density) { constraints.minHeight.toDp() }
    override val maxWidth = if (constraints.hasBoundedWidth) with(density) { constraints.maxWidth.toDp() } else Dp.Infinity
    override val maxHeight = if (constraints.hasBoundedHeight) with(density) { constraints.maxHeight.toDp() } else Dp.Infinity
}
