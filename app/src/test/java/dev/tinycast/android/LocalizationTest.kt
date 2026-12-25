package dev.tinycast.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Fails when a language lacks a text, a plural form or a value. docs/LOCALIZATION.md says how to fix each problem. */
class LocalizationTest {
    @Test fun everyLanguageHasEveryText() {
        val english = StringFiles.entries("en")
        val problems = AppLanguage.entries.flatMap { language -> problems(language.tag, english, StringFiles.entries(language.tag)) }
        assertTrue(problems.joinToString("\n", "\n"), problems.isEmpty())
    }

    @Test fun everyLanguageKeepsATextInTheSameFile() {
        val english = StringFiles.files("en").associate { file -> file.name to StringFiles.read(file).map { it.name } }
        AppLanguage.entries.forEach { language -> assertEquals(language.tag, english, StringFiles.files(language.tag).associate { file -> file.name to StringFiles.read(file).map { it.name } }) }
    }

    @Test fun androidOffersTheSameLanguages() = assertEquals(AppLanguage.entries.map { it.tag }, StringFiles.languagesDeclared())

    @Test fun theWidgetPageNamesTheBackupCategoryAsBackupsDo() = (listOf("en") + AppLanguage.entries.map { it.tag }).distinct().forEach { tag ->
        val texts = StringFiles.entries(tag).associate { it.name to it.forms.values.first() }
        assertTrue(tag, texts.getValue("backup_pins_and_aliases") in texts.getValue("widgets_with_a_keyboard_and_an_empty_search_press_on"))
    }

    @Test fun codeGivesEveryTextItsValuesAndNeverKeepsIt() {
        val texts = StringFiles.entries("en").associateBy { it.name }
        val problems = File("src/main/java").walk().filter { it.extension == "kt" }.flatMap { file -> codeProblems(file.name, file.readText(), texts) }.toList()
        assertTrue(problems.joinToString("\n", "\n"), problems.isEmpty())
    }

    /** A file that docs/LOCALIZATION.md lists as still in English is left out. */
    @Test fun codeShowsNoEnglishOfItsOwn() {
        val english = File("../docs/LOCALIZATION.md").readLines().filter { it.startsWith("| `") }.flatMap { row -> Regex("`(\\w+)`").findAll(row).map { it.groupValues[1] } }.toSet()
        val problems = File("src/main/java").walk().filter { it.extension == "kt" && it.nameWithoutExtension !in english && it.parentFile.name !in english }
            .flatMap { file -> englishShown(file.name, file.readText()) }.toList()
        assertTrue(problems.joinToString("\n", "\n"), problems.isEmpty())
    }

    @Test fun findsEnglishThatCodeShows() {
        fun found(code: String) = englishShown("A.kt", code)
        assertEquals(emptyList<String>(), found("""
            Text("Droidcast ${'$'}{app.version}"); Text("Ctrl + S"); Text(tr(R.string.done)); check(ready) { "Not ready yet" }
            Box(Modifier.semantics { contentDescription = tr(R.string.close) }.testTag("close-button"))
        """.trimIndent()))
        assertEquals(listOf("A.kt:1: Close"), found("""Modifier.semantics { contentDescription = "Close" }"""))
        assertEquals(listOf("A.kt:2: Open ${'$'}name"), found("val a = 1\nText(\"Open ${'$'}name\")"))
        assertEquals(listOf("A.kt:1: It did not open."), found("""Toast.makeText(context, "It did not open.", Toast.LENGTH_SHORT)"""))
    }

    @Test fun findsWhatIsWrongWithATranslation() {
        val english = listOf(text("a", "Open %1\$s in %2\$s"), text("b", "Done"), Entry("c", mapOf("one" to "%1\$d item", "other" to "%1\$d items"), true))
        fun found(vararg entries: Entry) = problems("ru", english, entries.toList())
        val good = arrayOf(text("a", "%2\$s: открыть %1\$s"), text("b", "Готово"), Entry("c", listOf("one", "few", "many", "other").associateWith { "%1\$d" }, true))
        assertEquals(emptyList<String>(), found(*good))
        assertEquals(listOf("ru: b is not translated"), found(good[0], good[2]))
        assertEquals(listOf("ru: b is empty"), found(good[0], text("b", " "), good[2]))
        assertEquals(listOf("ru: old is not in English any more"), found(*good, text("old", "Старый")))
        assertEquals(listOf("ru: a needs the values %1\$s %2\$s but has %1\$s"), found(text("a", "Открыть %1\$s"), good[1], good[2]))
        assertEquals(listOf("ru: a has a % that is not a value. Write %%"), found(text("a", "%1\$s %2\$s 5% %s"), good[1], good[2]))
        assertEquals(listOf("de: b needs a no-break space (\\u00a0) before …"), problems("de", listOf(text("a", "Saving…"), text("b", "Copy…")), listOf(text("a", "Wird gesichert\u00a0…"), text("b", "Kopieren …"))))
        assertEquals(listOf("ru: c needs the forms few, many, one, other but has one, other"), found(good[0], good[1], Entry("c", mapOf("one" to "%1\$d", "other" to "%1\$d"), true)))
    }

