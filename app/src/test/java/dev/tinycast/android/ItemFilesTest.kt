package dev.tinycast.android

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Instant
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Every file here is made up. None was written by Tinycast or Raycast. */
class ItemFilesTest {
    @get:Rule val english = EnglishText()

    /** Stands in for BackupCodec's link rule, which needs Android. ItemFilesDeviceTest uses the real one. */
    private val validate = { category: BackupCategory, item: SavedItem ->
        if (category == BackupCategory.LINKS) require(Regex("(https?://|intent:|mailto:).+").matches(item.body)) { "Not a link" }
        if (category == BackupCategory.SNIPPETS) SnippetRules.validate(item)
    }
    private fun importer(limits: ForeignImport.Limits = ForeignImport.Limits()) = ForeignImport(validate, { null }, limits)
    private fun read(bytes: ByteArray, name: String = "file.json", limits: ForeignImport.Limits = ForeignImport.Limits()) =
        importer(limits).read(Once(bytes), null, name) { throw AssertionError("Read as a Droidcast backup") }
    /** On a device a read after closing never returns. */
    private class Once(bytes: ByteArray) : java.io.FilterInputStream(ByteArrayInputStream(bytes)) {
        private var closed = false
        override fun close() { closed = true }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int { check(!closed); return super.read(buffer, offset, length) }
        override fun read(): Int { check(!closed); return super.read() }
    }
    private fun read(text: String, name: String = "file.json") = read(text.toByteArray(), name)
    private fun refusal(work: () -> Unit): String = assertThrows(ImportFailure::class.java) { work() }.message!!
    private fun BackupDocument.skip(what: String, reason: String) = skipped.single { it.what == what && reason in it.reason }
    private fun zip(vararg files: Pair<String, ByteArray>) = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip -> files.forEach { (name, content) -> zip.putNextEntry(ZipEntry(name)); zip.write(content); zip.closeEntry() } }
    }.toByteArray()
    private fun written(work: (ByteArrayOutputStream) -> Unit) = ByteArrayOutputStream().also(work).toByteArray().decodeToString()
    private fun List<SavedItem>.bare() = map { it.copy(id = "", alias = "") }

    @Test fun readsTinycastsQuicklinkDocument() {
        val document = read("""{"quicklinks":[
            {"createdAt":"2026-12-01T08:00:00Z","iconSymbol":"ladybug","id":"A","isEnabled":true,"link":"example.com/issues?q={argument}","name":"Issues","pinnedAt":"2026-12-02T08:00:00Z","showsInRootSearch":true},
            {"id":"B","isEnabled":true,"link":"https://example.com/team","name":"Team","openWithBundleID":"com.example.browser","showsInRootSearch":false,"iconSymbol":"graduationcap"},
            {"id":"C","isEnabled":false,"link":"https://example.com/old","name":"Old","showsInRootSearch":true},
            {"id":"D","link":"~/Projects","name":"Projects"}],"version":1}""")
        assertEquals("", document.source)
        val (issues, team) = document.data.links.also { assertEquals(2, it.size) }
        assertEquals(Triple("https://example.com/issues?q={query}", "bug-16", false), Triple(issues.body, issues.icon, issues.hidden))
        assertEquals(Triple("https://example.com/team", "", true), Triple(team.body, team.icon, team.hidden))
        assertEquals(setOf(issues.id), document.data.pins)
        assertEquals(setOf(BackupCategory.LINKS, BackupCategory.PREFERENCES), document.categories)
        assertEquals(listOf("Old"), document.skip("Quicklinks", "turned off").names)
        assertEquals(listOf("Projects"), document.skip("Quicklinks", "Not a link").names)
        assertEquals(listOf("Team"), document.skip("Quicklink apps", "default app").names)
        assertEquals(listOf("Team"), document.skip("Quicklink icons", "automatic one").names)
    }

    @Test fun readsRaycastsListsAndTellsQuicklinksFromSnippets() {
        val document = read("""[
            {"name":"Search","link":"https://example.com/?q={argument name=\"query\"}","iconName":"magnifying-glass-16","openWith":"Safari"},
            {"name":"Odd","link":"https://example.com/odd","iconName":"no-such-icon-16"},
            {"name":"Reply","text":"Thanks {argument}\n","keyword":"!re"},
            {"title":"Titled","text":"Named as in a Raycast export"},
            {"name":"Reply","text":"Thanks {argument}\n","keyword":"!re"},
            {"name":"Neither"}, 7, "text", null, [1]]""")
        assertEquals(listOf("magnifying-glass-16", ""), document.data.links.map { it.icon })
        assertEquals("https://example.com/?q={argument name=\"query\"}", document.data.links[0].body)
        assertEquals(listOf(Triple("Reply", "Thanks {argument}\n", "!re"), Triple("Titled", "Named as in a Raycast export", "")), document.data.snippets.map { Triple(it.title, it.body, it.alias) })
        assertEquals(listOf("Reply"), document.skip("Snippets", "more than once").names)
        assertEquals(5, document.skip("Other entries", "neither quicklinks nor snippets").count)
        assertEquals(listOf("Odd"), document.skip("Quicklink icons", "automatic one").names)
    }

    @Test fun readsMarkdownByNameAndWithAByteOrderMark() {
        val file = "---\nname: \"Sign \\\"off\\\"\"\nkeyword: \"!so\"\nenabled: true\nshow_confirmation: true\npinned: true\n---\nRegards,\n"
        for (text in listOf(file, "\uFEFF$file")) {
            val document = read(text, "sign-off.MD")
            assertEquals(listOf(Triple("Sign \"off\"", "Regards,\n", "!so")), document.data.snippets.map { Triple(it.title, it.body, it.alias) })
            assertEquals(document.data.snippets.map { it.id }.toSet(), document.data.pins)
            assertEquals(1, document.skip("Snippet messages", "").count)
        }
        // Any text can stand in a Markdown file, also what another format starts with.
        for (text in listOf("[a list] of words", "{\"quicklinks\":[]}", "Just words")) assertEquals(text, read(text, "my-words.md").data.snippets.single().body)
        assertEquals("My Words", read("Just words", "my-words.md").data.snippets.single().title)
        assertEquals(listOf("bad.md"), read("---\nname: broken\n---\nText", "bad.md").skip("Snippets", "settings block").names)
        assertEquals(listOf("bytes.md"), read(byteArrayOf(-1, -2, 3), "bytes.md").skip("Snippets", "readable text").names)
        assertEquals("Choose", refusal { read("Just words", "words.txt") }.take(6))
        assertEquals("A mark in front of JSON", "A", read("\uFEFF[{\"name\":\"A\",\"text\":\"b\"}]").data.snippets.single().title)
    }

    @Test fun readsAZipOfMarkdownFiles() {
        val document = read(zip("folder/" to ByteArray(0), "folder/hello-there.md" to "Hi".toByteArray(), "__MACOSX/folder/._hello-there.md" to byteArrayOf(0, 5), "notes.txt" to "x".toByteArray()), "a.zip")
        assertEquals(listOf("Hello There" to "Hi"), document.data.snippets.map { it.title to it.body })
        assertEquals(listOf("notes.txt"), document.skipped.single().names)
        assertTrue(read(zip("a.txt" to ByteArray(0)), "a.zip").categories.isEmpty())
    }

    @Test fun severalFilesMakeOneImport() {
        val files = importer().ItemFiles()
        files.add("a.json", """[{"name":"A","link":"https://example.com/a"}]""".byteInputStream())
        files.add("b.md", "B".byteInputStream())
        files.add("c.md", "B".byteInputStream())
        val document = files.document()
        assertEquals(listOf("A"), document.data.links.map { it.title }); assertEquals(listOf("B", "C"), document.data.snippets.map { it.title })
        assertTrue("Choose" in refusal { importer().ItemFiles().add("x.tinycast", "AEA1".byteInputStream()) })
    }

    @Test fun leavesDroidcastBackupsToTheirOwnReader() {
        val backup = BackupDocument(BackupData(), emptySet())
        for (text in listOf("""{"format":"dev.droidcast.backup","version":1,"categories":{"LINKS":[]}}""", "{\"quicklinks\":7}", "{}", "{broken", "", " {\"a\":{\"quicklinks\":[]}}")) {
            var given = ""
            assertSame(text, backup, importer().read(Once(text.toByteArray()), null, "x.json") { given = it.readBytes().toString(Charsets.UTF_8); backup })
            assertEquals(text, given)
        }
        // Past the backup limit its reader still gets everything, so that it can say that the file is too large.
        val long = "{" + " ".repeat(BackupCodec.MAX_BYTES + 100) + "}"
        importer().read(Once(long.toByteArray()), null, "x.json") { assertEquals(long.length, it.readBytes().size); backup }
    }

    @Test fun refusesDamagedAndHostileFiles() {
        val entry = """{"name":"A","link":"https://example.com"}"""
        for (text in listOf("[", "[$entry", "[$entry,]", "[$entry] more", "{\"quicklinks\":[$entry", "{\"quicklinks\":[$entry]} {}", "[" + "[".repeat(100_000))) assertTrue(text.take(40), refusal { read(text) }.isNotEmpty())
        val small = ForeignImport.Limits(itemBytes = 1L shl 20, files = 3)
        assertEquals("This file is larger than 1 MiB.", refusal { read(("[" + " ".repeat(2 shl 20) + "]").toByteArray(), limits = small) })
        // Little on disk, and far too much in memory. What is skipped counts as well.
        val zeros = ByteArray(3 shl 20)
        for (name in listOf("a.md", "a.bin", ".hidden")) assertTrue(name, "expands to more data" in refusal { read(zip(name to zeros), "a.zip", small) })
        assertTrue("too many files" in refusal { read(zip(*(1..4).map { "$it.md" to "x".toByteArray() }.toTypedArray()), "a.zip", small) })
        // Also cut exactly between two entries, where what is left looks like a complete shorter file.
        val whole = zip("a.md" to "First".toByteArray(), "b.md" to "Second".toByteArray())
        assertEquals(2, read(whole, "a.zip").data.snippets.size)
        for (length in 4 until whole.size) assertThrows("$length", ImportFailure::class.java) { read(whole.copyOf(length), "a.zip") }
        val many = read("[" + (0..2001).joinToString(",") { """{"name":"$it","text":"x"}""" } + "]")
        assertEquals(2000, many.data.snippets.size); assertEquals(2, many.skipped.single().count)
        assertEquals(1, read("""[{"name":"Long","text":"${"x".repeat(BoundedJson.MAX_TEXT + 1)}"}]""").skipped.single().count)
    }

    @Test fun itsOwnFormOfALinkCountsOnlyWhileItSaysTheSame() {
        val chosen = "intent://example.com/?q={query}#Intent;scheme=https;package=com.example.browser;end"
        fun link(visible: String, own: Any) = read(JSONArray().put(JSONObject().put("name", "A").put("link", visible).put("droidcast", own)).toString()).data.links.single().body
        assertEquals(chosen, link("https://example.com/?q={argument}", JSONObject().put("link", chosen)))
        assertEquals("https://other.example/", link("https://other.example/", JSONObject().put("link", chosen)))
        for (own in listOf(JSONObject().put("link", 7), "text", JSONArray())) assertEquals("https://example.com/", link("https://example.com/", own))
    }

    @Test fun exportedQuicklinksComeBackUnchanged() {
        val links = listOf(
            SavedItem("links:1", "Search \"docs\"", "https://example.com/?q={query}", "docs", "book-16", hidden = true),
            SavedItem("links:2", "Named", "https://example.com/{argument name=\"Page\"}/{argument}", "", "number-07-16"),
            SavedItem("links:3", "App", "intent://example.com/a#Intent;scheme=https;package=com.example.browser;end", icon = "airplane-takeoff-16"),
            SavedItem("links:4", "Café 🚀", "mailto:a@example.com"),
            SavedItem("links:5", "File", "droidcast-file:report.pdf"))
        val text = written { ItemExport.quicklinks(links, setOf("links:4", "links:5"), mapOf("links:3" to "app", "links:1" to "d"), Instant.parse("2026-12-25T10:20:30.456Z"), it) }
        val document = ForeignImport(validate, { null }, icons = setOf("book-16", "airplane-takeoff-16")).read(text.byteInputStream(), null, "x.json") { throw AssertionError() }
        assertEquals(emptyList<ImportSkip>(), document.skipped)
        val back = document.data.links
        assertEquals(links.dropLast(1).bare(), back.bare())
        assertEquals(mapOf(back[0].id to "d", back[2].id to "app"), document.data.aliases)
        assertEquals(setOf(back[3].id), document.data.pins)

        val rows = JSONArray(text)
        assertEquals(4, rows.length())
        assertEquals("https://example.com/?q={argument}", rows.getJSONObject(0).getString("link"))
        assertEquals("https://example.com/a", rows.getJSONObject(2).getString("link"))
        assertEquals("book", rows.getJSONObject(0).getString("iconSymbol")); assertFalse(rows.getJSONObject(0).getBoolean("showsInRootSearch"))
        assertEquals("2026-12-25T10:20:30Z", rows.getJSONObject(3).getString("pinnedAt"))
        assertEquals("A plain link needs only the two fields both apps have.", setOf("name", "link", "pinnedAt"), rows.getJSONObject(3).keys().asSequence().toSet())
    }

    @Test fun exportedSnippetsComeBackUnchangedInBothFormats() {
        val snippets = listOf(
            SavedItem("snippets:1", "Sign \"off\" \\ now", "Regards,\n{argument name=\"Name\"}\n", "!so"),
            SavedItem("snippets:2", "Same name", "---\nname: not settings\n---\n"),
            SavedItem("snippets:3", "Same name", "  Windows\r\nlines\r\n\r\n"),
            SavedItem("snippets:4", "a/b: c", "Tab\tand 🚀"))
        val zipped = ByteArrayOutputStream().also { NoteFiles.zip(ItemExport.markdown(snippets, setOf("snippets:2")), it) }.toByteArray()
        for (document in listOf(read(written { ItemExport.snippets(snippets, setOf("snippets:2"), it) }), read(zipped, "x.zip"))) {
            assertEquals(emptyList<ImportSkip>(), document.skipped)
            assertEquals(snippets.map { it.copy(id = "") }, document.data.snippets.map { it.copy(id = "") })
            assertEquals(setOf(document.data.snippets[1].id), document.data.pins)
        }
        val first = ItemExport.markdown(snippets, emptySet()).first().body
        assertEquals("---\nname: \"Sign \\\"off\\\" \\\\ now\"\nkeyword: \"!so\"\nenabled: true\nshow_confirmation: false\n---\nRegards,\n{argument name=\"Name\"}\n", first)
    }

    @Test fun importingAnExportAgainAddsNothing() {
        val current = BackupData(links = listOf(SavedItem("links:1", "Docs", "https://example.com/?q={query}", "docs", "book-16")), snippets = listOf(SavedItem("snippets:1", "Sig", "Bye", "!s")), aliases = mapOf("links:1" to "docs"))
        for (text in listOf(written { ItemExport.quicklinks(current.links, emptySet(), current.aliases, Instant.EPOCH, it) }, written { ItemExport.snippets(current.snippets, emptySet(), it) })) {
            val document = read(text)
            val plan = BackupPlanner.plan(current, document, document.categories, RestorePolicy.MERGE, emptyMap())
            assertEquals(0 to 1, plan.added to plan.skipped); assertEquals(current, plan.data)
        }
    }

    @Test fun everyIconIsBundledAndHasItsOwnName() {
        val bundled = File("src/main/assets/extension-icons.tsv").readLines().map { it.substringBefore('\t') }.toSet()
        assertEquals(emptySet<String>(), (QuicklinkIcons.names.keys + QuicklinkIcons.symbols.values) - bundled)
        assertTrue((bundled + "number-07-16").all(QuicklinkIcons::valid))
        for (bad in listOf("", "book", "../a-16", "Book-16", "a--16", "x".repeat(70) + "-16")) assertFalse(bad, QuicklinkIcons.valid(bad))
        val labels = QuicklinkIcons.names.keys.map(QuicklinkIcons::label)
        assertEquals(labels.size, labels.toSet().size)
        assertEquals("Airplane takeoff", QuicklinkIcons.label("airplane-takeoff-16"))
    }
}
