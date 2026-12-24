package dev.tinycast.android

import android.view.KeyEvent
import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

@RunWith(AndroidJUnit4::class)
class CalculatorDatesDeviceTest : CalculatorDeviceFixture() {
    private var hourStyle = ""

    @Before fun useTwelveHours() { hourStyle = device.executeShellCommand("settings get system time_12_24").trim(); hours("12") }
    @After fun restoreHours() {
        if (hourStyle == "null") device.executeShellCommand("settings delete system time_12_24") else if (hourStyle.isNotEmpty()) hours(hourStyle)
    }
    private fun hours(style: String) { device.executeShellCommand("settings put system time_12_24 $style") }
    private fun card(vararg texts: String) = texts.forEach { compose.onNodeWithTag("result-result").assertTextContains(it, substring = true) }

    @Test fun dateArithmeticAndCountdownsReadTheDeviceClock() {
        val today = LocalDate.now()
        val target = today.plusWeeks(3)
        val year = if (target.year == today.year) "" else ", yyyy"
        result("today + 3 weeks", target.format(DateTimeFormatter.ofPattern("d MMMM$year", Locale.getDefault())))
        val christmas = LocalDate.of(today.year, 12, 25).let { if (it < today) it.plusYears(1) else it }
        val days = ChronoUnit.DAYS.between(today, christmas)
        result("days until 25 Dec", if (days == 1L) "1 day" else "$days days")
        result("2026-08-01 - 2026-07-24", "8 days")
    }

    @Test fun timeInACityMatchesTheClockAndEnterCopiesOnlyTheTime() {
        fun jakarta() = ZonedDateTime.now(ZoneId.of("Asia/Jakarta")).format(DateTimeFormatter.ofPattern("h:mm a", Locale.US))
        val before = jakarta()
        search("time in Jakarta")
        val shown = store.results().first().payload
        assertTrue(shown, shown == before || shown == jakarta())
        card(shown, "Jakarta")
        key(KeyEvent.KEYCODE_ENTER)
        assertClipboard(shown)
    }

    @Test fun clockConversionFollowsTheTwentyFourHourSetting() {
        result("5pm Jakarta in Tokyo", "7:00 PM")
        card("Tokyo")
        hours("24")
        result("5pm Jakarta in Tokyo ", "19:00")
    }

    @Test fun wordedPercentagesUnitsAndBasesAnswerAndCopy() {
        for ((query, expected) in listOf("450 + 20%" to "540", "450 - 20%" to "360", "10kg + 20%" to "12 kg", "20% off 100" to "80", "255 to hex" to "0xFF", "5 ft 3 in to cm" to "160.02 cm", "how many minutes in 2 hours" to "120 min")) {
            result(query, expected)
            key(KeyEvent.KEYCODE_ENTER)
            assertClipboard(expected)
        }
    }

    @Test fun theActionsMenuCopiesTheSameAnswerAndDatesDoNotChain() {
        result("5pm Jakarta in Los Angeles", if (losAngelesIsInSummerTime()) "3:00 AM" else "2:00 AM")
        val time = store.results().first().payload
        compose.onNodeWithTag("actions-button").performClick()
        compose.onNodeWithTag("inline-menu-search").assertIsFocused()
        key(KeyEvent.KEYCODE_ENTER)
        assertClipboard(time)
        key(KeyEvent.KEYCODE_ENTER, KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON)
        assertClipboard("5pm Jakarta in Los Angeles = $time")
        key(KeyEvent.KEYCODE_ENTER, KeyEvent.META_CTRL_ON)
        assertEquals("5pm Jakarta in Los Angeles", store.query)
    }
    /** Tokyo is eight or nine hours ahead of London, so the answer is always the next day. */
    @Test fun aDayNoteIsShownAndSpokenButNotCopied() {
        val time = if (ZoneId.of("Europe/London").rules.isDaylightSavings(java.time.Instant.now())) "1:00 AM" else "2:00 AM"
        result("5pm London in Tokyo", time)
        card("$time (tomorrow)", "London", "Tokyo")
        compose.onNodeWithTag("result-result").assertContentDescriptionEquals("5pm London in Tokyo, London. Result $time (tomorrow), Tokyo")
        key(KeyEvent.KEYCODE_ENTER)
        assertClipboard(time)
    }

    /** Also run at phone size with a 200% font, where six places need more than eight lines. */
    @Test fun everyListedPlaceIsWrittenOut() {
        search("1pm et in tokyo, seoul, sydney, auckland, melbourne, brisbane")
        compose.onNodeWithTag("result-result").assertExists()
        val texts = compose.onAllNodes(hasAnyAncestor(hasTestTag("result-result")) and SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult), useUnmergedTree = true).fetchSemanticsNodes()
        assertEquals(4, texts.size)
        for (node in texts) {
            val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            node.config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action!!(layouts)
            assertFalse(layouts.single().layoutInput.text.text, layouts.single().let { it.hasVisualOverflow || it.isLineEllipsized(it.lineCount - 1) })
        }
    }
    private fun losAngelesIsInSummerTime() = ZoneId.of("America/Los_Angeles").rules.isDaylightSavings(java.time.Instant.now())

    @Test fun ordinarySearchesStaySearches() {
        for (query in listOf("today", "time", "monday", "march madness", "time machine", "may bank", "nice time", "windows 11 to 10", "iphone 15 vs 16", "paris hotels"))
            normalSearch(query, scrollToWeb = true)
        compose.activityRule.scenario.onActivity { it.store.filter("Pinned") }
        search("days until 25 Dec")
        compose.onNodeWithTag("result-result").assertDoesNotExist()
    }
}
