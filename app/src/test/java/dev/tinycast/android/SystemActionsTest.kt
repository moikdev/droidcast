package dev.tinycast.android

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class SystemActionsTest {
    @get:Rule val english = EnglishText()

    private val commands get() = SystemActions.available(36).map(SystemAction::command)

    @Test fun volumeWalksTinycastsGridWhenAndroidHasAStepForEveryLine() {
        // Tinycast's own examples: from 37% up is 40% and down is 30%, and a level stored slightly off still moves.
        assertEquals(40, VolumeLevel.stepped(37, 100, up = true))
        assertEquals(30, VolumeLevel.stepped(37, 100, up = false))
        assertEquals(500, VolumeLevel.stepped(451, 1000, up = true))
        assertEquals(400, VolumeLevel.stepped(451, 1000, up = false))
    }

    @Test fun everyPressMovesAtLeastOneRealStepAndStopsAtTheEnds() {
        for (max in listOf(1, 5, 7, 15, 16, 20, 25, 30, 100, 150)) {
            for (index in 0..max) {
                val up = VolumeLevel.stepped(index, max, up = true)
                val down = VolumeLevel.stepped(index, max, up = false)
                if (index == max) assertEquals(max, up) else assertTrue("$index up of $max gave $up", up in index + 1..max)
                if (index == 0) assertEquals(0, down) else assertTrue("$index down of $max gave $down", down in 0 until index)
            }
        }
    }

    @Test fun percentagesUseTheNearestRealStep() {
        assertEquals(listOf(0, 4, 8, 11, 15), listOf(0, 25, 50, 75, 100).map { VolumeLevel.index(it, 15) })
        assertEquals(listOf(0, 27, 53, 73, 100), listOf(0, 4, 8, 11, 15).map { VolumeLevel.percent(it, 15) })
    }

    @Test fun onlyWholePercentagesAreAccepted() {
        mapOf("50" to 50, " 50 % " to 50, "0" to 0, "100%" to 100, "007" to 7).forEach { (text, value) -> assertEquals(text, value, VolumeLevel.parse(text)) }
        listOf("", " ", "%", "-1", "101", "12.5", "NaN", "50%%", "5 0", "1e1", "0x10", "99999999999999999999", "fifty", "50\u0000")
            .forEach { assertNull("“$it”", VolumeLevel.parse(it)) }
    }

    @Test fun reportsTheLevelThatWasReached() {
        assertEquals("Volume 53%", VolumeLevel.report(7, 8, 8, 15))
        assertEquals("Volume 53%, the closest step to 50%", VolumeLevel.report(3, 8, 8, 15, 50))
        assertEquals("Volume 100%", VolumeLevel.report(3, 15, 15, 15, 100))
        assertEquals("Volume is already at 100%", VolumeLevel.report(15, 15, 15, 15))
        assertEquals("Android kept the volume at 60%. Its own volume buttons may go higher.", VolumeLevel.report(9, 15, 9, 15, 100))
        assertEquals("Android kept the volume at 60%", VolumeLevel.report(9, 0, 9, 15, 0))
    }

    @Test fun idsStayTheSameBecausePinsAliasesShortcutsAndBackupsStoreThem() {
        assertEquals(listOf("play-pause", "next-track", "previous-track", "volume-up", "volume-down", "set-volume", "volume-0", "volume-25", "volume-50",
            "volume-75", "volume-100", "toggle-mute", "lock-screen", "power-menu", "toggle-do-not-disturb", "dismiss-notifications")
            .map { "system-action:$it" }, commands.map { it.id })
        assertTrue(commands.all { ShortcutRules.targetAllowed(it.id) && it.kind == Kind.COMMAND && it.alias.isEmpty() && it.subtitle.isNotBlank() })
        assertTrue(commands.all { it.icon in systemGlyphs })
        assertTrue("The palette draws its own outline for these names", systemGlyphs.none { it in setOf("play", "pause", "sound") })
        assertTrue(commands.none { action -> SystemSettings.commands().any { it.id == action.id } })
    }

    @Test fun lockScreenNeedsAndroid9() {
        assertFalse(SystemAction.LOCK_SCREEN in SystemActions.available(27))
        assertTrue(SystemAction.LOCK_SCREEN in SystemActions.available(28))
        assertEquals(SystemAction.entries.size - 1, SystemActions.available(26).size)
    }

    @Test fun tinycastsNamesFindTheAndroidReplacement() {
        val all = commands + SystemSettings.commands()
        mapOf("lock screen" to "system-action:lock-screen", "sleep displays" to "system-action:lock-screen", "restart" to "system-action:power-menu", "shut down" to "system-action:power-menu",
            "volume up" to "system-action:volume-up", "volume down" to "system-action:volume-down", "50%" to "system-action:volume-50",
            "toggle mute" to "system-action:toggle-mute", "unmute" to "system-action:toggle-mute", "next" to "system-action:next-track", "pause" to "system-action:play-pause",
            "dnd" to "system-action:toggle-do-not-disturb", "toggle bluetooth" to "system:bluetooth", "toggle system appearance" to "system:display",
            "show screen saver" to "system:screen-saver", "eject all disks" to "system:storage", "bluetooth" to "system:bluetooth", "sound" to "system:sound")
            .forEach { (query, id) -> assertEquals(query, id, CommandSearch.find(all, query, emptySet(), emptyMap()).firstOrNull()?.id) }
    }
}
