package dev.tinycast.android

import android.app.ActivityManager
import android.content.Context
import android.net.TrafficStats
import android.os.SystemClock
import android.text.format.DateFormat
import android.text.format.Formatter
import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** The current time, updated at the start of each minute while the card is shown. */
@Composable
internal fun rememberMinute(): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    WhileShown { while (true) { now = System.currentTimeMillis(); delay(60_000 - now % 60_000) } }
    return now
}

/** [day] and its short form [shift], such as +1, are set only when the date there differs from the date here. */
internal data class ClockReading(val city: String, val time: String, val day: String? = null, val shift: String? = null)

internal fun clockReading(zone: String, city: String, now: Instant, home: ZoneId, pattern: String, locale: Locale): ClockReading {
    val there = now.atZone(ZoneId.of(zone))
    val days = there.toLocalDate().toEpochDay() - now.atZone(home).toLocalDate().toEpochDay()
    // Toki Pona's times start with a plain "#", which java.time refuses unless it is quoted.
    val time = there.format(DateTimeFormatter.ofPattern(pattern.replace("#", "'#'"), locale))
    return if (days == 0L) ClockReading(city, time) else ClockReading(city, time, there.dayOfWeek.getDisplayName(TextStyle.SHORT, locale), if (days > 0) "+$days" else "−${-days}")
}

internal fun cityName(zone: String, locale: Locale): String =
    runCatching { android.icu.text.TimeZoneNames.getInstance(locale).getExemplarLocationName(zone) }.getOrNull()?.takeIf { it.isNotBlank() }
        ?: zone.substringAfterLast('/').replace('_', ' ')

internal fun timePattern(context: Context, locale: Locale): String =
    DateFormat.getBestDateTimePattern(locale, if (DateFormat.is24HourFormat(context)) "Hm" else "hma")

