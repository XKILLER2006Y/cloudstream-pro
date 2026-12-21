package com.lagradost.cloudstream3

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ScoreTest {

    @Test
    fun stringScoresRejectNegativeAndOutOfRangeValues() {
        assertNull(Score.from("-5", 10))
        assertNull(Score.from(" -0.1 ", 10))
        assertNull(Score.from("11", 10))
        assertNull(Score.from("NaN", 10))
        assertNull(Score.from("Infinity", 10))
        assertNull(Score.from("", 10))
        assertNull(Score.from("abc", 10))
        assertNull(Score.from(null as String?, 10))
    }

    @Test
    fun stringScoresTrimAndMatchTheNumericOverload() {
        assertEquals(Score.from(5.0, 10), Score.from(" 5 ", 10))
        assertNotNull(Score.from("0", 10))
        assertNotNull(Score.from("10", 10))
    }
}
