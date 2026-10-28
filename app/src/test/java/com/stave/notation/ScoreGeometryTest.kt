package com.stave.notation

import com.stave.notation.engrave.PageLayout
import com.stave.notation.engrave.StaffLayout
import com.stave.notation.model.Fraction
import com.stave.notation.model.IdSource
import com.stave.notation.model.ScoreInfo
import com.stave.notation.model.Scores
import com.stave.notation.model.Timeline
import com.stave.ui.notation.ScoreGeometry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScoreGeometryTest {
    @Test fun `the cursor and taps find their bar on every line of a page, not just the first`() {
        val score = Scores.singleStaff(IdSource.counter(), ScoreInfo("Lines"), measures = 24)
        val starts = Timeline.starts(score)
        val pages = PageLayout(StaffLayout()).layout(score)
        val second = pages.systems[1].layout
        val first = second.measures.first()
        val last = second.measures.last()
        assertTrue("the second line starts later in the score", first.index > 0)

        // A beat into the line's first bar: inside that bar, not parked at the end of the line.
        val x = ScoreGeometry.cursorX(second, starts, starts[first.index] + Fraction.of(1, 4))
        assertTrue("x=$x should be inside bar ${first.index} (${first.left}..${first.right})", x > first.left && x < first.right)
        // Moving on through the line moves the cursor on.
        val later = ScoreGeometry.cursorX(second, starts, starts[last.index] + Fraction.of(1, 2))
        assertTrue(later > x && later < last.right)

        // A tap in the line's first bar means that bar; past the line's end, the next bar.
        assertEquals(starts[first.index], ScoreGeometry.positionAt(second, starts, first.contentLeft + 1.0))
        assertEquals(starts[last.index + 1], ScoreGeometry.positionAt(second, starts, last.right + 5.0))
    }
}
