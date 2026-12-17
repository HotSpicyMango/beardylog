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

    @Test
    fun defaultDpiFollowsResolution() {
        // S23 Ultra: 최대 QHD 1440px 기준 640, 출고 FHD+ 기준 480
        assertEquals(320, defaultDensityDpiAt(480, 640, 1440, 720)) // HD+
        assertEquals(480, defaultDensityDpiAt(480, 640, 1440, 1080)) // FHD+
        assertEquals(640, defaultDensityDpiAt(480, 640, 1440, 1440)) // QHD+
        // HD+에서 화면 크기를 0.875배로 줄인 설정(280)은 하한 0.9배(288)로 맞춘다. 예전에는 FHD+ 기준 480과 비교해 432로 키웠다
        assertEquals(288, cappedDensityDpi(280, defaultDensityDpiAt(480, 640, 1440, 720)))
    }

    @Test
    fun defaultDpiWithoutInitProperty() {
        assertEquals(420, defaultDensityDpiAt(420, 0, 1080, 1080)) // 해상도 그대로면 출고 값
        assertEquals(0, defaultDensityDpiAt(420, 0, 1440, 1080)) // 해상도가 바뀌었는데 기준을 모르면 상한 없음
        assertEquals(300, cappedDensityDpi(300, defaultDensityDpiAt(420, 0, 1440, 1080)))
    }
}
