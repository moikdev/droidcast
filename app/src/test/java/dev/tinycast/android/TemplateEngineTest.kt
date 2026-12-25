package dev.tinycast.android

import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.Locale
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Cases mirror Tinycast's SnippetsTests+Templates.swift; bounds and device patterns are Android's. */
class TemplateEngineTest {
    @get:Rule val english = EnglishText()

    private val now = ZonedDateTime.of(2026, 7, 24, 13, 5, 0, 0, ZoneOffset.UTC)
    private fun context(clipboard: List<String> = listOf("  newest  ", "older", "oldest"), selection: String = "picked",
                        uuid: () -> String = { "uuid" }, time: String? = null, dateTime: String? = null) =
        TemplateEngine.Context({ clipboard.getOrElse(it) { "" } }, selection, now, Locale.US, uuid, time, dateTime)
    private fun expand(text: String, values: Map<String, String> = emptyMap(), context: TemplateEngine.Context = context()) =
        TemplateEngine.expand(text, context, values)
    private fun snippet(id: String, body: String, title: String = id, keyword: String = "") = SavedItem(id, title, body, keyword)
    // JDK versions differ on the space before AM/PM.
    private fun plain(text: String) = text.replace('\u202F', ' ')

    @Test fun datesUseTheRequestedStyleOffsetAndLocale() {
        mapOf(
            "{date}" to "Jul 24, 2026", "{time}" to "1:05 PM", "{day}" to "Friday",
            """{date offset="+1d"}""" to "Jul 25, 2026", "{day offset=-3d}" to "Tuesday",
            """{date offset="+2y +5M"}""" to "Dec 24, 2028", """{time offset="+3h +30m"}""" to "4:35 PM",
            """{date locale="fr-FR"}""" to "24 juil. 2026", """{date offset="-1d" format="yyyy-MM-dd"}""" to "2026-07-23",
            "{date format=yyyy-MM-dd}" to "2026-07-24", "{date format=MMMM d, yyyy}" to "July 24, 2026",
            "{date format=MMM d offset=+1d}" to "Jul 25", "{date offset=+1d format=MMM d}" to "Jul 25",
            """{date format="yyyy|MM"}""" to "2026|07", "{date format=\u201Cyyyy|MM\u201D}" to "2026|07",
            "{DATE format=yyyy}" to "2026"
        ).forEach { (template, expected) -> assertEquals(template, expected, plain(expand(template).text)) }
        assertTrue(plain(expand("{datetime}").text).let { it.startsWith("Jul 24, 2026") && it.endsWith("1:05 PM") })
    }

    @Test fun devicePatternsHonorTheClockSettingUnlessATemplateNamesALocale() {
        val device = context(time = "HH:mm", dateTime = "MMM d, yyyy, HH:mm")
        assertEquals("13:05", expand("{time}", context = device).text)
        assertEquals("Jul 24, 2026, 13:05", expand("{datetime}", context = device).text)
        assertEquals("1:05 PM", plain(expand("{time locale=en-US}", context = device).text))
        assertEquals("1:05 PM", plain(expand("{time}", context = context(time = "not a pattern")).text))
    }

    @Test fun invalidPlaceholdersStayLiteral() {
        listOf(
            """{date offset="+1w"}""", """{date offset="d"}""", """{date format="yyyy" locale="fr-FR"}""", "{date format=}",
            "{clipboard offset=-1}", "{clipboard | shout}", "{cursor | uppercase}", """{argument name="Tone" options=", "}""",
            "{date format=\u201Cyyyy}", "{weather}", """{date style="long"}""", """{date offset="+1d" offset="+2d"}""",
            """{date format="yyyy}""", "{uuid offset=1}", "{selection offset=1}", "{snippet:}", "{snippet:A | trim}",
            "{date format=JJJJ}", "{", "}", "{}", "{{}}", "{date", """{argument name="bad\q"}"""
        ).forEach { assertEquals(it, expand(it).text) }
    }

