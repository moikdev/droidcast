package dev.tinycast.android

import java.util.Locale

/** `two plus three` and `half of twenty five`. Tinycast reads only digits. */
internal object CalcNumberWords {
    private val small = "zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen seventeen eighteen nineteen".split(' ')
    private val tens = "twenty thirty forty fifty sixty seventy eighty ninety".split(' ')
    private val scales = mapOf("thousand" to 1_000L, "million" to 1_000_000L, "billion" to 1_000_000_000L)
    private val names = (small + tens + "hundred" + scales.keys).joinToString("|", "(?:", ")")
    private val run = Regex("\\b$names(?:(?:[ -]|(?<=hundred|thousand|million|billion) and )$names)*\\b")
    private val compound = Regex("\\b$names(?:-(?!$names\\b)\\p{L}| gravity\\b)")

    /** [query] with its numbers in digits. A digit already there makes it a name more often than a sum, as in `one plus 12`. */
    fun digits(query: String): String? {
        if (query.any(Char::isDigit)) return null
        var valid = true
        val lower = query.lowercase(Locale.ROOT)
        // `two-half` and `zero gravity` are no sums.
        if (compound.containsMatchIn(lower)) return null
        return run.replace(lower) { match -> number(match.value.split(' ', '-'))?.toString() ?: "".also { valid = false } }.takeIf { valid && it != lower }
    }

    private fun number(words: List<String>): Long? {
        var total = 0L
        var group = 0L
        var scale = Long.MAX_VALUE
        for (word in words) {
            val unit = small.indexOf(word)
            val ten = tens.indexOf(word)
            when {
                word == "and" -> {}
                unit == 0 -> return if (words.size == 1) 0 else null
                unit > 0 -> if (group % 100 == 0L || (unit < 10 && group % 10 == 0L && group % 100 >= 20)) group += unit else return null
                ten >= 0 -> if (group % 100 == 0L) group += (ten + 2) * 10 else return null
                word == "hundred" -> if (group in 1..99) group *= 100 else return null
                else -> { val next = scales.getValue(word); if (group == 0L || next >= scale) return null; total += group * next; group = 0; scale = next }
            }
        }
        return total + group
    }
}
