package dev.tinycast.android

import java.text.Normalizer

/** Ported from Tinycast's `FileSearchQuery.swift` (AGPL-3.0): folded terms, one score, then matches through folders. */
internal object FileMatching {
    private const val VISIBLE = 1_500
    private const val MAX_FOLDER_TERMS = 8
    private val accents = Regex("[\\u0300-\\u036f]+")
    private val separators = Regex("[\\s/]+")

    /** Keeps the case, which marks word starts in `camelCase`. */
    fun fold(text: String): String =
        if (text.all { it.code < 0x80 }) text else accents.replace(Normalizer.normalize(text, Normalizer.Form.NFD), "")
    /** One character in, one out, so a position in the result is the same position in the text. */
    fun lower(text: String) = String(CharArray(text.length) { text[it].lowercaseChar() })
    /** No name holds a `/`, so a typed path separates its folders like spaces do. */
    fun terms(query: String): List<String> = lower(fold(query.trim().take(256))).split(separators).filter { it.isNotEmpty() }

    private class Name(text: String) {
        val folded = fold(text)
        val lower = lower(folded)
        fun startsWordAt(index: Int) = index == 0 || !folded[index - 1].isLetterOrDigit() ||
            (folded[index - 1].isLowerCase() && folded[index].isUpperCase())
        fun startsWord(term: String): Boolean {
            var at = lower.indexOf(term)
            while (at >= 0 && !startsWordAt(at)) at = lower.indexOf(term, at + 1)
            return at >= 0
        }
        fun lead(term: String, at: Int): Int {
            val end = at + term.length
            return (if (at == 0) 2_000 else if (startsWordAt(at)) 1_000 else 0) +
                (if (end == folded.length || !folded[end].isLetterOrDigit()) 500 else 0) - 4 * folded.length
        }
    }

    private fun score(terms: List<String>, name: Name, hidden: Boolean): Int? {
        if (terms.any { it !in name.lower }) return null
        val whole = terms.joinToString(" ")
        val order = if (name.lower == whole) 4_000 else if (terms.size > 1 && whole in name.lower) 1_500 else 0
        return name.lead(terms[0], name.lower.indexOf(terms[0])) + order + if (hidden) 0 else VISIBLE
    }
    /** Null when the name does not hold every term. */
    fun score(query: String, name: String, path: String = name): Int? =
        terms(query).takeIf { it.isNotEmpty() }?.let { score(it, Name(name), isHidden(path)) }

    private fun isHidden(path: String) = path.startsWith('.') || "/." in path
    private fun folders(entry: IndexedDocument) = entry.path.removeSuffix(entry.title).removeSuffix("/")

    /** Name matches first, then files whose folders supply the missing words. [entries] holds no duplicates. */
    fun search(entries: List<IndexedDocument>, query: String, limit: Int, checkCancelled: () -> Unit): List<IndexedDocument> {
        val terms = terms(query)
        val order = compareByDescending<Pair<IndexedDocument, Int>> { it.second }.thenBy { it.first.path.length }.thenBy { it.first.path }.thenBy { it.first.id }
        val named = ArrayList<Pair<IndexedDocument, Int>>()
        val rest = ArrayList<Pair<IndexedDocument, Name>>()
        entries.forEachIndexed { index, entry ->
            if (index % 32 == 0) checkCancelled()
            val name = Name(entry.title)
            val score = score(terms, name, isHidden(entry.path))
            if (score == null) rest.add(entry to name) else named.add(entry to score)
        }
        val hits = named.sortedWith(order).take(limit).map { it.first }
        if (hits.size == limit || terms.size > MAX_FOLDER_TERMS) return hits
        val started = HashMap<String, Set<String>>()
        val through = ArrayList<Pair<IndexedDocument, Int>>()
        rest.forEachIndexed { index, (entry, name) ->
            if (index % 32 == 0) checkCancelled()
            val held = terms.filter { it in name.lower }
            // Tinycast needs a term in the name. One word alone can still list what is inside a folder of that name.
            if (held.isEmpty() && terms.size > 1) return@forEachIndexed
            val inFolders = started.getOrPut(folders(entry)) {
                val parts = folders(entry).split('/').map(::Name)
                terms.filterTo(HashSet()) { term -> parts.any { it.startsWord(term) } }
            }
            if (terms.any { it !in held && it !in inFolders }) return@forEachIndexed
            val lead = held.firstOrNull()
            val score = if (lead == null) -4 * name.folded.length
                else name.lead(lead, name.lower.indexOf(lead)) + if (name.lower == lead) 4_000 else 0
            through.add(entry to score + if (isHidden(entry.path)) 0 else VISIBLE)
        }
        return hits + through.sortedWith(order).take(limit - hits.size).map { it.first }
    }
}

private const val LAUNCHER_FILES = 5
private const val LAUNCHER_QUERY = 3

/** Files keep their own order. Elsewhere up to five follow the ranked commands, so Enter on an app name never opens a file. */
internal fun PaletteStore.rankResults(all: List<Command>, query: String): MutableList<Command> {
    val found = folderSearch.matches.mapTo(HashSet()) { it.id }
    if (category == "Files" && query.isNotBlank()) return all.mapNotNull { file ->
        val score = if (file.alias.equals(query.trim(), true)) Int.MAX_VALUE
            else FileMatching.score(query, file.title, file.keywords) ?: if (file.id in found) Int.MIN_VALUE else null
        score?.let { file to it }
    }.sortedByDescending { it.second }.mapTo(ArrayList()) { it.first }
    val (files, others) = all.partition { query.isNotBlank() && it.id in found && it.id !in pins && it.alias.isBlank() }
    val ranked = CommandSearch.find(others, query, pins, usage).toMutableList()
    if (query.trim().length >= LAUNCHER_QUERY) ranked.addAll(files.take(LAUNCHER_FILES))
    return ranked
}

/** Null leaves the palette's own section title in place. */
internal fun fileSection(command: Command, store: PaletteStore): String? {
    if (command.kind != Kind.FILE || store.query.isBlank()) return null
    return when {
        command.id in store.folderSearch.textMatches -> tr(R.string.launcher_found_in_text)
        store.category == "Files" -> tr(R.string.results)
        command.id.startsWith("files:index:") && command.id !in store.pins && command.alias.isBlank() -> tr(R.string.files)
        else -> null
    }
}
