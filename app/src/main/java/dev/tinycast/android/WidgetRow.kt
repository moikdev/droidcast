@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package dev.tinycast.android

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.tinycast.android.Widgets.Companion.shown
import kotlinx.coroutines.CoroutineScope

/** Runs [block] while the calling card is composed and its window is visible, and cancels it otherwise. */
@Composable
internal fun WhileShown(vararg keys: Any?, block: suspend CoroutineScope.() -> Unit) {
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner, *keys) { owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED, block) }
}

@Composable
internal fun WidgetRow(store: PaletteStore, run: (Command) -> Unit, copy: (String) -> Unit) {
    val slots = store.widgets.shown(store)
    if (slots.isEmpty()) return
    val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    BoxWithConstraints(Modifier.fillMaxWidth().padding(bottom = 4.dp).testTag("widget-row")) {
        val gap = 8.dp
        // Below this width text would be cut off, so the row scrolls sideways instead.
        val minimum = minOf(170.dp * scale, maxWidth)
        val track = (maxWidth + gap) / 12
        Row(Modifier.horizontalScroll(rememberScrollState()).height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(gap)) {
            slots.forEach { slot -> key(slot.id) { WidgetCard(slot, maxOf(track * slot.span - gap, minimum), scale, store, run, copy) } }
        }
    }
}

