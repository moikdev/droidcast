package dev.tinycast.android

import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class WidgetsTest {
    @get:Rule val english = EnglishText()
    private fun row(vararg slots: Pair<String, Int>) = WidgetLayout(slots.map { WidgetSlot(it.first, it.second) })
    private fun WidgetLayout.spans() = slots.map { it.span }
    private fun WidgetLayout.ids() = slots.map { it.id }

    @Test fun addingAndRemovingShareTheWidthAndStopAtFour() {
        var layout = WidgetLayout()
        val spans = listOf("a", "b", "c", "d", "e").map { layout = layout.add(it); layout.spans() }
        assertEquals(listOf(listOf(12), listOf(6, 6), listOf(4, 4, 4), listOf(3, 3, 3, 3), listOf(3, 3, 3, 3)), spans)
        assertFalse(layout.has("e")); assertEquals(layout, layout.add("a"))
        assertEquals(listOf("a" to 4, "c" to 4, "d" to 4), layout.remove("b").slots.map { it.id to it.span })
        assertTrue("Adding turns the row back on", layout.copy(hidden = true).remove("d").add("e").visible.isNotEmpty())
        assertEquals(WidgetLayout(), row("a" to 12).copy(hidden = true).remove("a"))
    }

    @Test fun movingAndReplacingCarryTheWidth() {
        val layout = row("a" to 6, "b" to 3, "c" to 3)
        assertEquals(row("b" to 3, "a" to 6, "c" to 3), layout.move("a", 1))
        assertEquals(layout, layout.move("a", -1)); assertEquals(layout, layout.move("c", 1)); assertEquals(layout, layout.move("x", 1))
        assertEquals(row("x" to 6, "b" to 3, "c" to 3), layout.replace("a", "x"))
        assertEquals(layout, layout.replace("a", "b"))
    }

    @Test fun resizingAlwaysLeavesAValidRow() {
        val pair = row("a" to 6, "b" to 6)
        assertEquals(listOf(9, 3), pair.resize("a", 9).spans()); assertEquals(listOf(8, 4), pair.resize("b", 4).spans())
        val three = row("a" to 4, "b" to 4, "c" to 4)
        assertEquals(listOf(3, 6, 3), three.resize("b", 6).spans())
        assertEquals(listOf(6, 3, 3), three.resize("c", 3).spans())
        assertEquals(listOf(4, 4, 4), three.resize("b", 6).resize("a", 4).spans())
        assertEquals(8, pair.nextSpan("a", true)); assertEquals(4, pair.nextSpan("a", false)); assertNull(pair.resize("a", 9).nextSpan("a", true)); assertNull(row("a" to 12).nextSpan("a", false)); assertNull(pair.nextSpan("x", true))
        assertEquals(three, three.resize("a", 9)); assertEquals(row("a" to 12), row("a" to 12).resize("a", 6))
        for (layout in listOf(pair, three)) for (id in layout.ids()) for (span in layout.sizes) {
            val next = layout.resize(id, span)
            assertEquals(12, next.spans().sum()); assertEquals(next, WidgetLayout.decode(next.encode(), setOf("a", "b", "c")))
        }
    }

    @Test fun savedLayoutRoundTripsAndDropsWhatThisBuildDoesNotKnow() {
        val layout = row("weather" to 6, "memory" to 3, "notes" to 3).copy(hidden = true, zones = listOf("Asia/Jakarta", "UTC"))
        assertEquals(layout, WidgetLayout.decode(JSONObject(layout.encode().toString()), setOf("weather", "memory", "notes")))
        val older = WidgetLayout.decode(layout.encode(), setOf("weather", "memory"))
        assertEquals(row("weather" to 6, "memory" to 6).copy(hidden = true, zones = layout.zones), older)
        assertEquals(listOf("UTC"), WidgetLayout.decode(layout.copy(zones = listOf("Mars/Olympus", "UTC")).encode()).zones)
        assertEquals(WidgetLayout.DEFAULT_ZONES, WidgetLayout.decode(layout.copy(zones = listOf("Mars/Olympus")).encode()).zones)
    }

    @Test fun malformedLayoutsAreRejected() {
        fun rejected(edit: JSONObject.() -> Unit) {
            val json = row("weather" to 6, "memory" to 6).encode().apply(edit)
            assertThrows(Exception::class.java) { WidgetLayout.decode(json) }
        }
        fun card(id: Any, span: Any) = JSONObject().put("id", id).put("span", span)
        rejected { put("extra", 1) }
        rejected { remove("zones") }
        rejected { put("hidden", 2) }
        rejected { put("hidden", true) }
        rejected { put("zones", JSONArray()) }
        rejected { put("zones", JSONArray(listOf("UTC", "UTC"))) }
        rejected { put("zones", JSONArray(listOf("../../etc passwd"))) }
        rejected { put("zones", JSONArray((0..12).map { "Etc/GMT+$it" })) }
        rejected { put("cards", JSONArray(listOf(card("weather", 6)))) }
        rejected { put("cards", JSONArray(listOf(card("weather", 5), card("memory", 7)))) }
        rejected { put("cards", JSONArray(listOf(card("weather", 6), card("weather", 6)))) }
        rejected { put("cards", JSONArray(listOf(card("weather", "12")))) }
        rejected { put("cards", JSONArray(listOf(card("a b", 12)))) }
        rejected { put("cards", JSONArray(listOf(card("weather", 12).put("run", "x")))) }
        rejected { put("cards", JSONArray((1..5).map { card("a".repeat(it), 3) })) }
    }

    @Test fun everyRegisteredWidgetHasAUsableIdentity() {
        assertEquals(widgetKinds.size, widgetKinds.distinctBy { it.id }.size)
        widgetKinds.forEach { kind -> assertEquals(WidgetLayout().add(kind.id), WidgetLayout.decode(WidgetLayout().add(kind.id).encode())) }
    }

    /** The menu entry a person has to find in Android 16. */
    @Test fun theStepsNameTheAndroidMenuThatAllowsAService() = listOf("Allow restricted settings", "Eingeschränkte Einstellungen zulassen", "Permitir ajustes restringidos",
        "Autoriser les paramètres restreints", "制限付き設定を許可", "제한된 설정 허용", "Permitir configurações restritas", "Разрешить доступ к настройкам", "允许受限制的设置")
        .zip(listOf("en", "de", "es", "fr", "ja", "ko", "pt", "ru", "zh-Hans")).forEach { (name, tag) ->
            val steps = setOf("widgets_if_android_blocks_the_switch_open_app_info", "widgets_in_android_settings_choose_droidcast_dismiss", "widgets_in_android_settings_choose_droidcast_app")
            val shown = StringFiles.entries(tag).filter { it.name in steps }.map { it.forms.values.single() }
            assertEquals(3, shown.size); shown.forEach { assertTrue("$tag: $it", name in it) }
        }

    @Test fun clocksShowTheDayOnlyWhenItDiffers() {
        val now = Instant.parse("2026-03-29T00:30:00Z")
        fun read(zone: String, home: String) = clockReading(zone, zone, now, ZoneId.of(home), "HH:mm", Locale.US)
        assertEquals(ClockReading("Asia/Tokyo", "09:30"), read("Asia/Tokyo", "Europe/London"))
        assertEquals(ClockReading("America/New_York", "20:30", "Sat", "−1"), read("America/New_York", "Europe/London"))
        assertEquals(ClockReading("Asia/Tokyo", "09:30", "Sun", "+1"), read("Asia/Tokyo", "America/New_York"))
        assertEquals("06:15", read("Asia/Kathmandu", "UTC").time)
        assertEquals("After summer time starts", "02:00", clockReading("Europe/London", "", Instant.parse("2026-03-29T01:00:00Z"), ZoneId.of("UTC"), "HH:mm", Locale.US).time)
        assertEquals("A time that starts with a number sign", "#09:30", clockReading("Asia/Tokyo", "", now, ZoneId.of("UTC"), "#HH:mm", Locale("tok")).time)
    }

    @Test fun zonesAreFoundByCityOrRegionWithoutRepeats() {
        assertEquals("Asia/Jakarta", findZones("jakar", emptyList(), Locale.US).first())
        assertEquals("America/New_York", findZones("  new   york ", emptyList(), Locale.US).first())
        assertFalse("Asia/Jakarta" in findZones("jakarta", listOf("Asia/Jakarta"), Locale.US))
        assertTrue(findZones("asia", emptyList(), Locale.US).size == 6)
        assertTrue(findZones(" ", emptyList(), Locale.US).isEmpty()); assertTrue(findZones("zzzz", emptyList(), Locale.US).isEmpty())
    }

    @Test fun trafficIsARateAndNeverASpikeAfterAResetOrPause() {
        val old = TrafficCounters(1_000, 5_000, 1_000)
        assertEquals(TrafficRate(4_000.0, 200.0), trafficRate(old, TrafficCounters(1_500, 7_000, 1_100)))
        assertNull(trafficRate(null, old))
        assertNull("Counter reset", trafficRate(old, TrafficCounters(2_000, 10, 1_100)))
        assertNull("Long pause", trafficRate(old, TrafficCounters(9_000, 9_000, 9_000)))
        assertNull("Same instant", trafficRate(old, TrafficCounters(1_000, 9_000, 9_000)))
        assertNull("Unsupported", trafficRate(TrafficCounters(1_000, -1, -1), TrafficCounters(2_000, -1, -1)))
    }

    @Test fun historyKeepsAMinuteAndBreaksTheLineAfterAPause() {
        val history = MetricHistory()
        for (second in 0..90) history.add(second * 1_000L, second.toDouble())
        assertEquals(61, history.samples.size); assertEquals(30.0, history.samples.first().first, 0.0)
        assertFalse(history.samples.last().starts)
        history.add(100_000, 1.0)
        assertTrue(history.samples.last().starts)
        history.add(500_000, 1.0)
        assertEquals(1, history.samples.size)
    }
}
