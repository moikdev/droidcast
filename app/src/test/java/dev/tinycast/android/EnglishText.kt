package dev.tinycast.android

import org.junit.rules.ExternalResource
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** One `<string>` or `<plurals>`. A string has the single form "". */
internal data class Entry(val name: String, val forms: Map<String, String>, val plural: Boolean)

/** Reads the string resources from the source folder, because unit tests run without Android's own resources. */
internal object StringFiles {
    private val res = File("src/main/res")
    /** Language tag to folder, English first. */
    val folders: Map<String, File> = AppLanguage.entries.associate {
        it.tag to File(res, when (it) { AppLanguage.ENGLISH -> "values"; AppLanguage.CHINESE -> "values-b+zh+Hans"; else -> "values-${it.tag}" })
    }

    fun files(tag: String): List<File> = folders.getValue(tag).listFiles { file -> file.name.startsWith("strings") }!!.sortedBy { it.name }
    fun entries(tag: String): List<Entry> = files(tag).flatMap(::read)
    fun languagesDeclared(): List<String> = elements(File(res, "xml/languages.xml")).map { it.getAttribute("android:name") }

    fun read(file: File): List<Entry> = elements(file).map { node ->
        if (node.tagName == "plurals") Entry(node.getAttribute("name"), node.children().associate { it.getAttribute("quantity") to unescape(it.textContent) }, true)
        else Entry(node.getAttribute("name"), mapOf("" to unescape(node.textContent)), false)
    }

    private fun elements(file: File) = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).documentElement.children()
    private fun Element.children() = (0 until childNodes.length).mapNotNull { childNodes.item(it) as? Element }
    private fun unescape(text: String) = (if (text.length > 1 && text.startsWith('"') && text.endsWith('"') && !text.endsWith("\\\"")) text.drop(1).dropLast(1) else text)
        .replace(Regex("""\\(u[0-9a-fA-F]{4}|.)""")) { found ->
            val code = found.groupValues[1]
            when { code.length == 5 -> code.drop(1).toInt(16).toChar().toString(); code == "n" -> "\n"; code == "t" -> "\t"; else -> code }
        }
}

/** Gives [tr] the text of one language from the source files. */
internal class FileWords(tag: String) : Words {
    private val entries = StringFiles.entries(tag).associateBy { it.name }
    override fun text(id: Int) = entries.getValue(names.getValue(id)).forms.getValue("")
    override fun count(id: Int, count: Int) = entries.getValue(names.getValue(id)).forms.let { it["one"].takeIf { count == 1 } ?: it.getValue("other") }

    private companion object {
        val names = listOf(R.string::class.java, R.plurals::class.java).flatMap { it.fields.toList() }.associate { it.getInt(null) to it.name }
    }
}

/** `@get:Rule val english = EnglishText()` lets a unit test run code that calls [tr]. */
class EnglishText : ExternalResource() {
    override fun before() = Languages.use(FileWords("en"))
    override fun after() = Languages.use(null)
}
