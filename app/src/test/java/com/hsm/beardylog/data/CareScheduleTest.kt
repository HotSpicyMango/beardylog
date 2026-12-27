package com.hsm.beardylog.data

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CareScheduleTest {
    private val monday = LocalDate.of(2026, 11, 9)

    private fun schedule(type: String = "충식", date: LocalDate = monday, repeatDay: Int? = null) =
        CareSchedule().apply {
            careType = type
            scheduledDate = date.toEpochDay()
            repeatDayOfWeek = repeatDay
        }

    @Test
    fun oneTimeScheduleMatchesOnlyItsOwnDate() {
        val oneTime = schedule()
        assertTrue(oneTime.isScheduledOn(monday))
        assertFalse(oneTime.isScheduledOn(monday.plusDays(1)))
    }

    @Test
    fun weeklyScheduleMatchesItsWeekdayOnAnyDate() {
        val weeklyMonday = schedule(repeatDay = 1)
        assertTrue(weeklyMonday.isScheduledOn(monday.plusWeeks(5)))
        assertFalse(weeklyMonday.isScheduledOn(monday.plusDays(1)))
    }

    @Test
    fun onlyDietTypesCountAsDiet() {
        CareSchedule.DIET_TYPES.forEach { assertTrue(schedule(type = it).isDiet()) }
        assertFalse(schedule(type = "병원").isDiet())
    }

    @Test
    fun mealTimeIsPrefixedToMemoAndSplitsBack() {
        listOf("귀뚜라미 5마리", "").forEach { memo ->
            val saved = CareSchedule.memoWithMealTime("아침", memo)
            assertEquals("아침", CareSchedule.mealTimeOf(saved))
            assertEquals(memo, CareSchedule.memoWithoutMealTime(saved))
        }
        assertEquals("아침 · 청경채", CareSchedule.memoWithMealTime("아침", "저녁 · 청경채"))
        assertEquals("청경채", CareSchedule.memoWithMealTime(null, "청경채"))
        assertEquals(null, CareSchedule.mealTimeOf("아침에 먹다 남김"))
    }
}
