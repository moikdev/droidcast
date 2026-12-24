package dev.tinycast.android

import android.view.KeyEvent
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class CalculatorActionsTest {
    @get:Rule val english = EnglishText()
    init { CalcForms.throwsBugs = true }

    private fun selection(query: String): CalculatorSelection {
        val calculation = Calculator.evaluateSearch(query)!!
        return CalculatorSelection(query, "All", 0, 4, 8, "actions",
            Command("result", calculation.result, calculation.expression, Kind.CALC, "calculator", payload=calculation.copy))
    }
    private fun CalculatorActionSnapshot.selectionResult() = Calculator.evaluateSearch(selection.query)!!.result
    private fun snapshot(query: String) = CalculatorActionSnapshot.capture(selection(query))!!

    @Test fun fullCalculationUsesTheDisplayedMultiplicationAndStripsOnlyTheModePrefix() {
        for (query in listOf("12*3", "12x3", "12×3", "12X3", "= 12*3", "  = 12x3  ")) {
            assertEquals(query, "12 × 3 = 36", snapshot(query).calculation)
            assertEquals("36", snapshot(query).answer)
        }
    }
    @Test fun aScreenReaderHearsResultOnce() {
        fun spoken(query: String) = Calculator.evaluateSearch(query)!!.let { spokenCalculation(Command("result", it.result, it.expression, Kind.CALC, "calculator", badges=it.badges)) }
        assertEquals("20% of 450. Result 90", spoken("20% of 450"))
        assertEquals("= 5 km, Kilometers. Result 5 km", spoken("= 5 km"))
        assertEquals("10 km to mi, Kilometers. Result 6.213711922 mi, Miles", spoken("10 km to mi"))
        assertEquals("17 rounded to nearest 5. Result 15, Rounded", spoken("17 rounded to nearest 5"))
        assertEquals("speed of light. Result 299,792,458 m/s, Value", spoken("speed of light"))
        assertEquals("= Speed of light. Result 299,792,458 m/s, Value", spoken("= Speed of light"))
    }
    @Test fun functionsAndUnitsRetainTheirExpressionAndAnswer() {
        assertEquals("sqrt(81)+log(1000) = 12", snapshot("= sqrt(81)+log(1000)").calculation)
        assertEquals("1 m to in = 39.37007874 in", snapshot("1 m to in").calculation)
        assertEquals("100 c to f = 212 °F", snapshot("= 100 c to f").calculation)
    }
    @Test fun scalarChainingKeepsExplicitIntentAndAllowsTheNextOperation() {
        val chain = snapshot("12x3").chainQuery!!
        assertEquals("= 36", chain)
        assertEquals("36", Calculator.evaluateSearch(chain)?.result)
        assertEquals("144", Calculator.evaluateSearch(chain + "*4")?.result)
        assertNull(Calculator.evaluateSearch("36"))
    }
    @Test fun smallNonzeroAnswersSurviveCopyAndChaining() {
        for ((query, answer) in mapOf("1/1000000000000" to "1e-12", "-1/100000000000" to "-1e-11",
            "0.000000001 mm to m" to "1e-12 m", "1e-12 m to mm" to "1e-09 mm",
            "= 9.99999999999999E-11" to "1e-10", "= 1E-300" to "1e-300")) {
            val owner = snapshot(query)
            assertEquals(query, answer, owner.answer)
            assertEquals(query, "= $answer", owner.chainQuery)
            assertEquals(query, answer, Calculator.evaluateSearch(owner.chainQuery!!)?.result)
        }
        assertEquals("1", Calculator.evaluateSearch("= 1E-12 * 1E+12")?.result)
        assertEquals("0", Calculator.evaluateSearch("= -0e-400")?.result)
        assertNull(Calculator.evaluateSearch("1E-12"))
        for (bad in listOf("= 1e-999", "= 1e309", "= 1e-999 m", "1e309 m to mm")) {
            assertNull(bad, Calculator.evaluateSearch(bad))
        }
    }
    @Test fun unitConversionKeepsRepresentableResultsAtNumericLimits() {
        for ((query, expected) in mapOf("1e-322 mm to cm" to 1e-323, "-1e-322 mm to cm" to -1e-323,
            "1e308 km to mi" to (1e308 / 1.609344), "1e-322 f to f" to 1e-322,
            "1e-322 k to k" to 1e-322, "-459.67 f to k" to 0.0, "1e308 f to c" to (1e308 * (5.0 / 9.0)))) {
            val owner = snapshot(query)
            val (number, unit) = owner.answer.split(' ')
            assertEquals(query, query.substringAfterLast(' '), unit.removePrefix("°").lowercase())
            assertEquals(query, expected, number.toDouble(), Math.abs(expected) * 1e-9)
            owner.chainQuery?.let { assertEquals(query, owner.answer, Calculator.evaluateSearch(it)?.result) }
        }
        assertEquals("= " + snapshot("1e-322 mm to cm").answer, snapshot("1e-322 mm to cm").chainQuery)
        assertNull(Calculator.evaluateSearch("1e-323 mm to km"))
        assertNull(Calculator.evaluateSearch("1e308 km to mm"))
    }
    @Test fun quantitiesChainWithoutDiscardingTheirUnit() {
        for (query in listOf("1 m to in", "100 c to f", "1024 mib to gib", "1.5 h to min", "1 kg to lb")) {
            val owner = snapshot(query)
            assertEquals(query, "= " + owner.answer, owner.chainQuery)
            assertEquals(query, owner.answer, Calculator.evaluateSearch(owner.chainQuery!!)?.result)
            assertNull(Calculator.evaluateSearch(owner.answer))
        }
        // Chaining deliberately uses the rounded displayed answer, rather than
        // silently retrieving higher precision from the preceding expression.
        assertEquals("100 cm", Calculator.evaluateSearch(snapshot("1 m to in").chainQuery!! + " to cm")?.result)
        assertEquals("100 °C", Calculator.evaluateSearch(snapshot("100 c to f").chainQuery!! + " to c")?.result)
    }
    @Test fun explicitQuantityLiteralsAcceptOnlyKnownUnitsAndFiniteValues() {
        for (query in listOf("= 1 cm", "= 1\tcm", "= 1  cm", "= -3 c")) assertNotNull(query, Calculator.evaluateSearch(query))
        for (query in listOf("1 cm", "1\tcm", "= 1 unknown", "= 1 cm extra", "= 1 m + 2 kg")) {
            assertNull(query, Calculator.evaluateSearch(query))
        }
    }
    @Test fun theLargestAnswersChainAndTextDoesNot() {
        val owner = snapshot("10^308")
        assertEquals("1e+308", owner.answer)
        assertEquals("= 1e+308", owner.chainQuery)
        assertEquals("10^308 = 1e+308", owner.calculation)
        for (query in listOf("uppercase \"tiny\"", "is 7 prime")) assertNull(query, snapshot(query).chainQuery)
    }
    @Test fun groupedAnswersAreCopiedWithoutSeparators() {
        val owner = snapshot("1200*3")
        assertEquals("3,600", owner.selectionResult())
        assertEquals("3600", owner.answer)
        assertEquals("= 3600", owner.chainQuery)
    }
    @Test fun copyingUsesTheSelectedPayloadWithoutRoundingOrReevaluatingIt() {
        val original = selection("12x3")
        val owner = CalculatorActionSnapshot.capture(original.copy(command=original.command!!.copy(payload="36.0000000000")))!!
        assertEquals("36.0000000000", owner.answer)
        assertEquals("12 × 3 = 36.0000000000", owner.calculation)
        assertNull(owner.chainQuery)
    }
    @Test fun sharedResultIdsCannotAuthorizeChangedQueryValueSelectionCategoryOrRoute() {
        val original = selection("12x3")
        val owner = CalculatorActionSnapshot.capture(original)!!
        assertTrue(owner.isCurrent(original))
        for (changed in listOf(original.copy(query="6x6"), original.copy(category="Pinned"), original.copy(index=1),
            original.copy(revision=5), original.copy(focusEpoch=9), original.copy(route=null),
            original.copy(command=original.command!!.copy(payload="42")), original.copy(command=null))) {
            assertFalse(changed.toString(), owner.isCurrent(changed))
        }
    }
    @Test fun ordinaryCommandsAndWebResultsDoNotOfferCalculatorActions() {
        val original = selection("12x3")
        for (command in listOf(Command("web", "Search the web", "36"), Command("calculator", "Calculator", ""),
            original.command!!.copy(payload=""))) assertNull(CalculatorActionSnapshot.capture(original.copy(command=command)))
    }
    @Test fun acceleratorsConsumeHeldRepeatsAndReleaseAfterTheResultChanges() {
        for (key in listOf(KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER)) {
            val engine = ShortcutEngine()
            val down = ShortcutEngine.Input(true, key, ShortcutRules.CTRL)
            assertEquals(CalculatorAction.PUT_ANSWER.name, engine.handle(down, CalculatorAccelerators.bindings).target)
            repeat(12) { assertEquals(ShortcutEngine.Result(true), engine.handle(down.copy(repeat=it+1), emptyMap(), paused=true)) }
            assertEquals(ShortcutEngine.Result(true), engine.handle(down.copy(down=false, modifiers=0), emptyMap(), paused=true))
            assertFalse(engine.handle(down.copy(repeat=1), CalculatorAccelerators.bindings).consumed)
            assertEquals(CalculatorAction.COPY_CALCULATION.name,
                engine.handle(down.copy(modifiers=ShortcutRules.CTRL or ShortcutRules.SHIFT), CalculatorAccelerators.bindings).target)
        }
    }
    @Test fun modifiedEnterDefaultsDoNotReserveAnExistingConfigurableBinding() {
        assertNull(ShortcutRules.error(KeyChord(KeyEvent.KEYCODE_ENTER, ShortcutRules.CTRL or ShortcutRules.SHIFT)))
        val engine = ShortcutEngine()
        val chord = KeyChord(KeyEvent.KEYCODE_ENTER, ShortcutRules.CTRL or ShortcutRules.SHIFT)
        assertEquals("calculator", engine.handle(ShortcutEngine.Input(true, chord.keyCode, chord.modifiers), mapOf(chord to "calculator")).target)
    }
}
