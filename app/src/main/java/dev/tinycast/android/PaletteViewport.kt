package dev.tinycast.android

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/** Keep the search origin independent of the IME; only the space below it changes. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PaletteViewport(
    modifier: Modifier = Modifier,
    emptyFeedback: Boolean = false,
    content: @Composable BoxWithConstraintsScope.(wide: Boolean, top: Dp, height: Dp) -> Unit
) {
    val bars = WindowInsets.systemBars.union(WindowInsets.displayCutout)
    BoxWithConstraints(modifier.fillMaxSize().windowInsetsPadding(bars)) {
        val wide = maxWidth >= 700.dp.ofWindow()
        val top = if (wide && maxHeight > 600.dp.ofWindow()) maxHeight * .18f else 12.dp
        val density = LocalDensity.current
        // Read the destination inset, not each animated keyboard frame. Avoid
        // double-counting the navigation bar already consumed by the viewport.
        val keyboard = with(density) {
            (WindowInsets.imeAnimationTarget.getBottom(this) - bars.getBottom(this)).coerceAtLeast(0).toDp()
        }
        val preferredHeight=PaletteTheme.height*density.fontScale.coerceIn(1f,1.5f)
        val available = maxHeight - top - keyboard
        // Spend some of the usual gap on the primary message in a very short
        // empty viewport. The top/search origin never moves, and other routes
        // retain their existing spacing.
        val bottomGap = if (emptyFeedback && available < 180.dp) 4.dp else 12.dp
        val height = minOf(preferredHeight, (available - bottomGap).coerceAtLeast(0.dp))
        KeyboardAfterTurning(wide)
        content(wide, top, height)
    }
}

/** A wide layout puts the on-screen keyboard away. If it was open before, the narrow layout brings it back. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun KeyboardAfterTurning(wide: Boolean) {
    val visible = WindowInsets.isImeVisible
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val keyboard = LocalSoftwareKeyboardController.current
    var open by remember { mutableStateOf(false) }
    var turned by remember { mutableStateOf(false) }
    LaunchedEffect(wide, visible, windowFocused) {
        when {
            !windowFocused -> Unit
            wide -> turned = open
            turned -> { turned = false; if (!visible) keyboard?.show() }
            // Android can hide the keyboard for a moment before it reports the new size.
            else -> { if (!visible) delay(1000); open = visible }
        }
    }
}
