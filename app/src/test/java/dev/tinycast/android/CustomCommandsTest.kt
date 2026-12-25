package dev.tinycast.android

import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class CustomCommandsTest {
    @get:Rule val english = EnglishText()

    private val hostile = "a&b=c#d/../e?f;end \"q\" \$(id) `x` {date}\n日本"
    private val intent = CustomSpec(CustomAction.INTENT, intentAction = "android.intent.action.VIEW")
    private fun CustomSpec.fill(values: Map<String, String> = emptyMap(), clipboard: String = "", selection: String = "") = expand(values) { encode ->
        TemplateEngine.Context({ if (it == 0) clipboard else "" }, selection, ZonedDateTime.of(2026, 12, 23, 9, 5, 0, 0, ZoneOffset.UTC), Locale.US, { "u-1" }, percentEncodeValues = encode)
    }
    private fun rejected(spec: CustomSpec, message: String) {
        val error = assertThrows(IllegalArgumentException::class.java) { spec.validate() }
        assertTrue(error.message, error.message!!.contains(message))
    }

    @Test fun insertedValuesCannotChangeTheStructureOfTheData() {
        val spec = intent.copy(data = "https://example.com/find?q={argument name=\"Q\"}&clip={clipboard | trim}&sel={selection | percent-encode}&safe=1#end")
        val filled = spec.fill(mapOf("Q" to hostile), clipboard = " x&y ", selection = "s#t").spec.data
        assertEquals("https://example.com/find?q=${TemplateEngine.percentEncode(hostile)}&clip=x%26y&sel=s%23t&safe=1#end", filled)
        assertEquals(1, filled.count { it == '#' }); assertEquals(3, filled.count { it == '&' })
        // Raw is a formatting choice in snippets. It must not switch the encoding off here.
        assertEquals("tel:1%2C2%23", intent.copy(data = "tel:{argument | raw}").fill(mapOf("Argument" to "1,2#")).spec.data)
        assertEquals("tel:%2B62%208", intent.copy(data = "tel:{argument default=\"+62 8\"}").fill().spec.data)
    }

    @Test fun valuesStayExactAndSeparateInTextAndExtras() {
        val spec = intent.copy(extras = listOf(CustomExtra("a", ExtraType.TEXT, "{argument name=\"One\"}"), CustomExtra("b", ExtraType.TEXT, "{argument name=\"Two\"}")))
        val filled = spec.fill(mapOf("One" to hostile, "Two" to "{argument name=\"One\"}")).spec
        assertEquals(listOf("a" to hostile, "b" to "{argument name=\"One\"}"), filled.extras.map { it.name to it.parsed() })
        assertEquals(hostile, CustomSpec(CustomAction.SEND, text = "{argument}").fill(mapOf("Argument" to hostile)).spec.text)
    }

    @Test fun oneArgumentIsSharedByFieldsAndRequiredWhereverItHasNoDefault() {
        val spec = intent.copy(data = "tel:{argument name=\"N\" default=\"5\"}", extras = listOf(
            CustomExtra("n", ExtraType.INT, "{argument name=\"N\"}"), CustomExtra("size", ExtraType.TEXT, "{argument name=\"Size\" options=\"s, m\"}")))
        val open = spec.fill()
        assertEquals(listOf("N", "Size"), open.arguments.map { it.name })
        assertTrue(open.arguments.first().required); assertEquals("5", open.arguments.first().default)
        assertEquals(setOf("N", "Size"), open.missing); assertFalse(open.ready)
        val filled = spec.fill(mapOf("N" to "7", "Size" to "m"))
        assertTrue(filled.ready); assertEquals("tel:7", filled.spec.data); assertEquals(7, filled.spec.extras[0].parsed())
    }

    @Test fun extrasKeepTheirTypeAndExplainAWrongValue() {
        assertEquals(42, ExtraType.INT.parse(" 42 ")); assertEquals(5_000_000_000L, ExtraType.LONG.parse("5000000000"))
        assertEquals(1.5f, ExtraType.FLOAT.parse("1.5")); assertEquals(1.5, ExtraType.DOUBLE.parse("1.5"))
        assertEquals(true, ExtraType.BOOLEAN.parse("TRUE")); assertEquals(" 42 ", ExtraType.TEXT.parse(" 42 "))
        assertNull(ExtraType.INT.parse("5000000000")); assertNull(ExtraType.INT.parse("1; 2")); assertNull(ExtraType.INT.parse(""))
        assertNull(ExtraType.DOUBLE.parse("NaN")); assertNull(ExtraType.FLOAT.parse("Infinity")); assertNull(ExtraType.BOOLEAN.parse("yes"))
        val filled = intent.copy(extras = listOf(CustomExtra("length", ExtraType.INT, "{argument}"))).fill(mapOf("Argument" to "ten"))
        assertEquals("“length” needs a whole number", filled.problem); assertFalse(filled.ready)
    }

    @Test fun unsafeOrIncompleteCommandsCannotBeSaved() {
        rejected(CustomSpec(CustomAction.APP), "Choose an app")
        rejected(CustomSpec(CustomAction.SHORTCUT, "com.example"), "Choose an app shortcut")
        rejected(CustomSpec(CustomAction.SEND, text = " "), "Add the text")
        rejected(CustomSpec(CustomAction.INTENT), "Add an action")
        rejected(intent.copy(className = "com.example.Main"), "Add the package")
        rejected(intent.copy(packageName = BuildConfig.APPLICATION_ID, className = "dev.tinycast.android.SettingsActivity"), "can't open Droidcast itself")
        rejected(intent.copy(packageName = "com.example;x"), "Package names")
        rejected(intent.copy(packageName = "com.example", className = "a b"), "Activity names")
        rejected(intent.copy(intentAction = "two words"), "Actions look like")
        rejected(intent.copy(data = "{argument}"), "fixed scheme"); rejected(intent.copy(data = "example.com"), "fixed scheme")
        rejected(intent.copy(data = "FILE:///sdcard/a"), "file:")
        rejected(intent.copy(data = "Content://documents/1", intentAction = "android.intent.action.SEND"), "share access")
        rejected(intent.copy(data = "content://documents/1", intentAction = "android.intent.action.SEND_MULTIPLE"), "share access")
        intent.copy(data = "content://contacts/people/1").validate()
        rejected(intent.copy(extras = List(2) { CustomExtra("same", ExtraType.TEXT, "") }), "different name")
        rejected(intent.copy(extras = listOf(CustomExtra(" ", ExtraType.TEXT, ""))), "a name")
        rejected(intent.copy(extras = listOf(CustomExtra("n", ExtraType.INT, "x"))), "whole number")
        rejected(intent.copy(extras = List(21) { CustomExtra("$it", ExtraType.TEXT, "") }), "Use up to")
        CustomSpec(CustomAction.INTENT, "com.example", ".Main").relevant().also { it.validate(); assertEquals("com.example.Main", it.className) }
    }

    @Test fun aListShowsOnlyTheStartOfALongValue() {
        val text = intent.copy(extras = List(20) { CustomExtra("e$it", ExtraType.TEXT, "x".repeat(8192)) }).preview()
        assertTrue("${text.length}", text.length < 5000); assertTrue("Extra e0 · Text: ${"x".repeat(200)}…\n" in text)
        assertTrue("Action: android.intent.action.VIEW" in text)
    }

    private fun session(spec: CustomSpec, vararg clips: String) = CustomSession(SavedItem("custom:a", "A", ""), spec,
        SnippetSession.Capture(ZonedDateTime.of(2026, 12, 23, 9, 5, 0, 0, ZoneOffset.UTC), Locale.US, null, null) { clips.toList() })

    @Test fun anEmptyChoiceCanBeChosenAgain() {
        val session = session(intent.copy(data = "tel:{argument name=\"N\" default=\"\" options=\"1, 2\"}", extras = listOf(CustomExtra("n", ExtraType.TEXT, "{argument name=\"N\"}"))))
        assertTrue(session.expansion.ready); assertEquals("tel:", session.expansion.spec.data)
        session.choose("N", "2"); assertEquals("tel:2", session.expansion.spec.data)
        session.choose("N", ""); assertTrue("The empty choice counted as unanswered", session.expansion.ready); assertEquals("tel:", session.expansion.spec.data)
    }

    @Test fun oneCommandCannotAskForMoreThanOneFormHolds() {
        fun asks(count: Int, options: String = "") = intent.copy(extras = List(20) { extra ->
            CustomExtra("e$extra", ExtraType.TEXT, (0 until count).joinToString("") { "{argument name=\"${extra * count + it}\"$options}" }) })
        assertEquals(40, asks(2).fill().arguments.size); assertNull(asks(2).fill().problem)
        val many = asks(3).fill()
        assertEquals("This asks for too many values. Use up to 40 arguments and 200 choices.", many.problem)
        assertTrue(many.arguments.isEmpty()); assertFalse(many.ready)
        assertEquals(many.problem, asks(1, " options=\"${(0..10).joinToString()}\"").fill().problem)
        // One template over the limit used to say the text was too long.
        assertEquals(many.problem, intent.copy(data = "tel:" + (0..40).joinToString("") { "{argument name=\"$it\"}" }).fill().problem)
    }

    @Test fun aReviewSpellsOutWhatHidesOrReordersText() {
        assertEquals("https://[U+202E]moc.elpmaxe@evil.test/", spellHidden("https://\u202Emoc.elpmaxe@evil.test/"))
        assertEquals("[U+200B][U+FEFF][U+2028][U+000D][U+E0041][U+D800]", spellHidden("\u200B\uFEFF\u2028\r\uDB40\uDC41\uD800"))
        assertEquals("[U+3164][U+115F][U+2800][U+034F][U+E0100]", spellHidden("\u3164\u115F\u2800\u034F\uDB40\uDD00"))
        assertEquals("a[U+000A]b", spellHidden("a\nb")); assertEquals("a\n\tb", spellHidden("a\n\tb", lines = true))
        listOf("می\u200Cخواهم", "👩\u200D💻", "❤\uFE0F", "日本 é שלום").forEach { assertEquals(it, spellHidden(it)) }
    }

    @Test fun textThatTurnsOutEmptyIsStillNamed() {
        assertEquals("", CustomSpec(CustomAction.SEND, text = "").details().single { it.id == "Text" }.value)
        assertTrue(CustomSpec(CustomAction.INTENT, intentAction = "a").details().none { it.id == "Text" })
    }
    @Test fun aBackupPreviewSpellsOutHiddenCharactersAndCutsNone() {
        val spec = CustomSpec(CustomAction.SEND, text = "a\u202Eb\nc")
        assertTrue(spec.preview(), spec.preview().endsWith("Text: a[U+202E]b\nc"))
        val cut = CustomSpec(CustomAction.SEND, text = "x".repeat(199) + "\uD83C\uDF31tail").preview()
        assertTrue(cut, cut.endsWith("x".repeat(199) + "…"))
    }
    @Test fun aLongValueIsShownInPiecesThatLoseNothing() {
        assertEquals(emptyList<String>(), pieces("", 4)); assertEquals(listOf("abcd"), pieces("abcd", 4)); assertEquals(listOf("abcd", "e"), pieces("abcde", 4))
        // The plant takes two characters and must not be cut in half.
        assertEquals(listOf("abc", "\uD83C\uDF31de"), pieces("abc\uD83C\uDF31de", 4))
        val long = "https://trusted.example.com." + "a".repeat(3980) + "@evil.test/"
        assertEquals(2, pieces(long, 4000).size); assertEquals(long, pieces(long, 4000).joinToString(""))
        assertEquals(listOf("\uD83C\uDF31"), pieces("\uD83C\uDF31", 1).filter { it.isNotEmpty() }.joinToString("").let(::listOf))
    }
    @Test fun changingCaseAfterEncodingKeepsAnAddressEncoded() {
        val turkish = java.util.Locale.forLanguageTag("tr-TR")
        fun fill(modifiers: String, value: String) = CustomSpec(CustomAction.INTENT, intentAction = "a", data = "https://x/{argument name=\"n\" | percent-encode | $modifiers}")
            .expand(mapOf("n" to value)) { TemplateEngine.Context({ "" }, "", java.time.ZonedDateTime.now(), turkish, { "" }, null, null, it) }.spec.data
        assertEquals("https://x/i", fill("lowercase", "I")); assertEquals("https://x/I", fill("uppercase", "i"))
    }
    @Test fun missingClipboardTextIsShownBeforeAnythingRuns() {
        fun session(text: String, vararg clips: String) = session(CustomSpec(CustomAction.SEND, text = text), *clips)
        assertTrue(session("{clipboard}").asksFirst); assertTrue(session("{clipboard offset=1}", "now").asksFirst)
        assertFalse(session("{clipboard}", "now").asksFirst); assertFalse(session("Hi").asksFirst)
    }

    @Test fun tooMuchTextIsStoppedBeforeAndroidSeesIt() {
        val spec = intent.copy(extras = List(3) { CustomExtra("$it", ExtraType.TEXT, "{argument}") })
        assertTrue(spec.fill(mapOf("Argument" to "x".repeat(33_000))).ready)
        assertTrue(spec.fill(mapOf("Argument" to "x".repeat(34_000))).problem!!.contains("too much text"))
        assertTrue(spec.fill(mapOf("Argument" to "x".repeat(300_000))).problem!!.contains("too much text"))
    }

    @Test fun storedCommandsRoundTripAndDropWhatTheirActionDoesNotUse() {
        val spec = CustomSpec(CustomAction.INTENT, "com.example", "com.example.Main", intentAction = "a.B", data = "tel:{argument}",
            extras = listOf(CustomExtra("on", ExtraType.BOOLEAN, "true")), confirm = true)
        assertEquals(spec, CustomSpec.decode(JSONObject(spec.encode().toString())))
        val smuggled = spec.copy(action = CustomAction.APP, text = "hidden").encode()
        assertEquals(CustomSpec(CustomAction.APP, "com.example", "com.example.Main", confirm = true), CustomSpec.decode(smuggled))
    }

    @Test fun backupsRejectMalformedEntriesAndCannotSayACommandIsOn() {
        val item = SavedItem("custom:one", "Call", intent.encode().toString())
        fun entry() = CustomCommands.encodeBackup(listOf(item)).getJSONObject(0)
        // Host JSON does not keep key order, so compare meaning rather than text.
        assertEquals(item.customSpec(), CustomCommands.decodeBackup(JSONArray().put(entry())).single().customSpec())
        fun rejected(edit: (JSONObject) -> Unit) {
            val entry = JSONObject(entry().toString()).also(edit)
            assertThrows(Exception::class.java) { CustomCommands.decodeBackup(JSONArray().put(entry)) }
        }
        rejected { it.put("enabled", 1) }
        rejected { it.getJSONObject("command").put("enabled", 1) }
        rejected { it.put("id", "notes:one") }
        rejected { it.put("title", " ") }
        rejected { it.getJSONObject("command").put("action", "SHELL") }
        rejected { it.getJSONObject("command").put("confirm", 2) }
        rejected { it.getJSONObject("command").put("data", 5) }
        rejected { it.getJSONObject("command").put("package", BuildConfig.APPLICATION_ID) }
        rejected { it.getJSONObject("command").put("extras", JSONArray().put(JSONObject().put("name", "x").put("type", "PARCELABLE").put("value", ""))) }
        assertThrows(IllegalArgumentException::class.java) { CustomCommands.decodeBackup(JSONArray().put(entry()).put(entry())) }
    }
}
