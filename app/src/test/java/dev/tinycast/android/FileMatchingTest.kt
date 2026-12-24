package dev.tinycast.android

import org.junit.Assert.*
import org.junit.Test

class FileMatchingTest {
    private fun file(path: String, mime: String = "text/plain") = IndexedDocument(path, "tree", "content://fixture/$path", path.substringAfterLast('/'), path, mime, 0)
    private fun find(query: String, vararg paths: String, limit: Int = 100) = FileMatching.search(paths.map { file(it) }, query, limit) { }.map { it.path }

    @Test fun accentsAndCaseDoNotMatter() {
        assertEquals(listOf("Docs/Résumé.pdf"), find("resume", "Docs/Résumé.pdf", "Docs/other.pdf"))
        // The same name with the accent stored as its own character.
        assertEquals(listOf("Docs/Re\u0301sume\u0301.pdf"), find("RÉSUMÉ", "Docs/Re\u0301sume\u0301.pdf"))
        assertEquals(listOf("Docs/Ünal straße.txt"), find("unal", "Docs/Ünal straße.txt"))
    }
    @Test fun everyTermMustMatchInAnyOrder() {
        assertEquals(listOf("D/Budget 2026 final.xlsx"), find("final budget", "D/Budget 2026 final.xlsx", "D/Budget 2025.xlsx", "D/final.txt"))
    }
    @Test fun exactNamesLeadThenWordStartsThenInnerMatches() {
        assertEquals(listOf("D/note", "D/note.txt", "D/my note.txt", "D/keynote.txt"), find("note", "D/keynote.txt", "D/my note.txt", "D/note.txt", "D/note"))
        assertEquals("camelCase starts a word", listOf("D/theNote.txt", "D/keynote.txt"), find("note", "D/keynote.txt", "D/theNote.txt"))
    }
    @Test fun foldersSupplyMissingTermsAfterNameMatches() {
        val found = find("invoices march", "Work/Invoices/march.pdf", "Work/Invoices/april.pdf", "Work/invoices march.pdf", "Other/march.pdf")
        assertEquals(listOf("Work/invoices march.pdf", "Work/Invoices/march.pdf"), found)
        assertEquals("A typed path works like separate words", listOf("Work/Invoices/march.pdf"), find("invoices/march", "Work/Invoices/march.pdf"))
        assertEquals("Only the start of a folder's word counts", emptyList<String>(), find("voices march", "Work/Invoices/march.pdf"))
    }
    @Test fun hiddenFilesFollowVisibleOnesOfTheSameName() {
        assertEquals(listOf("D/plan.txt", "D/.cache/plan.txt"), find("plan", "D/.cache/plan.txt", "D/plan.txt"))
    }
    @Test fun hostileQueriesStayBounded() {
        assertEquals(emptyList<String>(), find("%' OR 1=1 --", "D/plan.txt"))
        assertEquals(256, FileMatching.terms("a".repeat(100_000)).single().length)
        assertTrue(FileMatching.terms(" / // \t\n ").isEmpty())
        assertEquals(emptyList<String>(), find((1..60).joinToString(" ") { "a$it" }, "a1/a2/a3.txt"))
        assertEquals(3, find("file", *(1..50).map { "D/file$it" }.toTypedArray(), limit = 3).size)
        // Lowercasing this character would otherwise make the text longer and shift positions.
        assertEquals(2, FileMatching.lower("İx").length)
        assertEquals(listOf("D/İstanbul.txt"), find("istanbul", "D/İstanbul.txt"))
    }
    @Test fun scoresNeedEveryTerm() {
        assertNull(FileMatching.score("alpha beta", "alpha.txt")); assertNull(FileMatching.score("  ", "alpha.txt"))
        assertTrue(FileMatching.score("alpha", "alpha.txt")!! > FileMatching.score("alpha", "alpha.txt", "D/.x/alpha.txt")!!)
    }
}
