package dev.tinycast.android

import androidx.compose.runtime.withFrameMillis

/** Non-snapshot bookkeeping: reading scroll layout must not cause a recompose loop. */
internal class PaletteScrollHistory {
    private var query: String? = null
    private var category: String? = null
    private var ids = emptyList<String>()
    private var selected = -1
    private var viewportHeight = -1
    private var scrolledAway = false
    private var covered = false

    // Layout observations arrive after measurement, independently of selection
    // and query recomposition. Ordinary scrolling must not force a selection back.
    // A caller that reports [scrolling] also keeps the place someone scrolled to when the keyboard opens.
    fun viewportMeasured(height: Int, fullyVisible: Boolean, scrolling: Boolean = false): Boolean {
        // A detached/re-entering lazy layout reports zero before its first real
        // measure. That is not an IME shrink and must not replace its anchor.
        if (height <= 0) return false
        val shrank = viewportHeight > 0 && height < viewportHeight
        viewportHeight = height
        if (fullyVisible) scrolledAway = false else if (scrolling) scrolledAway = true
        // Stays set until the row is back, because a keyboard can settle at a size between the two it reports first.
        covered = !fullyVisible && !scrolledAway && (covered || shrank)
        return covered
    }

    fun update(query: String, category: String, ids: List<String>, selected: Int, fullyVisible: Boolean): Boolean {
        val dataChanged = this.query != query || this.category != category || this.ids != ids
        val moved = this.selected != selected
        this.query = query; this.category = category; this.ids = ids; this.selected = selected
        if (dataChanged || moved) { scrolledAway = false; covered = false }
        return dataChanged || (moved && !fullyVisible)
    }
}

/** An opening keyboard can report twice its height for a moment. Callers wait this out, so the list doesn't jump for nothing. */
internal suspend fun awaitSettledViewport() {
    val start = withFrameMillis { it }
    while (withFrameMillis { it } - start < 150) Unit
}
