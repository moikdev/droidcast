package dev.tinycast.android

import android.view.KeyEvent
import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CalculatorMathDeviceTest : CalculatorDeviceFixture() {
    private fun card(vararg texts: String) = texts.forEach { compose.onNodeWithTag("result-result").assertTextContains(it, substring = true) }

    @Test fun moneyStatisticsAndWordsAnswer() {
        for ((query, expected) in listOf("85 + 20% split 3" to "34", "20% tip on 42" to "8.4", "average of 3, 4 and 8" to "5", "two plus three" to "5", "is 97 prime" to "true", "0.75 as fraction" to "3/4",
            "molar mass of H2O" to "18.015 g/mol", "a4 to hz" to "440 Hz", "2 cups butter to g" to "454 g", "60 mph * 2 h" to "120 mi", "1h 30m + 45m" to "135 min", "uppercase \"tiny\"" to "TINY")) result(query, expected)
        search("monthly payment on 200000 at 5% for 30 years")
        card("1,073.643246", "Monthly payment")
    }

    @Test fun largeNumbersAreGroupedOnTheCardAndPlainWhenCopiedOrContinued() {
        search("1200 * 1000")
        card("1,200,000", "1200 × 1000")
        key(KeyEvent.KEYCODE_ENTER)
        assertClipboard("1200000")
        key(KeyEvent.KEYCODE_ENTER, KeyEvent.META_CTRL_ON)
        assertEquals("= 1200000", store.query)
        card("1,200,000")
    }

    @Test fun aLoneAmountAnswersOnlyInCalculatorMode() {
        normalSearch("5ft", scrollToWeb = true)
        result("= 5ft", "1.524 m", "= 5ft")
        card("Feet", "Meters")
    }

    @Test fun moonHolidaysAreMarkedAsApproximate() {
        search("eid al-fitr 2027")
        card("March, 2027", "(±1 day)")
        assertFalse(store.results().first().payload.contains("±"))
    }

    @Test fun appAndProductNamesStaySearches() {
        for (query in listOf("prime video", "tax return", "split screen", "pixel 9 pro", "average joe", "round 2", "one plus 12", "2 of 3", "max", "x86", "4x4 trucks", "water bottle"))
            normalSearch(query, scrollToWeb = true)
    }

    @Test fun hostileTextLeavesTheSearchFieldResponsive() {
        for (query in listOf("(".repeat(256), "9^9^9^9^9^9", "2" + "^9".repeat(120), "1e15 choose 5e14", "sqrt(".repeat(50) + "1" + ")".repeat(50), "1" + "!".repeat(250), "molar mass of " + "(H".repeat(100))) {
            val start = android.os.SystemClock.uptimeMillis()
            search(query)
            assertTrue(query.take(20), android.os.SystemClock.uptimeMillis() - start < 5_000)
        }
        result("12x3", "36")
    }
}