@Composable
internal fun clockFace(scope: WidgetScope): WidgetFace {
    val context = LocalContext.current
    val locale = Languages.locale
    val now = rememberMinute()
    fun read(zone: String, at: Long) = clockReading(zone, cityName(zone, locale), Instant.ofEpochMilli(at), ZoneId.systemDefault(), timePattern(context, locale), locale)
    val zones = scope.store.widgets.layout.zones
    val readings = remember(zones, now, locale) { zones.map { read(it, now) } }
    val columns = scope.columns(150.dp)
    val pages = scope.pages(zones.size, columns * 3)
    val first = scope.page(pages) * columns * 3
    val shown = readings.drop(first).take(columns * 3)
    val copies = zones.mapIndexed { index, zone -> WidgetAction(tr(R.string.widgets_copy_time, readings[index].city), "clipboard") { scope.copy(read(zone, System.currentTimeMillis()).time) } }
    return WidgetFace(shown.joinToString(". ") { listOfNotNull(it.city, it.day, it.time).joinToString(" ") },
        copies.drop(first) + copies.take(first) + turnActions(scope, pages, R.string.widgets_next_clocks, R.string.widgets_previous_clocks) + WidgetAction(tr(R.string.widgets_choose_clocks), "settings") { scope.openSettings() }, pages) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            shown.chunked(3).forEach { column ->
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    column.forEach { clock ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(clock.city, fontSize = 13.sp, lineHeight = 18.sp, color = PaletteTheme.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            // The weekday would leave a narrow card too little room for the city.
                            (if (scope.room / columns < 200.dp) clock.shift else clock.day)?.let { Text(it, fontSize = 11.sp, lineHeight = 18.sp, color = PaletteTheme.secondary, maxLines = 1) }
                            Text(clock.time, fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                        }
                    }
                }
            }
            // A part-filled last page keeps the column width of a full one.
            repeat(columns - shown.chunked(3).size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

internal fun turnActions(scope: WidgetScope, pages: Int, @StringRes next: Int, @StringRes previous: Int): List<WidgetAction> =
    if (pages < 2) emptyList() else listOf(WidgetAction(tr(next), "arrow") { scope.turn(1) }, WidgetAction(tr(previous), "back") { scope.turn(-1) })

/** Up to a minute of readings. A reading taken after a pause starts a new line instead of joining across the gap. */
internal class MetricHistory {
    data class Sample(val time: Long, val first: Double, val second: Double, val starts: Boolean)
    var samples by mutableStateOf<List<Sample>>(emptyList()); private set
    fun add(time: Long, first: Double, second: Double = 0.0) {
        val previous = samples.lastOrNull()
        samples = (samples.filter { time - it.time in 0..WINDOW } + Sample(time, first, second, previous == null || time - previous.time !in 1..GAP)).takeLast(61)
    }
    companion object { const val WINDOW = 60_000L; const val GAP = 3_000L }
}

internal data class TrafficCounters(val time: Long, val received: Long, val sent: Long)
internal data class TrafficRate(val down: Double, val up: Double)

/** Bytes per second, or null when the counters are missing, went backwards or are too far apart to describe now. */
internal fun trafficRate(old: TrafficCounters?, new: TrafficCounters): TrafficRate? {
    if (old == null || old.received < 0 || old.sent < 0 || new.received < old.received || new.sent < old.sent) return null
    val elapsed = new.time - old.time
    if (elapsed !in 1..MetricHistory.GAP) return null
    return TrafficRate((new.received - old.received) * 1000.0 / elapsed, (new.sent - old.sent) * 1000.0 / elapsed)
}

/** Android has no per-app view like Activity Monitor, so the graphs open the closest system screen. */
private fun openSystem(scope: WidgetScope, id: String, label: String) = WidgetAction(label, "settings") { scope.run(SystemSettings.find(id)!!.command()) }

@Composable
internal fun memoryFace(scope: WidgetScope): WidgetFace {
    val context = LocalContext.current
    val history = scope.store.widgets.memory
    val open = openSystem(scope, "system:apps", tr(R.string.widgets_open_apps_settings))
    WhileShown {
        val manager = context.getSystemService(ActivityManager::class.java)
        while (true) {
            val info = withContext(Dispatchers.Default) { ActivityManager.MemoryInfo().also(manager::getMemoryInfo) }
            history.add(SystemClock.elapsedRealtime(), (info.totalMem - info.availMem).coerceAtLeast(0).toDouble(), info.totalMem.toDouble())
            delay(1000)
        }
    }
    val last = history.samples.lastOrNull() ?: return WidgetFace(tr(R.string.widgets_measuring), listOf(open)) { WidgetStatus("chip", tr(R.string.widgets_memory), tr(R.string.widgets_measuring_2)) }
    val used = Formatter.formatShortFileSize(context, last.first.toLong()); val total = Formatter.formatShortFileSize(context, last.second.toLong())
    val percent = tr(R.string.widgets_percent, Math.round(last.first * 100 / last.second.coerceAtLeast(1.0)))
    return WidgetFace(tr(R.string.widgets_of_used, used, total, percent), listOf(open)) {
        MetricCard(scope, listOf(tr(R.string.widgets_memory_2, percent) to true, used to false, tr(R.string.widgets_of, total) to true)) { MetricGraph(history, last.second, null) }
    }
}

@Composable
internal fun networkFace(scope: WidgetScope): WidgetFace {
    val context = LocalContext.current
    val history = scope.store.widgets.network
    val open = openSystem(scope, "system:wifi", tr(R.string.widgets_open_wi_fi_settings))
    var supported by remember { mutableStateOf(true) }
    WhileShown {
        var previous: TrafficCounters? = null
        while (true) {
            val next = withContext(Dispatchers.Default) { TrafficCounters(SystemClock.elapsedRealtime(), TrafficStats.getTotalRxBytes(), TrafficStats.getTotalTxBytes()) }
            supported = next.received >= 0 && next.sent >= 0
            trafficRate(previous, next)?.let { history.add(next.time, it.down, it.up) }
            delay(if (previous == null) 350 else 1000)
            previous = next
        }
    }
    if (!supported) return WidgetFace(tr(R.string.widgets_not_available_on_this_device), listOf(open)) { WidgetStatus("network", tr(R.string.widgets_network), tr(R.string.widgets_this_device_does_not_report_traffic)) }
    val last = history.samples.lastOrNull() ?: return WidgetFace(tr(R.string.widgets_measuring), listOf(open)) { WidgetStatus("network", tr(R.string.widgets_network), tr(R.string.widgets_measuring_2)) }
    fun speed(value: Double) = tr(R.string.widgets_per_second, Formatter.formatShortFileSize(context, value.toLong()))
    return WidgetFace(tr(R.string.widgets_download_upload, speed(last.first), speed(last.second)), listOf(open)) {
        // A floor keeps background chatter from filling the graph.
        val peak = history.samples.maxOf { maxOf(it.first, it.second) }.coerceAtLeast(10_000.0)
        MetricCard(scope, listOf(tr(R.string.widgets_network) to true, "↓ ${speed(last.first)}" to false, "↑ ${speed(last.second)}" to false)) { MetricGraph(history, peak, peak) }
    }
}

/** Three lines of text beside the graph, or above it when the card is narrow. A `true` line is quiet. */
@Composable
private fun MetricCard(scope: WidgetScope, lines: List<Pair<String, Boolean>>, graph: @Composable () -> Unit) {
    @Composable fun Lines(modifier: Modifier) = Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        lines.forEach { (text, quiet) ->
            Text(text, fontSize = if (quiet) 12.sp else 14.sp, lineHeight = if (quiet) 16.sp else 20.sp, fontWeight = if (quiet) FontWeight.Normal else FontWeight.Medium,
                color = if (quiet) PaletteTheme.secondary else PaletteTheme.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    if (scope.room >= 230.dp) Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Lines(Modifier.widthIn(min = 100.dp)); Box(Modifier.weight(1f).fillMaxHeight()) { graph() }
    } else Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Lines(Modifier.fillMaxWidth()); Box(Modifier.weight(1f).heightIn(min = 20.dp).fillMaxWidth()) { graph() }
    }
}

/** The last minute, newest at the right. With [below], the second value is drawn under a shared baseline. */
@Composable
private fun MetricGraph(history: MetricHistory, top: Double, below: Double?) {
    val upper = PaletteTheme.accent; val lower = PaletteTheme.secondary; val rule = PaletteTheme.separator
    Canvas(Modifier.fillMaxSize()) {
        val samples = history.samples
        val end = samples.lastOrNull()?.time ?: return@Canvas
        val base = if (below == null) size.height else size.height * .6f
        fun plot(color: Color, value: (MetricHistory.Sample) -> Double, peak: Double, height: Float) {
            val path = Path()
            samples.forEach { sample ->
                val x = size.width * (1 - (end - sample.time).toFloat() / MetricHistory.WINDOW)
                val y = base - (value(sample) / peak.coerceAtLeast(1.0)).toFloat().coerceIn(0f, 1f) * height
                if (sample.starts) path.moveTo(x, y) else path.lineTo(x, y)
            }
            drawPath(path, color, style = Stroke(1.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        drawLine(rule, Offset(0f, base), Offset(size.width, base), 1.dp.toPx())
        plot(upper, { it.first }, top, base - 1.dp.toPx())
        if (below != null) plot(lower, { it.second }, below, base - size.height + 1.dp.toPx())
    }
}
