package dev.tinycast.android.extensions

import org.commonmark.node.CustomNode
import org.commonmark.parser.beta.InlineContentParser
import org.commonmark.parser.beta.InlineContentParserFactory
import org.commonmark.parser.beta.InlineParserState
import org.commonmark.parser.beta.ParsedInline

/** `\(…\)`, `\[…\]`, `$$…$$` and the math/equation environments, taken before Markdown reads their backslashes. */
internal class MathNode(val source: String, val display: Boolean) : CustomNode()

internal object MathParserFactory : InlineContentParserFactory {
    private class Fence(val open: String, val close: String, val display: Boolean)
    private val fences = listOf(Fence("$$", "$$", true), Fence("\\(", "\\)", false), Fence("\\[", "\\]", true),
        Fence("\\begin{math}", "\\end{math}", false), Fence("\\begin{equation}", "\\end{equation}", true), Fence("\\begin{equation*}", "\\end{equation*}", true))
    override fun getTriggerCharacters() = setOf('$', '\\')
    /** One parser serves one run of text, so a fence that was never closed is looked for only once. */
    override fun create() = object : InlineContentParser {
        private val unclosed = mutableSetOf<Fence>()
        override fun tryParse(state: InlineParserState): ParsedInline? {
            val scanner = state.scanner(); val start = scanner.position()
            for (fence in fences) {
                scanner.setPosition(start)
                if (fence in unclosed || !scanner.next(fence.open)) continue
                val begin = scanner.position()
                var blank = true
                while (scanner.hasNext()) {
                    val end = scanner.position()
                    if (scanner.next(fence.close)) {
                        val source = scanner.getSource(begin, end).content.trim()
                        if (source.none(Char::isLetterOrDigit)) break // Escaped punctuation, not a formula.
                        return ParsedInline.of(MathNode(source, fence.display), scanner.position())
                    }
                    // A fence that opens again before any content starts there, so a run of them is read once.
                    if (blank && scanner.next(fence.open)) break
                    // An escaped character, such as the second half of `\\`, never closes a fence.
                    if (scanner.peek() == '\\') { scanner.next(); if (!scanner.hasNext()) break }
                    if (scanner.peek().isLetterOrDigit()) blank = false
                    scanner.next()
                }
                if (!scanner.hasNext()) unclosed += fence
            }
            return ParsedInline.none()
        }
    }
}

/** Writes common TeX math as Unicode text. Null means the notation is not covered, so the caller shows the source instead. */
internal object TexText {
    const val MAX_SOURCE = 2000
    private const val MAX_DEPTH = 16
    private class Unsupported : Exception()
    private fun pairs(text: String) = text.trim().split(Regex("\\s+")).chunked(2).associate { it[0] to it[1] }
    private val symbols = pairs("""alpha α beta β gamma γ delta δ epsilon ϵ varepsilon ε zeta ζ eta η theta θ vartheta ϑ iota ι kappa κ lambda λ mu μ nu ν
        xi ξ pi π varpi ϖ rho ρ varrho ϱ sigma σ varsigma ς tau τ upsilon υ phi ϕ varphi φ chi χ psi ψ omega ω Gamma Γ Delta Δ Theta Θ Lambda Λ Xi Ξ Pi Π
        Sigma Σ Upsilon Υ Phi Φ Psi Ψ Omega Ω times × cdot · div ÷ pm ± mp ∓ ast ∗ star ⋆ circ ∘ bullet • oplus ⊕ otimes ⊗ le ≤ leq ≤ ge ≥ geq ≥ ne ≠ neq ≠
        ll ≪ gg ≫ approx ≈ equiv ≡ sim ∼ simeq ≃ cong ≅ propto ∝ infty ∞ partial ∂ nabla ∇ forall ∀ exists ∃ nexists ∄ in ∈ notin ∉ ni ∋ subset ⊂ supset ⊃
        subseteq ⊆ supseteq ⊇ cup ∪ cap ∩ setminus ∖ emptyset ∅ varnothing ∅ land ∧ wedge ∧ lor ∨ vee ∨ lnot ¬ neg ¬ to → rightarrow → leftarrow ←
        leftrightarrow ↔ Rightarrow ⇒ Leftarrow ⇐ Leftrightarrow ⇔ implies ⇒ iff ⇔ mapsto ↦ uparrow ↑ downarrow ↓ sum ∑ prod ∏ int ∫ iint ∬ iiint ∭ oint ∮
        ldots … cdots ⋯ dots … vdots ⋮ ddots ⋱ prime ′ hbar ℏ ell ℓ Re ℜ Im ℑ aleph ℵ angle ∠ perp ⊥ parallel ∥ mid ∣ langle ⟨ rangle ⟩ lceil ⌈ rceil ⌉
        lfloor ⌊ rfloor ⌋ therefore ∴ because ∵ degree ° vert | Vert ‖ lbrace { rbrace } colon :""")
    private val functions = setOf("sin", "cos", "tan", "cot", "sec", "csc", "arcsin", "arccos", "arctan", "sinh", "cosh", "tanh", "log", "ln", "lg", "exp",
        "lim", "limsup", "liminf", "max", "min", "sup", "inf", "det", "dim", "ker", "gcd", "deg", "arg", "Pr", "mod")
    private val plain = setOf("text", "textrm", "textbf", "textit", "mathrm", "mathbf", "mathit", "mathsf", "mathtt", "boldsymbol", "displaystyle", "textstyle")
    private val blackboard = pairs("A 𝔸 B 𝔹 C ℂ D 𝔻 E 𝔼 F 𝔽 H ℍ N ℕ P ℙ Q ℚ R ℝ Z ℤ")
    private val accents = mapOf("hat" to '\u0302', "bar" to '\u0304', "vec" to '\u20d7', "dot" to '\u0307', "ddot" to '\u0308', "tilde" to '\u0303')
    private val finished = setOf(CharCategory.OTHER_NUMBER, CharCategory.NON_SPACING_MARK, CharCategory.ENCLOSING_MARK)
    private val lineEnvironments = setOf("aligned", "align", "align*", "split", "gathered", "gather", "gather*")
    private fun script(from: String, to: String) = from.toList().zip(to.toList()).toMap()
    private val superscripts = script("0123456789+−-=()abcdefghijklmnoprstuvwxyzT′", "⁰¹²³⁴⁵⁶⁷⁸⁹⁺⁻⁻⁼⁽⁾ᵃᵇᶜᵈᵉᶠᵍʰⁱʲᵏˡᵐⁿᵒᵖʳˢᵗᵘᵛʷˣʸᶻᵀ′")
    private val subscripts = script("0123456789+−-=()aehijklmnoprstuvx", "₀₁₂₃₄₅₆₇₈₉₊₋₋₌₍₎ₐₑₕᵢⱼₖₗₘₙₒₚᵣₛₜᵤᵥₓ")

