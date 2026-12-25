package dev.tinycast.android

import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ForeignImportTest {
    @get:Rule val english = EnglishText()

    /** Stands in for BackupCodec's link rule, which needs Android. ForeignImportDeviceTest uses the real one. */
    private val validate = { category: BackupCategory, item: SavedItem ->
        if (category == BackupCategory.LINKS) require(Regex("https?://[^/?#\\s]+.*").matches(item.body)) { "Quicklinks must use complete HTTP or HTTPS URLs" }
        if (category == BackupCategory.SNIPPETS) SnippetRules.validate(item)
    }
    private val inUse = mapOf("calc" to ("calculator" to "Calculator"))
    private fun read(bytes: ByteArray, password: String? = null, limits: ForeignImport.Limits = ForeignImport.Limits()) =
        ForeignImport(validate, inUse::get, limits).read(ByteArrayInputStream(bytes), password) { throw AssertionError("Not a Droidcast backup") }
    private fun refusal(work: () -> Unit): String = assertThrows(ImportFailure::class.java) { work() }.message!!
    private fun BackupDocument.skip(what: String, reason: String) = skipped.single { it.what == what && reason in it.reason }
    private fun manifest(counts: String = "{}", format: String = "2") = """{"format":$format,"appVersion":"1","createdAt":"2026-12-01T08:00:00Z","counts":$counts}"""
    private fun archive(vararg files: Pair<String, String>) = ArchiveBuilder().apply { files.forEach { file(it.first, it.second) } }.file("manifest.json", manifest()).seal()

    @Test fun mapsATinycastBackupAndListsEverythingElse() {
        val document = read(importFixture("sample.tinycast"))
        val data = document.data
        assertEquals("Tinycast", document.source)
        assertEquals(listOf("Café plan", "Field notes", "Packing list"), data.notes.map { it.title }.sorted())
        assertEquals("# Café plan\n\n- [ ] Book a table\n", data.notes.first { it.title == "Café plan" }.body)
        assertEquals(listOf("Search docs" to "https://example.com/search?q={query}", "Team page" to "https://example.com/team", "Look up clipboard" to "https://example.com/?q={clipboard}"), data.links.map { it.title to it.body })
        val signature = data.snippets.first { it.title == "Signature" }
        assertEquals("Regards,\n{argument name=\"Name\"}\n", signature.body)
        assertEquals("!sig", signature.alias)
        assertEquals("Today: {date}\n" to "", data.snippets.first { it.title == "Standup Notes" }.let { it.body to it.alias })
        assertEquals(listOf("Pinned address\n12 Example Street", "Newest copied text", "Older copied text"), data.clips.map { it.body })
        val docs = data.links.first().id
        assertEquals(setOf(docs, signature.id, data.clips.first().id, "new-note"), data.pins)
        assertEquals(mapOf(docs to "docs", signature.id to "sign"), data.aliases)
        // 67 and 81 days of ten-day half-lives are scores near 104 and 274.
        assertEquals(mapOf("search-files" to 1, docs to 3), data.usage)
        assertEquals(setOf(BackupCategory.NOTES, BackupCategory.LINKS, BackupCategory.CLIPS, BackupCategory.SNIPPETS, BackupCategory.PREFERENCES, BackupCategory.LEARNING), document.categories)
        assertTrue(data.shortcuts.bindings.isEmpty())

        assertEquals(listOf("Mail support", "Projects folder"), document.skip("Quicklinks", "complete HTTP or HTTPS").names)
        assertEquals(listOf("Old wiki"), document.skip("Quicklinks", "turned off").names)
        assertEquals(listOf("Team page"), document.skip("Quicklinks", "more than once").names)
        assertEquals(listOf("Team page"), document.skip("Quicklink apps", "default app").names)
        assertEquals(listOf("broken.md"), document.skip("Snippets", "settings block").names)
        assertEquals(listOf("Retired"), document.skip("Snippets", "turned off").names)
        assertEquals(listOf("Standup Notes"), document.skip("Snippet keywords", "one word").names)
        assertEquals(1, document.skip("Clipboard images", "text clips").count)
        assertEquals(listOf("report.pdf"), document.skip("Clipboard files", "Mac").names)
        assertEquals(listOf("calc, used by Calculator"), document.skip("Aliases", "already in use").names)
        assertEquals(listOf("two words → command:create-note"), document.skip("Aliases", "one word").names)
        assertEquals(listOf("togglePalette", "command:show-notes"), document.skip("Keyboard shortcuts", "Mac keys").names)
        assertEquals(listOf("com.example.editor"), document.skip("Favorites", "Mac apps").names)
        for (what in listOf("Custom commands", "Window layouts", "Mac settings")) assertTrue(what, document.skipped.any { it.what == what })
        assertFalse(data.toString().contains("echo"))
    }

    @Test fun mapsARaycastExportWithoutKeepingCredentials() {
        val file = importFixture("sample.rayconfig")
        assertNull(assertThrows(PasswordNeeded::class.java) { read(file) }.message)
        assertTrue("doesn't open this file" in assertThrows(PasswordNeeded::class.java) { read(file, "Fixture password") }.message!!)
        val document = read(file, "fixture password")
        val data = document.data
        assertEquals("Raycast", document.source)
        assertEquals(listOf("Search issues" to "https://example.com/issues?q={query}"), data.links.map { it.title to it.body })
        assertEquals(listOf(Triple("Reply", "Thanks {argument}", "!re")), data.snippets.map { Triple(it.title, it.body, it.alias) })
        assertEquals(listOf("Raycast pinned text", "Raycast recent text"), data.clips.map { it.body })
        assertEquals(setOf("search-files", data.clips.first().id), data.pins)
        assertEquals(mapOf("search-files" to "ff"), data.aliases)
        assertEquals(listOf("Open editor"), document.skip("Quicklinks", "HTTP").names)
        assertEquals(1, document.skip("Snippets", "text you want").count)
        assertEquals(listOf("tp → createNote", "evil → createNote"), document.skip("Aliases", "doesn't have").names)
        assertEquals(listOf("extensions"), document.skip("Other Raycast data", "never imports").names)
        assertFalse(document.toString().contains("fixture-token"))
    }

    @Test fun anyChangedOrMissingByteOfAnEncryptedExportIsRefused() {
        val whole = importFixture("sample.rayconfig")
        for (length in listOf(9, 11, 12, 40, whole.size / 2, whole.size - 1)) assertThrows("$length", Exception::class.java) { read(whole.copyOf(length), "fixture password") }
        for (at in listOf(8, 40, whole.size - 200, whole.size - 17, whole.size - 1)) {
            val changed = whole.copyOf().also { it[at] = (it[at].toInt() xor 1).toByte() }
            try { read(changed, "fixture password"); fail("Byte $at") } catch (_: PasswordNeeded) { } catch (_: ImportFailure) { }
        }
        assertTrue("format 4" in refusal { read(RaycastBuilder.seal("{}", version = 4), "synthetic") })
        assertThrows(ImportFailure::class.java) { read(RaycastBuilder.seal("""{"snippets":{"snippets":[}"""), "synthetic") }
        assertThrows(ImportFailure::class.java) { read(RaycastBuilder.seal("{} trailing"), "synthetic") }
        assertThrows(ImportFailure::class.java) { read(RaycastBuilder.seal("", payload = "not gzip".toByteArray()), "synthetic") }
    }

    @Test fun compressedExportsAndOversizedFilesStopAtTheirLimits() {
        val zeros = RaycastBuilder.seal("""{"extensions":"${"0".repeat(20_000_000)}"}""")
        assertTrue(zeros.size < 100_000)
        assertTrue("expands" in refusal { read(zeros, "synthetic", ForeignImport.Limits(decodedBytes = 1_000_000)) })
        assertTrue("larger than" in refusal { read(zeros, "synthetic", ForeignImport.Limits(exportBytes = 1000)) })
        assertTrue("larger than" in refusal { read(importFixture("sample.tinycast"), limits = ForeignImport.Limits(archiveBytes = 1000)) })
        val header = RaycastBuilder.gzip("""{"schemaVersion":3,"x":"${"0".repeat(3_000_000)}"}""".toByteArray())
        assertThrows(ImportFailure::class.java) { read("RAYCFG3\n".toByteArray() + ArchiveBuilder.int(header.size) + header + ByteArray(64), "x") }
    }

    @Test fun refusesOtherFormatsVersionsAndIncompleteBackups() {
        assertTrue("isn't a Tinycast backup" in refusal { read(ArchiveBuilder().file("notes/a.md", "a").seal()) })
        for (format in listOf("1", "3")) {
            // A newer layout is reported as its version, not as damage, even when the manifest comes last.
            val newer = ArchiveBuilder().file("clipboard/items.jsonl", "[changed").file("manifest.json", manifest(format = format)).seal()
            assertTrue("format $format" in refusal { read(newer) })
        }
        assertTrue("damaged" in refusal { read(ArchiveBuilder().file("manifest.json", manifest("""{"notes":2}""")).file("notes/a.md", "a").seal()) })
        // Quicklinks that were turned off or refused still count toward the total.
        val links = """{"quicklinks":[{"name":"Off","link":"https://example.com","isEnabled":false},{"name":"Folder","link":"~/a"}]}"""
        fun linked(total: Int) = read(ArchiveBuilder().file("manifest.json", manifest("""{"quicklinks":$total}""")).file("quicklinks.json", links).seal())
        assertEquals(2, linked(2).skipped.sumOf { it.count })
        assertTrue("damaged" in refusal { linked(3) })
        assertTrue("damaged" in refusal { read(archive("clipboard/items.jsonl" to """{"kind":"text","text":"a"}{"kind":""")) })
        assertTrue("unsafe" in refusal { read(archive("notes/../../a.md" to "a")) })
        assertTrue("Choose a" in refusal { read(ByteArray(64) { 0x55 }) })
        var droidcast = ""
        val text = "  {\"format\":\"dev.droidcast.backup\"}"
        ForeignImport(validate, inUse::get).read(ByteArrayInputStream(text.toByteArray()), null) { droidcast = it.readBytes().decodeToString(); BackupDocument(BackupData(), emptySet()) }
        assertEquals(text, droidcast)
    }

    @Test fun aFileCannotSmuggleOneCategoryInsideAnother() {
        val everything = """{"quicklinks":[{"name":"Crafted","link":"https://example.com"}],"launcherAliases":{"command:search-files":"zz"},"favoriteApps":["command:create-note"],"customCommands":[{"command":"echo"}]}"""
        read(archive("custom-commands.json" to everything)).let { assertTrue(it.categories.isEmpty()); assertEquals(BackupData(shortcuts = ShortcutConfiguration(emptyMap())), it.data) }
        assertEquals(setOf(BackupCategory.LINKS), read(archive("quicklinks.json" to everything)).categories)
        assertEquals(setOf(BackupCategory.PREFERENCES), read(archive("settings.json" to everything)).categories)
    }

    @Test fun importingTheSameFileAgainAddsNothingAndKeepsLocalEdits() {
        val first = read(importFixture("sample.tinycast"))
        fun merge(old: BackupData, document: BackupDocument) = document.fitting(old.clips, RestorePolicy.MERGE).let { BackupPlanner.plan(old, it, it.categories, RestorePolicy.MERGE, emptyMap()) }
        val once = merge(BackupData(), first)
        assertEquals(first.data.notes.size + first.data.links.size + first.data.clips.size + first.data.snippets.size, once.added)
        val edited = once.data.copy(notes = once.data.notes.map { if (it.title == "Café plan") it.copy(body = "Edited here") else it })
        val twice = merge(edited, read(importFixture("sample.tinycast")))
        assertEquals(0, twice.added)
        assertEquals(edited, twice.data)
    }

    @Test fun aLongHistoryKeepsPinnedAndNewestClipsAndNeverBlocksAMerge() {
        val lines = (0 until 500).joinToString("\n") { """{"kind":"text","text":"clip $it","createdAt":"2026-01-01T${"%02d".format(it / 60)}:${"%02d".format(it % 60)}:00Z"${if (it == 3) ",\"pinnedAt\":\"2026-01-01T00:00:00Z\"" else ""}}""" }
        val document = read(archive("clipboard/items.jsonl" to lines))
        assertEquals(listOf("clip 3") + (499 downTo 401).map { "clip $it" }, document.data.clips.map { it.body })
        assertEquals(400, document.skip("Saved clips", "up to 100").count)
        val saved = List(97) { SavedItem("clips:$it", "Mine $it", "mine") } + document.data.clips[1]
        val merged = document.fitting(saved, RestorePolicy.MERGE)
        assertEquals(listOf("clip 3", "clip 499", "clip 498"), merged.data.clips.map { it.body })
        assertEquals(100, BackupPlanner.plan(BackupData(clips = saved), merged, setOf(BackupCategory.CLIPS), RestorePolicy.MERGE, emptyMap()).data.clips.size)
        assertEquals(100, document.fitting(saved, RestorePolicy.REPLACE).data.clips.size)
        assertTrue(document.fitting(List(100) { SavedItem("clips:$it", "Mine $it", "mine") }, RestorePolicy.MERGE).data.pins.isEmpty())
    }

    @Test fun aWebsiteWithoutAProtocolKeepsItsNamedArguments() {
        fun link(link: String) = """{"name":"$link","link":"$link"}""".replace("'", "\\\"")
        val document = read(archive("quicklinks.json" to """{"quicklinks":[${listOf("example.com/find?q={argument name='Words' options='a, b'}&n={date}",
            "example.com{argument name='Rest'}", "two words.example.com", "example.com/a b").joinToString(transform = ::link)}]}"""))
        assertEquals(listOf("https://example.com/find?q={argument name=\"Words\" options=\"a, b\"}&n={date}"), document.data.links.map { it.body })
        assertEquals(3, document.skip("Quicklinks", "HTTP").count)
    }

    @Test fun aShortenedTitleNeverEndsInHalfAnEmoji() {
        val clip = "x".repeat(59) + "😀 tail"; val note = "y".repeat(119) + "😀 tail"; val skipped = "z".repeat(79) + "😀 tail"
        val document = read(archive("clipboard/items.jsonl" to """{"kind":"text","text":"$clip"}""", "notes/Untitled.md" to note,
            "quicklinks.json" to """{"quicklinks":[{"name":"$skipped","link":"~/Projects"}]}"""))
        assertEquals("x".repeat(59) to clip, document.data.clips.single().let { it.title to it.body })
        assertEquals("y".repeat(119) to note, document.data.notes.single().let { it.title to it.body })
        assertEquals(listOf("z".repeat(79)), document.skip("Quicklinks", "HTTP").names)
    }

    @Test fun oversizedItemsAreListedInsteadOfRefusingTheFile() {
        val long = "x".repeat(BoundedJson.MAX_TEXT + 1)
        val document = read(archive("notes/Long.md" to long, "notes/Huge.md" to "x".repeat(600_000), "notes/Kept.md" to "x".repeat(BoundedJson.MAX_TEXT),
            "clipboard/items.jsonl" to """{"kind":"text","text":"$long"}""", "quicklinks.json" to """{"quicklinks":[{"name":"${"n".repeat(513)}","link":"https://example.com"}]}"""))
        assertEquals(listOf("Kept"), document.data.notes.map { it.title })
        assertEquals(2, document.skipped.filter { it.what == "Notes" }.sumOf { it.count })
        assertEquals(1, document.skip("Saved clips", "longer than").count)
        assertEquals(1, document.skip("Quicklinks", "names are longer").count)
        val many = read(archive(*Array(60) { "notes/Note $it.md" to "$it" + "é".repeat(120_000) }))
        val limited = many.skip("Notes", "limit")
        assertEquals(60, limited.count + many.data.notes.size)
        assertTrue(many.data.notes.sumOf { it.body.toByteArray().size } < BackupCodec.MAX_BYTES)
        assertEquals(2000, read(archive(*Array(2005) { "notes/$it.md" to "$it" })).data.notes.size)
    }

    @Test fun textCutAtTheLimitIsNeverTrimmedIntoAWholeOne() {
        val long = " ".repeat(200) + "x".repeat(BoundedJson.MAX_TEXT)
        val document = read(archive("quicklinks.json" to """{"quicklinks":[{"name":"Link","link":"${" ".repeat(BoundedJson.MAX_TEXT - 20)}https://example.com/long"},{"name":"$long","link":"https://example.com"}]}""",
            "settings.json" to """{"launcherAliases":{"command:create-note":"${" ".repeat(1020)}abcdef"}}"""))
        assertTrue(document.data.links.isEmpty())
        assertEquals(1, document.skip("Quicklinks", "They are longer than").count); assertEquals(1, document.skip("Quicklinks", "names are longer").count)
        assertEquals("abcdef", document.data.aliases["new-note"])
    }

    @Test fun referencesFindALinkWhateverTheCaseOfItsId() {
        val document = read(archive("quicklinks.json" to """{"quicklinks":[{"id":"AbC-1","name":"Docs","link":"https://example.com"}]}""",
            "settings.json" to """{"launcherAliases":{"quicklink:ABC-1":"docs"},"favoriteApps":["quicklink:abc-1"]}"""))
        val id = document.data.links.single().id
        assertEquals("docs", document.data.aliases[id]); assertEquals(setOf(id), document.data.pins)
    }

    @Test fun aSnippetsMessageSettingIsListedAsLeftOut() {
        val document = read(archive("snippets/a.md" to "---\nname: \"Sign\"\nshow_confirmation: true\n---\nText", "snippets/b.md" to "---\nname: \"Quiet\"\nshow_confirmation: false\n---\nText"))
        assertEquals(setOf("Sign", "Quiet"), document.data.snippets.map { it.title }.toSet())
        assertEquals(listOf("Sign"), document.skip("Snippet messages", "kept").names)
    }

    @Test fun snippetFilesFollowTinycastsStrictSettingsBlock() {
        SnippetFile.parse("my-reply.md", "Just text").let { assertEquals("My Reply" to "Just text", it.name to it.text) }
        SnippetFile.parse("x.md", "---\r\nNAME: \"A \\\"b\\\"\\n\\\\\"\r\n\r\npinned: true\r\n---\r\nBody\r\n").let {
            assertEquals("A \"b\"\n\\", it.name); assertEquals("Body\r\n", it.text); assertTrue(it.pinned && it.enabled)
        }
        assertEquals("", SnippetFile.parse("x.md", "---\nenabled: true\n---").text)
        assertEquals("X", SnippetFile.parse("x.md", "---\nname: \"  \"\n---\nBody").name)
        for (bad in listOf("---\nname: \"a\"", "---\nname: a\n---\n", "---\nother: \"a\"\n---\n", "---\nenabled: yes\n---\n", "---\nenabled: true\nenabled: true\n---\n",
            "---\nno separator\n---\n", "---\nname: \"a\" b\n---\n", "---\nname: \"a\\q\"\n---\n", "---\nname: \"a\\\n---\n", "---\nname: \"\n---\n")) {
            assertThrows(bad, ImportFailure::class.java) { SnippetFile.parse("x.md", bad) }
        }
        assertEquals(100_000, SnippetFile.parse("x.md", "---\nname: \"${"n".repeat(100_000)}\"\n---\n").name.length)
    }

    @Test fun aFileThatNeedsTooMuchMemoryIsRefusedInsteadOfCrashing() {
        val full = object : InputStream() { override fun read(): Int = throw OutOfMemoryError() }
        assertTrue("more memory" in refusal { ForeignImport(validate, inUse::get).read(full, null) { throw AssertionError() } })
        // Names are cut long before thousands of them could fill the memory, so these two become one.
        val key = "k".repeat(100_000)
        val document = read(archive("settings.json" to """{"launcherAliases":{"${key}a":"one","${key}b":"two"}}""", "learning/ranking.json" to
            """{"${key}a":{"anchor":"2026-12-02T08:00:00Z"},"${key}b":{"anchor":"2026-12-02T08:00:00Z"}}"""))
        assertEquals(1, document.skip("Aliases", "doesn't have").count); assertEquals(1, document.skip("Ranking", "doesn't have").count)
    }

    @Test fun aFileThatNamesTooManyThingsKeepsOnlyTheFirstOnes() {
        val many = 1..5001
        val links = many.joinToString(",", """{"quicklinks":[""", "]}") { """{"id":"L$it","name":"Same","link":"https://example.com/","isEnabled":true}""" }
        // The link repeats under 5,001 ids. The last id is no longer known, so its alias has no target.
        val document = read(archive("quicklinks.json" to links, "settings.json" to """{"launcherAliases":{"quicklink:l1":"first","quicklink:l5001":"last"}}"""))
        assertEquals(listOf("first"), document.data.aliases.values.toList())
        assertEquals(5000, document.skip("Quicklinks", "more than once").count)
        assertEquals(listOf("last → quicklink:l5001"), document.skip("Aliases", "doesn't have").names)
        val references = read(archive(
            "settings.json" to """{"launcherAliases":{${many.joinToString(",") { "\"a$it\":\"x$it\"" }}},"favoriteApps":[${many.joinToString(",") { "\"f$it\"" }}]}""",
            "learning/ranking.json" to many.joinToString(",", "{", "}") { """"r$it":{"anchor":"2026-12-02T08:00:00Z"}""" }))
        for (what in listOf("Aliases", "Favorites", "Ranking")) references.skip(what, "doesn't have").let {
            assertEquals(what, 5000, it.count); assertEquals("Only the first names are kept", 200, it.names.size)
        }
    }

    @Test fun interruptingTheReaderStopsIt() {
        val endless = object : InputStream() {
            private val start = ByteArrayInputStream("RAYCFG3\n".toByteArray())
            override fun read(): Int = start.read().let { if (it >= 0) it else 0 }
        }
        val outcome = AtomicReference<Throwable>()
        for (work in listOf<() -> Unit>(
            { ForeignImport(validate, inUse::get, ForeignImport.Limits(exportBytes = Long.MAX_VALUE)).read(endless, "x") { throw AssertionError() } },
            { while (true) Scrypt.derive(ByteArray(1), ByteArray(1), 16384, 8, 32) })) {
            outcome.set(null)
            val reader = Thread { try { work() } catch (error: Throwable) { outcome.set(error) } }
            reader.start(); Thread.sleep(100); reader.interrupt(); reader.join(5000)
            assertTrue("${outcome.get()}", outcome.get() is InterruptedException)
        }
    }
}
