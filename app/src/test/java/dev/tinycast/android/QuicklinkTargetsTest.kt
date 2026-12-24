package dev.tinycast.android

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class QuicklinkTargetsTest {
    @get:Rule val english = EnglishText()

    private val app = "com.example.app"
    private fun link(id: String, title: String, body: String) = SavedItem("links:$id", title, body)

    @Test fun aChosenAppKeepsTheLinkAndPassesTheSameCheck() {
        for (link in listOf("https://example.com", "https://example.com/a?q={query}&r=1#part", "mailto:{argument name=\"To\"}?subject=Hi", "geo:0,0?q={clipboard | raw}",
            "https://例え.テスト/検索", "https://x.com/#Intent;scheme=file;package=a.b;end", "https://x.com/{argument name=\"a;package=b.c;end\"}")) {
            val joined = QuicklinkApps.join(link, app)
            assertEquals(link, link to app, QuicklinkApps.split(joined))
            val target = LinkTarget.parse(joined)
            assertEquals(link, link, target.uri); assertEquals(app, target.app)
            assertNull(target.inDefaultApp().app); assertEquals(link, target.inDefaultApp().uri)
        }
        assertEquals("https://x.com/" to app, QuicklinkApps.split(QuicklinkApps.join("HTTPS://x.com/", app)))
    }

    @Test fun anAppCannotBeAddedToARefusedLinkOrCarryAnythingElse() {
        for (link in listOf("javascript:alert(1)", "file:///sdcard/x", "content://a/b", "example.com", "", "intent://x#Intent;scheme=zxing;component=a.b/.C;end"))
            assertThrows(link, IllegalArgumentException::class.java) { QuicklinkApps.join(link, app) }
        for (bad in listOf("a.b;component=a.b/.C", "a.b;end", "{argument}", "a b", ""))
            assertThrows(bad, IllegalArgumentException::class.java) { LinkTarget.parse(QuicklinkApps.join("https://x.com", bad)) }
    }

    @Test fun otherIntentLinksAreShownAsTheyAreWritten() {
        for (link in listOf("intent://x#Intent;scheme=zxing;end", "intent://x#Intent;scheme=zxing;action=android.intent.action.VIEW;package=a.b;end",
            "intent://x#Intent;scheme=zxing;package=a.b;component=a.b/.C;end", "intent:", "https://x.com;end", "intent:#Intent;scheme=;end"))
            assertEquals(link to null, QuicklinkApps.split(link))
    }

    @Test fun fileQuicklinksSaveOnlyTheirName() {
        for (name in listOf("notes.txt", "a b#c%41/../é 日本 {query}.pdf", "content://a/b")) for (folder in listOf(true, false)) {
            val body = QuicklinkFile(name, folder).body
            assertEquals(QuicklinkFile(name, folder), QuicklinkFile.parse(body))
            assertFalse(body, "content://" in body || '{' in body)
            assertEquals("Backups and older versions read it as an app link", body, LinkTarget.parse(body).uri)
        }
        val chosen = QuicklinkFile("a.pdf", false, app)
        assertEquals(chosen, QuicklinkFile.parse(chosen.body))
        assertNull(QuicklinkFile.parse("https://x.com/droidcast-file:a"))
    }

    @Test fun hostileFileQuicklinksStayHarmless() {
        assertEquals("Document", QuicklinkFile.parse("droidcast-file:%0A%00")!!.name)
        assertEquals("%zz", QuicklinkFile.parse("droidcast-file:%zz")!!.name)
        assertEquals(512, QuicklinkFile.parse("droidcast-file:" + "a".repeat(5000))!!.name.length)
        assertEquals("日".repeat(512), QuicklinkFile.parse("droidcast-file:" + "%E6%97%A5".repeat(5000))!!.name)
        assertEquals("a" + "é".repeat(511), QuicklinkFile.parse("droidcast-file:a" + "%C3%A9".repeat(5000))!!.name)
        assertNull(QuicklinkFile.parse("droidcast-file:a#a.b;component=x")!!.app)
        assertNull("A long package from a backup is ignored", QuicklinkFile.parse("droidcast-file:a#a${".a".repeat(65_000)}")!!.app)
        assertNull("A folder has no app", QuicklinkFile.parse("droidcast-folder:a#$app")!!.app)
    }

    @Test fun aBackupFullOfLongFileNamesDoesNotSlowTheSearch() {
        // As much as a backup can hold. The list is built again for every typed letter, so the unread rest of a name must cost almost nothing.
        fun links(length: Int) = List(40) { link("$it", "File", "droidcast-file:" + "%41".repeat(length)) }
        fun time(items: List<SavedItem>) = List(12) {
            kotlin.system.measureNanoTime { repeat(5) { items.forEach { item -> assertEquals("File · " + "A".repeat(512), quicklinkCommand(item).subtitle) } } }
        }.min() / 1e6
        val short = links(2000); val long = links(43_000); time(short); time(long)
        val plain = time(short); val took = time(long)
        assertTrue("$took ms for long names, $plain ms for short ones", took < plain * 10)
    }

    @Test fun aChoiceThatIsNoLongerOfferedIsNotAnAnswer() {
        val state = QuicklinkArguments()
        fun field(vararg options: String, default: String? = null) = TemplateEngine.Argument("Sort", options.toList(), default, default == null)
        state.choose("links:a", "Sort", "old")
        assertTrue(state.answered("links:a", field("new", "old")))
        assertFalse(state.answered("links:a", field("new", "best")))
        assertTrue(state.answered("links:a", field("new", default = "old")))
        state.choose("links:a", "Sort", "")
        assertTrue("None is an answer", state.answered("links:a", field("new", default = "")))
        assertFalse(state.answered("links:a", field("new")))
    }

    @Test fun theEditorCompletesAPlainWebsiteOnly() {
        fun saved(text: String, with: String? = null) = QuicklinkDraft("").apply { this.app = with }.body(text)
        assertEquals("https://github.com/a?q={query}", saved("github.com/a?q={query}"))
        val named = "github.com/search?q={argument name=\"Words\"}&type={argument name=\"Type\" options=\"a, b\"}"
        assertEquals("https://$named", saved(named))
        assertEquals("https://example.com:8080/a", saved(" example.com:8080/a "))
        assertEquals("https://example.com/@me", saved("example.com/@me"))
        assertEquals("intent://example.com#Intent;scheme=https;package=$app;end", saved("example.com", app))
        for (text in listOf("localhost", "1.2.3", "10.5", "a..com", ".com", "example.com b", "example.c", "javascript:alert(1)", "tel:555", "example.com:x/a", "{query}.com x", "me@example.com"))
            assertEquals(text, saved(text))
    }

    @Test fun editingAnAppOrFileQuicklinkWithoutChangesKeepsIt() {
        for (body in listOf("https://x.com/{query}", QuicklinkApps.join("https://x.com/{query}", app), "intent://x#Intent;scheme=zxing;end",
            QuicklinkFile("a b.pdf", false, app).body, QuicklinkFile("Work", true).body))
            QuicklinkDraft(body).let { assertEquals(body, it.body(it.link)) }
        assertEquals("https://x.com", QuicklinkDraft(QuicklinkApps.join("https://x.com", app)).link)
    }

    @Test fun fieldsMoveBelowOrAwayWhenTheyDoNotFit() {
        assertEquals(ArgumentPlacement.HEADER, ArgumentPlacement.of(1280, 800, 1f))
        assertEquals(ArgumentPlacement.BELOW, ArgumentPlacement.of(1280, 800, 2f))
        assertEquals(ArgumentPlacement.BELOW, ArgumentPlacement.of(411, 890, 2f))
        assertEquals("Phone on its side", ArgumentPlacement.NONE, ArgumentPlacement.of(680, 360, 1f))
    }

    @Test fun aLargerInterfaceLeavesLessRoomForFields() {
        fun at(width: Int, height: Int, size: InterfaceSize) = ArgumentPlacement.of(width, height, 1f, size)
        assertEquals(ArgumentPlacement.HEADER, at(800, 1280, InterfaceSize.STANDARD))
        assertEquals("667 dp are left", ArgumentPlacement.BELOW, at(800, 1280, InterfaceSize.LARGER))
        assertEquals(ArgumentPlacement.BELOW, at(411, 700, InterfaceSize.STANDARD))
        assertEquals("583 dp are left", ArgumentPlacement.NONE, at(411, 700, InterfaceSize.LARGER))
    }

    @Test fun onlyLinksThatTakeTypedTextAreFallbacks() {
        val links = listOf(link("b", "beta", "https://b.com/?q={query}"), link("a", "Alpha", QuicklinkApps.join("https://a.com/?q={argument name=Q}", app)),
            link("s", "Selected", "https://s.com/{selection}"), link("plain", "Plain", "https://p.com"), link("clip", "Clip", "https://c.com/{clipboard}"),
            link("choice", "Choice", "https://c.com/{argument name=T options=\"a, b\"}"), link("file", "File", QuicklinkFile("{query}", false).body))
        val accepting = QuicklinkFallbacks.accepting(links)
        assertEquals(listOf("links:b", "links:a", "links:s"), accepting.map { it.id })
        val rows = QuicklinkFallbacks.rows(accepting, " cats & dogs ", setOf("links:s"))
        assertEquals(listOf("Selected", "Alpha", "beta"), rows.map { it.title })
        assertTrue(rows.all { it.argument == "cats & dogs" && it.alias.isEmpty() && QuicklinkFallbacks.isRow(it.id) })
        assertEquals("links:s", QuicklinkFallbacks.linkId(rows.first().id)); assertEquals("links:s", QuicklinkFallbacks.linkId("links:s"))
        assertEquals("https://a.com/?q={argument name=Q}", rows[1].subtitle)
    }

    @Test fun aLongQueryIsShortenedInTheHeading() {
        assertEquals("Use “cats” with…", QuicklinkFallbacks.title(" cats "))
        assertEquals(72, QuicklinkFallbacks.title("a".repeat(500) + "end").removePrefix("Use “").removeSuffix("” with…").also { assertTrue(it.endsWith("end")) }.length)
    }
}
