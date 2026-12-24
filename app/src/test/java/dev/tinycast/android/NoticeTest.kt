package dev.tinycast.android

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

class NoticeTest {
    /** The app carries its own copy, where bundled licenses are named without their folder in the source. */
    @Test fun theBundledNoticeSaysWhatTheSourceNoticeDoes() {
        fun lines(path: String) = File(path).readText().replace(Regex("bundled (?:in|as) `app/src/main/assets/"), "bundled as `").trim().lines()
        assertEquals(lines("../NOTICE.md"), lines("src/main/assets/NOTICE.md"))
    }
}