@Composable
private fun WidgetCard(slot: WidgetSlot, width: Dp, scale: Float, store: PaletteStore, run: (Command) -> Unit, copy: (String) -> Unit) {
    val widgets = store.widgets
    val kind = widgetKinds.first { it.id == slot.id }
    val room = width / scale
    val scope = remember(store, room, run, copy) { WidgetScope(slot.id, store, room, run, copy) }
    val face = kind.face(scope)
    SideEffect { widgets.faces[slot.id] = face }
    DisposableEffect(slot.id) { onDispose { widgets.faces.remove(slot.id) } }
    val active = widgets.selected == slot.id
    val reveal = remember { BringIntoViewRequester() }
    LaunchedEffect(active) { if (active) reveal.bringIntoView() }
    val shape = RoundedCornerShape(PaletteTheme.rowRadius)
    val page = if (face.pages > 1) scope.page(face.pages) else 0
    Box(Modifier.width(width).heightIn(min = 84.dp).fillMaxHeight().bringIntoViewRequester(reveal).clip(shape)
        .background(if (active) PaletteTheme.selection else PaletteTheme.hover)
        .border(1.dp, if (active) PaletteTheme.secondary else PaletteTheme.separator, shape)
        .combinedClickable(role = Role.Button, onClickLabel = face.actions.first().label, onClick = { widgets.runPrimary(slot.id) },
            onLongClickLabel = tr(R.string.open_actions), onLongClick = { widgets.selected = slot.id; widgets.menu = true })
        .semantics {
            selected = active
            contentDescription = "${kind.title}. ${face.description}" + if (face.pages > 1) ". " + tr(R.string.launcher_page_of, page + 1, face.pages) else ""
        }.testTag("widget-${slot.id}")) {
        Box(Modifier.fillMaxSize().clearAndSetSemantics {}.padding(start = 12.dp, end = if (face.pages > 1) 18.dp else 12.dp, top = 9.dp, bottom = 9.dp), content = face.content)
        if (face.pages > 1) Column(Modifier.align(Alignment.CenterEnd).padding(end = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            repeat(face.pages) { Box(Modifier.size(4.dp).clip(CircleShape).background(if (it == page) PaletteTheme.ink else PaletteTheme.tertiary)) }
        }
    }
}

/** The footer while a card is selected, with the menu opened by Ctrl+K, a long press or the Actions button. */
@Composable
internal fun WidgetFooterActions(store: PaletteStore, compact: Boolean) {
    val widgets = store.widgets
    val id = widgets.selected ?: return
    val face = widgets.faces[id] ?: return
    val kind = widgetKinds.first { it.id == id }
    Box {
        PaletteActionCapsule(face.actions.first().label, { widgets.runPrimary(id) }, { widgets.menu = true }, "primary-action", "actions-button", compact = compact)
        PaletteChoiceMenu(widgets.menu, { widgets.menu = false }, widgetChoices(widgets, id, face), title = kind.title, searchable = true)
    }
}

private fun widgetChoices(widgets: Widgets, id: String, face: WidgetFace): List<PaletteChoice> = buildList {
    face.actions.forEachIndexed { index, action ->
        add(PaletteChoice("widget-action-${action.label}", action.label, icon = action.icon, shortcut = if (index == 0) listOf("↵") else emptyList()) { action.run() })
    }
    val layout = widgets.layout
    val slot = layout.slots[layout.index(id)]
    fun arrange(label: String, icon: String, separator: Boolean = false, enabled: Boolean = true, shortcut: List<String> = emptyList(), change: (WidgetLayout) -> WidgetLayout) =
        add(PaletteChoice("widget-$label", label, enabled = enabled, icon = icon, separator = separator, shortcut = shortcut) { widgets.edit(change) })
    if (layout.slots.size > 1) {
        arrange(tr(R.string.launcher_move_left), "back", separator = true, enabled = layout.index(id) > 0) { it.move(id, -1) }
        arrange(tr(R.string.launcher_move_right), "arrow", enabled = layout.index(id) < layout.slots.lastIndex) { it.move(id, 1) }
    }
    val wider = layout.nextSpan(id, wider = true); val narrower = layout.nextSpan(id, wider = false)
    layout.sizes.filter { it != slot.span }.forEach { span ->
        arrange(tr(R.string.launcher_width, widthLabel(span)), "app", shortcut = when (span) { wider -> listOf("Ctrl", "+"); narrower -> listOf("Ctrl", "−"); else -> emptyList() }) { it.resize(id, span) }
    }
    arrange(tr(R.string.launcher_remove_widget), "trash", separator = true) { it.remove(id) }
}

internal fun widthLabel(span: Int) = tr(R.string.widgets_percent, Math.round(span * 100f / 12))

/** A card with nothing to show yet: what is going on, then what tapping it does. */
@Composable
internal fun WidgetStatus(icon: String, title: String, detail: String) {
    Row(verticalAlignment = Alignment.Top) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(detail, fontSize = 12.sp, lineHeight = 16.sp, color = PaletteTheme.secondary, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        WidgetGlyph(icon, PaletteTheme.tertiary, 18)
    }
}

/** Shapes the shared [Glyph] set does not have. Other names fall through to it. */
@Composable
internal fun WidgetGlyph(name: String, tint: Color = PaletteTheme.secondary, size: Int = 20) {
    if (name !in setOf("clock", "music", "chip", "network", "play", "pause", "sun", "moon", "cloud", "cloud-sun", "cloud-moon", "rain", "snow", "sleet", "thunder", "fog")) { Glyph(name, tint, size); return }
    Canvas(Modifier.size(size.dp)) {
        val u = this.size.width / 24f
        val stroke = Stroke(1.6f * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
        fun line(x: Float, y: Float, x2: Float, y2: Float) = drawLine(tint, Offset(x * u, y * u), Offset(x2 * u, y2 * u), 1.6f * u, StrokeCap.Round)
        fun ring(x: Float, y: Float, r: Float) = drawCircle(tint, r * u, Offset(x * u, y * u), style = stroke)
        fun dot(x: Float, y: Float, r: Float = 1.2f) = drawCircle(tint, r * u, Offset(x * u, y * u))
        fun shape(style: androidx.compose.ui.graphics.drawscope.DrawStyle = stroke, build: Path.() -> Unit) = drawPath(Path().apply(build), tint, style = style)
        fun sun(x: Float, y: Float, r: Float) {
            ring(x, y, r)
            for (i in 0..7) { val a = i * Math.PI / 4; val dx = kotlin.math.cos(a).toFloat(); val dy = kotlin.math.sin(a).toFloat(); line(x + dx * (r + 2.4f), y + dy * (r + 2.4f), x + dx * (r + 4f), y + dy * (r + 4f)) }
        }
        fun moon(x: Float, y: Float, s: Float) = shape { moveTo((x + 2 * s) * u, (y - 7 * s) * u); cubicTo((x - 13 * s) * u, (y - 6 * s) * u, (x - 8 * s) * u, (y + 13 * s) * u, (x + 7 * s) * u, (y + 4 * s) * u); cubicTo((x - 1 * s) * u, (y + 5 * s) * u, (x - 3 * s) * u, (y - 2 * s) * u, (x + 2 * s) * u, (y - 7 * s) * u); close() }
        fun cloud(y: Float) = shape { moveTo(7 * u, (y + 10) * u); cubicTo(1 * u, (y + 10) * u, 2 * u, (y + 3) * u, 7 * u, (y + 4) * u); cubicTo(8 * u, (y - 2) * u, 16 * u, (y - 2) * u, 17 * u, (y + 4) * u); cubicTo(23 * u, (y + 3) * u, 23 * u, (y + 10) * u, 17 * u, (y + 10) * u); close() }
        when (name) {
            "clock" -> { ring(12f, 12f, 9f); line(12f, 7f, 12f, 12f); line(12f, 12f, 15.5f, 14f) }
            "music" -> { ring(7f, 18f, 2.6f); ring(17f, 16f, 2.6f); line(9.6f, 18f, 9.6f, 6f); line(19.6f, 16f, 19.6f, 4f); line(9.6f, 6f, 19.6f, 4f) }
            "chip" -> { drawRoundRect(tint, Offset(6 * u, 6 * u), Size(12 * u, 12 * u), CornerRadius(2 * u), style = stroke); for (p in listOf(9f, 15f)) { line(p, 2.5f, p, 6f); line(p, 18f, p, 21.5f); line(2.5f, p, 6f, p); line(18f, p, 21.5f, p) } }
            "network" -> { line(8f, 4f, 8f, 20f); line(4f, 16f, 8f, 20f); line(12f, 16f, 8f, 20f); line(16f, 20f, 16f, 4f); line(12f, 8f, 16f, 4f); line(20f, 8f, 16f, 4f) }
            "play" -> shape(androidx.compose.ui.graphics.drawscope.Fill) { moveTo(7 * u, 4 * u); lineTo(20 * u, 12 * u); lineTo(7 * u, 20 * u); close() }
            "pause" -> { drawRoundRect(tint, Offset(6 * u, 5 * u), Size(4 * u, 14 * u), CornerRadius(1 * u)); drawRoundRect(tint, Offset(14 * u, 5 * u), Size(4 * u, 14 * u), CornerRadius(1 * u)) }
            "sun" -> sun(12f, 12f, 4.6f)
            "moon" -> moon(12f, 13f, 1.1f)
            "cloud" -> cloud(7f)
            "cloud-sun" -> { sun(17f, 7f, 2.4f); cloud(10f) }
            "cloud-moon" -> { moon(18f, 6f, .5f); cloud(10f) }
            "rain" -> { cloud(3f); for (x in listOf(8f, 12f, 16f)) line(x + .8f, 16.5f, x - .8f, 21f) }
            "snow" -> { cloud(3f); for (x in listOf(8f, 12f, 16f)) { dot(x, 17f); dot(x - 1f, 21f) } }
            "sleet" -> { cloud(3f); line(8.8f, 16.5f, 7.2f, 21f); dot(12f, 17f); dot(11f, 21f); line(16.8f, 16.5f, 15.2f, 21f) }
            "thunder" -> { cloud(3f); line(13f, 14.5f, 10f, 18.5f); line(10f, 18.5f, 14f, 18.5f); line(14f, 18.5f, 11f, 22.5f) }
            "fog" -> { cloud(1f); line(4f, 15f, 20f, 15f); line(6f, 18.5f, 18f, 18.5f); line(4f, 22f, 20f, 22f) }
        }
    }
}
