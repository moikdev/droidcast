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

    private val parts = mapOf("half" to 2, "quarter" to 4, "third" to 3, "fourth" to 4, "fifth" to 5, "sixth" to 6, "seventh" to 7, "eighth" to 8, "ninth" to 9, "tenth" to 10)
    /** `one-half` and `two thirds of`. Without the hyphen or an `of`, `one third` is only words. */
    private val fraction = Regex("(?<!$names[ -])\\b(one|two|three|four|five|six|seven|eight|nine)(?:-(\\p{L}+)| (\\p{L}+)(?= of ))(?![\\p{L}-])")

    /** [query] with its numbers in digits. A digit already there makes it a name more often than a sum, as in `one plus 12`. */
    fun digits(query: String): String? {
        val typed = query.lowercase(Locale.ROOT)
        val lower = fraction.replace(typed, ::share)
        if (query.any(Char::isDigit)) return lower.takeIf { it != typed }
        var valid = true
        // `two-half` and `zero gravity` are no sums.
        if (compound.containsMatchIn(lower)) return null
        return run.replace(lower) { match -> number(match.value.split(' ', '-'))?.toString() ?: "".also { valid = false } }.takeIf { valid && it != typed }
    }

    /** `two-thirds`, but not `two-third`, `one-thirds` or `three-halves`. */
    private fun share(match: MatchResult): String {
        val count = small.indexOf(match.groupValues[1])
        val name = match.groupValues[2] + match.groupValues[3]
        val part = parts[if (count > 1) name.removeSuffix("s") else name]?.takeIf { count < it && (count == 1 || name.endsWith('s')) }
        return if (part == null) match.value else "($count/$part)"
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