    @Test fun clipboardSelectionAndModifiers() {
        mapOf(
            "{clipboard}" to "  newest  ", "{clipboard offset=1}|{clipboard offset=2}" to "older|oldest", "{clipboard offset=9}" to "",
            "{selection | uppercase}|{selection | lowercase}" to "PICKED|picked", "{selectedText}" to "picked",
            "{clipboard | trim}" to "newest", "{clipboard | trim | uppercase}" to "NEWEST", "{clipboard | raw}" to "  newest  "
        ).forEach { (template, expected) -> assertEquals(template, expected, expand(template).text) }
        assertEquals("a%20b%2Fc%3Fd%26e%3Df~g-h%C3%A9", expand("{argument name=U | percent-encode}", mapOf("U" to "a b/c?d&e=f~g-hé")).text)
        assertEquals("a\\\"b\\\\c\\nd\\u0001", expand("{argument name=J | json-stringify}", mapOf("J" to "a\"b\\c\nd\u0001")).text)
    }

    @Test fun contextReadsAreReportedAndClipboardIsLazy() {
        var reads = 0
        val lazy = TemplateEngine.Context({ reads++; "clip" }, "", now, Locale.US, { "id" })
        TemplateEngine.expand("{date} {selection}", lazy).let { assertTrue(it.readsSelection); assertFalse(it.readsClipboard) }
        assertEquals(0, reads)
        assertTrue(TemplateEngine.expand("{clipboard}", lazy).readsClipboard)
        assertEquals(1, reads)
        val child = snippet("b", "> {selection}")
        val root = snippet("a", "{snippet:b}")
        assertTrue(TemplateEngine.expand(root, listOf(root, child), context()).readsSelection)
    }

    @Test fun eachUuidTokenDrawsItsOwnValue() {
        var count = 0
        assertEquals("uuid-1|uuid-2", expand("{uuid}|{uuid}", context = context(uuid = { "uuid-${++count}" })).text)
    }

    @Test fun argumentsReportNamesChoicesDefaultsAndRequiredness() {
        val tone = expand("""{argument name="Tone" default="happy"}""")
        assertEquals("happy", tone.text); assertTrue(tone.missing.isEmpty())
        assertEquals(listOf(TemplateEngine.Argument("Tone", emptyList(), "happy", false)), tone.arguments)
        assertEquals("sad", expand("""{argument name="Tone" default="happy"}""", mapOf("Tone" to "sad")).text)
        assertEquals(listOf(TemplateEngine.Argument("Tone", listOf("happy", "sad"), null, true)),
            expand("""{argument name="Tone" options="happy, sad"}""").arguments)
        assertTrue(expand("""{argument name="Tone" default="happy"}/{argument name="Tone"}""").arguments.single().required)
        assertEquals(listOf("Repo", "Branch"), expand("{argument name=Repo}/{argument name=Branch}?{argument name=Repo}").missing)
        assertEquals("Argument", expand("{argument}").missing.single())
        assertEquals("hi", expand("{query}", mapOf("Argument" to "hi")).text)
        assertEquals("Say \"hi\"", expand("{argument name=\u201CSay \"hi\"\u201D}").missing.single())
    }

    @Test fun suppliedAndCapturedValuesNeverBecomeTokens() {
        val hostile = context(clipboard = listOf("{date} 📋"), selection = "{cursor} selected")
        val template = "C:{clipboard}|S:{selection}|{argument name=First}|{argument}"
        val missing = expand(template, context = hostile)
        assertEquals("C:{date} 📋|S:{cursor} selected|{argument name=First}|{argument}", missing.text)
        val filled = expand(template, mapOf("First" to "{clipboard}", "Argument" to "{cursor}"), hostile)
        assertEquals("C:{date} 📋|S:{cursor} selected|{clipboard}|{cursor}", filled.text)
        assertNull(filled.cursor); assertTrue(filled.missing.isEmpty())
    }