    @Test fun findsWhatIsWrongInCode() {
        val texts = listOf(text("plain", "Done"), text("two", "%1\$s of %2\$s"), Entry("items", mapOf("one" to "%1\$d item", "other" to "%1\$d items"), true)).associateBy { it.name }
        fun found(code: String) = codeProblems("A.kt", code, texts)
        assertEquals(emptyList<String>(), found("""
            val now get() = tr(R.string.plain)
            fun a(names: List<String>) { val b = tr(R.string.two, names.joinToString(", "), "(") }
            fun c() = trCount(R.plurals.items, size)
        """.trimIndent()))
        assertEquals(listOf("A.kt:1: two needs 2 values but gets 1"), found("fun a() = tr(R.string.two, 1)"))
        assertEquals(listOf("A.kt:1: items needs 1 values but gets 0"), found("fun a() = trCount(R.plurals.items)"))
        assertEquals(listOf("A.kt:1: this keeps the text of one language. Use get()"), found("val a = tr(R.string.plain)"))
        assertEquals(listOf("A.kt:1: this keeps the text of one language. Use get()"), found("private val a by lazy { tr(R.string.plain) }"))
        assertEquals(listOf("A.kt:2: this keeps the text of one language. Use get()"), found("object A {\n    private val a = listOf(tr(R.string.plain))\n}"))
        assertEquals(listOf("A.kt:2: this keeps the text of one language. Use get()"), found("enum class A(val b: String) {\n    ONE(tr(R.string.plain))\n}"))
    }

    private fun text(name: String, value: String) = Entry(name, mapOf("" to value), false)

