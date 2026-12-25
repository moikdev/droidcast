package dev.tinycast.android

import org.junit.Assert.*
import org.junit.Test

class PaletteScrollHistoryTest {
    @Test fun detachedLayoutDoesNotScrollOrForgetTheLastMeasuredViewport() {
        val history=PaletteScrollHistory()
        assertFalse(history.viewportMeasured(500,false))
        assertFalse("Leaving composition is not a shrink",history.viewportMeasured(0,false))
        assertFalse("Re-entry at the same size preserves manual scrolling",history.viewportMeasured(500,false))
        assertFalse(history.viewportMeasured(0,false))
        assertTrue("A real smaller viewport still recovers hidden selection",history.viewportMeasured(300,false))
        assertFalse(history.viewportMeasured(200,true))
    }
    @Test fun aShorterViewportKeepsThePlaceSomeoneScrolledTo() {
        val history = PaletteScrollHistory()
        history.update("", "", listOf("a", "b"), 0, true)
        assertFalse(history.viewportMeasured(500, true))
        assertFalse(history.viewportMeasured(500, false, scrolling = true))
        assertFalse("The keyboard must not undo a scroll", history.viewportMeasured(300, false))
        assertFalse(history.viewportMeasured(500, true)) // Back in view: followed again.
        assertTrue(history.viewportMeasured(300, false))
        history.viewportMeasured(500, false, scrolling = true)
        history.update("", "", listOf("a", "b"), 1, false)
        assertTrue("Moving the selection follows it again", history.viewportMeasured(300, false))
    }
}