    @Test fun referencesPreferNamesThenKeywordsWithStableOrder() {
        val root = snippet("m", "{snippet:cHiLd}|{snippet:!kEy}|{snippet name=\"Child\"}|{snippet:missing}")
        val all = listOf(snippet("z", "Z", "Child"), snippet("k", "K", "Other", "!Key"), root, snippet("a", "A", "Child", "!CHILD"))
        assertEquals("A|K|A|{snippet:missing}", TemplateEngine.expand(root, all, context()).text)
    }

    @Test fun nestedArgumentsAndCursorFollowExpandedOrder() {
        val child = snippet("c", "{argument name=Nested}|{argument name=Root}{cursor}é{cursor}", "Child")
        val root = snippet("r", "🙂{argument name=Root}{snippet:Child}{argument name=Last}{cursor}")
        val result = TemplateEngine.expand(root, listOf(root, child), context(), mapOf("Root" to "R", "Nested" to "N", "Last" to "L"))
        assertEquals("🙂RN|RéL", result.text); assertEquals("🙂RN|R".length, result.cursor)
        assertEquals(listOf("Root", "Nested", "Last"), result.arguments.map { it.name })
    }

    @Test fun cyclesAndDepthLeaveTheReferenceVisible() {
        val a = snippet("a", "{snippet:B}", "A"); val b = snippet("b", "{snippet:A}", "B")
        assertEquals("{snippet:A}", TemplateEngine.expand(a, listOf(a, b), context()).text)
        val self = snippet("s", "x{snippet:s}")
        assertEquals("x{snippet:s}", TemplateEngine.expand(self, listOf(self), context()).text)
        val chain = (0..6).map { snippet("s$it", if (it == 6) "End" else "{snippet:S${it + 1}}", "S$it") }
        assertEquals("{snippet:S6}", TemplateEngine.expand(chain[0], chain, context()).text)
    }

    @Test(timeout = 10_000) fun fanOutOversizeAndBraceFloodsAreBounded() {
        // 50^5 references, with and without output.
        for (leaf in listOf("", "text")) {
            val wide = (0..5).map { snippet("w$it", if (it == 5) leaf else "{snippet:W${it + 1}}".repeat(50), "W$it") }
            assertThrows(TemplateEngine.TooLarge::class.java) { TemplateEngine.expand(wide[0], wide, context()) }
        }
        assertThrows(TemplateEngine.TooLarge::class.java) {
            expand("{clipboard}{clipboard}{clipboard}", context = context(clipboard = listOf("x".repeat(100_000))))
        }
        assertThrows(TemplateEngine.TooLarge::class.java) {
            expand("{clipboard" + " | percent-encode".repeat(40) + "}", context = context(clipboard = listOf("%".repeat(100_000))))
        }
        val flood = "{".repeat(65_000) + "}".repeat(65_000)
        assertEquals(flood, expand(flood).text)
        val open = "{".repeat(130_000)
        assertEquals(open, expand(open).text)
    }

    @Test(timeout = 5_000) fun aFullLibraryOfNearIdenticalNamesResolvesQuickly() {
        val names = (0 until 1_997).map { snippet("n%04d".format(it), "{cursor}", "a".repeat(500) + "%04d".format(it)) }
        val mid = snippet("y", "{snippet:${"A".repeat(500)}1996}".repeat(99), "Mid")
        val root = snippet("x", "{snippet:Mid}".repeat(100), "Root")
        val all = names + mid + root
        val library = TemplateEngine.Library(all)
        repeat(20) { assertEquals("", TemplateEngine.expand(root, library, context()).text) }
        val missing = snippet("w", "{snippet:${"a".repeat(500)}9999}".repeat(200), "Missing")
        repeat(20) { assertEquals(missing.body, TemplateEngine.expand(missing, library, context()).text) }
    }

