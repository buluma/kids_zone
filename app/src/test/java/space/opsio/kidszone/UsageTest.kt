package space.opsio.kidszone

import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class UsageTest {
    private val own = "kidszone"
    private val approved = setOf("paint", "maths")
    private val second = 1_000L
    private val minute = 60 * second
    private val hour = 60 * minute

    /** A device clock where [wall] and [elapsed] can be moved separately. */
    private fun reading(day: Int, hour: Int, minute: Int = 0, elapsed: Long = 0, zone: String = "Africa/Nairobi",
        boot: Int = 5, automatic: Boolean = false) = Reading(
        LocalDateTime.of(2026, 12, day, hour, minute).atZone(ZoneId.of(zone)).toInstant().toEpochMilli(), zone, elapsed, boot, automatic)

    private val start = reading(28, 16)
    private fun Reading.after(time: Long) = copy(wall = wall + time, elapsed = elapsed + time)
    private fun opened(time: Long, activity: String) = ScreenEvent(start.wall + time, ScreenEvent.Type.OPENED, activity)
    private fun closed(time: Long, activity: String) = ScreenEvent(start.wall + time, ScreenEvent.Type.CLOSED, activity)
    private fun screen(time: Long, on: Boolean) =
        ScreenEvent(start.wall + time, if (on) ScreenEvent.Type.SCREEN_ON else ScreenEvent.Type.SCREEN_OFF, "")

    private fun begin(child: String = "ada", at: Reading = start) = UsageLog().begin(child, deadline = hour, at)
    private fun UsageLog.follow(events: List<ScreenEvent>?, until: Reading) = follow(events, until, setOf(own), approved)
    private fun UsageLog.today(child: String = "ada") = used(child)

    // Measuring

    @Test fun countsEachAppWhileItIsOnScreen() {
        val events = listOf(opened(10 * second, "paint/Main"), closed(40 * second, "paint/Main"), opened(40 * second, "$own/Main"),
            closed(50 * second, "$own/Main"), opened(50 * second, "maths/Main"))
        val used = begin().follow(events, start.after(minute)).today()
        assertEquals(mapOf("paint" to 30 * second, "maths" to 10 * second), used.apps)
        assertEquals(40 * second, used.device)
        assertEquals(0L, used.untracked)
    }

    @Test fun lateCloseOfThePreviousAppIsIgnored() {
        val events = listOf(opened(0, "paint/Main"), opened(20 * second, "maths/Main"), closed(21 * second, "paint/Main"))
        val used = begin().follow(events, start.after(minute)).today()
        assertEquals(mapOf("paint" to 20 * second, "maths" to 40 * second), used.apps)
    }

    @Test fun screenOffTimeIsNotCounted() {
        val events = listOf(opened(0, "paint/Main"), screen(10 * second, false), screen(40 * second, true))
        assertEquals(30 * second, begin().follow(events, start.after(minute)).today().apps["paint"])
    }

    @Test fun unapprovedAppsCountOnlyTowardsTheDevice() {
        val used = begin().follow(listOf(opened(0, "browser/Main")), start.after(minute)).today()
        assertEquals(emptyMap<String, Long>(), used.apps)
        assertEquals(minute, used.device)
    }

    @Test fun checkpointsDoNotLoseOrRepeatTime() {
        val events = listOf(opened(5 * second, "paint/Main"), closed(47 * second, "paint/Main"), opened(47 * second, "maths/Main"))
        val once = begin().follow(events, start.after(minute))
        val steps = (1L..12L).fold(begin()) { log, step -> log.follow(events, start.after(step * 5 * second)) }
        assertEquals(once.today(), steps.today())
        assertEquals(once, once.follow(events, start.after(minute)))
        assertEquals(once, once.follow(events, start.after(30 * second)))
    }

    @Test fun restartContinuesFromTheSavedCheckpoint() {
        val saved = begin().follow(listOf(opened(0, "paint/Main")), start.after(10 * second))
        val loaded = Json.decodeFromString<UsageLog>(Json.encodeToString(saved)).begin("ada", hour, start.after(40 * second))
        val events = listOf(closed(30 * second, "paint/Main"), opened(30 * second, "$own/Main"))
        assertEquals(30 * second, loaded.follow(events, start.after(minute)).today().apps["paint"])
    }

    @Test fun switchingChildrenKeepsTheirTimeApart() {
        val ada = begin().follow(listOf(opened(0, "paint/Main")), start.after(10 * second))
        val zuri = ada.begin("zuri", hour, start.after(20 * second))
            .follow(listOf(opened(20 * second, "maths/Main")), start.after(40 * second))
        val back = zuri.begin("ada", hour, start.after(50 * second)).follow(emptyList(), start.after(minute))
        assertEquals(mapOf("paint" to 10 * second), back.today("ada").apps)
        assertEquals(mapOf("maths" to 20 * second), back.today("zuri").apps)
    }

    @Test fun missingEvidenceIsRecordedAsAGap() {
        val log = begin().follow(listOf(opened(0, "paint/Main")), start.after(10 * second)).follow(null, start.after(40 * second))
        assertEquals(10 * second, log.today().apps["paint"])
        assertEquals(30 * second, log.today().untracked)
    }

    @Test fun clockChangeCountsRealTimeForTheOpenApp() {
        val log = begin().follow(listOf(opened(0, "paint/Main")), start.after(10 * second))
        val jumped = start.after(20 * second).let { it.copy(wall = it.wall + 5 * hour) }
        assertEquals(20 * second, log.follow(emptyList(), jumped).today().apps["paint"])
    }

    @Test fun afterAClockChangeTheScreenIsUnknownUntilSomethingOpens() {
        val log = begin().follow(listOf(opened(0, "paint/Main")), start.after(10 * second))
        val jumped = start.after(20 * second).let { it.copy(wall = it.wall + 5 * hour) }
        val unsure = log.follow(emptyList(), jumped)
        assertFalse(unsure.mark!!.screen.known)
        val maths = ScreenEvent(jumped.wall + 10 * second, ScreenEvent.Type.OPENED, "maths/Main")
        val sure = unsure.follow(listOf(maths), jumped.after(30 * second))
        assertTrue(sure.mark!!.screen.known)
        assertEquals(mapOf("paint" to 20 * second, "maths" to 20 * second), sure.today().apps)
        assertEquals(10 * second, sure.today().untracked)
    }

    @Test fun unknownScreenTimeIsAGapNotFreeTime() {
        val log = UsageLog().begin("ada", hour, start, Screen(known = false)).follow(emptyList(), start.after(minute))
        assertEquals(Used(untracked = minute), log.today())
        assertFalse(log.mark!!.screen.known)
        assertFalse(Screen(known = false).after(screen(0, true)).known)
    }

    @Test fun kidsZoneOnScreenSettlesAnUnknownScreen() {
        val unsure = UsageLog().begin("ada", hour, start, Screen(known = false))
        val home = unsure.atHome()
        assertEquals(Screen(), home.mark!!.screen)
        assertEquals(Used(), home.follow(emptyList(), start.after(minute)).today())
        val painting = begin().follow(listOf(opened(0, "paint/Main")), start.after(second))
        assertEquals(painting, painting.atHome())
    }

    @Test fun removingAChildRemovesTheirTime() {
        val log = begin().follow(listOf(opened(0, "paint/Main")), start.after(minute)).forget("ada")
        assertEquals(Used(), log.today())
        assertNull(log.mark)
    }

    // Finished uses of an app, for the history

    private fun UsageLog.uses() = finished.map { it.pkg to it.time }

    @Test fun eachUseOfAnAppIsKeptOnce() {
        val events = listOf(opened(10 * second, "paint/Main"), closed(40 * second, "paint/Main"), opened(40 * second, "$own/Main"),
            opened(50 * second, "browser/Main"))
        val once = begin().follow(events, start.after(minute)).close()
        assertEquals(listOf("paint" to 30 * second, "browser" to 10 * second), once.uses())
        assertEquals(listOf(true, false), once.finished.map { it.approved })
        assertEquals(start.after(10 * second), once.finished.first().start)
        val steps = (1L..12L).fold(begin()) { log, step -> log.follow(events, start.after(step * 5 * second)) }.close()
        assertEquals(once.finished, steps.finished)
        assertEquals(steps, steps.close())
    }

    @Test fun usesAddUpToTheDailyTotal() {
        val events = listOf(opened(0, "paint/Main"), screen(10 * second, false), screen(40 * second, true),
            opened(45 * second, "maths/Main"), opened(50 * second, "paint/Main"))
        val log = begin().follow(events, start.after(minute)).close()
        assertEquals(listOf("paint" to 10 * second, "paint" to 5 * second, "maths" to 5 * second, "paint" to 10 * second), log.uses())
        assertEquals(log.today().apps, log.finished.groupBy { it.pkg }.mapValues { (_, uses) -> uses.sumOf { it.time } })
    }

    @Test fun movingBetweenScreensOfAnAppIsOneUse() {
        val events = listOf(opened(0, "paint/Main"), closed(10 * second, "paint/Main"), opened(10 * second + 200, "paint/Canvas"))
        assertEquals(listOf("paint" to minute - 200), begin().follow(events, start.after(minute)).close().uses())
    }

    @Test fun aRestartContinuesTheSameUse() {
        val saved = begin().follow(listOf(opened(0, "paint/Main")), start.after(10 * second))
        assertEquals(emptyList<Stretch>(), saved.finished)
        val loaded = Json.decodeFromString<UsageLog>(Json.encodeToString(saved)).begin("ada", hour, start.after(40 * second))
        assertEquals(listOf("paint" to minute), loaded.follow(emptyList(), start.after(minute)).close().uses())
    }

    @Test fun anotherSessionEndsTheOpenUse() {
        val log = begin().follow(listOf(opened(0, "paint/Main")), start.after(10 * second)).begin("zuri", hour, start.after(20 * second))
        assertEquals(listOf("ada" to "paint"), log.finished.map { it.child to it.pkg })
    }

    @Test fun aUsePastMidnightIsSplitLikeTheTotals() {
        val late = reading(28, 23, 59)
        fun step(log: UsageLog, time: Long) = log.follow(emptyList(), late.after(time))
        val open = UsageLog().begin("ada", hour, late, Screen(front = "paint/Main"))
        val log = step(step(step(open, 30 * second), minute), 90 * second).close()
        assertEquals(listOf("2026-12-28" to minute, "2026-12-29" to 30 * second), log.finished.map { it.day to it.time })
        log.finished.forEach { assertEquals(it.time, log.children["ada"]!![it.day]!!.apps["paint"]) }
    }

    @Test fun lostEvidenceEndsAUse() {
        val open = begin().follow(listOf(opened(0, "paint/Main")), start.after(10 * second))
        assertEquals(listOf("paint" to 10 * second), open.follow(null, start.after(40 * second)).uses())
        val jumped = start.after(20 * second).let { it.copy(wall = it.wall + 5 * hour) }
        val unsure = open.follow(emptyList(), jumped).follow(emptyList(), jumped.after(10 * second))
        assertEquals(listOf("paint" to 20 * second), unsure.uses())
    }

    @Test fun removingAChildRemovesTheirUses() {
        val log = begin().follow(listOf(opened(0, "paint/Main")), start.after(minute)).close()
        assertEquals(emptyList<Stretch>(), log.forget("ada").finished)
        assertEquals(1, log.forget("zuri").finished.size)
    }

    // The daily reset

    private val evening = reading(28, 20)
    private fun UsageLog.date() = day!!.date

    @Test fun aNewDayStartsAtLocalMidnight() {
        val log = UsageLog().at(evening)
        assertEquals("2026-12-28", log.at(evening.after(4 * hour - 1)).date())
        assertEquals("2026-12-29", log.at(evening.after(4 * hour)).date())
    }

    @Test fun usedTimeStartsAgainAndHistoryStays() {
        val log = begin().follow(listOf(opened(0, "paint/Main")), start.after(minute))
        val tomorrow = log.at(start.after(9 * hour))
        assertEquals(Used(), tomorrow.today())
        assertEquals(minute, tomorrow.children["ada"]!!["2026-12-28"]!!.device)
    }

    @Test fun movingTheClockForwardHoldsTheDay() {
        val log = UsageLog().at(evening)
        val jumped = log.at(evening.after(minute).let { it.copy(wall = it.wall + 5 * hour) })
        assertTrue(jumped.held)
        assertEquals("2026-12-28", jumped.date())
        val later = jumped.at(jumped.clock!!.after(30 * hour))
        assertTrue(later.held)
        assertEquals("2026-12-28", later.date())
    }

    @Test fun pastEventsNeverLandAfterTheHeldDay() {
        val log = UsageLog().at(evening)
        val jumped = evening.after(minute).let { it.copy(wall = it.wall + 72 * hour) }
        assertEquals("2026-12-28", log.dayOf(jumped, jumped))
        assertEquals("2026-12-27", log.dayOf(evening.copy(wall = evening.wall - 24 * hour), evening.after(minute)))
        val tomorrow = evening.after(5 * hour)
        assertEquals("2026-12-29", log.dayOf(tomorrow, tomorrow))
    }

    @Test fun automaticTimeOrAParentReleasesTheDay() {
        val held = UsageLog().at(evening).at(evening.copy(wall = evening.wall + 5 * hour))
        val automatic = held.at(held.clock!!.copy(automatic = true))
        assertFalse(automatic.held)
        assertEquals("2026-12-29", automatic.date())
        val confirmed = held.confirmDate(held.clock!!)
        assertFalse(confirmed.held)
        assertEquals("2026-12-29", confirmed.date())
        assertFalse(confirmed.at(confirmed.clock!!.after(minute)).held)
    }

    @Test fun automaticCorrectionsDoNotHoldTheDay() {
        val log = UsageLog().at(evening.copy(automatic = true))
        assertFalse(log.at(evening.copy(wall = evening.wall + 5 * hour, automatic = true)).held)
    }

    @Test fun movingTheClockBackKeepsUsedTime() {
        val log = begin().follow(listOf(opened(0, "paint/Main")), start.after(minute))
        val back = log.at(start.after(2 * minute).let { it.copy(wall = it.wall - 48 * hour) })
        assertEquals("2026-12-28", back.date())
        assertEquals(minute, back.today().device)
    }

    @Test fun rebootKeepsUsedTimeEvenIfTheClockReadsEarlier() {
        val log = begin().follow(listOf(opened(0, "paint/Main")), start.after(minute))
        val rebooted = log.at(reading(28, 17, elapsed = minute, boot = 6))
        assertEquals(minute, rebooted.today().device)
        assertFalse(rebooted.held)
        assertEquals("2026-12-28", log.at(reading(27, 9, elapsed = minute, boot = 6)).date())
        assertEquals("2026-12-29", log.at(reading(29, 9, elapsed = minute, boot = 6)).date())
    }

    @Test fun travellingEastDoesNotStartTheDayEarly() {
        val log = UsageLog().at(evening)
        val auckland = evening.copy(zone = "Pacific/Auckland")
        assertEquals("2026-12-28", log.at(auckland).date())
        assertEquals("2026-12-29", log.at(auckland.after(4 * hour)).date())
    }

    @Test fun travellingWestDoesNotRepeatADay() {
        val log = UsageLog().at(evening).at(evening.copy(zone = "America/New_York"))
        assertEquals("2026-12-28", log.at(evening.copy(zone = "America/New_York").after(5 * hour)).date())
        assertEquals("2026-12-29", log.at(evening.copy(zone = "America/New_York").after(12 * hour)).date())
    }

    @Test fun oldDaysAreDropped() {
        val log = (0L until 40L).fold(UsageLog()) { log, day ->
            val now = start.after(day * 24 * hour)
            log.begin("ada", now.elapsed + hour, now).follow(null, now.after(minute))
        }
        assertEquals(31, log.children["ada"]!!.size)
        assertEquals("2027-02-05", log.children["ada"]!!.keys.max())
    }

    private fun recorded(vararg days: Pair<String, Used>, today: String = "2026-12-28") =
        UsageLog(day = Day(today, "Africa/Nairobi"), children = mapOf("ada" to mapOf(*days)))

    @Test fun trendHasEveryDayUpToToday() {
        val monday = Used(mapOf("paint" to hour), hour)
        val trend = recorded("2026-12-21" to monday, "2026-12-22" to monday, "2026-12-28" to monday).trend("ada", 7)
        assertEquals((22..28).map { "2026-12-$it" }, trend.days.map { it.first.toString() })
        assertEquals(listOf(hour, 0, 0, 0, 0, 0, hour), trend.days.map { it.second.device })
        assertEquals(mapOf("paint" to 2 * hour), trend.total.apps)
    }

    @Test fun averageLeavesOutTodayAndDaysBeforeTheFirstRecord() {
        val log = recorded("2026-12-25" to Used(device = 3 * hour), "2026-12-28" to Used(device = 5 * hour))
        assertEquals(hour, log.trend("ada", 7).average)
        assertEquals(hour, log.trend("ada", 30).average)
    }

    @Test fun averageCountsQuietDaysAfterAnOlderRecord() {
        val log = recorded("2026-12-01" to Used(device = hour), "2026-12-27" to Used(device = 6 * hour))
        assertEquals(hour, log.trend("ada", 7).average)
    }

    @Test fun thereIsNoAverageOnTheFirstDay() {
        assertNull(recorded("2026-12-28" to Used(device = hour)).trend("ada", 7).average)
        assertNull(recorded().trend("ada", 7).average)
    }

    @Test fun trendKeepsGapsAndEndsOnAHeldDay() {
        val log = recorded("2026-12-27" to Used(untracked = hour)).copy(held = true)
        val trend = log.trend("ada", 7)
        assertEquals("2026-12-28", trend.days.last().first.toString())
        assertEquals(hour, trend.total.untracked)
    }

    @Test fun unmeasuredTimeKeepsTheHeldDay() {
        val held = UsageLog().at(evening).at(evening.copy(wall = evening.wall + 5 * hour))
        val spent = held.unmeasured("ada")
        assertEquals("2026-12-28", spent.day.toString())
        assertTrue(spent.held)
        assertNull(spent.used)
        assertFalse(UsageLog().at(evening).unmeasured("ada").held)
        assertTrue(held.spent(Profile(id = "ada", name = "Ada")).held)
    }

    // Extra time

    private val quarter = Amounts(device = 15 * minute, apps = mapOf("paint" to 15 * minute))

    @Test fun extraTimeAddsUpForTodayOnly() {
        val log = begin().give("ada", quarter).give("ada", Amounts(apps = mapOf("paint" to 5 * minute)))
        assertEquals(Amounts(device = 15 * minute, apps = mapOf("paint" to 20 * minute)), log.extra("ada"))
        assertEquals(Amounts(), log.extra("zuri"))
        assertEquals(Amounts(), log.at(start.after(9 * hour)).extra("ada"))
    }

    @Test fun extraTimeStaysWithAHeldDay() {
        val held = begin().at(start.copy(wall = start.wall + 24 * hour)).give("ada", quarter)
        assertTrue(held.held)
        assertEquals(quarter, held.extra("ada"))
        assertEquals(setOf("2026-12-28"), held.extras.getValue("ada").keys)
    }

    @Test fun extraTimeCanBeTakenBack() {
        val log = begin().give("ada", quarter)
        assertEquals(begin(), log.takeBack("ada"))
        assertEquals(emptyMap<String, Any>(), log.forget("ada").extras)
    }

    @Test fun oldExtraTimeIsDropped() {
        val log = (0L until 40L).fold(UsageLog()) { log, day -> log.at(start.after(day * 24 * hour)).give("ada", quarter) }
        assertEquals(31, log.extras.getValue("ada").size)
    }

    @Test fun logsSavedBeforeExtraTimeHaveNone() {
        val saved = readUsage("""{"day":{"date":"2026-12-28","zone":"Africa/Nairobi"},"children":{"ada":{"2026-12-28":{"device":5}}}}""") { fail() }
        assertEquals(Amounts(), saved.extra("ada"))
        assertEquals(5L, saved.used("ada").device)
    }

    // Measuring must never stop the session timer

    @Test fun damagedLogStartsAgain() {
        var reported: Exception? = null
        assertEquals(UsageLog(), readUsage("""{"day":""") { reported = it })
        assertNotNull(reported)
        assertEquals(UsageLog(), readUsage(null) { fail() })
        val log = begin()
        assertEquals(log, readUsage(Json.encodeToString(log)) { fail() })
    }

    @Test fun measuringFailuresAreReportedAndSkipped() = runBlocking {
        val reported = mutableListOf<Exception>()
        optional(reported::add) { throw SecurityException() }
        assertTrue(reported.single() is SecurityException)
    }

    @Test fun cancellationStillStopsMeasuring() {
        assertThrows(CancellationException::class.java) {
            runBlocking { optional({ fail() }) { throw CancellationException() } }
        }
    }
}
