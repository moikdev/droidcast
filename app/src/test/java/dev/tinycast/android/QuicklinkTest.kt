package dev.tinycast.android

import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.Locale
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class QuicklinkTest {
    @get:Rule val english = EnglishText()

    private val now = ZonedDateTime.of(2026, 7, 24, 13, 5, 0, 0, ZoneOffset.UTC)
    private fun session(link: String, typed: String? = null, clipboard: List<String> = listOf("a b&c")) =
        SnippetSession(SavedItem("links:one", "Link", link), emptyList(),
            SnippetSession.Capture(now, Locale.US, null, null) { clipboard }, link = true, typed = typed)
    private fun SnippetSession.opens() = (expansion as SnippetExpansion.Ready).text
    private fun rejected(link: String) = assertThrows(link, IllegalArgumentException::class.java) { LinkTarget.parse(link) }.message!!

    @Test fun webLinksAcceptedBeforeStillWork() {
        listOf("https://example.com", "http://example.com:8080/a", "https://example.com/search?q={query}", "https://{query}.example.com/",
            "https://{query}", "https://例え.テスト/検索?q={query}", "https://example.com/with a space?q={query}", "https://user:pw@example.com:/",
            "https://[::1]:80/", "https://example.com/{unknown}").forEach { assertEquals(it, LinkTarget.parse(it).uri) }
        assertEquals("https://Example.com/A", LinkTarget.parse("HTTPS://Example.com/A").uri)
    }

    @Test fun punctuationThatUriEncodeLeavesAloneIsEncoded() {
        assertEquals("https://example.com/?q=a%21%27%28%29%2A-._~", session("https://example.com/?q={query}", typed = "a!'()*-._~").opens())
    }

    @Test fun aLinkWithTooManyFieldsDoesNotMentionSnippets() {
        val link = "https://example.com/" + (0..TemplateEngine.MAX_ARGUMENTS).joinToString("") { "{argument name=\"f$it\"}" }
        assertEquals("This asks for too many values. Use up to 40 arguments and 200 choices.", (session(link).expansion as SnippetExpansion.Failed).message)
    }

    @Test fun appLinksAreAccepted() {
        listOf("mailto:{argument name=\"To\"}?subject=Hi", "tel:5551234", "tel:{argument}", "geo:0,0?q={argument name=\"Place\"}", "sms:911",
            "spotify:search:{query}", "market://details?id=x", "com.example.app://open", "web+thing:a").forEach { assertEquals(it, LinkTarget.parse(it).uri) }
    }

    @Test fun unsafeAndMalformedLinksAreRejected() {
        for (scheme in listOf("javascript", "JavaScript", "vbscript", "file", "FILE", "content", "data", "blob", "filesystem", "jar", "view-source", "android-app", "android.resource"))
            assertEquals("Droidcast does not open ${scheme.lowercase()}: links", rejected("$scheme:anything//x"))
        listOf("", " ", "example.com", "example.com:8080", "localhost:8080/a", "c:/windows", "/etc/hosts", "~/x", "mailto:", "mailto: ", ":x", "//example.com",
            " javascript:alert(1)", "java\nscript:alert(1)", "java\u0000script:alert(1)", "{clipboard | raw}", "{argument}:x", "java{cursor}script:x")
            .forEach { assertTrue(it, rejected(it).startsWith("Start the link with")) }
        listOf("https:example.com", "https://", "https:///path", "http://:80/", "https://user@/", "https://?q=x").forEach { assertTrue(it, rejected(it).startsWith("Enter a complete")) }
    }

    @Test fun intentLinksKeepOnlyASchemeAndAPackage() {
        val target = LinkTarget.parse("intent://scan/a;b#Intent;scheme=zxing;package=com.example.scan;action=android.intent.action.VIEW;category=android.intent.category.BROWSABLE;end")
        assertEquals("zxing://scan/a;b", target.uri)
        assertEquals("com.example.scan is not installed or does not accept this link.", target.unavailable)
        assertEquals("No app on this device accepts zxing: links.", LinkTarget.parse("intent:x#Intent;scheme=zxing;end").unavailable)
        listOf("component=com.example/.Main", "SEL", "S.key=value", "B.key=true", "i.key=1", "launchFlags=0x3", "type=text/plain", "identifier=x", "sourceBounds=0",
            "action=android.intent.action.CALL", "action=android.intent.action.DELETE", "category=android.intent.category.HOME", "package=", "package={argument}", "package=a b", "%53.x=1", "end")
            .forEach { assertTrue(it, rejected("intent://x#Intent;scheme=zxing;$it;end").contains("can only set")) }
        listOf("intent://x", "intent://x#Intent;scheme=zxing", "intent://x#Intent;end", "intent://x#Intent;scheme=javascript;end", "intent:/sdcard/x#Intent;scheme=file;end",
            "intent://a#Intent;scheme=content;end", "intent://x#Intent;scheme={argument};end", "intent:https:#Intent;scheme=https;end",
            "intent:x#Intent;scheme=INTENT;end").forEach { rejected(it) }
        // The scheme is written once, as a bare name. A pasted value can neither replace it nor add a host or a package.
        listOf("intent:x#Intent;scheme=https://example.com/{clipboard | raw};end", "intent:x#Intent;scheme=https://example.com/a;scheme=tel:5551234#;package=com.example.dialer;end",
            "intent://x#Intent;scheme={clipboard | raw};scheme=https;end", "intent://x#Intent;scheme=https;scheme=tel;end", "intent://x#Intent;scheme=;scheme=https;end",
            "intent://x#Intent;scheme=zxing;package=com.a.b;package=com.c.d;end", "intent:x#Intent;scheme=https;end#Intent;scheme=intent://example.com/;end")
            .forEach { assertTrue(it, rejected(it).contains("can only set")) }
        rejected("intent:" + "#Intent;scheme=intent;end".repeat(5000))
        // This one overflowed the stack, and so closed the app when a backup held it.
        rejected("intent:x" + "#Intent;scheme=intent:;end".repeat(5000))
        assertTrue(rejected("intent://x#Intent;scheme=zxing;package=a${".a".repeat(65_000)};end").contains("can only set"))
        // The scheme is shown in messages, so an imported one must stay short enough to read.
        assertEquals("a".repeat(255), LinkTarget.parse("a".repeat(255) + ":x").scheme)
        for (link in listOf("a".repeat(256) + ":x", "a".repeat(90_000) + ":x", "intent:x#Intent;scheme=${"a".repeat(90_000)};end"))
            assertTrue(rejected(link).startsWith("Start the link with"))
    }

    @Test fun valuesAreEncodedAfterModifiersUnlessTheTemplateOptsOut() {
        val context = TemplateEngine.Context({ "a b/é" }, "x&y", now, Locale.US, { "id" })
        fun expand(text: String, encode: Boolean = true) = TemplateEngine.expand(text, context, mapOf("Q" to "a b&c#%"), encode).text
        mapOf(
            "https://x/?q={argument name=Q}&r=1 2" to "https://x/?q=a%20b%26c%23%25&r=1 2", "{clipboard | uppercase}" to "A%20B%2F%C3%89",
            "{clipboard | raw}" to "a b/é", "{clipboard | raw | uppercase}" to "A B/É", "{clipboard | percent-encode}" to "a%20b%2F%C3%A9",
            "{clipboard | percent-encode | uppercase}" to "A%20B%2F%C3%A9".uppercase(), "{selection}" to "x%26y",
            "{date format=\"d MMM\"}" to "24%20Jul", "{uuid}" to "id", "{unknown} {snippet:A}" to "{unknown} {snippet:A}"
        ).forEach { (template, expected) -> assertEquals(template, expected, expand(template)) }
        assertEquals("a b/é", expand("{clipboard}", encode = false))
    }

    @Test fun aLinkOpensAtOnceOnlyWhenNothingIsOwed() {
        assertFalse(session("https://example.com").asksForInput)
        session("https://x.com/{date format=yyyy}?q={clipboard}").let { assertFalse(it.asksForInput); assertEquals("https://x.com/2026?q=a%20b%26c", it.opens()) }
        assertTrue(session("https://x.com/?q={clipboard}", clipboard = listOf("")).asksForInput)
        assertTrue(session("https://x.com/?q={clipboard | trim}", clipboard = listOf(" \n")).asksForInput)
        assertTrue("No saved clip to read", session("https://x.com/?q={clipboard offset=1}", clipboard = listOf("now")).asksForInput)
        session("https://x.com/?q={clipboard offset=1}", clipboard = listOf("", "saved")).let { assertFalse(it.asksForInput); assertEquals("https://x.com/?q=saved", it.opens()) }
        assertTrue(session("https://x.com/?q={query}").asksForInput)
        assertTrue("A default can still be changed", session("https://x.com/{argument name=A default=b}").asksForInput)
        session("https://x.com/?q={selection}").let {
            assertTrue(it.asksForInput); assertTrue(it.expansion is SnippetExpansion.Incomplete)
            it.selection = "a b"; assertEquals("https://x.com/?q=a%20b", it.opens())
        }
    }

    @Test fun textAfterAnAliasFillsTheFirstOwedField() {
        session("https://x.com/?q={query}", "Café & 日本").let { assertFalse(it.asksForInput); assertEquals("https://x.com/?q=Caf%C3%A9%20%26%20%E6%97%A5%E6%9C%AC", it.opens()) }
        assertTrue(session("https://x.com/?q={query}", " ").asksForInput)
        session("https://x.com/{argument name=Kind default=all}/{argument name=Q}", "hi").let { assertFalse(it.asksForInput); assertEquals("https://x.com/all/hi", it.opens()) }
        session("https://x.com/{argument name=A}/{argument name=B}", "one").let {
            assertTrue(it.asksForInput); it.set("B", "two"); assertEquals("https://x.com/one/two", it.opens())
        }
        assertTrue("A choice is still yours", session("https://x.com/{argument name=T options=\"a, b\"}/{argument name=Q}", "hi").asksForInput)
        session("https://x.com/?q={selection}", "hi").let { assertFalse(it.asksForInput); assertEquals("https://x.com/?q=hi", it.opens()) }
        assertEquals("https://x.com/?q=%7Bclipboard%7D", session("https://x.com/?q={query}", "{clipboard}").opens())
    }

    @Test fun filledInLinksAreCheckedAgain() {
        session("https://{argument name=Host default=\"\"}/").let {
            assertTrue(it.expansion is SnippetExpansion.Failed); assertTrue(it.asksForInput)
            it.set("Host", "example.com"); assertEquals("https://example.com/", it.opens())
        }
        val hostile = session("intent://{argument name=Path | raw}#Intent;scheme=zxing;end", "x#Intent;component=a.b/.C;end")
        assertEquals("zxing://x#Intent;component=a.b/.C;end", LinkTarget.parse(hostile.opens()).uri)
        for (length in listOf(LinkTarget.MAX_LENGTH, 262_144)) {
            val long = session("https://x.com/?q={clipboard}", clipboard = listOf("x".repeat(length)))
            assertEquals(LinkTarget.TOO_LONG, (long.expansion as SnippetExpansion.Failed).message); assertTrue(long.asksForInput)
        }
    }
}
