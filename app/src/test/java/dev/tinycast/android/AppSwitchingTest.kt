package dev.tinycast.android

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class AppSwitchingTest {
    @get:Rule val english = EnglishText()

    private val now = 1_800_000_000_000L
    private val hour = 3_600_000L
    private fun app(payload: String, title: String = payload) = Command("app:$payload", title, AppActions.OPEN, Kind.APP, "app", payload = payload)
    private fun order(apps: List<Command>, used: Map<String, Long>, main: (String) -> String? = { null }) =
        RecentApps.order(apps, used, now, main) { "Used ${(now - it) / hour} h ago" }

    @Test fun targetKeepsProfileApartFromComponent() {
        assertEquals(AppTarget("a.b/a.b.Main", null), AppTarget.parse("a.b/a.b.Main"))
        assertEquals(AppTarget("a.b/a.b.Main\$Inner", 10), AppTarget.parse(AppTarget.payload("a.b/a.b.Main\$Inner", 10)))
        assertEquals("a.b", AppTarget.parse("a.b/a.b.Main:u10").packageName)
        // A class that merely contains "u10" is not a profile.
        assertNull(AppTarget.parse("a.b/a.b.u10").profile)
        assertEquals("", AppTarget.parse("").packageName)
        assertTrue(ShortcutRules.targetAllowed("app:" + AppTarget.payload("a.b/a.b.Main\$Inner", 10)))
    }

    @Test fun recentAppsAreNewestFirstAndSayWhen() {
        val recent = order(listOf(app("a/M"), app("b/M"), app("c/M")), mapOf("a" to now - 5 * hour, "b" to now - hour, "other" to now))
        assertEquals(listOf("app:b/M", "app:a/M"), recent.map { it.id })
        assertEquals("Used 1 h ago", recent[0].subtitle)
        assertEquals("Used 1 h ago", recent[0].rowNote)
        assertTrue(recent.none { it.subtitle.contains("running", true) })
    }

    @Test fun neverUsedOldAndFutureTimesAreLeftOut() {
        val used = mapOf("a" to 0L, "b" to now - 8 * 24 * hour, "c" to now + hour, "d" to -1L, "e" to now)
        assertEquals(listOf("app:e/M"), order(listOf("a", "b", "c", "d", "e").map { app("$it/M") }, used).map { it.id })
    }

    @Test fun oneRowPerAppPrefersItsMainEntryAndSkipsOtherProfiles() {
        val apps = listOf(app("a/First"), app("a/Main"), app("a/Main:u10"), app("b/Only:u10"))
        val used = mapOf("a" to now, "b" to now)
        assertEquals(listOf("app:a/Main"), order(apps, used) { "a/Main" }.map { it.id })
        assertEquals(listOf("app:a/First"), order(apps, used) { "a/Hidden" }.map { it.id })
    }

    @Test fun aWorkCopyIsNeverTheAppOfThisProfile() {
        // Sorted by title, "Work YouTube" comes before "YouTube".
        val apps = listOf(app("a/M:u10", "Work YouTube"), app("a/M", "YouTube"))
        assertEquals(listOf("YouTube"), apps.ofThisProfile().map { it.title })
    }

    @Test fun viewKeepsItsOrderUntilSearched() {
        val view = AppView("Recently used", listOf(app("z/M", "Zoo"), app("c/M", "Clock")), "")
        assertEquals(listOf("Zoo", "Clock"), view.results(" ").map { it.title })
        assertEquals(listOf("Clock"), view.results("clo").map { it.title })
        assertTrue(view.results("nothing").isEmpty())
    }

    @Test fun onlyCatalogRowsCanBeSaved() {
        assertTrue(Command(AppActions.SHORTCUT + "any id {%", "x", "").isTransient)
        assertTrue(Command("web", "x", "").isTransient)
        assertFalse(app("a/M").isTransient)
        AppActions.commands().forEach { assertFalse(it.isTransient); assertTrue(ShortcutRules.targetAllowed(it.id)) }
        assertNull(app("a/M").rowNote)
        assertEquals("App shortcut", Command(AppActions.SHORTCUT + "x", "x", "Clock").rowNote)
    }

    @Test fun sideBySideNeedsTwelveLAndSplitScreenSupport() {
        assertTrue(AppActions.canPair(32, lowRam = false))
        assertFalse(AppActions.canPair(31, lowRam = false))
        assertFalse(AppActions.canPair(36, lowRam = true))
    }

    @Test fun pairsOfferOtherAppsOfThisProfileRecentFirst() {
        val apps = listOf(app("a/M"), app("b/M"), app("c/M"), app("c/M:u10")).map { it.copy(alias = "x") }
        val pairs = AppActions.pairs(apps[0].copy(id = "app-beside"), listOf(apps[2].copy(subtitle = "Used just now")), apps)
        assertEquals(listOf("app-pair:a/M|c/M", "app-pair:a/M|b/M"), pairs.map { it.id })
        assertEquals("Used just now", pairs[0].rowNote)
        assertEquals("c/M", pairs[0].payload)
        assertTrue(pairs.all { it.isTransient })
        assertEquals("An alias finds the app here too", 2, AppView("", pairs, "").results("x").size)
    }
}
