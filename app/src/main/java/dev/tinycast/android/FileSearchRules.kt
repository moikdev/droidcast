package dev.tinycast.android

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer

/** What a folder scan leaves out. Modelled on Tinycast's `FileSearchIgnoreList.swift` (AGPL-3.0). */
data class FileSearchRules(val added: List<String> = emptyList(), val removedDefaults: List<String> = emptyList(), val includeHidden: Boolean = false) {
    /** A shipped rule is governed by [removedDefaults] alone, even when [added] repeats it. */
    val patterns: List<String> get() = DEFAULTS.filter { it !in removedDefaults } + added.filter { it !in DEFAULTS }

    /** Changes when an index built under other rules has to be rebuilt. */
    val fingerprint: String get() = JSONArray(patterns + if (includeHidden) "hidden" else "visible").toString()

    /** [pattern] is a shipped rule to bring back, or a new one. */
    fun add(pattern: String): FileSearchRules {
        val rule = check(pattern)
        require(rule !in patterns) { tr(R.string.files_this_rule_is_already_in_the_list) }
        if (rule in DEFAULTS) return copy(removedDefaults = removedDefaults - rule)
        require(added.size < MAX_ADDED) { tr(R.string.files_remove_a_rule_first_droidcast_keeps_up_to_of, MAX_ADDED) }
        return copy(added = added + rule)
    }
    fun remove(pattern: String) = if (pattern in DEFAULTS) copy(removedDefaults = removedDefaults + pattern) else copy(added = added - pattern)
    fun restoreDefaults() = copy(added = emptyList(), removedDefaults = emptyList())

    /** Tests one item. The scan never enters a folder it skips, so the parents need no second look. */
    inner class Filter {
        private val byPath = patterns.filter { '/' in it }.map { if (it[0] == '/' || it[0] == '*') it else "/$it" }.map(::composed)
        private val byName = patterns.filter { '/' !in it }.map(::composed)
        fun skips(name: String, path: String): Boolean {
            if (!includeHidden && name.startsWith('.')) return true
            val plain = composed(name)
            if (byName.any { matches(it, plain) }) return true
            val full = composed("/$path")
            return byPath.any { matches(it, full) }
        }
        /** For an item kept from an earlier scan: true when it or a folder above it is skipped now. */
        fun skipsTree(path: String): Boolean {
            val parts = path.split('/')
            return (1 until parts.size).any { skips(parts[it], parts.subList(0, it + 1).joinToString("/")) }
        }
    }

    fun encode(): JSONObject = JSONObject().put("added", JSONArray(added)).put("removedDefaults", JSONArray(removedDefaults)).put("includeHidden", if (includeHidden) 1 else 0)

    companion object {
        const val KEY = "fileSearchRules"
        const val MAX_ADDED = 200
        private const val MAX_LENGTH = 256

        /** Compiled in, not stored, so a changed list reaches installs that already ran. */
        val DEFAULTS = listOf(
            "node_modules", ".git", ".build", "build", "dist", "target", "DerivedData", "Pods", ".next", ".venv", "__pycache__", ".cache",
            "*.photoslibrary", ".thumbnails", ".trashed-*", ".pending-*", "LOST.DIR",
            "**/.claude/worktrees", "**/.codex/worktrees", "**/.cursor/worktrees", "**/.gemini/worktrees", "**/.windsurf/worktrees",
            "**/.local/share/opencode/worktree", "**/conductor/workspaces"
        )

        private fun composed(text: String) = Normalizer.normalize(text, Normalizer.Form.NFC)
        private fun check(pattern: String): String {
            val rule = pattern.trim()
            require(rule.isNotEmpty()) { tr(R.string.files_type_a_name_or_pattern_first) }
            require(rule.length <= MAX_LENGTH && rule.none { it.isISOControl() }) { tr(R.string.files_use_up_to_characters_on_one_line, MAX_LENGTH) }
            return rule
        }

        /** `fnmatch` without its path mode, ignoring case, so `*` also spans `/`. It never backtracks past the last `*`. */
        internal fun matches(pattern: String, text: String): Boolean {
            var p = 0; var t = 0; var star = -1; var mark = 0
            while (t < text.length) {
                val next = if (p < pattern.length && pattern[p] != '*') step(pattern, p, text[t]) else -1
                when {
                    p < pattern.length && pattern[p] == '*' -> { star = p++; mark = t }
                    next > 0 -> { p = next; t++ }
                    star >= 0 -> { p = star + 1; t = ++mark }
                    else -> return false
                }
            }
            while (p < pattern.length && pattern[p] == '*') p++
            return p == pattern.length
        }
        /** The position after the token at [at] when it accepts [char], otherwise -1. */
        private fun step(pattern: String, at: Int, char: Char): Int {
            fun same(other: Char) = other.equals(char, ignoreCase = true)
            when (pattern[at]) {
                '?' -> return at + 1
                '\\' -> if (at + 1 < pattern.length) return if (same(pattern[at + 1])) at + 2 else -1
                '[' -> {
                    val negated = pattern.getOrNull(at + 1) == '!' || pattern.getOrNull(at + 1) == '^'
                    val start = at + if (negated) 2 else 1
                    // A `]` right after the bracket is a member. Without a closing bracket the `[` is plain text.
                    val end = pattern.indexOf(']', start + 1)
                    if (end > 0) {
                        var found = false; var i = start
                        while (i < end) {
                            if (i + 2 < end && pattern[i + 1] == '-') {
                                val range = pattern[i]..pattern[i + 2]
                                found = found || char.lowercaseChar() in range || char.uppercaseChar() in range
                                i += 3
                            } else { found = found || same(pattern[i]); i++ }
                        }
                        return if (found != negated) end + 1 else -1
                    }
                }
            }
            return if (same(pattern[at])) at + 1 else -1
        }

        fun decode(json: JSONObject): FileSearchRules {
            require(json.keys().asSequence().toSet() == setOf("added", "removedDefaults", "includeHidden")) { tr(R.string.files_unexpected_or_missing_file_search_rules) }
            fun list(key: String): List<String> {
                val array = json.getJSONArray(key)
                require(array.length() <= MAX_ADDED) { tr(R.string.files_too_many_file_search_rules) }
                return (0 until array.length()).map { index ->
                    val rule = array.get(index)
                    require(rule is String && runCatching { check(rule) }.getOrNull() == rule) { tr(R.string.files_invalid_file_search_rule) }
                    rule
                }.also { require(it.distinct().size == it.size) { tr(R.string.files_duplicate_file_search_rule) } }
            }
            val hidden = json.get("includeHidden")
            require(hidden is Int && hidden in 0..1) { tr(R.string.files_invalid_hidden_files_setting) }
            return FileSearchRules(list("added"), list("removedDefaults"), hidden == 1)
        }
        fun read(prefs: SharedPreferences): FileSearchRules =
            runCatching { decode(JSONObject(prefs.getString(KEY, null)!!)) }.getOrDefault(FileSearchRules())

        fun restore(current: FileSearchRules, incoming: FileSearchRules, policy: RestorePolicy): FileSearchRules {
            if (policy == RestorePolicy.REPLACE) return incoming
            val merged = FileSearchRules((current.added + incoming.added).distinct(), (current.removedDefaults + incoming.removedDefaults).distinct(),
                current.includeHidden || incoming.includeHidden)
            require(merged.added.size <= MAX_ADDED && merged.removedDefaults.size <= MAX_ADDED) { tr(R.string.files_too_many_file_search_rules_after_merge) }
            return merged
        }
    }
}