    @Test(timeout = 5_000) fun nestedOpeningBracesDoNotMultiplyTheWork() {
        val body = ("{".repeat(1_023) + "}").repeat(128).take(131_072)
        val floods = listOf(snippet("c", body, "C1"), snippet("d", body.dropLast(1) + " ", "C2"))
        val root = snippet("r", "{snippet:C1}{snippet:C2}")
        val library = TemplateEngine.Library(floods + root)
        repeat(50) { assertEquals(floods[0].body + floods[1].body, TemplateEngine.expand(root, library, context()).text) }
        // Real command names that never form a token cost a scan each, so they are limited instead.
        for (opening in listOf("{day ", "{date a=", "{snippet:|", "{day \"")) {
            val hostile = snippet("h", (opening.repeat(1_000 / opening.length) + "|}").repeat(128).take(131_072))
            repeat(5) {
                assertThrows(TemplateEngine.TooLarge::class.java) { TemplateEngine.expand(hostile, listOf(hostile), context()) }
            }
        }
    }

    @Test fun skippingUnknownCommandsKeepsTheGrammar() {
        val child = snippet("c", "ok", "a{b")
        val root = snippet("r", "{{{snippet:a{b}|{ SELECTION }|{nope {uuid}|{date{uuid}|{Cursor}|{snippet :x}|{day|uppercase}|{argument default=\"{x\"}")
        assertEquals("{{ok|picked|{nope id|{dateid|{Cursor}|{snippet :x}|FRIDAY|{x",
            TemplateEngine.expand(root, listOf(root, child), context(selection = "picked", uuid = { "id" })).text)
    }

    @Test fun namesMatchExactlyAsCaseInsensitiveEqualityDoes() {
        for ((name, key) in listOf("Straße" to "STRAßE", "İx" to "ix", "ıx" to "IX", "ΣΑΣ" to "σας", "K" to "\u212A", "ǅ" to "ǆ", "Strasse" to "Straße")) {
            val child = snippet("c", "found", name)
            val root = snippet("r", "{snippet:$key}")
            assertEquals("$name / $key", if (name.equals(key, ignoreCase = true)) "found" else root.body,
                TemplateEngine.expand(root, listOf(root, child), context()).text)
        }
    }
    @Test fun importedTemplatesCannotAskForThousandsOfFields() {
        fun fields(count: Int) = (1..count).joinToString("") { "{argument name=a$it}{argument name=a$it}" }
        assertEquals(TemplateEngine.MAX_ARGUMENTS, expand(fields(TemplateEngine.MAX_ARGUMENTS)).arguments.size)
        assertThrows(TemplateEngine.TooManyFields::class.java) { expand(fields(TemplateEngine.MAX_ARGUMENTS + 1)) }
        fun choices(count: Int) = (0 until count).chunked(50).withIndex().joinToString("") { (at, options) ->
            val token = "{argument name=c$at options=\"${options.joinToString()}\"}"
            token + token // Asking twice for the same choice is one choice.
        }
        assertEquals(TemplateEngine.MAX_CHOICES, expand(choices(TemplateEngine.MAX_CHOICES)).arguments.sumOf { it.options.size })
        assertThrows(TemplateEngine.TooManyFields::class.java) { expand(choices(TemplateEngine.MAX_CHOICES + 1)) }
        // The limit covers included snippets, and a later occurrence that brings the choices.
        assertThrows(TemplateEngine.TooManyFields::class.java) {
            expand("{argument name=c0}{argument name=c1}{argument name=c2}{argument name=c3}{argument name=c4}" + choices(TemplateEngine.MAX_CHOICES + 1))
        }
    }
    @Test fun caseModifiersFollowTheCapturedLanguage() {
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            assertEquals("PICKED", expand("{selection | uppercase}").text)
            assertEquals("i", expand("{selection | lowercase}", context = context(selection = "I")).text)
        } finally { Locale.setDefault(before) }
    }
}
