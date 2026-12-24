package dev.tinycast.android

import org.junit.Assert.*
import org.junit.Test

class KeyboardBackTest {
    private var visible = true
    private var accepted = true
    private var requests = 0
    private val back = KeyboardBack({ visible }) { requests++; accepted }

    @Test fun oneBackHidesTheKeyboardAndTheNextLeaves() {
        assertTrue(back.take()); visible = false; back.keyboardHidden()
        assertFalse(back.take())
        visible = true
        assertTrue("A keyboard that was opened again is hidden again", back.take())
    }
    @Test fun aKeyboardThatStaysCannotTrapBack() {
        assertTrue(back.take())
        repeat(3) { assertFalse(back.take()) }
        assertEquals(1, requests)
        // It closed and came back without a Back press in between.
        back.keyboardHidden()
        assertTrue(back.take())
    }
    @Test fun aRefusedRequestLeavesAtOnce() { accepted = false; assertFalse(back.take()); assertFalse(back.take()) }
    @Test fun withoutAKeyboardBackLeaves() { visible = false; assertFalse(back.take()); assertEquals(0, requests) }
}