    fun convert(source: String): String? = if (source.length > MAX_SOURCE) null else try {
        Reader(source).run { sequence(0, null).also { if (at < text.length) throw Unsupported() } }
            .lines().joinToString("\n") { it.trim().replace(Regex(" {2,}"), " ") }.trim().ifEmpty { null }
    } catch (_: Unsupported) { null }

    private enum class Ending { PLAIN, FUNCTION, FRACTION, OPEN }
    private val rowSpace = Regex("\\s*\\[\\s*-?[0-9.]+\\s*(pt|em|ex|mm|cm|in|bp|pc|mu)\\s*]")

    private class Reader(val text: String) {
        var at = 0
        /** How the text just read ends, so that what follows cannot be taken for a part of it. */
        private var ending = Ending.PLAIN
        private fun group(value: String) = if (value.codePointCount(0, value.length) <= 1 || value.all(Char::isDigit)) value else "($value)"
        /** Reads to the closing brace, bracket or environment end named by [until]. */
        fun sequence(depth: Int, until: String?): String {
            if (depth > MAX_DEPTH) throw Unsupported()
            val out = StringBuilder(); var tail = Ending.PLAIN
            // `2\frac{1}{2}` must not become 21/2, nor `\frac{1}{2}m` 1/2m. TeX shows the difference by position; text needs a space.
            fun add(piece: String, kind: Ending) {
                if (piece.isBlank()) { out.append(piece); if ('\n' in piece) tail = Ending.PLAIN; return }
                val last = out.lastOrNull() ?: ' '; val first = piece.first()
                val argument = tail == Ending.FUNCTION && kind == Ending.FRACTION
                val space = !last.isWhitespace() && !argument && when {
                    kind == Ending.FRACTION || kind == Ending.FUNCTION -> last.isLetterOrDigit() || last in ")]}⟩⌉⌋′" || last.category in finished
                    tail == Ending.FUNCTION -> first in 'a'..'z' || first in 'A'..'Z' || first in '0'..'9'
                    tail != Ending.PLAIN -> first.isLetterOrDigit() || first in "([{√∛∜"
                    else -> false
                }
                if (space) out.append(' ')
                if (argument) out.append('(').append(piece).append(')') else out.append(piece)
                tail = if (argument) Ending.PLAIN else kind
            }
            while (at < text.length && (until == null || !text.startsWith(until, at))) when (val char = text[at]) {
                '\\' -> { ending = Ending.PLAIN; val piece = raised(command(depth)); add(piece, ending) }
                '{' -> { val piece = argument(depth); val whole = if (ending == Ending.PLAIN && scripted()) group(piece) else raised(piece); add(whole, ending) }
                '}' -> throw Unsupported()
                '^', '_' -> {
                    at++; val value = argument(depth); val table = if (char == '^') superscripts else subscripts
                    if (value.isEmpty()) throw Unsupported()
                    val small = value.all { it in table }
                    out.append(if (small) value.map(table::getValue).joinToString("") else "$char${group(value)}")
                    if (tail != Ending.FUNCTION) tail = if (small) Ending.PLAIN else Ending.OPEN
                }
                '&' -> { if (until?.startsWith("\\end") != true) throw Unsupported(); at++ }
                '~', '\n', '\r', '\t' -> { add(" ", Ending.PLAIN); at++ }
                '-' -> { add("−", Ending.PLAIN); at++ }
                '\'' -> { add("′", Ending.PLAIN); at++ }
                '%', '#', '$' -> throw Unsupported()
                else -> { add(char.toString(), Ending.PLAIN); at++ }
            }
            if (until != null) { if (!text.startsWith(until, at)) throw Unsupported(); at += until.length }
            ending = tail
            return out.toString()
        }
        private fun scripted(): Boolean { var next = at; while (next < text.length && text[next] == ' ') next++; return next < text.length && text[next] in "^_'" }
        /** A power of a whole fraction or root needs the brackets that its height gives it in TeX. */
        private fun raised(piece: String) = if (ending in listOf(Ending.FRACTION, Ending.OPEN) && scripted()) "($piece)".also { ending = Ending.PLAIN } else piece
        private fun argument(depth: Int): String {
            while (at < text.length && text[at].isWhitespace()) at++
            if (at >= text.length) throw Unsupported()
            ending = Ending.PLAIN
            return when (text[at]) {
                '{' -> { at++; sequence(depth + 1, "}") }
                '\\' -> command(depth + 1)
                '}', '^', '_', '&' -> throw Unsupported()
                '-' -> { at++; "−" }
                else -> { val size = Character.charCount(text.codePointAt(at)); text.substring(at, at + size).also { at += size } }
            }
        }
        private fun name(): String {
            if (at >= text.length || text[at] != '{') throw Unsupported()
            val end = text.indexOf('}', at).takeIf { it in at..at + 32 } ?: throw Unsupported()
            return text.substring(at + 1, end).also { at = end + 1 }
        }
        private fun raw(): String {
            while (at < text.length && text[at] == ' ') at++
            if (at >= text.length || text[at] != '{') throw Unsupported()
            val end = text.indexOf('}', at); if (end < 0 || text.substring(at + 1, end).any { it in "\\{$" }) throw Unsupported()
            return text.substring(at + 1, end).also { at = end + 1 }
        }
        private fun command(depth: Int): String {
            if (depth > MAX_DEPTH || ++at >= text.length) throw Unsupported()
            if (!text[at].isLetter()) return when (val char = text[at++]) {
                '\\' -> { rowSpace.matchAt(text, at)?.let { at = it.range.last + 1 }; "\n" }
                ',', ';', ':', ' ' -> " "; '!' -> ""; '|' -> "‖"
                '{', '}', '%', '$', '#', '&', '_' -> char.toString()
                else -> throw Unsupported()
            }
            val start = at; while (at < text.length && text[at] in 'a'..'z' || at < text.length && text[at] in 'A'..'Z') at++
            val name = text.substring(start, at)
            symbols[name]?.let { return it }
            accents[name]?.let { mark -> return argument(depth + 1).also { if (it.codePointCount(0, it.length) != 1) throw Unsupported(); ending = Ending.PLAIN } + mark }
            return when (name) {
                in functions -> name.also { ending = Ending.FUNCTION }
                "operatorname" -> argument(depth + 1).also { ending = Ending.FUNCTION }
                "displaystyle", "textstyle", "limits", "nolimits", "big", "Big", "bigg", "Bigg" -> ""
                "text", "textrm", "textbf", "textit" -> raw()
                in plain -> argument(depth + 1)
                "frac", "dfrac", "tfrac" -> group(argument(depth + 1)) + "/" + group(argument(depth + 1)).also { ending = Ending.FRACTION }
                "sqrt" -> {
                    val index = if (at < text.length && text[at] == '[') { at++; sequence(depth + 1, "]") } else ""
                    val root = when (index) { "" -> "√"; "3" -> "∛"; "4" -> "∜"; else -> throw Unsupported() }
                    root + group(argument(depth + 1)).also { ending = Ending.OPEN }
                }
                "mathbb" -> blackboard[argument(depth + 1)] ?: throw Unsupported()
                "quad", "qquad" -> "  "
                "left", "right" -> { while (at < text.length && text[at] == ' ') at++; if (at < text.length && text[at] == '.') { at++; "" } else "" }
                "begin" -> name().let { if (it !in lineEnvironments) throw Unsupported(); sequence(depth + 1, "\\end{$it}") }
                else -> throw Unsupported()
            }
        }
    }
}
