package dev.tinycast.android

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.time.Instant

class CalculatorHistoryTest {
    @get:Rule val english = EnglishText()
    private val saved = Instant.parse("2026-12-23T09:30:15.250Z").toEpochMilli()
    private fun item(question: String, answer: String = "42", copy: String = answer, at: Long = saved, pinned: Boolean = false) = SavedCalculation(question, answer, copy, at, pinned)
    private fun many(count: Int, pinned: Boolean = false, prefix: String = "q") = (count downTo 1).map { item("$prefix$it", at = saved + it, pinned = pinned) }

    @Test fun aRepeatMovesToTheTopWithItsNewDateAndKeepsItsPin() {
        val first = CalculationRules.record(listOf(item("1 + 1", "2"), item("6 x 7", pinned = true)), item("= 6 x 7", at = saved + 5))
        assertEquals(listOf(item("= 6 x 7", at = saved + 5, pinned = true), item("1 + 1", "2")), first)
        assertEquals("6 x 7 = 42", first[0].calculation)
    }

    @Test fun aNewAnswerToTheSameQuestionNeverReplacesTheOldOne() {
        val yesterday = item("100 usd to eur", "92.10 EUR", "92.1")
        val today = item("100 usd to eur", "91.80 EUR", "91.8", saved + 86400000)
        assertEquals(listOf(today, yesterday), CalculationRules.record(listOf(yesterday), today))
        // The same card with a different exact value is a different answer too.
        assertEquals(2, CalculationRules.record(listOf(yesterday), yesterday.copy(copy = "92.1000001")).size)
        // Moving text between the fields must not make two entries look the same.
        assertNotEquals(item("ab", "c", "d").key, item("a", "bc", "d").key)
    }

    @Test fun onlyTheNewest200StayAndPinnedAnswersAreKept() {
        val old = item("oldest", at = 1, pinned = true)
        val full = many(200) + old
        val next = CalculationRules.record(full, item("new", at = saved + 999))
        assertEquals(201, next.size); assertEquals("new", next.first().question)
        assertTrue(old in next); assertFalse(next.any { it.question == "q1" }); assertTrue(next.any { it.question == "q2" })
    }

    @Test fun emptyAndOversizeTextIsNotSaved() {
        val refused = listOf(item(""), item(" = "), item("usd", ""), item("usd", "Loading", ""), item("1", copy = " "), item("9".repeat(513)), item("1", "9".repeat(2049)), item("1", "9", "9".repeat(2049)), item("1", at = -1), item("1", at = Long.MAX_VALUE))
        refused.forEach { assertEquals(it.toString().take(80), emptyList<SavedCalculation>(), CalculationRules.record(emptyList(), it)) }
        assertEquals(1, CalculationRules.record(emptyList(), item("9".repeat(512), "9".repeat(2048))).size)
    }

    @Test fun searchFindsQuestionsAndAnswersWithPinnedFirst() {
        val items = listOf(item("12 × 3", "36"), item("5 km to mi", "3.106855961 mi"), item("100 usd to eur", "1,234.50 EUR", "1234.5", pinned = true))
        fun find(query: String) = CalculationRules.search(items, query).map { it.question }
        assertEquals(listOf("100 usd to eur", "12 × 3", "5 km to mi"), find("  "))
        assertEquals(listOf("12 × 3"), find("12x3")); assertEquals(listOf("12 × 3"), find("12 * 3"))
        assertEquals(listOf("5 km to mi"), find("MI 3.1068"))
        assertEquals(listOf("100 usd to eur"), find("1234.5")); assertEquals(listOf("100 usd to eur"), find("1,234"))
        assertEquals(emptyList<String>(), find("usd 36"))
        assertEquals("A word never joins the question to its answer", emptyList<String>(), find("336"))
    }

    @Test(timeout = 5000) fun aLargePasteIntoSearchIsNotWorkedThrough() {
        val full = many(300).map { it.copy(answer = "0".repeat(2047) + "9") }
        assertEquals(emptyList<SavedCalculation>(), CalculationRules.search(full, "9 ".repeat(100_000)))
        assertEquals(300, CalculationRules.search(full, "9 ".repeat(256)).size)
    }

