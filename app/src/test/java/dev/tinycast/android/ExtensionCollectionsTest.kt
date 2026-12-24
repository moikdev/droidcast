package dev.tinycast.android

import dev.tinycast.android.extensions.*
import java.time.Instant
import java.time.ZoneOffset
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ExtensionCollectionsTest {
    @get:Rule val english = EnglishText()
    private val now = Instant.parse("2026-12-23T12:00:00Z")

    @Test fun lateSearchEchoesNeverUndoNewerTypingButRealChangesApply() {
        val echo = SearchEcho()
        echo.sent("a"); echo.sent("ab"); echo.sent("abc")
        assertNull(echo.receive("a", "a", "abc")); assertNull(echo.receive("a", "a", "abc")); assertNull(echo.receive("abc", "abc", "abc"))
        assertEquals("", echo.receive("", "abc", "abc"))
        assertNull(echo.receive(null, "abc", "")); assertEquals("preset", echo.receive("preset", null, ""))
        echo.sent("draft"); assertEquals("DRAFT", echo.receive("DRAFT", "draft", "draft"))
    }
    @Test fun aTransformedSearchWaitsForTheAnswerToTheNewestTyping() {
        val echo = SearchEcho()
        echo.sent("a"); echo.sent("ab")
        assertNull(echo.receive("A", "a", "ab")); assertEquals("AB", echo.receive("AB", "ab", "ab"))
    }
    @Test fun accessoriesKeepTextTagsDatesIconsAndSpokenHints() {
        val row = JSONObject("""{"props":{"accessories":[{"text":"12"},{"tag":{"value":"Open","color":"raycast-green"},"icon":"star-16"},
            {"date":{"${'$'}date":"2026-12-22T11:00:00.000Z"}},{"tag":{"value":{"${'$'}date":"2026-12-23T14:30:00Z"},"color":"#f00"},"tooltip":"Due"},
            {"icon":"clock-16","tooltip":"Later"},{"text":null},{"text":{"value":null}},{},{"text":7}]}}""")
        val found = rowAccessories(row, now, ZoneOffset.UTC)
        assertEquals(listOf("12", "Open", "1d", "in 2h", "", "7"), found.map { it.text })
        assertEquals(listOf(false, true, false, true, false, false), found.map { it.tag })
        assertEquals("in 2h, Due", found[3].description); assertEquals("Later", found[4].description); assertTrue(found[2].description.contains("2026"))
        assertEquals("star-16", found[1].icon); assertEquals("raycast-green", found[1].color)
    }
    @Test fun aDateOutsideTheCalendarIsLeftOut() {
        val row = JSONObject("""{"props":{"accessories":[{"date":{"${'$'}date":"+1000000000-12-31T23:59:59Z"}},{"date":{"${'$'}date":"-1000000000-01-01T00:00:00Z"}},{"text":"kept"}]}}""")
        assertEquals(listOf("kept"), rowAccessories(row, now, ZoneOffset.UTC).map { it.text })
    }
    @Test fun aTooltipThatAlreadySaysTheValueIsNotRepeated() {
        fun spoken(json: String) = rowAccessories(JSONObject("""{"props":{"accessories":[$json]}}""")).single().description
        assertEquals("42, Votes", spoken("""{"text":"42","tooltip":"Votes"}""")); assertEquals("42 votes", spoken("""{"text":"42","tooltip":"42 votes"}"""))
        assertEquals("4, 42 votes", spoken("""{"text":"4","tooltip":"42 votes"}""")); assertEquals("42", spoken("""{"text":"42","tooltip":" "}"""))
    }
    @Test fun theSameNumberOfRowsMayAskAgainAfterAnotherSearchOrPage() {
        val pages = PageRequests()
        assertTrue(pages.waiting("", 20)); pages.ask("", 20); assertFalse(pages.waiting("", 20))
        assertTrue(pages.waiting("", 40)); assertTrue("Back to one page after a reload", pages.waiting("", 20))
        pages.ask("a", 20); assertFalse(pages.waiting("a", 20)); assertTrue(pages.waiting("b", 20)); assertTrue(pages.waiting("a", 20))
        pages.ask("", 40); assertTrue(pages.waiting("", 20)); assertFalse("Rows that only shrank and returned do not ask twice", pages.waiting("", 40))
    }
    private fun listRows(vararg ids: Int) = ids.map { JSONObject().put("id", it).put("type", "List.Item").put("props", JSONObject().put("id", "row$it")) }
    @Test fun theChosenRowStaysChosenWhileOthersArriveOrLeave() {
        val state = ExtensionListState(); val root = node("List", "0")
        val first = listRows(1, 2, 3); assertEquals("Without a choice the first row", 0, state.selected(listRows(9, 1)))
        state.choose(1, first); state.adopt(root, first)
        val more = listRows(8, 9, 1, 2, 3); assertEquals(3, state.selected(more)); state.adopt(root, more)
        state.adopt(root, emptyList()); assertEquals(3, state.selected(more))
        assertEquals("The next row takes the place of a missing one", 3, state.selected(listRows(8, 9, 1, 3)))
        state.startOver(); assertEquals(0, state.selected(more))
        state.adopt(node("List", "0", JSONObject("""{"selectedItemId":"row3"}""")), more); assertEquals(1, state.selected(listRows(1, 3)))
    }
    @Test fun relativeDatesCoverEveryUnitInBothDirections() {
        fun at(seconds: Long) = relativeDate(now.plusSeconds(seconds), now)
        assertEquals("now", at(-59)); assertEquals("1m", at(-60)); assertEquals("59m", at(-3599)); assertEquals("23h", at(-86_399))
        assertEquals("6d", at(-6 * 86_400L)); assertEquals("1w", at(-7 * 86_400L)); assertEquals("1mo", at(-30 * 86_400L))
        assertEquals("12mo", at(-364 * 86_400L)); assertEquals("2y", at(-730 * 86_400L)); assertEquals("in 5m", at(300))
    }
    private fun node(type: String, id: String, props: JSONObject = JSONObject(), vararg children: JSONObject) =
        JSONObject().put("type", type).put("id", id).put("props", props).put("children", JSONArray(children.toList()))
    @Test fun gridSectionsOverrideTheRootGeometry() {
        val root = node("Grid", "0", JSONObject("""{"columns":5,"aspectRatio":"16/9","inset":"sm"}"""),
            node("Grid.Section", "1", JSONObject("""{"columns":3,"fit":"fill","aspectRatio":"2/3","inset":"lg"}"""), node("Grid.Item", "2")),
            node("Grid.Section", "3", JSONObject("""{"columns":null}"""), node("Grid.Item", "4")))
        val geometry = gridSections(root, "").map { gridGeometry(root, it, 800f) }
        assertEquals(listOf(GridGeometry(3, 2f / 3, true, "lg"), GridGeometry(5, 16f / 9, false, "sm")), geometry)
        assertEquals(listOf(1, 1), gridSections(root, "").map { gridGeometry(root, it, 90f).columns })
    }
    @Test fun everyColumnCountDividesTheSharedTracks() {
        for (a in 1..8) for (b in 1..8) gridTracks(listOf(a, b)).let { assertEquals(0, it % a); assertEquals(0, it % b) }
        assertEquals(840, gridTracks((1..8).toList())); assertEquals(1, gridTracks(emptyList()))
    }
    @Test fun columnsStayWithinAPixelWithAnyTrackCount() {
        for (width in listOf(320, 1001, 1077)) for (columns in listOf(listOf(5, 2, 3), (1..8).toList())) {
            val tracks = evenTracks(width, gridTracks(columns)); assertEquals(width, tracks.sum())
            for (count in columns) tracks.chunked(tracks.size / count).map { it.sum() }.let { assertTrue("$width/$count: $it", it.max() - it.min() <= 1) }
        }
    }
    @Test fun verticalMovesKeepTheirPlaceAcrossDifferentColumnCounts() {
        val sizes = listOf(6, 4); val columns = listOf(6, 2)
        assertEquals(6, gridMove(2, GridMove.DOWN, sizes, columns)); assertEquals(7, gridMove(3, GridMove.DOWN, sizes, columns))
        assertEquals(3, gridMove(7, GridMove.UP, sizes, columns)); assertEquals(8, gridMove(6, GridMove.DOWN, sizes, columns))
    }
    @Test fun rowsKnowTheirSectionAndLooseRowsHaveNone() {
        val root = node("List", "0", JSONObject(), node("List.Item", "1"), node("List.Section", "2", JSONObject("""{"title":"Docs"}"""), node("List.Item", "3")))
        assertEquals(mapOf("3" to "Docs"), listRowSections(root).mapValues { it.value.props().optString("title") })
    }
    @Test fun aViewWithoutANativeCounterpartIsNamed() {
        fun tree(vararg children: JSONObject) = JSONObject().put("children", JSONArray(listOf(node("__screen", "1", JSONObject().put("active", true), *children))))
        assertEquals("MenuBarExtra", unsupportedView(tree(node("MenuBarExtra", "2"))))
        assertNull(unsupportedView(tree(node("List", "2")))); assertNull(unsupportedView(tree())); assertNull(unsupportedView(null))
    }
}
