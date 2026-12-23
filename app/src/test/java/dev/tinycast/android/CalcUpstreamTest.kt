package dev.tinycast.android

import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.*
import org.junit.Test

class CalcUpstreamTest {
    private data class Case(val area: String, val query: String, val kind: String, val expected: String, val clock: CalcClock)

    private val cases = checkNotNull(javaClass.getResourceAsStream("/calculator/upstream-cases.tsv")).bufferedReader().readLines().filter { !it.startsWith("#") }.map { line ->
        val f = line.split('\t').map { it.replace("\\t", "\t").replace("\\n", "\n").replace("\\r", "\r") }
        val locale = f[7].ifEmpty { "en_US" }
        Case(f[0], f[1], f[2], if (f[2] == "badges") "${f[3]} → ${f[4]}" else f[3],
            CalcClock(Instant.parse(f[5].ifEmpty { "2026-07-24T00:18:00Z" }).atZone(ZoneId.of(f[6].ifEmpty { "UTC" })), Locale.forLanguageTag(locale.substringBefore('@').replace('_', '-')),
                if ("@hours=" in locale) locale.endsWith("h23") else locale.startsWith("en_GB")))
    }

    private fun answer(case: Case, prefix: String = ""): String {
        val it = Calculator.evaluateSearch(prefix + case.query, case.clock) ?: return ""
        return when (case.kind) { "copy" -> it.copy; "expression" -> it.expression; "badges" -> it.badges?.let { (a, b) -> "$a → $b" }.orEmpty(); else -> it.result }
    }

    @Test fun report() {
        val misses = cases.mapNotNull { c -> val a = answer(c); val ok = if (c.kind == "error" || c.kind == "none") a == "" else a.equals(c.expected, ignoreCase = c.kind == "badges"); if (ok) null else listOf(c.area, c.kind, c.query, c.expected, a, if (answer(c, "= ") == c.expected) "WITH =" else "") }
        File(System.getProperty("java.io.tmpdir"), "calc-misses.tsv").writeText(misses.joinToString("\n") { it.joinToString("\t") })
        val asks = File(System.getProperty("java.io.tmpdir"), "calc-ask.txt")
        if (asks.exists()) File(asks.parentFile, "calc-answers.txt").writeText(asks.readLines().joinToString("\n") { q -> val a = Calculator.evaluateSearch(q, cases[0].clock); "$q\t${a?.result ?: "-"}\t${a?.copy.orEmpty()}\t${a?.badges?.first.orEmpty()}\t${a?.badges?.second.orEmpty()}" })
        println("MISSES ${misses.size} of ${cases.size} " + cases.groupBy { it.area }.mapValues { (a, c) -> "${misses.count { it[0] == a }}/${c.size}" })
        println("CASES " + cases.groupBy { it.kind }.mapValues { (a, c) -> "${misses.count { it[1] == a }}/${c.size}" })
    }
}