    @Test fun storageKeepsExactTextAndSkipsOnlyDamagedEntries() {
        val items = listOf(item("1 / 3e12", "3.333333333e-13"), item("days until 25 Dec", "2 days\n(Friday) \"≈\"", "2 days", pinned = true))
        val raw = CalculationRules.encode(items)
        assertEquals(items, CalculationRules.load(raw.toString()))
        raw.put(JSONObject().put("question", "broken")).put("text").put(raw.getJSONObject(0))
        assertEquals(items, CalculationRules.load(raw.toString()))
        listOf(null, "", "{}", "[", "null").forEach { assertEquals(emptyList<SavedCalculation>(), CalculationRules.load(it)) }
    }

    @Test fun backupsRejectAnythingUnexpected() {
        val good = CalculationRules.encode(listOf(item("6 x 7"), item("1 + 1", "2")))
        fun copy() = JSONArray(good.toString())
        assertEquals(2, CalculationRules.decodeBackup(copy()).size)
        fun rejects(name: String, edit: (JSONObject) -> Unit) = assertThrows(name, IllegalArgumentException::class.java) {
            CalculationRules.decodeBackup(copy().also { edit(it.getJSONObject(0)) })
        }
        rejects("missing") { it.remove("copy") }
        rejects("unknown") { it.put("command", "app:evil") }
        rejects("type") { it.put("answer", 42) }
        rejects("null") { it.put("question", JSONObject.NULL) }
        rejects("blank") { it.put("question", "= ") }
        rejects("long question") { it.put("question", "9".repeat(513)) }
        rejects("long answer") { it.put("copy", "9".repeat(2049)) }
        for (pin in listOf(2, -1, true, "1", 1.5)) rejects("pin $pin") { it.put("pinned", pin) }
        for (date in listOf("", "yesterday", "2026-12-23", "1969-12-31T23:59:59Z", "+10000-01-01T00:00:00Z", "+1000000000-12-31T23:59:59Z")) rejects(date) { it.put("savedAt", date) }
        rejects("duplicate") { it.put("question", "= 1 + 1").put("answer", "2").put("copy", "2") }
        assertThrows(Exception::class.java) { CalculationRules.decodeBackup(JSONArray().put("text")) }
        assertThrows(IllegalArgumentException::class.java) { CalculationRules.decodeBackup(CalculationRules.encode(many(301))) }
        assertThrows(IllegalArgumentException::class.java) { CalculationRules.decodeBackup(CalculationRules.encode(many(101, pinned = true))) }
        assertEquals(300, CalculationRules.decodeBackup(CalculationRules.encode(many(300))).size)
    }

    private fun plan(old: List<SavedCalculation>, incoming: List<SavedCalculation>, policy: RestorePolicy = RestorePolicy.MERGE, selected: BackupCategory = BackupCategory.CALCULATIONS) =
        BackupPlanner.plan(BackupData(calculations = old), BackupDocument(BackupData(calculations = incoming), setOf(BackupCategory.CALCULATIONS, BackupCategory.NOTES)), setOf(selected), policy, emptyMap())

    @Test fun mergingAddsOnlyNewAnswersInDateOrder() {
        val mine = listOf(item("6 x 7", at = saved + 10, pinned = true), item("1 + 1", "2", at = saved))
        val incoming = listOf(item("= 6 x 7", at = saved + 99), item("2 + 2", "4", at = saved + 5))
        val merged = plan(mine, incoming)
        assertEquals(listOf(mine[0], incoming[1], mine[1]), merged.data.calculations)
        assertEquals("1 1 0", "${merged.added} ${merged.skipped} ${merged.removed}")
        assertEquals("Backup restored · 1 item applied, 1 duplicate kept", merged.completionMessage())
        val again = plan(merged.data.calculations, incoming)
        assertEquals(merged.data.calculations, again.data.calculations); assertEquals(0, again.added)
    }

    @Test fun mergingStaysWithinTheLimitsAndReportsWhatIsDropped() {
        val merged = plan(many(200), many(3, prefix = "new").map { it.copy(savedAt = it.savedAt + 1000) } + item("ancient", at = 5))
        assertEquals(200, merged.data.calculations.size)
        assertEquals("3 0 3", "${merged.added} ${merged.skipped} ${merged.removed}")
        assertThrows(IllegalArgumentException::class.java) { plan(many(100, true), many(1, true, "new")) }
    }

    @Test fun replacingAndLeavingOutTheCategory() {
        val mine = listOf(item("6 x 7")); val incoming = listOf(item("1 + 1", "2"))
        val replaced = plan(mine, incoming, RestorePolicy.REPLACE)
        assertEquals(incoming, replaced.data.calculations); assertEquals(1, replaced.removed)
        assertEquals(mine, plan(mine, incoming, RestorePolicy.REPLACE, BackupCategory.NOTES).data.calculations)
    }
}
