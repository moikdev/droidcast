package dev.tinycast.android

import androidx.camera.core.CameraSelector.LENS_FACING_BACK
import androidx.camera.core.CameraSelector.LENS_FACING_EXTERNAL
import androidx.camera.core.CameraSelector.LENS_FACING_FRONT
import androidx.camera.core.CameraSelector.LENS_FACING_UNKNOWN
import androidx.camera.core.CameraState
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class CameraRulesTest {
    @get:Rule val english = EnglishText()
    @Test fun saysTheReasonTheUserCanActOnFirst() {
        fun before(granted: Boolean = true, blocked: Boolean = false, off: Boolean = false, cameras: Int = 2) =
            CameraRules.beforeOpening(granted, blocked, off, cameras)
        assertNull(before())
        // A stale "blocked" answer must not outlive access granted in Android settings.
        assertNull(before(blocked = true))
        assertEquals(CameraIssue.DENIED, before(granted = false))
        assertEquals(CameraIssue.BLOCKED, before(granted = false, blocked = true))
        // Asking for access is pointless when no camera could be opened with it.
        assertEquals(CameraIssue.NO_CAMERA, before(granted = false, cameras = 0))
        assertEquals(CameraIssue.DISABLED, before(granted = false, off = true, cameras = 0))
        assertEquals(CameraIssue.DISABLED, before(off = true))
    }

    @Test fun closingTheQuestionIsNotARefusalForGood() {
        fun stopped(granted: Boolean = false, rationale: Boolean = false, refusedBefore: Boolean = false, unanswered: Boolean = false) =
            CameraRules.stoppedAsking(granted, rationale, refusedBefore, unanswered)
        assertFalse("closed without a choice", stopped())
        assertFalse("refused once", stopped(rationale = true))
        assertTrue("refused twice", stopped(refusedBefore = true))
        // Refused in Android settings, where Droidcast never saw it: the second silent answer settles it.
        assertTrue(stopped(unanswered = true))
        assertFalse(stopped(granted = true, refusedBefore = true, unanswered = true))
    }

    @Test fun everyCameraErrorHasItsOwnExplanation() {
        val opening = CameraState.Type.OPENING
        assertEquals(CameraIssue.IN_USE, CameraRules.whileOpen(opening, CameraState.ERROR_CAMERA_IN_USE))
        assertEquals(CameraIssue.IN_USE, CameraRules.whileOpen(opening, CameraState.ERROR_MAX_CAMERAS_IN_USE))
        assertEquals(CameraIssue.IN_USE, CameraRules.whileOpen(CameraState.Type.PENDING_OPEN, null))
        assertEquals(CameraIssue.DISABLED, CameraRules.whileOpen(CameraState.Type.CLOSING, CameraState.ERROR_CAMERA_DISABLED))
        assertEquals(CameraIssue.DO_NOT_DISTURB, CameraRules.whileOpen(CameraState.Type.CLOSED, CameraState.ERROR_DO_NOT_DISTURB_MODE_ENABLED))
        for (error in listOf(CameraState.ERROR_CAMERA_FATAL_ERROR, CameraState.ERROR_STREAM_CONFIG, 8, 99))
            assertEquals(CameraIssue.FAILED, CameraRules.whileOpen(CameraState.Type.CLOSED, error))
        // CameraX retries this one by itself, so it is a failure only once it has given up.
        assertNull(CameraRules.whileOpen(opening, CameraState.ERROR_OTHER_RECOVERABLE_ERROR))
        assertEquals(CameraIssue.FAILED, CameraRules.whileOpen(CameraState.Type.CLOSED, CameraState.ERROR_OTHER_RECOVERABLE_ERROR))
        assertNull(CameraRules.whileOpen(CameraState.Type.OPEN, null))
    }

    @Test fun switchingCyclesThroughEachDirectionOnce() {
        val lenses = CameraRules.lenses(listOf(LENS_FACING_BACK, LENS_FACING_BACK, LENS_FACING_UNKNOWN, LENS_FACING_FRONT, LENS_FACING_BACK))
        assertEquals(listOf(LENS_FACING_FRONT, LENS_FACING_BACK), lenses)
        assertEquals(LENS_FACING_BACK, CameraRules.next(lenses, LENS_FACING_FRONT))
        assertEquals(LENS_FACING_FRONT, CameraRules.next(lenses, LENS_FACING_BACK))
        assertEquals(LENS_FACING_FRONT, CameraRules.next(lenses, LENS_FACING_EXTERNAL))
        assertNull(CameraRules.next(emptyList(), LENS_FACING_FRONT))
        assertEquals(emptyList<Int>(), CameraRules.lenses(emptyList()))
    }

    @Test fun onlyTheFrontCameraIsEverMirrored() {
        assertTrue(CameraRules.mirrors(LENS_FACING_FRONT, true))
        assertFalse(CameraRules.mirrors(LENS_FACING_FRONT, false))
        assertFalse(CameraRules.mirrors(LENS_FACING_BACK, true))
        assertFalse(CameraRules.mirrors(LENS_FACING_EXTERNAL, true))
        assertFalse(CameraRules.mirrors(null, true))
    }
}
