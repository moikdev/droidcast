package dev.tinycast.android

import org.junit.Assert.*
import org.junit.Test

class MenuReaderTest {
    private class Fake(override var label: CharSequence? = null, private vararg val children: Fake?, override var isClickable: Boolean = false,
                       override var isLongClickable: Boolean = false, private val private: Boolean = false, override var isVisible: Boolean = true,
                       override var isEnabled: Boolean = true, override var checked: Boolean? = null, override val type: String = "View",
                       override var customActions: List<Pair<Int, CharSequence?>> = emptyList(), private val alive: Boolean = true) : ScreenElement {
        var asked = false
        var onRefresh: () -> Unit = {}
        override val isPrivate get() = private
        override val childCount get() = children.size.also { asked = true }
        override fun child(index: Int) = children[index]
        override fun refresh() = alive.also { onRefresh() }
    }
    private fun button(label: String?, vararg children: Fake?) = Fake(label, *children, isClickable = true)
    private fun read(vararg children: Fake?, now: () -> Long = { 0 }) = MenuReader(now).read(Fake(null, *children))
    private fun ScreenReading.rows() = found.map { (action, _) -> "${action.title}|${action.detail}|${action.kind}" }

    /** The menu entry a person has to find in Android 16. */
    @Test fun theStepsNameTheAndroidMenuThatAllowsTheService() = listOf("Allow restricted settings", "Eingeschränkte Einstellungen zulassen", "Permitir ajustes restringidos",
        "Autoriser les paramètres restreints", "制限付き設定を許可", "제한된 설정 허용", "Permitir configurações restritas", "Разрешить доступ к настройкам", "允许受限制的设置")
        .zip(listOf("en", "de", "es", "fr", "ja", "ko", "pt", "ru", "zh-Hans")).forEach { (name, tag) ->
            val shown = StringFiles.entries(tag).single { it.name == "mcp_in_android_settings_choose_droidcast_app" }.forms.values.single()
            assertTrue("$tag: $shown", name in shown)
        }

    @Test fun namesAControlFromItselfThenFromTheTextInsideIt() {
        val row = button(null, Fake("Network"), Fake(null, Fake("Mobile, Wi-Fi")), button("More"))
        assertEquals(listOf("Save||TAP", "Network|Mobile, Wi-Fi|TAP", "More|Network|TAP"), read(button(" Save\n"), row).rows())
    }

    @Test fun repeatedButtonsKeepTheTextTheyBelongTo() {
        val flat = read(Fake("Invoice"), button("Delete"), button("Archive"), Fake("Contract"), Fake("Draft"), button("Delete"))
        assertEquals(listOf("Delete|Invoice|TAP", "Archive|Invoice|TAP", "Delete|Contract, Draft|TAP"), flat.rows())
        val rows = read(Fake(null, Fake("Inbox")), Fake(null, Fake("Ann"), button("Reply")), Fake(null, button("Reply")))
        assertEquals("A row without text falls back to its section, never to the row before", listOf("Reply|Ann|TAP", "Reply|Inbox|TAP"), rows.rows())
    }

    @Test fun offersHoldAndCustomActionsSeparately() {
        val item = Fake("Mail", isClickable = true, isLongClickable = true, customActions = listOf(9 to "Archive", 10 to " ", 11 to null))
        assertEquals(listOf("Mail||TAP", "Mail||HOLD", "Archive|Mail|CUSTOM"), read(item).rows())
        assertEquals("An action name is enough", listOf("Pin||CUSTOM"), read(Fake(null, customActions = listOf(9 to "Pin"))).rows())
    }

    @Test fun leavesOutWhatCannotBeUsedOrNamed() {
        val off = button("Off").apply { isEnabled = false }
        val hidden = button("Hidden").apply { isVisible = false }
        assertTrue(read(off, hidden, button(null), button("  "), null).found.isEmpty())
    }

    @Test fun neverReadsPrivateFieldsOrAnythingInsideThem() {
        val inside = button("secret child")
        val field = object : ScreenElement by Fake("secret", inside, isClickable = true) {
            override val isPrivate = true
            override val label get() = error("read a private label")
            override val childCount get() = error("read private children")
            override val customActions get() = error("read private actions")
        }
        val root = object : ScreenElement by Fake() {
            override val childCount = 2
            override fun child(index: Int) = if (index == 0) button(null, Fake("Login")) else field
        }
        val reading = MenuReader { 0 }.read(root)
        assertEquals(listOf("Login||TAP"), reading.rows())
        assertFalse(inside.asked)
        assertTrue("A row holding only a private field has no name to show", read(button(null, Fake("secret", private = true))).found.isEmpty())
    }

