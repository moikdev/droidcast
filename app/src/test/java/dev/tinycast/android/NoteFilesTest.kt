package dev.tinycast.android

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.zip.ZipInputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class NoteFilesTest {
    @get:Rule val english = EnglishText()

    private fun read(name: String, bytes: ByteArray) = NoteFiles.read(name, ByteArrayInputStream(bytes))
    private fun rejected(name: String, bytes: ByteArray) = assertThrows(NoteFiles.Rejected::class.java) { read(name, bytes) }.message!!
    private fun note(title: String, body: String = "", id: String = "notes:$title") = SavedItem(id, title, body)

    @Test fun textIsReadExactlyAndLineEndingsBecomeUniform() {
        assertEquals(NoteFiles.Entry("Plan 日本", "# Hé 🌱\nb\nc"), read("Plan 日本.md", "# Hé 🌱\r\nb\rc".toByteArray()))
        assertEquals("a.b", read("a.b.TXT", ByteArray(0)).title)
        assertEquals("Untitled", read(" .markdown", "x".toByteArray()).title)
        assertEquals(NoteRules.MAX_TITLE, read("t".repeat(900) + ".md", ByteArray(0)).title.length)
    }
    @Test fun knownEncodingsAreAcceptedAndOthersAreNotGuessed() {
        val text = "é日🌱"
        assertEquals(text, read("a.md", byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + text.toByteArray()).body)
        assertEquals(text, read("a.md", byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + text.toByteArray(Charsets.UTF_16LE)).body)
        assertEquals(text, read("a.md", byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + text.toByteArray(Charsets.UTF_16BE)).body)
        assertTrue(rejected("a.md", "café".toByteArray(Charsets.ISO_8859_1)).contains("UTF-8"))
        assertTrue(rejected("a.md", byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x00, 0xD8.toByte())).contains("UTF-8"))
        assertEquals("This file isn't text.", rejected("a.txt", byteArrayOf(80, 75, 0, 1)))
    }
    @Test fun onlyTextFileNamesAndSizesAreAccepted() {
        for (name in listOf("a.png", "a", "md", "a.md.exe", "")) assertTrue(rejected(name, "x".toByteArray()).startsWith("Only .md"))
        assertEquals(NoteRules.MAX_BODY, read("a.md", "日".repeat(NoteRules.MAX_BODY).toByteArray()).body.length)
        assertTrue(rejected("a.md", ByteArray(NoteRules.MAX_BODY + 1) { 'a'.code.toByte() }).contains("131"))
        // An endless provider stream stops at the limit.
        val endless = object : InputStream() { var served = 0L; override fun read(): Int { served++; return 'a'.code } }
        assertThrows(NoteFiles.Rejected::class.java) { NoteFiles.read("a.md", endless) }
        assertTrue(endless.served <= NoteFiles.MAX_FILE_BYTES + 1L)
    }
    @Test fun importingAgainAddsNothingAndNeverReplacesANote() {
        val notes = listOf(note("Plan", "old"), note("Kept", "same"))
        val plan = NoteFiles.plan(notes, listOf("plan" to "new", "Kept" to "same", "PLAN" to "newer", "Kept" to "same").map { it.first to NoteFiles.Entry(it.first, it.second) }, emptyList())
        assertEquals(listOf("plan 2", "PLAN 3"), plan.added.map { it.title }); assertEquals(2, plan.duplicates)
        assertEquals(plan.added.size, plan.added.map { it.id }.toSet().size)
        assertTrue(plan.added.all { Regex("notes:[A-Za-z0-9_-]{1,80}").matches(it.id) })
        val full = NoteFiles.plan(List(NoteRules.MAX_COUNT) { note("n$it") }, listOf("x.md" to NoteFiles.Entry("x", "y")), emptyList())
        assertTrue(full.added.isEmpty()); assertEquals("x.md", full.problems.single().file)
    }
    @Test fun aLongImportedNameIsNotCutInsideACharacter() {
        val title = read("a" + "🌱".repeat(300) + ".md", "x".toByteArray()).title
        assertEquals("a" + "🌱".repeat((NoteRules.MAX_TITLE - 1) / 2), title)
        val numbered = NoteFiles.plan(listOf(note(title)), listOf("x.md" to NoteFiles.Entry(title, "y")), emptyList()).added.single().title
        assertTrue(numbered, numbered.endsWith(" 2") && numbered.toByteArray().toString(Charsets.UTF_8) == numbered && numbered.length <= NoteRules.MAX_TITLE)
    }
    @Test fun fileNamesAreSafeAndUniqueInTheZip() {
        assertEquals("a-b-c", NoteFiles.fileName("a/b\\c")); assertEquals("Untitled", NoteFiles.fileName("../..".replace("/", "")))
        assertEquals("-etc-passwd", NoteFiles.fileName("../etc/passwd")); assertEquals("Untitled", NoteFiles.fileName(" . "))
        assertEquals(99, NoteFiles.fileName("x" + "🌱".repeat(80)).length)
        // Windows keeps these names for devices, with any ending.
        for ((title, name) in mapOf("CON" to "CON_", "nul" to "nul_", "AUX.txt" to "AUX_.txt", "com1" to "com1_", "LPT9 . x" to "LPT9_ . x", "Console" to "Console", "COM10" to "COM10", "a.con" to "a.con"))
            assertEquals(name, NoteFiles.fileName(title))
        assertEquals("CON_", NoteFiles.fileName("CON" + " ".repeat(97) + "x"))
        // File systems count bytes, and the longest number and ending still have to fit.
        for (title in listOf("日".repeat(100), "🌱".repeat(100), "é".repeat(300), "a".repeat(300), "a" + "日".repeat(200))) {
            val bytes = (NoteFiles.fileName(title) + " 2000.md").toByteArray().size
            assertTrue("$title: $bytes", bytes <= 255 && NoteFiles.fileName(title).toByteArray().toString(Charsets.UTF_8) == NoteFiles.fileName(title))
        }
        assertEquals("a-b", NoteFiles.fileName("a\ud83cb"))
        val notes = listOf(note("Same", "one", "1"), note("same", "two 日本", "2"), note("Same 2", "three", "3"), note("../up", "", "4"))
        val output = ByteArrayOutputStream(); NoteFiles.zip(notes, output)
        val files = LinkedHashMap<String, String>()
        ZipInputStream(ByteArrayInputStream(output.toByteArray())).use { zip -> while (true) { val entry = zip.nextEntry ?: break; files[entry.name] = zip.readBytes().toString(Charsets.UTF_8) } }
        assertEquals(mapOf("Same.md" to "one", "same 2.md" to "two 日本", "Same 2 2.md" to "three", "-up.md" to ""), files)
    }
    @Test fun anOldOversizedNoteCanBeShortenedButNotGrown() {
        val old = note("Big", "a".repeat(NoteRules.MAX_BODY + 10))
        NoteRules.validate(old.copy(body = old.body.dropLast(1)), listOf(old))
        assertThrows(IllegalArgumentException::class.java) { NoteRules.validate(old.copy(body = old.body + "a"), listOf(old)) }
        assertThrows(IllegalArgumentException::class.java) { NoteRules.validate(old.copy(id = "notes:other"), listOf(old)) }
        assertThrows(IllegalArgumentException::class.java) { NoteRules.validate(note("one more"), List(NoteRules.MAX_COUNT) { note("n$it") }) }
    }
}
