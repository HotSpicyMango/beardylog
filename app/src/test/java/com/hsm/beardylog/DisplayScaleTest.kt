package com.hsm.beardylog

import org.junit.Assert.assertEquals
import org.junit.Test

class DisplayScaleTest {
    @Test
    fun followsSystemUpToOnePointTwo() {
        assertEquals(420, cappedDensityDpi(420, 420)) // 기본
        assertEquals(399, cappedDensityDpi(399, 420)) // 0.95배 축소는 그대로
        assertEquals(460, cappedDensityDpi(460, 420)) // 1.1배 확대는 그대로
        assertEquals(504, cappedDensityDpi(504, 420)) // 정확히 1.2배
    }

    @Test
    fun capsAboveOnePointTwo() {
        assertEquals(504, cappedDensityDpi(546, 420)) // 1.3배
        assertEquals(504, cappedDensityDpi(700, 420))
    }

    @Test
    fun capsBelowZeroPointNine() {
        assertEquals(378, cappedDensityDpi(378, 420)) // 정확히 0.9배
        assertEquals(378, cappedDensityDpi(357, 420)) // 0.85배는 0.9배로
        assertEquals(378, cappedDensityDpi(200, 420))
    }

    @Test
    fun unknownStableDensityKeepsCurrent() {
        assertEquals(500, cappedDensityDpi(500, 0))
    }
}
