package dev.tinycast.android

import android.content.Context
import androidx.annotation.StringRes
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.text.Normalizer
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.Inflater

internal enum class WordPart(@StringRes private val title: Int) {
    NOUN(R.string.mcp_noun), VERB(R.string.mcp_verb), ADJECTIVE(R.string.mcp_adjective), ADVERB(R.string.mcp_adverb);
    val label get() = tr(title)
}

internal data class DictionarySense(val definition: String, val examples: List<String>, val synonyms: List<String>)

/** [inflection] is the searched form when it led here, as "children" leads to "child". */
internal data class DictionaryEntry(val word: String, val inflection: String?, val parts: List<Pair<WordPart, List<DictionarySense>>>)

internal sealed interface DictionaryResult {
    val term: String
    data class Found(override val term: String, val entries: List<DictionaryEntry>) : DictionaryResult
    data class Missing(override val term: String, val suggestions: List<String>) : DictionaryResult
}

internal class DictionaryDamaged(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * The offline dictionary written by scripts/generate-dictionary.py, which documents the layout.
 * Only the block directory stays in memory. A lookup reads and inflates the few blocks it needs.
 */
internal class DictionaryFile(size: Long, private val read: (offset: Long, size: Int) -> ByteArray) {
    private class Block(val offset: Long, val size: Int, val rawSize: Int, val crc: Int, val firstKey: ByteArray, val firstOrdinal: Int)
    private class Part(val part: WordPart, val irregularPast: Boolean, val doubles: Boolean, val synsets: List<Int>)
    private class Headword(val spelling: String, val parts: List<Part>)
    private class Word(val headwords: List<Headword>, val bases: List<Pair<String, WordPart>>)

    private val words: List<Block>
    private val synsets: List<Block>

    init {
        val tables = checked {
            val header = ByteBuffer.wrap(read(0, HEADER))
            val magic = ByteArray(MAGIC.length).also(header::get)
            if (String(magic, Charsets.US_ASCII) != MAGIC || header.int.toLong() != size) throw DictionaryDamaged("Unexpected header")
            val length = header.int
            if (length !in 1..MAX_BLOCK) throw DictionaryDamaged("Unexpected directory size")
            val directory = read(HEADER.toLong(), length)
            if (crc(directory) != header.int) throw DictionaryDamaged("Directory checksum mismatch")
            val input = Cursor(directory)
            fun table(keyed: Boolean) = List(input.int()) {
                Block(input.int().toLong(), input.int(), input.int(), input.int(),
                    if (keyed) input.bytes(input.varint()) else ByteArray(0), if (keyed) 0 else input.int()).also {
                    if (it.size !in 1..MAX_BLOCK || it.rawSize !in 1..MAX_BLOCK) throw DictionaryDamaged("Unexpected block size")
                }
            }
            table(true) to table(false)
        }
        words = tables.first
        synsets = tables.second
    }

    /** [checkActive] may throw to abandon the slower scan for suggestions. */
    fun lookup(input: String, checkActive: () -> Unit = {}): DictionaryResult = checked { Lookup(input.trim(), checkActive).run() }

    /** Blocks inflated for one lookup are shared within it and then released. */
    private inner class Lookup(private val term: String, private val checkActive: () -> Unit) {
        private val inflated = HashMap<Block, ByteArray>()

        fun run(): DictionaryResult {
            val typed = fold(term)
            if (typed.isEmpty() || typed.length > MAX_TERM) return DictionaryResult.Missing(term, emptyList())
            val bare = bare(typed).ifEmpty { typed }
            // "co-operate" is listed as "cooperate".
            val joined = bare(fold(term.replace(hyphens, "")))
            for (key in linkedSetOf(typed, bare, joined)) entries(key).let { if (it.isNotEmpty()) return DictionaryResult.Found(term, it) }
            return DictionaryResult.Missing(term, suggest(bare))
        }

        private fun bare(text: String) = text.trim { !it.isLetterOrDigit() }

        private fun entries(key: String): List<DictionaryEntry> {
            val word = word(key)
            val entries = ArrayList<DictionaryEntry>()
            word?.headwords?.sortedBy { it.spelling != term }?.mapTo(entries) { entry(it, null, it.parts) }
            for ((base, parts) in bases(key, word)) {
                val found = word(base)!!.headwords
                // "marches" is the verb and the noun, not the month.
                val common = found.filter { it.spelling == it.spelling.lowercase(Locale.ROOT) }.ifEmpty { if (word == null) found else emptyList() }
                for (headword in common) {
                    val matching = headword.parts.filter { it.part in parts }
                    if (matching.isNotEmpty()) entries += entry(headword, term, matching)
                }
            }
            return entries
        }

        private fun entry(headword: Headword, inflection: String?, parts: List<Part>) = DictionaryEntry(headword.spelling, inflection,
            parts.map { part -> part.part to part.synsets.map { sense(it, headword.spelling) } })

        /** Irregular forms come from the dataset. Regular ones are undone here and kept only if the base word exists. */
        private fun bases(key: String, word: Word?): Map<String, Set<WordPart>> {
            val found = LinkedHashMap<String, MutableSet<WordPart>>()
            word?.bases?.forEach { (base, part) -> found.getOrPut(base) { mutableSetOf() } += part }
            fun part(base: String, part: WordPart) = word(base)?.headwords?.firstNotNullOfOrNull { headword -> headword.parts.find { it.part == part } }
            fun accept(base: String, regular: Regular) {
                val match = part(base, regular.part) ?: return
                if (regular.ending == "ed" && match.irregularPast && base !in alsoRegularPast) return
                // The data lists the right forms of a verb it knows to double: "hitting", not "hitted".
                if (regular.doubled) { if (match.doubles || !endsShort(base)) return }
                // "hated" is hate, not hat, which would double its t.
                else if ((match.doubles || endsShort(base)) && regular.ending in setOf("ed", "ing") && part(base + "e", WordPart.VERB) != null) return
                found.getOrPut(base) { mutableSetOf() } += regular.part
            }
            // "number" is not more "numb", so a known word is not also read as a comparative.
            regularBases(key).filter { word == null || it.part != WordPart.ADJECTIVE }.forEach { accept(it.base, it) }
            // "gave up" and "running away" inflect their first word.
            val first = key.substringBefore(' ')
            if (first != key) {
                val rest = key.substring(first.length)
                word(first)?.bases?.filter { it.second == WordPart.VERB }?.forEach { accept(it.first + rest, Regular(it.first, it.second, "")) }
                regularBases(first).filter { it.part == WordPart.VERB }.forEach { accept(it.base + rest, it) }
            }
            return found.filterKeys { it != key && (key to it) !in notForms }
        }

        private fun word(key: String): Word? {
            val target = key.toByteArray()
            val block = words[lastAtMost(words) { compare(it.firstKey, target) } ?: return null]
            val input = Cursor(inflate(block))
            while (input.hasMore) {
                val name = input.bytes(input.varint())
                input.byte()
                val end = input.varint() + input.position
                if (!name.contentEquals(target)) { input.position = end; continue }
                val headwords = List(input.varint()) {
                    Headword(input.string().ifEmpty { key }, List(input.varint()) {
                        val code = input.byte()
                        Part(WordPart.entries[code and 0x3f], code and 0x80 != 0, code and 0x40 != 0, List(input.varint()) { input.varint() })
                    })
                }
                return Word(headwords, List(input.varint()) { input.string() to WordPart.entries[input.byte()] })
            }
            return null
        }

        private fun sense(ordinal: Int, word: String): DictionarySense {
            val block = synsets[lastAtMost(synsets) { it.firstOrdinal.compareTo(ordinal) }!!]
            val input = Cursor(inflate(block))
            repeat(ordinal - block.firstOrdinal) { input.skip(input.varint()) }
            input.varint()
            return DictionarySense(input.string(), List(input.varint()) { input.string() },
                List(input.varint()) { input.string() }.filter { !it.equals(word, true) })
        }

        private fun inflate(block: Block): ByteArray = inflated.getOrPut(block) { unpack(block) }

        /** Spelling slips first, then words that continue what was typed, then looser matches. */
        private fun suggest(key: String): List<String> {
            // "can't" leads to "can". Words that only look like it have nothing to do with it.
            contracted(key)?.let { full -> return listOf(full).filter { entries(it).isNotEmpty() } }
            val target = key.toByteArray()
            val limit = if (target.size < 3) 0 else if (target.size < 5) 1 else 2
            class Match(val rank: Int, val weight: Int, val key: ByteArray)
            val matches = ArrayList<Match>()
            for (block in words) {
                checkActive()
                val raw = unpack(block)
                val input = Cursor(raw)
                while (input.hasMore) {
                    val size = input.varint()
                    val start = input.position
                    input.skip(size)
                    val weight = input.byte()
                    input.skip(input.varint())
                    val distance = if (kotlin.math.abs(size - target.size) > limit) limit + 1 else distance(target, raw, start, size, limit)
                    val continues = size > target.size && target.indices.all { raw[start + it] == target[it] }
                    val rank = when { distance in 1..minOf(limit, 1) -> 1; continues -> 2; distance <= limit -> 3; else -> continue }
                    matches += Match(rank, weight, raw.copyOfRange(start, start + size))
                }
            }
            // "goed" and "bootstrapped" are not known forms, but their base is the likeliest word.
            val bases = regularBases(key).filter { base -> word(base.base)?.headwords.orEmpty().any { headword -> headword.parts.any { it.part == base.part } } }.map { it.base }
            val close = matches.sortedWith(compareBy({ it.rank }, { it.key[0] != target[0] }, { -it.weight }, { it.key.size })).map { String(it.key) }
            return (bases + close).distinct().take(MAX_SUGGESTIONS)
        }
    }

    private fun unpack(block: Block): ByteArray {
        val stored = read(block.offset, block.size)
        if (crc(stored) != block.crc) throw DictionaryDamaged("Block checksum mismatch")
        val raw = ByteArray(block.rawSize)
        val inflater = Inflater(true)
        try {
            inflater.setInput(stored)
            var filled = 0
            while (filled < raw.size) {
                val count = inflater.inflate(raw, filled, raw.size - filled)
                if (count == 0) throw DictionaryDamaged("Short block")
                filled += count
            }
        } finally { inflater.end() }
        return raw
    }

    private class Cursor(private val data: ByteArray) {
        var position = 0
        val hasMore get() = position < data.size
        fun byte() = data[position++].toInt() and 0xff
        fun int() = byte() shl 24 or (byte() shl 16) or (byte() shl 8) or byte()
        fun varint(): Int {
            var value = 0
            var shift = 0
            while (true) {
                val next = byte()
                value = value or (next and 0x7f shl shift)
                if (next < 0x80) return value
                shift += 7
            }
        }
        fun skip(size: Int) { position += size }
        fun bytes(size: Int) = data.copyOfRange(position, position + size).also { position += size }
        fun string(): String { val size = varint(); return String(data, position, size).also { position += size } }
    }

    companion object {
        const val ASSET = "dictionary.dict"
        private const val MAGIC = "DCDICT01"
        private const val HEADER = 20
        private const val MAX_BLOCK = 1 shl 20
        private const val MAX_TERM = 100
        private const val MAX_SUGGESTIONS = 12
        private val hyphens = Regex("\\p{Pd}+")
        private val spaces = Regex("[\\s_\\p{Pd}]+")
        /** Accents, and invisible characters such as the soft hyphens in text copied from a page. */
        private val marks = Regex("[\\p{Mn}\\p{Cf}]+")
        /** The data lists only the irregular past of these verbs ("wrought", "shown"), but "worked" and "showed" are as good. */
        private val alsoRegularPast = """abide address beseech bestrew bless burn bypass caddie caddy chide chivy cleave clothe coordinate
            curse dive dream dwell floodlight foreshow geld gild gird gnaw grave hang heave hew interweave inweave kneel lade lean leap learn
            lie light melt misspell mow outshine overflow oversew prove reave reeve resew ring rive saw sew shave shew shine shoe show shrive
            ski skydive smell sneak sow spell spill spoil spotlight squeegee stave strew strive swell thrive trammel transfix unclothe
            undergird unlearn upheave wake weave whipsaw wind work""".split(Regex("\\s+")).toSet()
        /** Spelled like a form of the second word, but not one. Its real base, if any, is found as well. */
        private val notForms = setOf("corps" to "corp", "genus" to "genu", "physics" to "physic", "species" to "specie",
            "dying" to "dye", "singing" to "singe", "swinging" to "swinge")
        private var shared: DictionaryFile? = null

        /** Opened on first use, off the main thread, and kept: the directory is about 10 KB. */
        @Synchronized fun get(context: Context): DictionaryFile = shared ?: run {
            // The asset is stored uncompressed (noCompress in build.gradle.kts), so its bytes can be read in place.
            val asset = context.applicationContext.assets.openFd(ASSET)
            val channel = FileInputStream(asset.fileDescriptor).channel
            DictionaryFile(asset.length) { offset, size ->
                val buffer = ByteBuffer.allocate(size)
                // Capturing the descriptor also keeps it from being collected and closed.
                while (buffer.hasRemaining()) {
                    if (channel.read(buffer, asset.startOffset + offset + buffer.position()) < 0) throw DictionaryDamaged("File is cut short")
                }
                buffer.array()
            }
        }.also { shared = it }

        /** The search key. `fold` in the generator must agree. */
        fun fold(text: String): String = Normalizer.normalize(text.lowercase(Locale.ROOT).replace('’', '\''), Normalizer.Form.NFKD)
            .replace(marks, "").replace(spaces, " ").trim()

        /** The word that a shortened "not", "is", "will" or the like was joined to. */
        private fun contracted(key: String): String? = irregularContractions[key]
            ?: contractions.firstOrNull { key.length > it.length && key.endsWith(it) }?.let(key::removeSuffix)
        private val irregularContractions = mapOf("can't" to "can", "won't" to "will", "shan't" to "shall", "ain't" to "be")
        private val contractions = listOf("n't", "'s", "'re", "'ll", "'ve", "'d", "'m")

        /** [doubled] when the ending also doubled the last letter, as in "blogging". */
        private class Regular(val base: String, val part: WordPart, val ending: String, val doubled: Boolean = false)

        /** One syllable with a short vowel, so an ending doubles its last letter: blog, stag, quip. */
        private fun endsShort(word: String) = word.matches(shortWord)
        private val shortWord = Regex("(y|[^aeiouyq]*|s?qu)[aeiou][bdgklmnprtvz]")

        private fun regularBases(key: String): List<Regular> = buildList {
            fun undo(ending: String, replacement: String, part: WordPart, shortest: Int = 3) {
                val base = key.removeSuffix(ending) + replacement
                if (key.endsWith(ending) && base.length >= shortest) add(Regular(base, part, ending))
            }
            fun undoDoubled(ending: String, part: WordPart) {
                val stem = key.removeSuffix(ending)
                if (key.endsWith(ending) && stem.length > 3 && stem.last() == stem[stem.length - 2]) add(Regular(stem.dropLast(1), part, ending, doubled = true))
            }
            if (!key.endsWith("ss")) {
                undo("s", "", WordPart.NOUN); undo("s", "", WordPart.VERB)
            }
            for (ending in listOf("s", "x", "z", "ch", "sh", "o")) {
                undo(ending + "es", ending, WordPart.NOUN); undo(ending + "es", ending, WordPart.VERB, 2)
            }
            undo("ies", "y", WordPart.NOUN); undo("ies", "y", WordPart.VERB); undo("men", "man", WordPart.NOUN)
            undo("ied", "y", WordPart.VERB); undo("ed", "e", WordPart.VERB); undo("ed", "", WordPart.VERB, 2)
            undo("ing", "", WordPart.VERB, 2); undo("ing", "e", WordPart.VERB)
            undo("er", "", WordPart.ADJECTIVE); undo("er", "e", WordPart.ADJECTIVE); undo("ier", "y", WordPart.ADJECTIVE)
            undo("est", "", WordPart.ADJECTIVE); undo("est", "e", WordPart.ADJECTIVE); undo("iest", "y", WordPart.ADJECTIVE)
            undoDoubled("ed", WordPart.VERB); undoDoubled("ing", WordPart.VERB);
        }

        private fun crc(data: ByteArray) = CRC32().apply { update(data) }.value.toInt()

        /** Checksums catch damage first; this keeps anything they miss from crashing the palette. */
        private inline fun <T> checked(block: () -> T): T = try { block() }
            catch (e: IndexOutOfBoundsException) { throw DictionaryDamaged("Unreadable record", e) }
            catch (e: IllegalArgumentException) { throw DictionaryDamaged("Unreadable record", e) }
            catch (e: java.util.zip.DataFormatException) { throw DictionaryDamaged("Unreadable block", e) }

        private fun compare(a: ByteArray, b: ByteArray): Int {
            for (i in 0 until minOf(a.size, b.size)) if (a[i] != b[i]) return (a[i].toInt() and 0xff) - (b[i].toInt() and 0xff)
            return a.size - b.size
        }

        private inline fun lastAtMost(blocks: List<Block>, compare: (Block) -> Int): Int? {
            var low = 0
            var high = blocks.lastIndex
            while (low <= high) {
                val middle = (low + high) / 2
                if (compare(blocks[middle]) <= 0) low = middle + 1 else high = middle - 1
            }
            return high.takeIf { it >= 0 }
        }

        /** Edits (including swapped neighbours) from [a] to a slice of [b], or limit + 1 once it is certain to be more. */
        private fun distance(a: ByteArray, b: ByteArray, start: Int, size: Int, limit: Int): Int {
            var beforeLast = IntArray(size + 1)
            var last = IntArray(size + 1) { it }
            var row = IntArray(size + 1)
            var lastBest = 0
            for (i in 1..a.size) {
                row[0] = i
                var best = i
                for (j in 1..size) {
                    val same = a[i - 1] == b[start + j - 1]
                    var cost = minOf(last[j] + 1, row[j - 1] + 1, last[j - 1] + if (same) 0 else 1)
                    if (i > 1 && j > 1 && a[i - 1] == b[start + j - 2] && a[i - 2] == b[start + j - 1]) cost = minOf(cost, beforeLast[j - 2] + 1)
                    row[j] = cost
                    if (cost < best) best = cost
                }
                // A swap builds on the row before last, so one hopeless row is not enough.
                if (best > limit && lastBest > limit) return limit + 1
                lastBest = best
                val spare = beforeLast; beforeLast = last; last = row; row = spare
            }
            return last[size]
        }
    }
}
