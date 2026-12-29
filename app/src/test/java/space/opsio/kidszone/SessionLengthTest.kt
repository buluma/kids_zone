package space.opsio.kidszone

import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Test

class SessionLengthTest {
    private val minute = 60_000L
    private val hour = 60 * minute
    private fun at(hour: Int, minute: Int = 0, second: Int = 0) =
        ZonedDateTime.of(2026, 12, 28, hour, minute, second, 0, ZoneId.of("Africa/Nairobi"))

    @Test fun sessionPickersDefaultToThirtyMinutesAndStopAtThreeHours() {
        assertEquals(sessionDurations.values.first(), SessionChoice())
        assertEquals(listOf("30 min", "1 hr", "2 hr", "3 hr"), sessionDurations.keys.toList())
        assertEquals(listOf(30 * minute, hour, 2 * hour, 3 * hour),
            sessionDurations.values.map { it.length(at(10)) })
        assertEquals(3 * hour, sessionDurations.getValue("3 hr").length(at(10)))
    }

    @Test fun typedMinutesHaveLimits() {
        assertEquals(minute, sessionMinutes("1"))
        assertEquals(95 * minute, sessionMinutes("95"))
        assertEquals(12 * hour, sessionMinutes("720"))
        for (text in listOf("", "0", "721", "9999999999999999999999")) assertNull(text, sessionMinutes(text))
    }

    @Test fun anEndTimeRunsToThatMoment() {
        assertEquals(hour, sessionUntil(LocalTime.of(17, 0), at(16)))
        assertEquals(30_000L, sessionUntil(LocalTime.of(17, 0), at(16, 59, 30)))
    }

    @Test fun anEndTimeIsNeverShownAMinuteEarly() {
        val now = at(16, 10, 20).plusNanos(500)
        val length = sessionUntil(LocalTime.of(17, 0), now)!!
        assertEquals(17, now.plusNanos(length * 1_000_000).hour)
        assertEquals("50 min", sessionDuration(length))
        assertEquals("1 h 35 min", sessionDuration(95 * minute))
    }

    @Test fun anEndTimeThatPassedMeansTomorrow() {
        assertEquals(3 * hour, sessionUntil(LocalTime.of(1, 0), at(22)))
        assertEquals(12 * hour, sessionUntil(LocalTime.of(10, 0), at(22)))
    }

    @Test fun anEndTimeMoreThanTwelveHoursAwayIsRefused() {
        assertNull(sessionUntil(LocalTime.of(10, 1), at(22)))
        assertNull(sessionUntil(LocalTime.of(16, 0), at(16)))
        assertNull(sessionUntil(LocalTime.of(15, 59), at(16)))
    }

    @Test fun anEndTimeCountsRealTimeAcrossADaylightSavingChange() {
        val night = ZonedDateTime.of(2026, 3, 8, 0, 0, 0, 0, ZoneId.of("America/New_York"))
        assertEquals(5 * hour, sessionUntil(LocalTime.of(6, 0), night))
    }

    @Test fun longCountdownsShowHours() {
        assertEquals("0:09", countdown(9))
        assertEquals("59:59", countdown(3_599))
        assertEquals("1:00:00", countdown(3_600))
        assertEquals("12:00:00", countdown(43_200))
        assertEquals("1:05:07", countdown(3_907))
    }
}
