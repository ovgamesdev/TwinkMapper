package app.twinkmapper.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Сдвиг номеров точек (LedMapper.shiftNumbers): положение на фото не меняется, вышедшие за ленту удаляются. */
class ShiftNumbersTest {

    private val anchors = listOf(
        Anchor(0, 0.1f, 0.1f, Anchor.DETECTED),
        Anchor(5, 0.5f, 0.2f, Anchor.MANUAL),
        Anchor(9, 0.9f, 0.9f, Anchor.DOUBTFUL),
    )

    @Test fun shiftDownDropsFirstPoint() {
        val r = LedMapper.shiftNumbers(anchors, -1, 10)
        assertEquals(listOf(4, 8), r.map { it.led })
        assertEquals(1, LedMapper.shiftLost(anchors, -1, 10))
        assertEquals(Anchor(4, 0.5f, 0.2f, Anchor.MANUAL), r[0])
        assertEquals(Anchor(8, 0.9f, 0.9f, Anchor.DOUBTFUL), r[1])
    }

    @Test fun shiftUpDropsPointsPastTheEnd() {
        val r = LedMapper.shiftNumbers(anchors, 2, 10)
        assertEquals(listOf(2, 7), r.map { it.led })
        assertEquals(1, LedMapper.shiftLost(anchors, 2, 10))
        assertEquals(0.5f, r[1].x, 0f)
    }

    @Test fun zeroShiftKeepsEverything() {
        assertEquals(anchors, LedMapper.shiftNumbers(anchors, 0, 10))
        assertEquals(0, LedMapper.shiftLost(anchors, 0, 10))
    }

    @Test fun resultIsSortedAndNothingIsLostInsideTheStrip() {
        val shuffled = listOf(Anchor(7, 0f, 0f), Anchor(3, 1f, 1f), Anchor(5, 0.5f, 0.5f))
        val r = LedMapper.shiftNumbers(shuffled, 1, 20)
        assertEquals(listOf(4, 6, 8), r.map { it.led })
        assertEquals(0, LedMapper.shiftLost(shuffled, 1, 20))
    }

    @Test fun staleOutOfRangePointsAreNotCountedAsLost() {
        val a = listOf(Anchor(2, 0f, 0f), Anchor(50, 1f, 1f))
        assertEquals(0, LedMapper.shiftLost(a, 1, 10))
        assertEquals(listOf(3), LedMapper.shiftNumbers(a, 1, 10).map { it.led })
    }

    @Test fun shiftCanRemoveEverything() {
        assertTrue(LedMapper.shiftNumbers(anchors, 100, 10).isEmpty())
        assertEquals(3, LedMapper.shiftLost(anchors, 100, 10))
    }

    @Test fun signedText() {
        assertEquals("+3", LedMapper.signed(3))
        assertEquals("−1", LedMapper.signed(-1))
        assertEquals("0", LedMapper.signed(0))
    }
}