    @Test fun aChangedNeighbourStateOrPlaceIsADifferentControl() {
        fun first(vararg nodes: Fake?) = read(*nodes).found.first { it.first.title == "Delete" }.first
        val before = first(button("Delete"), Fake("Invoice"))
        assertEquals(before, first(button("Delete"), Fake("Invoice")))
        assertNotEquals("Text after the button", before, first(button("Delete"), Fake("Contract")))
        assertNotEquals("Position", before, first(Fake(), button("Delete"), Fake("Invoice")))
        val switch = { on: Boolean -> read(button(null, Fake("Alerts"), Fake(null).apply { checked = on })).found.single().first }
        assertEquals(true, switch(true).checked); assertNotEquals(switch(true), switch(false))
        assertEquals("Screen text stays out of logs", "MenuAction", before.toString())
    }

    @Test fun checksTheLiveElementBeforeUse() {
        val action = read(button("Go")).found.single().first
        assertTrue(MenuReader.stillOffers(button("Go"), action))
        assertFalse(MenuReader.stillOffers(Fake("Go", isClickable = true, alive = false), action))
        assertFalse(MenuReader.stillOffers(button("Go").apply { isEnabled = false }, action))
        assertFalse(MenuReader.stillOffers(button("Go").apply { isVisible = false }, action))
        assertFalse(MenuReader.stillOffers(button("Go").apply { isClickable = false }, action))
        assertFalse(MenuReader.stillOffers(Fake("Go", isClickable = true, private = true), action))
        listOf("Pay", null).forEach { now ->
            assertFalse("A reused element that now says $now", MenuReader.stillOffers(button("Go").apply { onRefresh = { label = now } }, action))
        }
        val row = read(button(null, Fake("Network"))).found.single().first
        assertTrue("Named by the text inside it", MenuReader.stillOffers(button(null), row))
        val custom = read(Fake("Mail", customActions = listOf(9 to "Archive"))).found.single().first
        assertTrue(MenuReader.stillOffers(Fake("Mail", customActions = listOf(9 to "Archive")), custom))
        assertFalse("The same action on another message", MenuReader.stillOffers(Fake("Mail", customActions = listOf(9 to "Archive")).apply { onRefresh = { label = "Bank" } }, custom))
        assertFalse("Same number, different meaning", MenuReader.stillOffers(Fake("Mail", customActions = listOf(9 to "Delete")), custom))
    }

    @Test fun stopsAtItsLimitsAndSaysSo() {
        val many = read(*Array(5000) { button("Item $it") })
        assertTrue(many.truncated); assertTrue(many.found.size in 1..MenuReader.MAX_ELEMENTS)
        assertEquals("Item 0", many.found.first().first.title)

        val endless = object : ScreenElement by Fake("Loop") {
            override val childCount get() = Int.MAX_VALUE
            override fun child(index: Int) = this
        }
        assertTrue(MenuReader { 0 }.read(endless).truncated)
        val silent = object : ScreenElement by Fake() { override val childCount = Int.MAX_VALUE; override fun child(index: Int) = null }
        var time = 0L
        assertTrue("Missing children cannot outlast the clock", MenuReader { time++ }.read(silent).truncated)
        assertFalse(read(button("Small")).truncated)
        val actions = read(Fake("Row", customActions = List(500) { 100 + it to "Action $it" }))
        assertEquals(MenuReader.MAX_CUSTOM, actions.found.size); assertTrue(actions.truncated)
        val crowded = read(*Array(1000) { Fake("Row $it", customActions = List(20) { 100 + it to "Action $it" }) })
        assertEquals(MenuReader.MAX_ELEMENTS, crowded.found.size); assertTrue(crowded.truncated)
    }

    @Test fun cleansHostileLabels() {
        val title = read(button("Pay\u202E evil\u0000\n" + "x".repeat(100_000))).found.single().first.title
        assertTrue(title.startsWith("Pay evil x")); assertEquals(MenuReader.MAX_LABEL, title.length)
    }

    @Test fun searchPrefersNamesOverContextAndKeepsScreenOrderWhenEmpty() {
        val actions = read(Fake("Share settings"), button("Open"), button("Share")).found.map { it.first }
        assertEquals(actions, MenuReader.search(actions, " "))
        assertEquals(listOf("Share", "Open"), MenuReader.search(actions, "share").map { it.title })
        assertTrue(MenuReader.search(actions, "zzz").isEmpty())
    }
}
