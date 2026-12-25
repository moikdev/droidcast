package dev.tinycast.android

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class FileSearchRulesTest {
    @get:Rule val english = EnglishText()

    private val defaults = FileSearchRules()
    private fun failure(block: () -> Unit) = assertThrows(IllegalArgumentException::class.java) { block() }.message
    private fun FileSearchRules.skips(path: String) = Filter().skips(path.substringAfterLast('/'), path)

    @Test fun defaultsSkipBuildFoldersAndHiddenItems() {
        assertTrue(defaults.skips("Code/app/node_modules")); assertTrue(defaults.skips("Code/BUILD")); assertTrue(defaults.skips("Code/.env"))
        assertFalse(defaults.skips("Code/builder")); assertFalse(defaults.skips("Code/notes.txt"))
        val hidden = defaults.copy(includeHidden = true)
        assertFalse(hidden.skips("Code/.env")); assertTrue("Still an ignored name", hidden.skips("Code/.git"))
        assertTrue(hidden.skips("Code/.claude/worktrees")); assertFalse(hidden.skips("Code/worktrees"))
    }
    @Test fun defaultsCanBeRemovedAndRestored() {
        val without = defaults.remove("build")
        assertFalse(without.skips("Code/build")); assertEquals(without, without.remove("build").copy(removedDefaults = listOf("build")))
        assertTrue("Adding a removed default brings it back", without.add("build").let { it == defaults })
        val changed = without.add("*.tmp")
        assertTrue(changed.skips("a/B.TMP")); assertEquals(defaults, changed.restoreDefaults())
        assertTrue("Restoring keeps the hidden files choice", changed.copy(includeHidden = true).restoreDefaults().includeHidden)
        assertNotEquals(defaults.fingerprint, without.fingerprint); assertNotEquals(defaults.fingerprint, defaults.copy(includeHidden = true).fingerprint)
    }
    @Test fun pathsMatchFromTheChosenFolder() {
        val rules = defaults.add("Documents/Archive")
        assertTrue(rules.skips("Documents/Archive")); assertFalse(rules.skips("Other/Documents/Archive"))
        assertTrue(rules.Filter().skipsTree("Documents/Archive/2020/a.txt")); assertFalse(rules.Filter().skipsTree("Documents/a.txt"))
        assertFalse("The chosen folder itself is never skipped", defaults.Filter().skipsTree("build/a.txt"))
    }
    @Test fun badRulesAreRefused() {
        assertEquals("Type a name or pattern first", failure { defaults.add("   ") })
        assertEquals("This rule is already in the list", failure { defaults.add(" node_modules ") })
        assertEquals("Use up to 256 characters on one line", failure { defaults.add("a".repeat(257)) })
        assertEquals("Use up to 256 characters on one line", failure { defaults.add("a\nb") })
        val full = FileSearchRules((1..FileSearchRules.MAX_ADDED).map { "rule$it" })
        assertTrue(failure { full.add("one more") }!!.startsWith("Remove a rule first"))
    }
    @Test fun patternsFollowFnmatch() {
        fun yes(pattern: String, text: String) = assertTrue("$pattern ~ $text", FileSearchRules.matches(pattern, text))
        fun no(pattern: String, text: String) = assertFalse("$pattern ~ $text", FileSearchRules.matches(pattern, text))
        yes("*.log", "a.LOG"); no("*.log", "a.logs"); yes("a?c", "abc"); no("a?c", "ac"); yes("*", ""); yes("**/x", "/a/b/x")
        yes("[a-c]1", "B1"); no("[!a-c]1", "b1"); yes("[!a-c]1", "d1"); yes("[]]", "]"); yes("a[b", "a[b"); yes("\\*", "*"); no("\\*", "x"); yes("a\\", "a\\")
    }
    @Test(timeout = 2000) fun hostilePatternsFinishQuickly() {
        assertFalse(FileSearchRules.matches("*a".repeat(120) + "b", "a".repeat(4096)))
    }
    @Test fun storedRulesRoundTripAndRejectDamage() {
        val rules = defaults.remove("dist").add("*.bak").copy(includeHidden = true)
        assertEquals(rules, FileSearchRules.decode(JSONObject(rules.encode().toString())))
        fun bad(change: (JSONObject) -> Unit) { failure { FileSearchRules.decode(rules.encode().also(change)) } }
        bad { it.put("extra", 1) }; bad { it.remove("added") }; bad { it.put("includeHidden", 2) }; bad { it.put("added", JSONArray(listOf(1))) }
        bad { it.put("added", JSONArray(listOf(" padded "))) }; bad { it.put("added", JSONArray(listOf("x", "x"))) }
        bad { it.put("added", JSONArray((0..FileSearchRules.MAX_ADDED).map { i -> "r$i" })) }
    }
    @Test fun mergeKeepsBothSidesAndReplaceTakesTheBackup() {
        val local = defaults.add("*.a"); val incoming = defaults.add("*.a").add("*.b").remove("dist").copy(includeHidden = true)
        assertEquals(FileSearchRules(listOf("*.a", "*.b"), listOf("dist"), true), FileSearchRules.restore(local, incoming, RestorePolicy.MERGE))
        assertEquals(incoming, FileSearchRules.restore(local, incoming, RestorePolicy.REPLACE))
        failure { FileSearchRules.restore(FileSearchRules((1..150).map { "a$it" }), FileSearchRules((1..150).map { "b$it" }), RestorePolicy.MERGE) }
    }
}