    private companion object {
        /** The plural forms Android asks for in each language. */
        val FORMS = mapOf("en" to "one other", "de" to "one other", "es" to "many one other", "fr" to "many one other", "pt" to "many one other",
            "ja" to "other", "ko" to "other", "zh-Hans" to "other", "ru" to "few many one other").mapValues { it.value.split(' ') }
        /** Dots that touch the word before them, or that may start a line. Code such as `scheme=…` is left alone. */
        val DOTS = Regex("""[^\u00a0=]…""")
        val VALUE = Regex("""%\d+\${'$'}[sd]""")

        fun values(text: String) = VALUE.findAll(text).map { it.value }.toSortedSet().joinToString(" ")

        fun problems(tag: String, english: List<Entry>, translated: List<Entry>): List<String> {
            val found = translated.associateBy { it.name }
            return english.flatMap { source ->
                val entry = found[source.name] ?: return@flatMap listOf("${source.name} is not translated")
                val needed = if (source.plural) FORMS.getValue(tag) else listOf("")
                if (entry.forms.keys.sorted() != needed) return@flatMap listOf("${source.name} needs the forms ${needed.joinToString()} but has ${entry.forms.keys.sorted().joinToString()}")
                val wanted = values(source.forms.getValue(if (source.plural) "other" else ""))
                entry.forms.flatMap { (form, text) ->
                    listOfNotNull(
                        "${source.name} is empty".takeIf { text.isBlank() },
                        // "One item" may leave the count out.
                        "${source.name} needs the values $wanted but has ${values(text)}".takeIf { text.isNotBlank() && values(text) != wanted && !(form == "one" && values("$text %1\$d") == wanted) },
                        "${source.name} needs a no-break space (\\u00a0) before …".takeIf { tag == "de" && DOTS.containsMatchIn(text) },
                        "${source.name} has a % that is not a value. Write %%".takeIf { wanted.isNotEmpty() && '%' in text.replace("%%", "").replace(VALUE, "") })
                }
            }.plus((found.keys - english.map { it.name }.toSet()).map { "$it is not in English any more" }).map { "$tag: $it" }
        }

        val CALL = Regex("""\b(?:(?:tr|KeptText|AiFailure)\(R\.string|(?:trCount|KeptText\.count)\(R\.plurals)\.(\w+)""")
        // A property or an enum constant at the top of a file, object or enum. Functions, getters and classes start again below it.
        val KEPT = Regex("""^(?: {4})?(?:(?:private |internal |override )*val \w+(?:: [^=]+)?(?: = | by lazy )|[A-Z][A-Z0-9_]+\().*\btr(?:Count)?\(R\.""")

        fun codeProblems(name: String, code: String, texts: Map<String, Entry>): List<String> {
            fun line(at: Int) = code.substring(0, at).count { it == '\n' } + 1
            val wrong = CALL.findAll(code).mapNotNull { call ->
                val text = texts[call.groupValues[1]] ?: return@mapNotNull null
                val needed = Regex("""%(\d+)""").findAll(values(text.forms.values.last())).maxOfOrNull { it.groupValues[1].toInt() } ?: 0
                val given = argumentsAfter(code, call.range.last + 1)
                if (given == needed) null else call.range.first to "${text.name} needs $needed values but gets $given"
            }
            var at = 0
            val kept = code.lines().mapNotNull { row ->
                val start = at; at += row.length + 1
                if (KEPT.containsMatchIn(row) && !insideFunction(code, start)) start to "this keeps the text of one language. Use get()" else null
            }
            return (wrong + kept).sortedBy { it.first }.map { (place, problem) -> "$name:${line(place)}: $problem" }.toList()
        }

        /** Counts the values up to the bracket that closes the call. */
        fun argumentsAfter(code: String, start: Int): Int {
            var depth = 0; var count = 0; var i = start
            while (depth > 0 || code[i] != ')') {
                when (code[i]) {
                    '"' -> { i = endOfText(code, i); continue }
                    '\'' -> { i = code.indexOf('\'', if (code[i + 1] == '\\') i + 3 else i + 2) }
                    '(', '[', '{' -> depth++
                    ')', ']', '}' -> depth--
                    ',' -> if (depth == 0 && code.substring(i + 1).trimStart().first() != ')') count++
                }
                i++
            }
            return count
        }

        fun endOfText(code: String, start: Int): Int {
            var i = start + 1
            while (code[i] != '"') {
                if (code[i] == '\\') i += 2
                else if (code.startsWith("\${", i)) {
                    var depth = 1; i += 2
                    while (depth > 0) when (code[i]) { '"' -> i = endOfText(code, i); '{' -> { depth++; i++ }; '}' -> { depth--; i++ }; else -> i++ }
                } else i++
            }
            return i + 1
        }

        /** True when the nearest less indented line above starts a function, a getter or a lambda, not a class or object. */
        fun insideFunction(code: String, start: Int): Boolean {
            val row = code.substring(start)
            if (!row.startsWith(" ")) return false
            val above = code.substring(0, start).lines().lastOrNull { it.isNotBlank() && !it.startsWith(" ") && !it.startsWith(")") && !it.startsWith("}") } ?: return false
            return !Regex("""\b(?:object|class|interface)\b""").containsMatchIn(above)
        }

        /** Text that code puts on the screen or gives to a screen reader without a resource. */
        val SHOWN = Regex("""(?:\b(?:contentDescription|stateDescription|onClickLabel|onLongClickLabel|text|message|title) *= *|\b(?:Text|BasicText|Notice|say|setTitle|setContentTitle|setContentText)\(|\bmakeText\([^"\n]*, *)"((?:[^"\\\n]|\\.)*)"""")
        val WORDS = Regex("""[A-Z][a-z]{2,}|[a-z]{3,} [a-z]{2,}""")
        /** Names that are the same in every language. Key names are too. */
        val NAMES = setOf("Droidcast", "MET Norway", "Authorization")

        fun englishShown(name: String, code: String) = SHOWN.findAll(code).filter { match ->
            val text = match.groupValues[1].replace(Regex("""\${'$'}\{[^}]*\}|\${'$'}\w+|\b(?:Ctrl|Alt|Shift|Meta|Enter|Esc|Tab)\b"""), "").trim()
            WORDS.containsMatchIn(text) && text !in NAMES
        }.map { "$name:${code.substring(0, it.range.first).count { c -> c == '\n' } + 1}: ${it.groupValues[1]}" }.toList()
    }
}
