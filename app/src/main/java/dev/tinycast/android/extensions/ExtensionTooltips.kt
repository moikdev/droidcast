package dev.tinycast.android.extensions

import android.view.WindowManager.LayoutParams
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import dev.tinycast.android.InterfaceScale
import dev.tinycast.android.PaletteTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

/** The tooltip of Raycast's `{ value, tooltip }` pairs. */
internal fun extensionTooltip(value: Any?): String? = ((value as? JSONObject)?.opt("tooltip") as? String)?.trim()?.takeIf(String::isNotEmpty)
/** What TalkBack says for text with a tooltip: both, once. */
internal fun spokenWithTooltip(text: String, tooltip: String?): String = listOfNotNull(text, tooltip).filter(String::isNotBlank).distinct().joinToString(", ")
/** Everything a list row explains on hover, in reading order. A finger cannot point at one word of it. */
internal fun rowTooltips(props: JSONObject, accessories: List<RowAccessory>): String? =
    (listOf("icon", "title", "subtitle").map { extensionTooltip(props.opt(it)) } + accessories.map { it.tooltip }).filterNotNull().distinct().joinToString("\n").ifEmpty { null }

internal class ExtensionTooltips {
    class Shown(val owner: Any, val text: String, val anchor: Rect)
    var shown by mutableStateOf<Shown?>(null); private set
    fun show(owner: Any, text: String, anchor: Rect) { shown = Shown(owner, text, anchor) }
    fun hide(owner: Any) { if (shown?.owner === owner) shown = null }
    fun clear() { shown = null }
}
internal val LocalExtensionTooltips = staticCompositionLocalOf<ExtensionTooltips?> { null }

private const val HOVER_DELAY = 500L

/** Draws the one tooltip that is open over [content]. TalkBack reads the text on the item itself, so the bubble is silent. */
@Composable
internal fun ExtensionTooltipHost(content: @Composable () -> Unit) {
    val tooltips = remember { ExtensionTooltips() }
    CompositionLocalProvider(LocalExtensionTooltips provides tooltips, content = content)
    val shown = tooltips.shown ?: return
    val gap = with(LocalDensity.current) { 6.dp.roundToPx() }
    Popup(remember(shown, gap) { object : PopupPositionProvider {
        override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
            val x = (shown.anchor.center.x.toInt() - popupContentSize.width / 2).coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0))
            // Above, where neither a finger nor the pointer covers it.
            val above = shown.anchor.top.toInt() - gap - popupContentSize.height
            return IntOffset(x, if (above >= 0) above else shown.anchor.bottom.toInt() + gap)
        }
    } }, onDismissRequest = tooltips::clear,
        // The bubble covers other rows. Touches go through to them, and the next one anywhere closes it.
        properties = PopupProperties(LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCHABLE or LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH)) {
        InterfaceScale {
            Surface(shape = RoundedCornerShape(8.dp), color = PaletteTheme.surface, border = BorderStroke(1.dp, PaletteTheme.separator), shadowElevation = 6.dp,
                modifier = Modifier.padding(horizontal = 8.dp).widthIn(max = 320.dp).clearAndSetSemantics { testTag = "extension-tooltip" }) {
                Text(shown.text, color = PaletteTheme.ink, fontSize = 13.sp, lineHeight = 19.sp, modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp))
            }
        }
    }
}

/** Shows [hover] while a mouse or stylus rests here, and [touch] on a long press, which then does not count as a tap. */
@Composable
internal fun Modifier.extensionTooltip(hover: String?, touch: String? = hover): Modifier {
    val tooltips = LocalExtensionTooltips.current
    if (tooltips == null || (hover == null && touch == null)) return this
    val owner = remember { Any() }
    val place = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val haptics = LocalHapticFeedback.current
    DisposableEffect(tooltips, hover, touch) { onDispose { tooltips.hide(owner) } }
    fun show(text: String) { place[0]?.takeIf { it.isAttached }?.let { tooltips.show(owner, text, it.boundsInWindow()) } }
    return onGloballyPositioned { place[0] = it }.pointerInput(tooltips, hover, touch) {
        coroutineScope {
            var closing: Job? = null
            if (hover != null) launch { awaitPointerEventScope {
                var waiting: Job? = null
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (event.changes.any { it.type == PointerType.Touch }) continue
                    when (event.type) {
                        PointerEventType.Enter -> { waiting?.cancel(); waiting = this@coroutineScope.launch { delay(HOVER_DELAY); show(hover) } }
                        PointerEventType.Exit, PointerEventType.Press, PointerEventType.Scroll -> { waiting?.cancel(); tooltips.hide(owner) }
                    }
                }
            } }
            if (touch != null) awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                if (down.type != PointerType.Touch) return@awaitEachGesture
                closing?.cancel(); tooltips.hide(owner)
                val slop = viewConfiguration.touchSlop
                val ended = try {
                    withTimeout(viewConfiguration.longPressTimeoutMillis) {
                        var moved = androidx.compose.ui.geometry.Offset.Zero
                        do {
                            val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id }
                            change?.let { moved += it.positionChange() }
                        } while (change != null && change.pressed && moved.getDistance() <= slop)
                        true
                    }
                } catch (_: PointerEventTimeoutCancellationException) { false }
                if (ended) return@awaitEachGesture
                show(touch); haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                do { val event = awaitPointerEvent(PointerEventPass.Initial); event.changes.forEach { it.consume() } } while (event.changes.any { it.pressed })
                closing = this@coroutineScope.launch { delay(1500L + 40L * touch.length); tooltips.hide(owner) }
            }
        }
    }
}
