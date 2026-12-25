package dev.tinycast.android

import java.io.File
import java.io.RandomAccessFile
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class DictionaryTest {
    @get:Rule val english = EnglishText()
    private val asset = File("src/main/assets/dictionary.dict")
    private var bytesRead = 0L
    private val dictionary = RandomAccessFile(asset, "r").let { file ->
        DictionaryFile(file.length()) { offset, size -> bytesRead += size; ByteArray(size).also { file.seek(offset); file.readFully(it) } }
    }
    private fun found(term: String) = (dictionary.lookup(term) as? DictionaryResult.Found ?: error("$term was not found")).entries
    private fun missing(term: String) = (dictionary.lookup(term) as DictionaryResult.Missing).suggestions
    /** "run/verb" for every part shown for an inflected word. */
    private fun forms(term: String) = found(term).filter { it.inflection != null }.flatMap { entry -> entry.parts.map { "${entry.word}/${it.first.label}" } }.toSet()

    @Test fun aWordHasOrderedSensesExamplesAndSynonyms() {
        val entry = found("serendipity").single()
        assertEquals("serendipity", entry.word); assertNull(entry.inflection)
        assertEquals("good luck in making unexpected and fortunate discoveries", entry.parts.single().second.single().definition)
        val run = found("run").single()
        assertEquals(listOf(WordPart.VERB, WordPart.NOUN), run.parts.map { it.first })
        assertTrue(run.parts[0].second.size > 30)
        assertTrue(run.parts[0].second.first().examples.isNotEmpty())
        val happy = found("happy").single().parts.single().second
        assertTrue(happy.any { "glad" in it.synonyms }); assertTrue(happy.none { "happy" in it.synonyms })
        assertTrue(found("dog").flatMap { it.parts }.flatMap { it.second }.any { "Canis familiaris" in it.synonyms })
    }

    @Test fun theFirstAndLastWordsAreReachable() {
        assertTrue(found("'hood").isNotEmpty())
        assertTrue(found("zymurgy").isNotEmpty())
        assertEquals(emptyList<String>(), missing("!"))
        assertTrue(missing("zzzzzzzzzz").isEmpty())
    }

    @Test fun inflectedFormsLeadToTheirBase() {
        val expected = mapOf("children" to "child/noun", "mice" to "mouse/noun", "ran" to "run/verb", "running" to "run/verb", "went" to "go/verb",
            "goes" to "go/verb", "does" to "do/verb", "being" to "be/verb", "stopped" to "stop/verb", "walked" to "walk/verb", "studies" to "study/noun",
            "studied" to "study/verb", "boxes" to "box/noun", "watches" to "watch/verb", "making" to "make/verb", "happiest" to "happy/adjective",
            "colder" to "cold/adjective", "wider" to "wide/adjective", "faster" to "fast/adjective", "closest" to "close/adjective", "dying" to "die/verb", "firemen" to "fireman/noun", "leaves" to "leaf/noun",
            "agreed" to "agree/verb", "hot dogs" to "hot dog/noun", "gave up" to "give up/verb", "running away" to "run away/verb", "looked up" to "look up/verb")
        for ((form, base) in expected) assertTrue("$form gave ${forms(form)}", base in forms(form))
        assertEquals("children", found("children").single().inflection)
    }

    @Test fun regularPastsOfVerbsWithAnIrregularOneAreFoundToo() {
        // The data lists only wrought, shown, hung and so on for these.
        for ((form, base) in mapOf("worked" to "work", "showed" to "show", "hanged" to "hang", "lied" to "lie", "learned" to "learn", "addressed" to "address",
            "spelled" to "spell", "leaned" to "lean", "coordinated" to "coordinate", "dived" to "dive", "skied" to "ski", "overflowed" to "overflow"))
            assertTrue("$form gave ${forms(form)}", "$base/verb" in forms(form))
        // Still not forms: the base is only suggested.
        for ((form, base) in mapOf("goed" to "go", "runned" to "run", "hitted" to "hit", "bootstrapped" to "bootstrap")) assertEquals(base, missing(form).first())
    }

    @Test fun aDoubledLastLetterIsUndone() {
        for ((form, base) in mapOf("blogging" to "blog", "spammed" to "spam", "slimmed" to "slim", "vlogged" to "vlog")) assertEquals(form, setOf("$base/verb"), forms(form))
        // "stagged" is stag, so "staged" is only stage.
        for ((form, base) in mapOf("staged" to "stage", "paring" to "pare", "slimed" to "slime")) assertEquals(form, setOf("$base/verb"), forms(form))
    }

    @Test fun lookalikesAreNotCalledInflections() {
        for (word in listOf("seed", "offer", "pass", "king", "bed", "his", "number", "child", "march", "species", "physics", "genus", "corps")) {
            val forms = when (val result = dictionary.lookup(word)) { is DictionaryResult.Found -> forms(word); is DictionaryResult.Missing -> emptySet() }
            assertEquals(word, emptySet<String>(), forms)
        }
        assertTrue(found("marches").none { it.word == "March" })
        // Words that share a stem with a verb that doubles its last letter.
        for ((form, base) in mapOf("hated" to "hate", "rates" to "rate", "riding" to "ride", "stripes" to "stripe", "feed" to null))
            assertEquals(form, setOfNotNull(base), found(form).filter { it.inflection != null }.map { it.word }.toSet())
        assertEquals(setOf("travel/verb"), forms("traveled"))
        assertEquals(setOf("die/verb"), forms("dying")); assertEquals(setOf("sing/verb"), forms("singing"))
    }

    @Test fun spellingVariantsReachTheSameWord() {
        val expected = found("ice cream").map { it.word }
        for (typed in listOf("ICE CREAM", "  ice   cream ", "ice-cream", "“ice cream”", "ice cream.", "ice\u2011cream", "ice\u2010cream", "ice–cream", "ice cr\u00ADeam")) assertEquals(typed, expected, found(typed).map { it.word })
        assertTrue(found("cafe").any { it.word == "café" } || found("café").any { it.word == "cafe" })
        assertEquals(found("jack-o'-lantern"), found("jack-o’-lantern"))
        for ((typed, word) in mapOf("co-operate" to "cooperate", "pre-heated" to "preheat", "to-day" to "today")) assertEquals(typed, word, found(typed).first().word)
        // The spelling that was typed comes first.
        assertEquals("march", found("march").first().word); assertEquals("March", found("March").first().word)
    }

    @Test fun nearMissesAreSuggestedInOrder() {
        for ((typed, word) in mapOf("recieve" to "receive", "definately" to "definitely", "accomodate" to "accommodate", "hapy" to "happy",
            "childern" to "children", "serendipty" to "serendipity", "teh" to "tea")) assertTrue("$typed gave ${missing(typed)}", word in missing(typed))
        assertEquals("receive", missing("recieve").first())
        assertTrue(missing("serendip").first() == "serendipity")
        assertTrue(missing("xq").isEmpty())
    }

    @Test fun aShortenedWordLeadsOnlyToItsFullOne() {
        for ((typed, full) in mapOf("can't" to "can", "can’t" to "can", "won't" to "will", "doesn't" to "does", "teacher's" to "teacher"))
            assertEquals(typed, listOf(full), missing(typed))
        // The dictionary has no pronouns, and a word that only looks like this one is no help.
        assertEquals(emptyList<String>(), missing("we'll"))
    }

    @Test fun hostileInputIsJustNotFound() {
        for (term in listOf("", " ", "\u0000", "a".repeat(100_000), "%s{clipboard}", "../../etc", "слово", "日本語", "😀", "\uD800", "---", "'"))
            assertTrue(term.take(20), dictionary.lookup(term) is DictionaryResult.Missing || term == "'")
    }

    @Test fun aLookupReadsOnlyTheBlocksItNeeds() {
        assertTrue(bytesRead < 32 * 1024)
        bytesRead = 0; found("serendipity")
        assertTrue("read $bytesRead bytes", bytesRead < 100 * 1024)
        bytesRead = 0; found("run")
        assertTrue("read $bytesRead bytes", bytesRead < 1024 * 1024)
    }

    @Test fun damageIsReportedWhereverItIs() {
        val good = asset.readBytes()
        fun open(data: ByteArray, size: Long = data.size.toLong()) = DictionaryFile(size) { offset, count ->
            if (offset + count > data.size) throw DictionaryDamaged("short"); data.copyOfRange(offset.toInt(), offset.toInt() + count)
        }
        assertTrue(open(good).lookup("run") is DictionaryResult.Found)
        for (at in listOf(0, 9, 13, 17, 200)) assertThrows("byte $at", DictionaryDamaged::class.java) {
            open(good.copyOf().also { it[at] = (it[at] + 1).toByte() })
        }
        assertThrows(DictionaryDamaged::class.java) { open(good.copyOf(good.size / 2)) }
        assertThrows(DictionaryDamaged::class.java) { open(ByteArray(0)) }
        // Damage in the word and definition blocks is only met by the lookups that need them.
        for (range in listOf(20_000 until good.size / 3, good.size / 2 until good.size)) {
            val bad = good.copyOf().also { data -> for (i in range step 1000) data[i] = (data[i] + 1).toByte() }
            assertThrows(DictionaryDamaged::class.java) { open(bad).lookup("run") }
        }
    }

    @Test fun theWholeFileIsReadable() {
        // Spread across every word block: each of these must parse with its definitions.
        val words = listOf("aardvark", "break", "cut", "draw", "eat", "fall", "get", "hold", "it", "jump", "keep", "light", "make", "note", "open", "play", "quick", "read", "set", "take", "up", "voice", "work", "xylophone", "year", "zebra")
        for (word in words) for (entry in found(word)) for ((_, senses) in entry.parts) {
            assertTrue(word, senses.isNotEmpty()); assertTrue(word, senses.all { it.definition.isNotBlank() })
        }
    }

    @Test fun defineTakesTheWordFromThePaletteQuery() {
        assertEquals("ice cream", wordToDefine("  Define  ice cream ", ""))
        assertEquals("run", wordToDefine("d run", "d"))
        for (query in listOf("define", "define ", "defined run", "d run", "", " run")) assertNull(query, wordToDefine(query, ""))
    }

    @Test fun theEnglishNameOfTheCommandFindsItInEveryLanguage() {
        val define = Command("define", "Wort definieren", "", englishName = "Define word", alias = "d")
        for (query in listOf("Define word", " define word ", "wort definieren", "define")) assertNull(query, wordToDefine(query, define))
        assertEquals("words", wordToDefine("define words", define))
        assertEquals("word", wordToDefine("d word", define))
    }

    @Test fun theEntryCopiesAsPlainText() {
        val entry = DictionaryEntry("run", "ran", listOf(WordPart.VERB to listOf(DictionarySense("move fast", listOf("Don't run"), listOf("sprint", "dash")), DictionarySense("flee", emptyList(), emptyList()))))
        assertEquals("run\nverb\n1. move fast\n   “Don't run”\n   Similar: sprint, dash\n2. flee", DictionaryResult.Found("ran", listOf(entry)).text())
    }
}
