package dev.tinycast.android

/**
 * What a reply says, and the short answers it offers. Ported from Tinycast's ChatChoices: a reply can end with a
 * `choices` block, or with a line that says "choices" over a list. A choice is only ever a message the user can send.
 */
internal data class AiChoices(val text: String, val choices: List<String> = emptyList()) {
    companion object {
        /** Tinycast's words. Sent with each message while suggested replies are on. */
        const val INSTRUCTIONS = "To offer a choice of a few next steps, end with a block that opens with ```choices and closes with ```, " +
            "one short option per line; each becomes a button that answers for the user."
        const val MAX = 6
        /** A longer line is a sentence that got into the block, not an option. */
        const val MAX_LENGTH = 160
        private const val FENCE = "```choices"
        private val label = Regex("(?i)(?:#{1,6}\\s*)?(?:\\*\\*|__)?choices:?(?:\\*\\*|__)?:?")
        private val marker = Regex("^(?:[-*•]|\\d{1,9}[.)])\\s+")

        /** A block that isn't closed yet is taken out too, so it doesn't show while a reply arrives. */
        fun split(reply: String): AiChoices {
            val open = reply.lastIndexOf(FENCE)
            if (open < 0 || open > 0 && reply[open - 1] != '\n') return labelled(reply) ?: AiChoices(reply)
            val body = reply.substring(open + FENCE.length)
            val close = body.indexOf("```")
            val prose = listOf(reply.substring(0, open), if (close < 0) "" else body.substring(close + 3)).map(String::trim).filter(String::isNotEmpty).joinToString("\n\n")
            return AiChoices(withoutDanglingFence(prose), options((if (close < 0) body else body.substring(0, close)).lines()))
        }

        /** Small models write the word and a list, sometimes with loose fences around them. */
        private fun labelled(reply: String): AiChoices? {
            if (!reply.contains("choices", ignoreCase = true)) return null
            val lines = reply.split('\n').dropLastWhile { it.isBlank() || it.trim() == "```" }
            val at = lines.indexOfLast { it.contains("choices", ignoreCase = true) && label.matches(it.trim()) }
            if (at < 0) return null
            val items = lines.drop(at + 1).filter(String::isNotBlank)
            if (!items.all { line -> line.trim().let { item -> marker.find(item)?.let { it.range.last < item.lastIndex } == true } }) return null
            val choices = options(items).ifEmpty { return null }
            var before = lines.take(at).dropLastWhile(String::isBlank)
            openFence(before)?.let { (line, bare) ->
                // Inside a code sample, or anything else than a loose fence right above the word, it is an example.
                if (!bare || line != before.lastIndex) return null
                before = before.dropLast(1)
            }
            return AiChoices(before.joinToString("\n").trim(), choices)
        }

        /** The line of a code fence that is still open at the end, and whether it names no language. */
        private fun openFence(lines: List<String>): Pair<Int, Boolean>? {
            var open: Triple<Int, Int, Boolean>? = null
            lines.forEachIndexed { index, line ->
                val text = line.trim()
                val run = text.indexOfFirst { it != '`' }.let { if (it < 0) text.length else it }
                if (run < 3) return@forEachIndexed
                val bare = run == text.length
                val current = open
                if (current == null) open = Triple(index, run, bare) else if (bare && run >= current.second) open = null
            }
            return open?.let { it.first to it.third }
        }
        private fun withoutDanglingFence(prose: String): String {
            val lines = prose.split('\n')
            return if (openFence(lines)?.first == lines.lastIndex) lines.dropLast(1).joinToString("\n").trim() else prose
        }

        private fun options(lines: List<String>) = lines.map { visible(it.trim().replace(marker, "")) }.filter { it.isNotEmpty() && it.length <= MAX_LENGTH }.distinct().take(MAX)

        /**
         * The one text that a button shows and sends. Characters that draw nothing or change the order of others are taken
         * out, so a reply can't hide words in it. The joiners that emoji and some alphabets need stay, next to such a character.
         */
        fun visible(value: String): String {
            val kept = StringBuilder()
            var last = 0; var joined = 0; var at = 0
            while (at < value.length) {
                val char = value.codePointAt(at)
                at += Character.charCount(char)
                when {
                    char == 0x200C || char == 0x200D || char == 0xFE0F -> if (joined < 2 && (last > 0x7F || char == 0xFE0F && last > 0 && last.toChar() in "0123456789#*")) { kept.appendCodePoint(char); joined++ }
                    Character.isWhitespace(char) || Character.isSpaceChar(char) || char == 0x2800 -> { if (last != ' '.code) kept.append(' '); last = ' '.code; joined = 0 }
                    !hidden(char) -> { kept.appendCodePoint(char); last = char; joined = 0 }
                }
            }
            return kept.trim { it.isWhitespace() || it == '\u200C' || it == '\u200D' }.toString()
        }
        private val hiddenTypes = setOf(Character.CONTROL, Character.FORMAT, Character.SURROGATE, Character.PRIVATE_USE, Character.UNASSIGNED).map(Byte::toInt)
        /** Fillers and variation marks that Unicode doesn't count as format characters. */
        private val fillers = setOf(0x034F, 0x115F, 0x1160, 0x17B4, 0x17B5, 0x3164, 0xFFA0) + (0x180B..0x180F) + (0xFE00..0xFE0E)
        private fun hidden(char: Int) = Character.getType(char) in hiddenTypes || char in fillers || char in 0xE0000..0xE0FFF
    }
}

/** Names a chat after its topic. The words of the request and the clean-up are Tinycast's. */
internal object AiTitle {
    const val INSTRUCTIONS = "Name this conversation in three to six words. Reply with the title only: no quotes, no trailing punctuation, no preamble."
    const val MAX = 60
    /** Enough of the first message and reply to name them, never a whole pasted text. */
    private const val EXCERPT = 800
    private val label = Regex("^title\\s*:\\s*", RegexOption.IGNORE_CASE)
    private const val wrapping = "*_\"'“”„‘’`«»「」 "
    private val spaces = Regex("\\s+")

    fun ask(question: String, reply: String) = "User: ${start(question, EXCERPT)}\nAssistant: ${start(AiChoices.split(reply).text, EXCERPT)}"

    /** Null when the reply has no title in it. */
    fun clean(reply: String): String? {
        val line = reply.lineSequence().map(String::trim).firstOrNull(String::isNotEmpty) ?: return null
        return cut(AiChoices.visible(line.trimStart('#', ' ').replace(label, "").trimStart { it in wrapping }.trimEnd { it in wrapping || it in ".:;,!。" })).ifEmpty { null }
    }
    /** One line that fits in the list of chats. */
    fun cut(text: String): String = text.trim().replace(spaces, " ").let { if (it.length > MAX) start(it, MAX - 1).trimEnd() + "…" else it }
    /** Never half of a character that takes two. */
    private fun start(text: String, length: Int) = text.take(length).let { if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it }
}
