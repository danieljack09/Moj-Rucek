package com.mojrucek.app.domain.usecase

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime

class LunchDayTest {
    private val sunday = LocalDate.of(2026, 12, 6)
    private fun at(h: Int, m: Int = 0, day: LocalDate = sunday) = LocalDateTime.of(day.year, day.month, day.dayOfMonth, h, m)

    @Test fun beforeSevenInTheEvening_itIsToday() {
        assertEquals(sunday, WeekCalculator.lunchDay(at(0)))
        assertEquals(sunday, WeekCalculator.lunchDay(at(18, 59)))
    }

    @Test fun fromSevenOn_itIsTomorrow() {
        val tomorrow = sunday.plusDays(1)
        assertEquals(tomorrow, WeekCalculator.lunchDay(at(19, 0)))
        assertEquals(tomorrow, WeekCalculator.lunchDay(at(22, 25)))
        assertEquals(tomorrow, WeekCalculator.lunchDay(at(23, 59)))
    }

    @Test fun onSundayEvening_tomorrowIsNextWeeksMonday() {
        assertEquals(DayOfWeek.SUNDAY, sunday.dayOfWeek)
        val day = WeekCalculator.lunchDay(at(20, 0))
        assertEquals(DayOfWeek.MONDAY, day.dayOfWeek)
        assertEquals(WeekCalculator.nextWeekMonday(sunday), WeekCalculator.mondayOf(day))
    }
}
