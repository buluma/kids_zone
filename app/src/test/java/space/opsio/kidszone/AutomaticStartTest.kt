package space.opsio.kidszone

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class AutomaticStartTest {
    private val weekdays = DayOfWeek.entries.toSet() - DayOfWeek.SATURDAY - DayOfWeek.SUNDAY
    private val afternoon = AutoStart("ada", weekdays, LocalTime.of(15, 0), LocalTime.of(18, 0))
    private val night = AutoStart("ada", setOf(DayOfWeek.MONDAY), LocalTime.of(22, 0), LocalTime.of(2, 0))
    private val monday = LocalDate.of(2026, 12, 28)
    private fun at(day: LocalDate, hour: Int, minute: Int = 0, second: Int = 0) =
        ZonedDateTime.of(day, LocalTime.of(hour, minute, second), ZoneId.of("Africa/Nairobi"))
    private fun with(vararg starts: AutoStart) = Settings(starts = starts.toList())

    @Test fun aStartRunsFromItsFirstMomentToItsLast() {
        val settings = with(afternoon)
        assertNull(settings.automatic(at(monday, 14, 59, 59)))
        assertEquals("ada", settings.automatic(at(monday, 15))?.start?.child)
        assertEquals(at(monday, 18), settings.automatic(at(monday, 17, 59))?.span?.until)
        assertNull(settings.automatic(at(monday, 18)))
    }

    @Test fun aStartWithUnderAMinuteLeftIsNotWorthStarting() {
        assertNotNull(with(afternoon).automatic(at(monday, 17, 59)))
        assertNull(with(afternoon).automatic(at(monday, 17, 59, 1)))
    }

    @Test fun otherDaysStayClosed() {
        val saturday = monday.plusDays(5)
        assertNull(with(afternoon).automatic(at(saturday, 16)))
        assertEquals(at(monday.plusDays(7), 15), with(afternoon).nextAutomatic(at(saturday, 16))?.span?.from)
    }

    @Test fun aNightBelongsToTheDayItStarts() {
        val tuesday = monday.plusDays(1)
        val running = with(night).automatic(at(tuesday, 1))
        assertEquals(monday, running?.span?.day)
        assertEquals(at(tuesday, 2), running?.span?.until)
        assertNull(with(night).automatic(at(tuesday, 23)))
        // Skipping Tuesday must not cut off Monday's night.
        assertNotNull(with(night).copy(skipped = tuesday).automatic(at(tuesday, 1)))
    }

    @Test fun skippingADayLeavesTheNextOne() {
        val settings = with(afternoon).copy(skipped = monday)
        assertNull(settings.automatic(at(monday, 16)))
        assertEquals(at(monday.plusDays(1), 15), settings.nextAutomatic(at(monday, 10))?.span?.from)
        assertNotNull(settings.automatic(at(monday.plusDays(1), 16)))
    }

    @Test fun aParentExitEndsOnlyTheTimeThatIsRunning() {
        val evening = afternoon.copy(child = "zuri", start = LocalTime.of(19, 0), end = LocalTime.of(20, 0))
        val settings = with(afternoon, evening).endAutomatic(at(monday, 16))
        assertNull(settings.automatic(at(monday, 16, 30)))
        assertEquals("zuri", settings.automatic(at(monday, 19, 30))?.start?.child)
        assertEquals("ada", settings.automatic(at(monday.plusDays(1), 16))?.start?.child)
    }

    @Test fun aParentExitBeforeTheStartChangesNothing() {
        val settings = with(afternoon).endAutomatic(at(monday, 14))
        assertEquals(with(afternoon), settings)
    }

    @Test fun aParentCanContinueTheTimeTheyEnded() {
        val ended = with(afternoon).endAutomatic(at(monday, 16))
        assertEquals("ada", ended.continueAutomatic().automatic(at(monday, 16, 5))?.start?.child)
        assertNull(ended.copy(skipped = monday).continueAutomatic().automatic(at(monday, 16, 5)))
    }

    @Test fun theEarlierStartWinsAndTheOtherFollows() {
        val late = afternoon.copy(child = "zuri", start = LocalTime.of(17, 0), end = LocalTime.of(19, 0))
        val settings = with(late, afternoon)
        assertEquals("ada", settings.automatic(at(monday, 17, 30))?.start?.child)
        assertEquals("zuri", settings.automatic(at(monday, 18))?.start?.child)
        assertEquals("ada", settings.nextAutomatic(at(monday, 10))?.start?.child)
    }

    @Test fun aClockThatWasChangedStartsNothing() {
        val settings = with(afternoon)
        val now = Reading(at(monday, 16).toInstant().toEpochMilli(), "Africa/Nairobi", 90_000_000, 5, false)
        fun log(day: LocalDate, held: Boolean = false) = UsageLog(Day(day.toString(), "Africa/Nairobi"), now, held)
        assertNotNull(settings.dueStart(at(monday, 16), log(monday), now))
        assertNull(settings.dueStart(at(monday, 16), log(monday, held = true), now))
        // The day was already Tuesday, so the clock went back.
        assertNull(settings.dueStart(at(monday, 16), log(monday.plusDays(1)), now))
        // Moved by hand from 10:00 to 16:00.
        val before = now.earlier(3_600_000).copy(wall = at(monday, 9).toInstant().toEpochMilli())
        assertNull(settings.dueStart(at(monday, 16), log(monday).copy(clock = before), now))
        assertNotNull(settings.dueStart(at(monday, 16), log(monday).copy(clock = before), now.copy(automatic = true)))
    }

    @Test fun startsNeedAChildADayAndALengthUpToTwelveHours() {
        val children = setOf("ada")
        assertTrue(afternoon.complete(children))
        assertTrue(night.complete(children))
        assertFalse(afternoon.copy(child = "gone").complete(children))
        assertFalse(afternoon.copy(days = emptySet()).complete(children))
        assertTrue(afternoon.copy(start = LocalTime.of(6, 0)).complete(children))
        assertFalse(afternoon.copy(start = LocalTime.of(5, 59)).complete(children))
        assertFalse(afternoon.copy(end = afternoon.start).complete(children))
    }

    @Test fun settingsSavedBeforeThisStillOpen() {
        assertEquals(Settings(pin = "hash"), Json.decodeFromString<Settings>("""{"pin":"hash"}"""))
        val settings = with(afternoon.copy(done = monday)).copy(skipped = monday)
        assertEquals(settings, Json.decodeFromString<Settings>(Json.encodeToString(settings)))
    }

    @Test fun historyTellsAutomaticSessionsApart() {
        assertEquals("Session started automatically • 180 min", SessionStarted(180, true, true).describe({ it }, { it }))
        // A server that does not know the new field still gets what it expects from other sessions.
        assertEquals("""{"minutes":15,"managed":true}""", Json.encodeToString(SessionStarted(15, true)))
    }
}
