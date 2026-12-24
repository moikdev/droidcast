package dev.tinycast.android

import org.junit.Assert.*
import org.junit.Test

class CommandEngineTest {
    private fun result(expression: String) = Calculator.evaluate(expression)?.result
    @Test fun arithmeticPrecedence() { assertEquals("14", result("2 + 3 * 4")); assertEquals("20", result("(2 + 3) * 4")) }
    @Test fun rightAssociativePower() { assertEquals("512", result("2^3^2")) }
    @Test fun unaryMinusPrecedence() { assertEquals("-4", result("-2^2")); assertEquals("4", result("(-2)^2")); assertEquals("0.25", result("2^-2")) }
    @Test fun percentages() { assertEquals("30", result("200 * 15%")); assertEquals("1.5", result("150%")) }
    @Test fun functions() { assertEquals("9", result("sqrt(81)")); assertEquals("3", result("log(1000)")); assertEquals("7", result("abs(-7)")) }
    @Test fun invalidMathDoesNotCrashOrProduceNan() {
        listOf("", "1/0", "sqrt(-1)", "(2+3", "2+", "1..5", "hello", "2+2xyz", "3(2)", "9^999", "unknown(5)").forEach { assertNull(it, result(it)) }
    }
    @Test fun calculatorPrefixAndUnicodeOperators() { assertEquals("42", result("= 6 × 7")); assertEquals("4", result("8 ÷ 2")) }
    @Test fun ordinaryNumbersRemainRootSearches() {
        listOf("123", "12.5", ".5", "123.", " 123 ", "(123)", "((12.5))").forEach {
            assertNotNull("Still valid in calculator mode: $it", Calculator.evaluate(it))
            assertNull("No automatic calculator: $it", Calculator.evaluateSearch(it))
        }
    }
    @Test fun explicitCalculatorModeAcceptsNumbers() {
        mapOf("=123" to "123", "= .5" to "0.5", "= (123)" to "123").forEach { (query, expected) ->
            assertEquals(expected, Calculator.evaluateSearch(query)?.result)
        }
    }
    @Test fun arithmeticOperatorsTriggerRootCalculation() {
        mapOf("12+3" to "15", "12-3" to "9", "12x3" to "36", "12X3" to "36",
            "12*3" to "36", "12×3" to "36", "12/3" to "4", "12÷3" to "4",
            "-12" to "-12", "+12" to "12", "2^3" to "8", "15%" to "0.15").forEach { (query, expected) ->
            assertEquals(query, expected, Calculator.evaluateSearch(query)?.result)
        }
    }
    @Test fun xMultiplicationRetainsPrecedenceAndFunctionNames() {
        mapOf("2+3x4" to "14", "(2+3)x4" to "20", "2x-3" to "-6", "-2x3" to "-6",
            "2x3x4" to "24", "sqrt(9)x4" to "12", "2xabs(-3)" to "6").forEach { (query, expected) ->
            assertEquals(query, expected, Calculator.evaluateSearch(query)?.result)
        }
    }
    @Test fun xInWordsAndIncompleteExpressionsRemainSearches() {
        listOf("x", "x12", "12px", "box12", "12x", "12+", "12xscreen", "12x3cm", "2+2xyz", "linux16", "max(2)").forEach {
            assertNull(it, Calculator.evaluateSearch(it))
        }
    }
    @Test fun multiplicationDisplayUsesTheRealSymbolAndKeepsResultsNumeric() {
        listOf("12x3", "12X3", "12*3", "12 × 3").forEach {
            val calculation = Calculator.evaluateSearch(it)!!
            assertEquals("12 × 3", calculation.expression)
            assertEquals("36", calculation.result)
        }
        assertEquals("= 12 × 3", Calculator.evaluateSearch("= 12 * 3")?.expression)
        assertEquals("2 × abs(-3)", Calculator.evaluateSearch("2xabs(-3)")?.expression)
    }
    @Test fun functionsConstantsAndConversionsKeepTheirIntentionalSearchBehavior() {
        listOf("sqrt(81)", "log(1000)", "abs(-7)", "pi", "e", "10 km to mi", "32 f to c").forEach {
            assertEquals(it, Calculator.evaluate(it)?.result, Calculator.evaluateSearch(it)?.result)
            assertNotNull(it, Calculator.evaluateSearch(it))
        }
    }
    @Test fun constantsCanImmediatelyPrecedeAsciiMultiplication() {
        mapOf("pix2" to "6.2831853072", "ex2" to "5.4365636569", "2xpix3" to "18.8495559215",
            "= 2xpix3" to "18.8495559215", "piX2" to "6.2831853072").forEach { (query, expected) ->
            assertEquals(query, expected, Calculator.evaluateSearch(query)?.result)
        }
        assertEquals("= 2 × pi × 3", Calculator.evaluateSearch("= 2xpix3")?.expression)
    }
    @Test fun knownConstantOperandsDoNotNeedADecimalDigitAndWordsStillFail() {
        mapOf("pixpi" to "9.8696044011", "pi*pi" to "9.8696044011", "expi" to "8.5397342227",
            "sqrt(pi)" to "1.7724538509").forEach { (query, expected) ->
            assertEquals(query, expected, Calculator.evaluateSearch(query)?.result)
        }
        listOf("pixel2", "extra12", "example2", "pie2", "ex", "pix", "exp(2)").forEach {
            assertNull(it, Calculator.evaluateSearch(it))
        }
    }
    @Test fun convertsLength() { assertEquals("6.2137119224 mi", result("10 km to mi")); assertEquals("30.48 cm", result("1 ft in cm")) }
    @Test fun convertsTemperature() { assertEquals("0 c", result("32 f to c")); assertEquals("212 f", result("100 c to f")); assertEquals("273.15 k", result("0 c to k")) }
    @Test fun convertsTimeAndData() { assertEquals("90 min", result("1.5 h to min")); assertEquals("1024 mib", result("1 gib to mib")) }
    @Test fun rejectsIncompatibleUnits() { assertNull(result("2 kg to km")); assertNull(result("3 foo to bar")) }
    @Test fun refusesOversizedExpression() { assertNull(result("1+".repeat(200) + "1")) }
    @Test fun localeIndependentOutput() {
        val before = java.util.Locale.getDefault()
        try { java.util.Locale.setDefault(java.util.Locale.GERMANY); assertEquals("1.5", result("3/2")) } finally { java.util.Locale.setDefault(before) }
    }
    @Test fun fuzzySubsequenceMatches() { assertTrue(CommandSearch.score("clcltr", "Calculator") >= 0); assertEquals(-1, CommandSearch.score("xyz", "Calculator")) }
    @Test fun exactAndPrefixRankAboveSubsequence() { assertTrue(CommandSearch.score("cal", "Calendar") > CommandSearch.score("cal", "Create a link")) }
    @Test fun exactAliasWins() {
        val commands = listOf(Command("a", "Calculator", "", alias = "math"), Command("b", "Math reference", ""))
        assertEquals("a", CommandSearch.find(commands, "math", emptySet(), emptyMap()).first().id)
    }
    @Test fun pinsLeadEmptyQuery() {
        val commands = listOf(Command("a", "First", ""), Command("b", "Second", ""))
        assertEquals("b", CommandSearch.find(commands, "", setOf("b"), emptyMap()).first().id)
    }
    @Test fun stableOrderingAndUsage() {
        val commands = listOf(Command("a", "First", ""), Command("b", "Second", ""))
        assertEquals(listOf("a", "b"), CommandSearch.find(commands, "", emptySet(), emptyMap()).map { it.id })
        assertEquals("b", CommandSearch.find(commands, "", emptySet(), mapOf("b" to 1)).first().id)
    }
    @Test fun searchFindsWordsJoinedOrSplitDifferently() {
        val commands = listOf(Command("new-link", "Create a quicklink", "", Kind.COMMAND), Command("new-note", "Create a note", "", Kind.COMMAND),
            Command("wifi", "Wi-Fi settings", "", Kind.COMMAND), Command("emoji", "Search Emoji", "", Kind.COMMAND))
        fun find(query: String) = CommandSearch.find(commands, query, emptySet(), emptyMap()).map { it.id }
        assertEquals("new-link", find("Create a quick link").first())
        assertEquals(listOf("new-link"), find("quick link"))
        assertEquals(listOf("emoji"), find("searchemoji"))
        assertEquals(emptyList<String>(), find("quick note"))
        assertTrue("Exact spacing ranks first", CommandSearch.score("quick link", "My quick link") > CommandSearch.score("quick link", "My quicklink"))
        assertTrue("However far along it is", CommandSearch.score("quick link", "x ".repeat(200) + "quick link") > CommandSearch.score("quick link", "quicklink"))
        assertTrue("A split word counts as found", CommandSearch.score("e mail", "Email") > CommandSearch.score("e mail", "e-m-a-i-l"))
    }
    @Test fun ignoringSpacesDoesNotInventMatches() {
        fun find(query: String, vararg commands: Command) = CommandSearch.find(commands.toList(), query, emptySet(), emptyMap()).map { it.id }
        fun named(title: String, keywords: String = "") = Command(title, title, "", keywords = keywords)
        assertEquals("Bank", find("pin", named("Droidcast app info"), named("Bank", "pin 1234")).first())
        assertEquals("Chai", find("tea", named("Create a note"), named("Create a quicklink"), named("Chai", "tea recipe")).first())
        // Single letters are initials: they must not turn into the inside of another word.
        assertEquals("Add search folder", find("a s", named("Raycast Store"), named("Droidcast preferences"), named("Assistant"), named("Add search folder")).first())
        assertEquals("Annual Report.pdf", find("a r", named("archive.zip"), named("calendar.ics"), named("Annual Report.pdf")).first())
    }
    @Test fun joinedWordsRankAboveScatteredLetters() {
        assertTrue(CommandSearch.score("quicklink", "My quick link") > CommandSearch.score("quicklink", "Quickly link"))
        // The first place it could match is inside a word; the next one counts.
        assertEquals(CommandSearch.score("ab", "x a b"), CommandSearch.score("ab", "xa b a b") + 3)
        // A match can begin inside one that failed.
        assertEquals(497, CommandSearch.score("aab", "a aa b"))
    }
    @Test fun wordsStartAfterAccentsAndRareLettersCorrectly() {
        fun joined(query: String, text: String) = CommandSearch.score(query, text) in 350..499
        assertFalse("An accent is part of its word", joined("stapp", "te\u0301st app"))
        assertFalse("So is a vowel sign", joined("\u092C\u0910", "\u0915\u093F\u0924\u093E\u092C \u0910\u092A"))
        assertFalse("So is a letter outside the basic plane", joined("bcdef", "\uD835\uDC1Abc def"))
        assertFalse("Two such letters are initials", joined("\uD801\uDC28 \uD801\uDC29", "\uD801\uDC28\uD801\uDC29x"
            .replaceFirst("\uD801\uDC28", "- \uD801\uDC28")))
        assertTrue(joined("te\u0301stapp", "te\u0301st app"))
    }
    @Test(timeout = 5000) fun longQueriesAndTextStayLinear() {
        val text = "a ".repeat(500_000)
        assertEquals(-1, CommandSearch.score("a".repeat(20_000) + "b", text))
        assertEquals(-1, CommandSearch.score("aa ".repeat(20_000) + "b", text))
    }
    @Test(timeout = 5000) fun longTextIsSearchedQuickly() {
        val text = "a ".repeat(50_000)
        repeat(20) { CommandSearch.score("a".repeat(200) + "b", text) }
    }
}
