package dev.tinycast.android

/** A run of text on one side of a comparison. [changed] text is missing from the other side. */
internal data class TextDiffPart(val text: String, val changed: Boolean)
/** [marked] is false when the text was too long to compare word by word. */
internal data class TextDiffResult(val before: List<TextDiffPart>, val after: List<TextDiffPart>, val marked: Boolean = true) {
    val same get() = marked && before.none { it.changed } && after.none { it.changed }
}

/** Word-level comparison, ported from Tinycast's TextDiffEngine.swift. Quadratic, so run it off the main thread. */
internal object TextDiff {
    const val MAX_TOKENS = 4_000

    fun compare(before: String, after: String): TextDiffResult {
        val old = tokens(before); val new = tokens(after)
        if (old.size > MAX_TOKENS || new.size > MAX_TOKENS)
            return TextDiffResult(listOf(TextDiffPart(before, false)), listOf(TextDiffPart(after, false)), marked = false)
        // One bit per cell: whether the longest common run is kept by skipping a new word instead of an old one.
        val inserts = java.util.BitSet(old.size * new.size)
        val scores = IntArray(new.size + 1)
        for (i in old.indices) {
            var diagonal = 0
            for (j in new.indices) {
                val above = scores[j + 1]
                if (old[i] == new[j]) scores[j + 1] = diagonal + 1
                else if (scores[j] >= above) { scores[j + 1] = scores[j]; inserts.set(i * new.size + j) }
                diagonal = above
            }
        }
        val left = ArrayList<TextDiffPart>(); val right = ArrayList<TextDiffPart>()
        var i = old.size; var j = new.size
        while (i > 0 || j > 0) when {
            i > 0 && j > 0 && old[i - 1] == new[j - 1] -> { left += TextDiffPart(old[--i], false); right += TextDiffPart(new[--j], false) }
            j > 0 && (i == 0 || inserts[(i - 1) * new.size + j - 1]) -> right += TextDiffPart(new[--j], true)
            else -> left += TextDiffPart(old[--i], true)
        }
        return TextDiffResult(join(left), join(right))
    }

    /** Puts tokens found from the end back in order, as one part for each changed or unchanged phrase. */
    private fun join(reversed: List<TextDiffPart>): List<TextDiffPart> = buildList {
        val phrase = StringBuilder()
        for (index in reversed.indices.reversed()) {
            phrase.append(reversed[index].text)
            if (index == 0 || reversed[index - 1].changed != reversed[index].changed) { add(TextDiffPart(phrase.toString(), reversed[index].changed)); phrase.setLength(0) }
        }
    }

    /** Words and the runs between them, so a change never starts inside a word. */
    private fun tokens(text: String): List<String> = buildList {
        var start = 0
        for (index in 1..text.length) if (index == text.length || word(text[index]) != word(text[index - 1])) {
            if (index > start) add(text.substring(start, index))
            start = index
        }
    }
    private fun word(char: Char) = char.isLetterOrDigit() || Character.getType(char).toByte() in setOf(Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK)
}
