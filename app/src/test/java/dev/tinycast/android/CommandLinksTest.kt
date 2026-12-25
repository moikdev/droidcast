package dev.tinycast.android

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class CommandLinksTest {
    @get:Rule val english = EnglishText()

    private fun refused(vararg links: String?) = links.forEach { assertNull(it?.take(200), CommandLink.parse(it)) }
    private fun link(id: String, query: String) = CommandLink.parse("droidcast://${id.replaceFirst(':', '/')}?$query")

    @Test fun everyLinkableIdSurvivesTheRoundTrip() {
        listOf("calculator", "new-note", "system:wifi", "app:com.example.app/com.example.app.Main\$Inner", "ext:abc-1/find_it",
            "notes:5f0c", "links:5f0c", "snippets:5f0c", "custom:5f0c", "later-kind:a:b/c").forEach { id ->
            val url = CommandLink.url(id)
            assertNotNull(id, url)
            assertEquals(CommandLink(id), CommandLink.parse(url))
        }
        assertEquals("droidcast://command/calculator", CommandLink.url("calculator"))
        assertEquals("droidcast://system/wifi", CommandLink.url("system:wifi"))
        assertEquals("calculator", CommandLink.parse("DROIDCAST://Command/calculator")!!.target)
    }

    @Test fun rowsThatAreNotCommandsHaveNoLink() {
        listOf("result", "web", "backup-write", "backup-read", "files:1", "files:index:x", "clips:1", ShortcutRules.PALETTE,
            "app:com.example/日本", "has space", "", "command:calculator").forEach { assertNull(it, CommandLink.url(it)) }
        refused("droidcast://command/web", "droidcast://command/result", "droidcast://files/1", "droidcast://clips/1", "droidcast://global/palette",
            "droidcast://command/files:1", "droidcast://command/system:wifi")
    }

    @Test fun paletteAndSearchLinks() {
        listOf("droidcast://", "droidcast:///", "droidcast://search", "droidcast://search/", "droidcast://search?fallbackText=").forEach {
            assertEquals(it, CommandLink(), CommandLink.parse(it))
        }
        assertEquals("2+2 = é", CommandLink.parse("droidcast://search?FALLBACKTEXT=2+2%20%3D%20%C3%A9")!!.text)
    }

    @Test fun malformedLinksAreRefusedWhole() = refused(null, "", "droidcast:", "droidcast:/command/calculator", "tinycast://command/calculator", "raycast://oauth",
        "https://example.com", "droidcast://command", "droidcast://command/", "droidcast://system", "droidcast:///wifi", "droidcast://user@system/wifi",
        "droidcast://system:80/wifi", "droidcast://system/wifi#x", " droidcast://search", "droidcast://search?fallbackText=a\u0000", "droidcast://command/new-note\n",
        "droidcast://notes/a%20b", "droidcast://notes/%E2%80%AEx")

    @Test fun brokenPercentEncodingIsRefused() = listOf("%", "%2", "%zz", "%2g", "%C3", "%FF", "%C0%AF", "%ED%A0%80", "%00", "%1B", "%\uFF12\uFF10").forEach {
        refused("droidcast://search?fallbackText=$it", "droidcast://notes/a$it")
    }

    @Test fun duplicateUnknownAndBareParametersAreRefused() = refused("droidcast://search?fallbackText=a&fallbackText=b", "droidcast://search?fallbackText=a&FallbackText=b",
        "droidcast://search?fallbackText=a&%66allbackText=b", "droidcast://search?confirm=true", "droidcast://search?fallbackText=a&always=1",
        "droidcast://search?fallbackText", "droidcast://search?&", "droidcast://search?fallbackText=a&arguments=%7B%22a%22%3A%22b%22%7D")

    @Test fun oversizedInputIsRefusedAtTheBoundary() {
        val most = "a".repeat(CommandLink.MAX_TEXT)
        assertEquals(most, CommandLink.parse("droidcast://search?fallbackText=$most")!!.text)
        refused("droidcast://search?fallbackText=${most}a", "droidcast://search?arguments=" + "%7B%22a%22%3A%22${most}a%22%7D")
        val padding = "droidcast://search?fallbackText="
        // Encoded text may be three times as long as the text it stands for.
        assertNotNull(CommandLink.parse(padding + "%61".repeat(CommandLink.MAX_TEXT)))
        refused(padding + "%61".repeat(CommandLink.MAX_LINK / 3), "droidcast://notes/" + "a".repeat(1025))
        // 12 characters of a link for 2 of text, so only the link itself is too long.
        val emoji = "%F0%9F%98%80"
        assertNotNull(CommandLink.parse(padding + emoji.repeat((CommandLink.MAX_LINK - padding.length) / emoji.length)))
        refused(padding + emoji.repeat(CommandLink.MAX_LINK / emoji.length + 1))
    }

    @Test fun argumentsAreOneFlatObject() {
        fun arguments(json: String) = CommandLink.parse("droidcast://ext/a/b?arguments=" + java.net.URLEncoder.encode(json, "UTF-8").replace("+", "%20"))
        assertEquals(mapOf("To" to "Sari {x}", "n" to "3", "on" to "true", "none" to ""), arguments("""{"To":"Sari {x}","n":3,"on":true,"none":null}""")!!.arguments)
        assertEquals(mapOf("a" to "", "b" to "-1.5"), arguments(" { \"a\" : \"\" ,\n\"b\":-1.5 }\n")!!.arguments)
        // As they were written, so an order number keeps every digit.
        assertEquals(mapOf("a" to "12345678901234567890", "b" to "007"), arguments("{\"a\":12345678901234567890,\"b\":007}")!!.arguments)
        assertEquals(emptyMap<String, String>(), arguments("{ }")!!.arguments)
        assertEquals(mapOf("q" to "a\"}[/#'\\"), arguments("""{"q":"a\"}[/#'\\"}""")!!.arguments)
        listOf("", "{", "}", "[]", "[\"a\"]", "{\"a\":{\"b\":1}}", "{\"a\":[1]}", "{\"a\":\"b\"} x", "{\"a\":\"b\"}{}", "{'a':'b'}", "{\"a\":\"b}", "{\"a\":\"b\"}//",
            "{\"a\":\"\\u0000\"}", "[".repeat(8000), "{\"a\":".repeat(1500), "nul", "\u0000{\"a\":\"b\"}", "{\"\\u0000\":\"b\"}",
            "{a:b}", "{\"a\":b}", "{\"a\"=\"b\"}", "{\"a\":\"b\";\"c\":1}", "{\"a\":1,}", "{,}", "{\"a\":0x1F}", "{\"a\":\"\\q\"}", "{\"a\":\"\\u+041\"}", "{\"a\":\"b\nc\"}", "{\"a\":\"1\",\"a\":\"2\"}", "{" + (0..64).joinToString(",") { "\"a$it\":1" } + "}").forEach {
            assertNull(it.take(80), arguments(it))
        }
    }

    @Test fun inputMustFitTheCommand() {
        val fields = listOf(LinkField("Name"), LinkField("Tone", listOf("warm", "brief")), LinkField("Key", secret = true))
        assertEquals(mapOf("Name" to "Sari"), link("snippets:1", "fallbackText=Sari")!!.fill(fields))
        assertEquals(mapOf("Tone" to "warm"), CommandLink("x", arguments = mapOf("Tone" to "warm")).fill(fields))
        assertNull(CommandLink("x", arguments = mapOf("Tone" to "rude")).fill(fields))
        assertNull(CommandLink("x", arguments = mapOf("Key" to "secret")).fill(fields))
        assertNull(CommandLink("x", arguments = mapOf("Name" to "a", "Other" to "b")).fill(fields))
        assertNull("two text fields", CommandLink("x", "a").fill(listOf(LinkField("A"), LinkField("B"))))
        assertNull(CommandLink("x", "a").fill(emptyList()))
        assertEquals(emptyMap<String, String>(), CommandLink("x").fill(fields))
    }

    private val run = LinkDecision.Run(emptyMap())
    private val text = listOf(LinkField("Text"))
    private fun decide(link: CommandLink, tapped: Boolean = false, available: Boolean = true, fields: List<LinkField> = text, now: String? = "v1", allowed: String? = null, form: Boolean = false) =
        CommandLinkPolicy.decide(link, tapped, available, fields, now, allowed, form)

    @Test fun outsideLinksAskUntilThisExactCommandIsAllowed() {
        val link = CommandLink("links:1")
        assertEquals(LinkDecision.Ask(emptyMap(), true), decide(link))
        assertEquals(run, decide(link, allowed = "v1"))
        assertEquals("changed target", LinkDecision.Ask(emptyMap(), true), decide(link, now = "v2", allowed = "v1"))
        assertEquals("unsaved form", LinkDecision.Ask(emptyMap(), true), decide(link, allowed = "v1", form = true))
        assertEquals("no fingerprint", LinkDecision.Ask(emptyMap(), false), decide(link, now = null, allowed = null))
        assertEquals(run, decide(link, tapped = true))
    }

    @Test fun inputAlwaysAsksAndCanNeverBeAllowed() {
        val asks = LinkDecision.Ask(mapOf("Text" to "a"), false)
        assertEquals(asks, decide(CommandLink("links:1", "a"), allowed = "v1"))
        assertEquals(asks, decide(CommandLink("links:1", arguments = mapOf("Text" to "a")), allowed = "v1"))
        assertEquals(asks, decide(CommandLink(text = "a"), now = null))
        assertEquals(LinkDecision.Refuse(CommandLinkPolicy.NO_INPUT), decide(CommandLink("links:1", "a"), fields = emptyList(), allowed = "v1"))
    }

    @Test fun removedCommandsRunNothingAndThePaletteJustOpens() {
        val gone = LinkDecision.Refuse(CommandLinkPolicy.UNAVAILABLE)
        assertEquals(gone, decide(CommandLink("links:1"), available = false, now = null, allowed = "v1"))
        assertEquals(gone, decide(CommandLink("links:1"), available = false, tapped = true, now = null))
        assertEquals(gone, decide(CommandLink("links:1", "a"), available = false, fields = emptyList(), now = null))
        assertEquals(run, decide(CommandLink(), available = false, now = null))
    }

    @Test fun fingerprintFollowsWhatACommandDoes() {
        fun print(kind: Kind, payload: String = "", title: String = "T", version: String? = null) = CommandLinkPolicy.fingerprint(Command("x", title, "", kind, payload = payload), version)
        assertEquals(print(Kind.LINK, "https://a"), print(Kind.LINK, "https://a", "Renamed"))
        assertNotEquals(print(Kind.LINK, "https://a"), print(Kind.LINK, "https://b"))
        assertNotEquals(print(Kind.SNIPPET, "https://a"), print(Kind.LINK, "https://a"))
        assertNotEquals(print(Kind.EXTENSION, version = "1"), print(Kind.EXTENSION, version = "2"))
        assertEquals("a note's text is not what its link does", print(Kind.NOTE, "one"), print(Kind.NOTE, "two"))
        assertNull(print(Kind.EXTENSION))
        listOf("droidcast://links/x", "tel:1", "intent:#Intent;scheme=droidcast;end", "",
            // Allowed once, a web page could send the clipboard to that address at any time.
            "https://a/?q={clipboard}", "https://a/?q={query}", "https://a/?q={argument default=\"x\"}").forEach { assertNull(it, print(Kind.LINK, it)) }
        listOf(Kind.FILE, Kind.CLIP, Kind.CALC).forEach { assertNull(it.name, print(it, "a")) }
    }

    @Test fun displayedTextCannotHideOrReorder() {
        assertEquals("pay[U+202E]exe.lla[U+2066]", CommandLinkPolicy.visible("pay\u202Eexe.lla\u2066"))
        assertEquals("[U+200B][U+FEFF][U+00AD][U+2028][U+0007][U+E0041]", CommandLinkPolicy.visible("\u200B\uFEFF\u00AD\u2028\u0007\uDB40\uDC41"))
        assertEquals("a[U+000A]b", CommandLinkPolicy.visible("a\nb"))
        assertEquals("a\nb", CommandLinkPolicy.visible("a\nb", lines = true))
        assertEquals("[U+3164][U+115F][U+2800][U+034F][U+E0100]", CommandLinkPolicy.visible("\u3164\u115F\u2800\u034F\uDB40\uDD00"))
        assertEquals("[U+D800]", CommandLinkPolicy.visible("\uD800"))
        listOf("می\u200Cخواهم", "👩\u200D💻", "❤\uFE0F", "日本 é שלום").forEach { assertEquals(it, CommandLinkPolicy.visible(it)) }
    }

    @Test fun aSnippetQuestionSaysWhetherItCopiesOrFillsIn() {
        val command = Command("snippets:1", "Reply", "", Kind.SNIPPET, payload = "Hi {argument}")
        assertEquals("Snippet · Copies this text to your clipboard:\nHi {argument}", command.linkDetail(null))
        assertEquals("Snippet · Fills in this text:\nHi {argument}", command.linkDetail(null, fills = true))
    }

    @Test fun aLineBreakInACustomCommandCannotAddARowToTheQuestion() {
        val command = Command("custom:1", "Track", "", Kind.CUSTOM)
        assertEquals("Custom command\nAddress: https://a.example/ ↵ App: Bank ↵ x\nApp: Browser",
            command.linkDetail(listOf("Address" to "https://a.example/\nApp: Bank\r\nx", "App" to "Browser")))
        assertEquals("Custom command\nname ↵ App: value", command.linkDetail(listOf("name\nApp" to "value")))
    }
}
