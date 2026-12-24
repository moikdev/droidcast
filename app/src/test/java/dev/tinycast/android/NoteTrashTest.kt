package dev.tinycast.android

import java.io.File
import java.io.IOException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NoteTrashTest {
    @get:Rule val english = EnglishText()
    @get:Rule val temporary = TemporaryFolder()
    private val folder get() = File(temporary.root, "deleted-notes")
    private var now = 1_800_000_000_000L
    private val day = 86_400_000L
    private val trash by lazy { NoteTrash(folder) { now } }
    private fun note(id: String, title: String = id, body: String = "text of $id") = SavedItem("notes:$id", title, body)

    @Test fun aNoteComesBackAsItWas() {
        val entry = DeletedNote(note("a", "Títle \"1\"", "# Hé 🌱\r\n\u2028\\ end" + "x".repeat(NoteRules.MAX_BODY)), true, "memo", KeyChord(50, ShortcutRules.CTRL or ShortcutRules.ALT))
        val file = trash.add(entry)
        assertEquals(entry, NoteTrash(folder) { now }.read(file)); assertEquals(DeletedNote(note("b")), trash.read(trash.add(DeletedNote(note("b")))))
    }
    @Test fun theListIsNewestFirstAndNamesUnnamedNotesByTheirFirstLine() {
        assertEquals(emptyList<NoteTrash.Row>(), trash.list())
        trash.add(DeletedNote(note("old", "Named", "one\n\n two"))); now += day; trash.add(DeletedNote(note("new", "Untitled 3", "- [ ] Milk\nand eggs")))
        assertEquals(listOf(Triple("Milk", "and eggs", now), Triple("Named", "one two", now - day)), trash.list().map { Triple(it.title, it.excerpt, it.deletedAt) })
    }
    @Test fun notesAreErasedAfterThirtyDaysAndNotBefore() {
        trash.add(DeletedNote(note("a", body = "first secret"))); now += day; val second = trash.add(DeletedNote(note("b")))
        now += 29 * day - 1; assertEquals(2, trash.list().size)
        now += 1; assertEquals(listOf(second), trash.list().map { it.file })
        assertTrue("Nothing of it is left", folder.walk().filter(File::isFile).none { "first secret" in it.readText() })
        now += day; trash.purge(); assertEquals(0, folder.list()!!.size)
    }
    @Test fun aClockThatWasAheadKeepsNothingLonger() {
        now += 400 * day; trash.add(DeletedNote(note("a"), true)); now -= 400 * day
        val row = trash.list().single(); assertEquals(now, row.deletedAt); assertEquals(DeletedNote(note("a"), true), trash.read(row.file))
        now += 30 * day - 1; assertEquals(listOf(row), trash.list()); now += 1; assertEquals(0, trash.list().size)
    }
    @Test fun anExcerptEndsWithAWholeCharacter() {
        trash.add(DeletedNote(note("a", "Named", "x" + "🌱".repeat(100)))); assertEquals("x" + "🌱".repeat(79) + "…", trash.list().single().excerpt)
    }
    @Test fun erasingRemovesTheFile() {
        val file = trash.add(DeletedNote(note("a"))); trash.add(DeletedNote(note("b")))
        assertTrue(trash.erase(file)); assertNull(trash.read(file)); assertEquals(1, folder.list()!!.size); assertTrue("Twice is fine", trash.erase(file))
    }
    @Test fun damagedAndUnfinishedFilesDoNoHarm() {
        val file = trash.add(DeletedNote(note("a")))
        File(folder, file).writeText("{\"id\":"); File(folder, "$now-x.part").writeText("half a note")
        val row = trash.list().single(); assertEquals("This note can’t be read", row.title); assertNull(trash.read(file)); assertEquals(1, folder.list()!!.size)
        val blocked = File(temporary.root, "blocked").apply { writeText("a file, not a folder") }
        try { NoteTrash(blocked) { now }.add(DeletedNote(note("b"))); fail("Must say that it was not stored") } catch (_: IOException) { }
    }
}
