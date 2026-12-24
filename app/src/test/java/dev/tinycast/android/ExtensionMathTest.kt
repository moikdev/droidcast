package dev.tinycast.android

import dev.tinycast.android.extensions.*
import org.junit.Assert.*
import org.junit.Test

class ExtensionMathTest {
    private fun math(source: String) = ExtensionMarkdown.parse(source).blocks
    private fun inline(source: String) = (math(source).single() as MarkdownBlock.Paragraph).content

    @Test fun commonNotationBecomesReadableText() {
        for ((tex, text) in listOf("E = mc^2" to "E = mc²", "\\frac{a+b}{2}" to "(a+b)/2", "x_{12} \\le \\sqrt{y}" to "x₁₂ ≤ √y",
            "\\sum_{i=1}^{n} i" to "∑ᵢ₌₁ⁿ i", "e^{i\\pi}" to "e^(iπ)", "\\left( \\alpha \\right)" to "( α )", "\\vec{v} \\in \\mathbb{R}^3" to "v⃗ ∈ ℝ³",
            "\\sin\\theta - \\text{if odd}" to "sinθ − if odd", "\\begin{aligned} a &= b \\\\ c &= d \\end{aligned}" to "a = b\nc = d",
            "\\sqrt[3]{x+1}" to "∛(x+1)", "f'(x)" to "f′(x)")) assertEquals(tex, text, TexText.convert(tex))
    }
    @Test fun notationThatCannotBeWrittenHonestlyIsRefused() {
        for (tex in listOf("\\begin{pmatrix} 1 & 2 \\end{pmatrix}", "\\unknown{x}", "a & b", "\\frac{a}", "{a", "a}", "x^", "\\", "\\hat{ab}",
            "{".repeat(40) + "}".repeat(40), "x".repeat(TexText.MAX_SOURCE + 1), "", "\\text{a\\b}", "%")) assertNull(tex.take(40), TexText.convert(tex))
    }
    @Test fun delimitersBecomeMathWhileMoneyAndCodeStayWords() {
        assertEquals(MarkdownInline.Math("x_1^2", "x₁²", false, null), inline("Take \\(x_1^2\\) now")[1])
        assertEquals("It costs $5 and $6.", inline("It costs $5 and $6.").joinToString("") { (it as MarkdownInline.Words).value })
        assertTrue(inline("`\\(x\\)`").single() is MarkdownInline.Words)
        assertTrue(inline("**\\(x\\)**").single() is MarkdownInline.Math)
        val blocks = math("Before\n$$\na^2\n$$\nafter \\[ \\oops \\] end \\begin{equation}y\\end{equation}")
        assertEquals(listOf(MarkdownBlock.Formula("a^2", "a²"), MarkdownBlock.Formula("\\oops", null), MarkdownBlock.Formula("y", "y")), blocks.filterIsInstance<MarkdownBlock.Formula>())
        assertEquals(3, blocks.filterIsInstance<MarkdownBlock.Paragraph>().size)
    }
    @Test fun unclosedFencesStayTextAndDoNotAffectLaterParagraphs() {
        val blocks = math("open \\(x\n\nthen \\(y\\)")
        assertTrue((blocks[0] as MarkdownBlock.Paragraph).content.all { it is MarkdownInline.Words })
        assertTrue((blocks[1] as MarkdownBlock.Paragraph).content.any { it is MarkdownInline.Math })
        assertTrue(inline("$$$$ x").all { it is MarkdownInline.Words })
    }
    @Test(timeout = 10_000) fun manyUnclosedFencesParseInLinearTime() {
        assertNull(ExtensionMarkdown.parse("\\( ".repeat(5_000) + "\\[ ".repeat(5_000)).problem)
    }
    @Test(timeout = 10_000) fun manyEmptyFencesBeforeOneCloseParseInLinearTime() {
        for (open in listOf("\\(", "\\[", "\\begin{math}")) {
            val close = open.replace("(", ")").replace("[", "]").replace("begin", "end")
            assertNull(ExtensionMarkdown.parse((open + " ").repeat(500_000 / (open.length + 1)) + close).problem)
        }
        assertEquals(MarkdownInline.Math("x", "x", false, null), inline("\\( \\( x \\)").last())
    }
    @Test fun linkTitlesAreShownOncePerLinkUnlessTheyRepeatItsWords() {
        val content = inline("[Same](a \"Same\") [one *more*](b \"Title\") [](c \"Alone\") [x](d) [y](e \" \")")
        assertEquals(listOf("one more: Title"), linkTitles(content))
        assertEquals(listOf("x: T"), linkTitles(inline("[x](a \"T\")")))
    }
    @Test(timeout = 5_000) fun manyTitledLinksAreCollectedInLinearTime() {
        val content = List(40_000) { MarkdownInline.Words("w", MarkdownMarks(), MarkdownLink("https://example.com/$it", "T")) }
        assertEquals(40_000, linkTitles(content).size)
    }
}
