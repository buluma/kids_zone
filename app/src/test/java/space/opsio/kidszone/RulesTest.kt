package space.opsio.kidszone

import java.time.DayOfWeek
import java.time.DayOfWeek.*
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class RulesTest {
    private val nairobi = ZoneId.of("Africa/Nairobi")
    private val ada = Profile(name = "Ada", apps = mapOf("paint" to 10L, "maths" to 20L),
        groups = mapOf("paint" to "Art"))
    private val paint = Target.App("paint", 10)
    private val maths = Target.App("maths", 20)

    private val bedtime = Window("Bedtime", DayOfWeek.entries.toSet(), LocalTime.of(21, 0), LocalTime.of(7, 0))
    private val school = Window("School", setOf(MONDAY), LocalTime.of(8, 0), LocalTime.of(15, 0), setOf("maths"))
    private val everyDay = DayOfWeek.entries.toSet()

    /** 28 December 2026 is a Monday. */
    private fun at(day: Int, hour: Int, minute: Int = 0, zone: ZoneId = nairobi) =
        ZonedDateTime.of(2026, 12, day, hour, minute, 0, 0, zone)

    private fun minutes(count: Long) = count * 60_000
    private fun budgets(limits: Amounts) = DayOfWeek.entries.associateWith { limits }

    private fun decide(target: Target = paint, rules: Rules = Rules(), now: ZonedDateTime = at(28, 16),
        sessionLeft: Long? = null, used: Amounts? = Amounts(), bonus: Amounts = Amounts()) =
        rules.decide(ada, target, now, sessionLeft, used, bonus)

    // One test for each rule

    @Test fun rule1EmergencyAndParentExitAreAlwaysAvailable() {
        for (target in listOf(Target.Emergency, Target.ParentExit)) {
            val decision = decide(target)
            assertTrue(decision.allowed)
            assertNull(decision.left)
        }
    }

    @Test fun rule2UnapprovedReinstalledMissingAndBlockedAppsAreDenied() {
        assertEquals(Reason.UNAPPROVED, decide(Target.App("game", 30)).reason)
        assertEquals(Reason.UNAPPROVED, decide(Target.App("paint", 11)).reason)
        assertEquals(Reason.UNAPPROVED, decide(Target.App("paint", null)).reason)
        assertEquals(Reason.BLOCKED, decide(rules = Rules(blocked = setOf("paint"))).reason)
        assertEquals(Reason.ALLOWED, decide(maths, Rules(blocked = setOf("paint"))).reason)
    }

    @Test fun rule3WindowsDenyAppsTheyDoNotAllow() {
        val rules = Rules(windows = listOf(school))
        val denied = decide(paint, rules, at(28, 9))
        assertEquals(Reason.WINDOW, denied.reason)
        assertEquals("School", denied.window)
        assertFalse(denied.allowed)
        assertTrue(decide(maths, rules, at(28, 9)).allowed)
        assertTrue(decide(paint, rules, at(29, 9)).allowed)
    }

    @Test fun rule4ExpiredSessionIsDenied() {
        assertEquals(Reason.SESSION, decide(sessionLeft = 0).reason)
        assertTrue(decide(sessionLeft = 1).allowed)
    }

    @Test fun rule5UnrestrictedDaySkipsBudgets() {
        val rules = Rules(unrestricted = setOf(MONDAY), budgets = budgets(Amounts(device = minutes(30))))
        val used = Amounts(device = minutes(30))
        assertTrue(decide(rules = rules, used = used).allowed)
        assertFalse(decide(rules = rules, used = used, now = at(29, 16)).allowed)
    }

    @Test fun rule6EachBudgetDeniesWhenItRunsOut() {
        fun reason(limits: Amounts, used: Amounts) = decide(rules = Rules(budgets = budgets(limits)), used = used).reason
        val half = minutes(30)
        assertEquals(Reason.APP_BUDGET, reason(Amounts(apps = mapOf("paint" to half)), Amounts(apps = mapOf("paint" to half))))
        assertEquals(Reason.CATEGORY_BUDGET, reason(Amounts(categories = mapOf("Art" to half)), Amounts(categories = mapOf("Art" to half))))
        assertEquals(Reason.DEVICE_BUDGET, reason(Amounts(device = half), Amounts(device = half)))
        assertEquals(Reason.DEVICE_BUDGET, reason(Amounts(device = 0), Amounts()))
        assertEquals(Reason.ALLOWED, reason(Amounts(apps = mapOf("maths" to 0L)), Amounts()))
    }

    // One test for each neighbouring pair

    @Test fun rule1BeatsRule2AndEverythingElse() {
        val rules = Rules(blocked = setOf("paint"), windows = listOf(bedtime), budgets = budgets(Amounts(device = 0)))
        for (target in listOf(Target.Emergency, Target.ParentExit)) {
            assertTrue(decide(target, rules, at(28, 22), sessionLeft = 0, used = null).allowed)
        }
        assertFalse(decide(paint, rules, at(28, 22), sessionLeft = 0, used = null).allowed)
    }

    @Test fun rule2BeatsRule3() {
        val window = school.copy(apps = setOf("paint", "game"))
        val rules = Rules(blocked = setOf("paint"), windows = listOf(window))
        assertEquals(Reason.BLOCKED, decide(paint, rules, at(28, 9)).reason)
        assertEquals(Reason.UNAPPROVED, decide(Target.App("game", 30), rules, at(28, 9)).reason)
    }

    @Test fun rule3BeatsRule4() {
        assertEquals(Reason.WINDOW, decide(rules = Rules(windows = listOf(bedtime)), now = at(28, 22), sessionLeft = 0).reason)
    }

    @Test fun rule4BeatsRule5() {
        assertEquals(Reason.SESSION, decide(rules = Rules(unrestricted = everyDay), sessionLeft = 0).reason)
    }

    @Test fun rule5DoesNotLiftBlocksOrWindows() {
        val rules = Rules(blocked = setOf("maths"), windows = listOf(bedtime), unrestricted = everyDay)
        assertEquals(Reason.BLOCKED, decide(maths, rules).reason)
        assertEquals(Reason.WINDOW, decide(paint, rules, at(28, 22)).reason)
    }

    @Test fun rule5BeatsRule6() {
        val rules = Rules(unrestricted = everyDay, budgets = budgets(Amounts(0, mapOf("Art" to 0L), mapOf("paint" to 0L))))
        assertTrue(decide(rules = rules).allowed)
    }

    // PP-48: an overnight window belongs to the day it starts

    @Test fun overnightWindowBelongsToTheDayItStarts() {
        val rules = Rules(windows = listOf(bedtime.copy(days = setOf(FRIDAY))), unrestricted = setOf(SATURDAY))
        fun allowed(day: Int, hour: Int, minute: Int = 0) = decide(rules = rules, now = at(day, hour, minute)).allowed
        assertTrue(allowed(25, 6))
        assertTrue(allowed(25, 20, 59))
        assertFalse(allowed(25, 21))
        assertFalse(allowed(25, 23, 59))
        assertFalse(allowed(26, 0))
        assertFalse(allowed(26, 6, 59))
        assertTrue(allowed(26, 7))
        assertTrue(allowed(26, 21))
    }

    @Test fun windowEndingWhenItStartsLastsAWholeDay() {
        val rules = Rules(windows = listOf(Window("Grounded", setOf(MONDAY), LocalTime.NOON, LocalTime.NOON)))
        assertTrue(decide(rules = rules, now = at(28, 11, 59)).allowed)
        assertFalse(decide(rules = rules, now = at(28, 12)).allowed)
        assertFalse(decide(rules = rules, now = at(29, 11, 59)).allowed)
        assertTrue(decide(rules = rules, now = at(29, 12)).allowed)
    }

    // PP-49: every active window must allow the app

    @Test fun overlappingWindowsMustAllAllowTheApp() {
        val homework = Window("Homework", setOf(MONDAY), LocalTime.of(14, 0), LocalTime.of(17, 0), setOf("paint", "maths"))
        for (windows in listOf(listOf(school, homework), listOf(homework, school))) {
            val rules = Rules(windows = windows)
            assertTrue(decide(maths, rules, at(28, 14, 30)).allowed)
            assertEquals("School", decide(paint, rules, at(28, 14, 30)).window)
            assertTrue(decide(paint, rules, at(28, 15, 30)).allowed)
        }
        val neither = Rules(windows = listOf(school.copy(apps = emptySet()), homework.copy(apps = emptySet())))
        assertEquals("School", decide(maths, neither, at(28, 14, 30)).window)
    }

    // PP-50: time left runs to the earliest limit

    @Test fun timeLeftIsTheEarliestLimit() {
        val rules = Rules(windows = listOf(bedtime), budgets = budgets(Amounts(device = minutes(60))))
        fun left(hour: Int, minute: Int, session: Long, usedMinutes: Long) =
            decide(rules = rules, now = at(28, hour, minute), sessionLeft = minutes(session), used = Amounts(minutes(usedMinutes))).left
        assertEquals(minutes(10), left(16, 0, session = 30, usedMinutes = 50))
        assertEquals(minutes(5), left(16, 0, session = 5, usedMinutes = 50))
        assertEquals(minutes(3), left(20, 57, session = 5, usedMinutes = 50))
    }

    @Test fun timeLeftIgnoresWindowsThatAllowTheApp() {
        val rules = Rules(windows = listOf(school, bedtime))
        assertEquals(minutes(60), decide(paint, rules, at(28, 7)).left)
        assertEquals(minutes(14 * 60), decide(maths, rules, at(28, 7)).left)
    }

    @Test fun timeLeftOnAnUnrestrictedDayKeepsSessionAndWindows() {
        val rules = Rules(windows = listOf(bedtime), unrestricted = everyDay, budgets = budgets(Amounts(device = minutes(1))))
        assertEquals(minutes(60), decide(rules = rules, now = at(28, 20)).left)
        assertEquals(minutes(20), decide(rules = rules, now = at(28, 20), sessionLeft = minutes(20)).left)
    }

    @Test fun timeLeftIsEmptyWithoutLimitsAndZeroWhenDenied() {
        assertNull(decide().left)
        assertEquals(0L, decide(sessionLeft = 0).left)
        assertEquals(0L, decide(Target.App("game", 30)).left)
    }

    @Test fun timeLeftFindsAWeeklyWindowThatJustEnded() {
        val now = at(28, 15)
        assertEquals(minutes((7 * 24 - 7) * 60), decide(paint, Rules(windows = listOf(school)), now).left)
    }

    // Budgets and bonuses

    @Test fun shortestBudgetWins() {
        val rules = Rules(budgets = budgets(Amounts(minutes(60), mapOf("Art" to minutes(40)), mapOf("paint" to minutes(50)))))
        val used = Amounts(minutes(10), mapOf("Art" to minutes(10)), mapOf("paint" to minutes(10)))
        assertEquals(minutes(30), decide(rules = rules, used = used).left)
        assertEquals(minutes(50), decide(maths, rules, used = used).left)
    }

    @Test fun bonusRaisesOnlyTheBudgetItNames() {
        val rules = Rules(budgets = budgets(Amounts(device = minutes(30), apps = mapOf("paint" to minutes(10)))))
        val appSpent = Amounts(device = minutes(10), apps = mapOf("paint" to minutes(10)))
        val appBonus = Amounts(apps = mapOf("paint" to minutes(15)))
        assertEquals(minutes(15), decide(rules = rules, used = appSpent, bonus = appBonus).left)
        val deviceSpent = appSpent.copy(device = minutes(30))
        assertEquals(Reason.DEVICE_BUDGET, decide(rules = rules, used = deviceSpent, bonus = appBonus).reason)
        assertEquals(minutes(5), decide(maths, rules, used = deviceSpent, bonus = Amounts(device = minutes(5))).left)
    }

    @Test fun bonusNeverOverridesBedtimeOrCreatesALimit() {
        val bonus = Amounts(device = minutes(60))
        assertEquals(Reason.WINDOW, decide(rules = Rules(windows = listOf(bedtime)), now = at(28, 22), bonus = bonus).reason)
        assertNull(decide(bonus = bonus).left)
    }

    @Test fun budgetsFollowTheWeekday() {
        val rules = Rules(budgets = mapOf(MONDAY to Amounts(device = minutes(30)), SATURDAY to Amounts(device = minutes(90))))
        assertEquals(minutes(30), decide(rules = rules, now = at(28, 16)).left)
        assertEquals(minutes(90), decide(rules = rules, now = at(26, 16)).left)
        assertNull(decide(rules = rules, now = at(29, 16)).left)
    }

    @Test fun unknownUsageDeniesOnlyAppsWithABudget() {
        val rules = Rules(budgets = mapOf(MONDAY to Amounts(apps = mapOf("paint" to minutes(30)))), unrestricted = setOf(TUESDAY))
        assertEquals(Reason.USAGE_UNKNOWN, decide(paint, rules, used = null).reason)
        assertTrue(decide(maths, rules, used = null).allowed)
        assertTrue(decide(paint, rules, at(29, 16), used = null).allowed)
        assertFalse(decide(maths, Rules(budgets = budgets(Amounts(device = minutes(30)))), used = null).allowed)
    }

    // Clock

    @Test fun windowsUseLocalTimeInTheCurrentZone() {
        val rules = Rules(windows = listOf(bedtime))
        val now = at(28, 20)
        assertTrue(decide(rules = rules, now = now).allowed)
        assertFalse(decide(rules = rules, now = now.withZoneSameInstant(ZoneId.of("Asia/Dubai"))).allowed)
    }

    @Test fun timeLeftCountsRealTimeAcrossADaylightSavingChange() {
        val newYork = ZoneId.of("America/New_York")
        val morning = Window("Morning", setOf(SUNDAY), LocalTime.of(8, 0), LocalTime.of(9, 0))
        val beforeSpringForward = ZonedDateTime.of(2026, 3, 8, 0, 0, 0, 0, newYork)
        assertEquals(minutes(7 * 60), decide(rules = Rules(windows = listOf(morning)), now = beforeSpringForward).left)
    }

    // Rules saved with a profile

    @Test fun rulesSurviveSaving() {
        val rules = Rules(setOf("paint"), listOf(bedtime, school), setOf(SUNDAY),
            mapOf(MONDAY to Amounts(minutes(30), mapOf("Art" to minutes(10)), mapOf("paint" to minutes(5)))))
        val child = ada.copy(rules = rules)
        assertEquals(child, Json.decodeFromString<Profile>(Json.encodeToString(child)))
    }

    @Test fun profilesSavedBeforeRulesHaveNone() {
        val saved = Json.decodeFromString<Profile>("""{"id":"ada","name":"Ada","apps":{"paint":10}}""")
        assertEquals(Rules(), saved.rules)
        assertEquals(setOf("paint"), saved.open(at(28, 22), unmeasured))
    }

    @Test fun exportKeepsRules() {
        val rules = Rules(blocked = setOf("paint"), windows = listOf(bedtime))
        assertEquals(rules, ada.copy(rules = rules).portable().rules)
    }

    @Test fun unapprovingAnAppDropsItFromRules() {
        val child = ada.copy(rules = Rules(blocked = setOf("maths", "paint"), windows = listOf(school)))
        val rules = child.unapprove("maths").rules
        assertEquals(setOf("paint"), rules.blocked)
        assertEquals(emptySet<String>(), rules.windows.single().apps)
    }

    @Test fun openAppsFollowTheClock() {
        val child = ada.copy(rules = Rules(windows = listOf(school, bedtime)))
        assertEquals(setOf("paint", "maths"), child.open(at(28, 7), unmeasured))
        assertEquals(setOf("maths"), child.open(at(28, 8), unmeasured))
        assertEquals(emptySet<String>(), child.open(at(28, 21), unmeasured))
        assertEquals(setOf("maths"), ada.copy(rules = Rules(blocked = setOf("paint"))).open(at(28, 7), unmeasured))
    }

    @Test fun nextClosingIsTheFirstOpenAppToClose() {
        val child = ada.copy(rules = Rules(windows = listOf(school, bedtime)))
        assertEquals(minutes(60), child.nextClosing(at(28, 7), unmeasured))
        assertEquals(minutes(13 * 60), child.nextClosing(at(28, 8), unmeasured))
        assertNull(child.nextClosing(at(28, 22), unmeasured))
        assertNull(ada.nextClosing(at(28, 7), unmeasured))
    }

    @Test fun closedAppsExplainWhy() {
        val rules = Rules(blocked = setOf("maths"), windows = listOf(bedtime))
        fun text(decision: Decision) = decision.explain { it.toLocalTime().toString() }
        val asleep = decide(paint, rules, at(28, 22))
        assertEquals(at(29, 7), asleep.until)
        assertEquals("Bedtime until 07:00", text(asleep))
        assertEquals("Bedtime until 07:00", text(decide(paint, rules, at(29, 3))))
        assertEquals("Paused by a parent", text(decide(maths, rules)))
        assertEquals("Ask a parent to review this app", text(decide(Target.App("game", 30))))
        assertEquals("Time is up", text(decide(sessionLeft = 0)))
        val spent = Rules(budgets = budgets(Amounts(device = 0)))
        assertEquals("Screen time used up today", text(decide(rules = spent)))
        assertEquals("App limit reached", text(Decision(Reason.APP_BUDGET, 0)))
        assertEquals("Category limit reached", text(Decision(Reason.CATEGORY_BUDGET, 0)))
        assertEquals("Ask a parent to check usage access", text(decide(rules = spent, used = null)))
    }

    @Test fun previewFindsOvernightConflictsAndHonoursTheStartingDatesException() {
        val monday = at(28, 20)
        val overnight = bedtime.copy(days = setOf(MONDAY), apps = setOf("paint"))
        val morning = school.copy(days = setOf(TUESDAY), start = LocalTime.of(6, 0))
        val rules = Rules(windows = listOf(overnight, morning))
        val clash = rules.firstConflict(ada.apps.keys, monday)
        assertEquals(at(29, 6), clash)
        assertNull(rules.firstConflict(ada.apps.keys, at(29, 7)))
        val date = monday.toLocalDate()
        val holiday = SpecialDate("Holiday", date, date, setOf(overnight.id))
        assertNull(rules.copy(dates = listOf(holiday)).firstConflict(ada.apps.keys, monday))
        assertNull(rules.copy(windows = listOf(overnight, morning.copy(apps = ada.apps.keys))).firstConflict(ada.apps.keys, monday))
    }

    // Daily limits

    private val unmeasured = Spent("ada", at(28, 0).toLocalDate(), null, null)
    private fun spent(used: Used, front: String? = null, day: Int = 28) = Spent("ada", at(day, 0).toLocalDate(), used.amounts(ada), front)
    private fun limited(limits: Amounts) = ada.copy(rules = Rules(budgets = budgets(limits)))

    @Test fun usedTimeAddsUpByCategory() {
        val child = ada.copy(groups = mapOf("paint" to "Fun", "maths" to "Fun"))
        val used = Used(mapOf("paint" to 5L, "maths" to 7L, "gone" to 9L), device = 30)
        assertEquals(Amounts(30, mapOf("Fun" to 12L), mapOf("paint" to 5L, "maths" to 7L, "gone" to 9L)), used.amounts(child))
    }

    @Test fun appsCloseWhenTheirLimitRunsOut() {
        val child = limited(Amounts(apps = mapOf("paint" to minutes(30))))
        assertEquals(setOf("paint", "maths"), child.open(at(28, 16), spent(Used(mapOf("paint" to minutes(29))))))
        assertEquals(setOf("maths"), child.open(at(28, 16), spent(Used(mapOf("paint" to minutes(30))))))
        assertEquals(emptySet<String>(), limited(Amounts(device = minutes(30))).open(at(28, 16), spent(Used(device = minutes(30)))))
    }

    @Test fun withoutMeasuringOnlyLimitedAppsClose() {
        assertEquals(setOf("maths"), limited(Amounts(apps = mapOf("paint" to minutes(30)))).open(at(28, 16), unmeasured))
    }

    @Test fun aHeldDayKeepsItsOwnLimits() {
        val child = ada.copy(rules = Rules(budgets = mapOf(MONDAY to Amounts(device = minutes(30)))))
        val used = Used(device = minutes(30))
        assertEquals(emptySet<String>(), child.open(at(29, 16), spent(used)))
        assertEquals(setOf("paint", "maths"), child.open(at(29, 16), spent(used, day = 29)))
    }

    @Test fun nextClosingIncludesLimits() {
        val child = limited(Amounts(apps = mapOf("paint" to minutes(30))))
        assertEquals(minutes(10), child.nextClosing(at(28, 16), spent(Used(mapOf("paint" to minutes(20))))))
    }

    @Test fun lookingAheadCountsOnlyTheAppOnScreen() {
        val child = limited(Amounts(apps = mapOf("paint" to minutes(30), "maths" to minutes(30))))
        val used = Used(mapOf("paint" to minutes(29) + 1, "maths" to minutes(29) + 1), device = minutes(59))
        val ahead = spent(used, front = "paint").ahead(minutes(1), child)
        assertEquals(setOf("maths"), child.open(at(28, 16), ahead))
        assertEquals(minutes(60), ahead.used!!.device)
        assertEquals(minutes(1), spent(Used(), front = "paint").ahead(minutes(1), child).used!!.categories["Art"])
        assertEquals(spent(used), spent(used).ahead(minutes(1), child))
        assertEquals(unmeasured, unmeasured.ahead(minutes(1), child))
    }

    @Test fun noticesNameWhatCloses() {
        val rules = Rules(windows = listOf(bedtime), budgets = budgets(Amounts(minutes(60), mapOf("Art" to minutes(40)), mapOf("paint" to minutes(30)))))
        fun reason(used: Used, hour: Int = 16) = decide(rules = rules, now = at(28, hour), used = used.amounts(ada))
        val app = reason(Used(mapOf("paint" to minutes(30))))
        assertEquals("No time left today for Paint", app.notice("Paint"))
        assertEquals("One minute left today for Paint", app.warning("Paint"))
        val device = reason(Used(device = minutes(60)))
        assertEquals("No screen time left today", device.notice("Paint"))
        assertEquals("One minute of screen time left today", device.warning("Paint"))
        val asleep = reason(Used(), hour = 22)
        assertEquals("Bedtime has started", asleep.notice("Paint"))
        assertEquals("Bedtime starts in one minute", asleep.warning("Paint"))
        assertNull(reason(Used()).notice("Paint"))
    }

    @Test fun editingLimitsLeavesNothingEmptyBehind() {
        val rules = Rules().withLimits(MONDAY, Amounts(device = minutes(30)))
        assertEquals(mapOf(MONDAY to Amounts(device = minutes(30))), rules.budgets)
        assertEquals(DayOfWeek.entries.toSet(), rules.copyLimits(MONDAY).budgets.keys)
        assertEquals(Rules(), rules.withLimits(MONDAY, Amounts()))
        val free = Rules(unrestricted = setOf(MONDAY)).copyLimits(TUESDAY)
        assertEquals(emptySet<DayOfWeek>(), free.unrestricted)
        assertEquals(everyDay, Rules(unrestricted = setOf(MONDAY)).copyLimits(MONDAY).unrestricted)
    }

    @Test fun unapprovingAnAppDropsItsLimit() {
        val limits = Amounts(minutes(60), apps = mapOf("paint" to minutes(30)))
        val rules = limited(limits).unapprove("paint").rules
        assertEquals(budgets(Amounts(minutes(60))), rules.budgets)
        assertEquals(Rules(), limited(Amounts(apps = mapOf("paint" to 0L))).unapprove("paint").rules)
    }

    // Extra time

    @Test fun extraTimeReopensOnlyWhatItNames() {
        val child = limited(Amounts(device = minutes(60), apps = mapOf("paint" to minutes(30), "maths" to minutes(30))))
        val used = spent(Used(mapOf("paint" to minutes(30), "maths" to minutes(30)), device = minutes(60)))
        val app = Amounts(apps = mapOf("paint" to minutes(10)))
        assertEquals(emptySet<String>(), child.open(at(28, 16), used.copy(extra = app)))
        assertEquals(setOf("paint"), child.open(at(28, 16), used.copy(extra = app + Amounts(device = minutes(5)))))
        assertEquals(minutes(5), child.nextClosing(at(28, 16), used.copy(extra = app + Amounts(device = minutes(5)))))
    }

    @Test fun limitsTodayShowWhatIsLeft() {
        val child = limited(Amounts(minutes(60), mapOf("Art" to minutes(40), "Gone" to minutes(5)), mapOf("paint" to minutes(30), "game" to minutes(5))))
        val used = spent(Used(mapOf("paint" to minutes(30)), device = minutes(50))).copy(extra = Amounts(device = minutes(15)))
        assertEquals(listOf(Limit(Reason.DEVICE_BUDGET, "", minutes(25)), Limit(Reason.CATEGORY_BUDGET, "Art", minutes(10)),
            Limit(Reason.APP_BUDGET, "paint", 0)), child.limitsToday(used))
        assertEquals(listOf(Limit(Reason.DEVICE_BUDGET, "", minutes(25))), child.limitsToday(used, "maths"))
        assertEquals(3, child.limitsToday(used, "paint").size)
        assertEquals(emptyList<Limit>(), child.copy(rules = child.rules.copy(unrestricted = everyDay)).limitsToday(used))
    }

    @Test fun chosenLimitsBecomeExtraTime() {
        val chosen = listOf(Limit(Reason.DEVICE_BUDGET, "", 0), Limit(Reason.CATEGORY_BUDGET, "Art", 0), Limit(Reason.APP_BUDGET, "paint", 0))
        assertEquals(Amounts(minutes(5), mapOf("Art" to minutes(5)), mapOf("paint" to minutes(5))), chosen.extra(minutes(5)))
        assertEquals(Amounts(), emptyList<Limit>().extra(minutes(5)))
        assertEquals(Amounts(apps = mapOf("paint" to 1L)), Amounts() + Amounts(apps = mapOf("paint" to 1L)))
    }

    // Special dates

    private fun date(day: Int) = at(day, 0).toLocalDate()
    private val holiday = SpecialDate("Holiday", date(28), date(30), skipped = setOf(school.id))

    @Test fun aSpecialDateSwitchesOffOnlyTheChosenTimes() {
        val everySchoolDay = school.copy(days = everyDay)
        val rules = Rules(windows = listOf(everySchoolDay, bedtime), dates = listOf(holiday))
        assertTrue(decide(paint, rules, at(28, 9)).allowed)
        assertTrue(decide(paint, rules, at(30, 9)).allowed)
        assertEquals("School", decide(paint, rules, at(27, 9)).window)
        assertEquals("School", decide(paint, rules, at(31, 9)).window)
        assertEquals("Bedtime", decide(paint, rules, at(29, 22)).window)
    }

    @Test fun aSwitchedOffNightCoversTheWholeNight() {
        val rules = Rules(windows = listOf(bedtime), dates = listOf(SpecialDate("New Year's Eve", date(31), date(31), setOf(bedtime.id))))
        val newYear = at(31, 23, 59).plusMinutes(1)
        assertFalse(decide(rules = rules, now = at(31, 6)).allowed)
        assertTrue(decide(rules = rules, now = at(31, 22)).allowed)
        assertTrue(decide(rules = rules, now = newYear.plusHours(3)).allowed)
        assertFalse(decide(rules = rules, now = newYear.plusHours(21)).allowed)
        assertEquals(minutes(22 * 60), decide(rules = rules, now = at(31, 23)).left)
    }

    @Test fun aSpecialDateCanChangeLimits() {
        val usual = Rules(budgets = mapOf(MONDAY to Amounts(minutes(30)), SATURDAY to Amounts(minutes(90))), unrestricted = setOf(SUNDAY))
        fun left(date: SpecialDate, day: Int = 28) = decide(rules = usual.copy(dates = listOf(date)), now = at(day, 16)).left
        val plain = SpecialDate("Day off", date(28), date(28))
        assertEquals(minutes(30), left(plain))
        assertEquals(minutes(90), left(plain.copy(limitsLike = SATURDAY)))
        assertNull(left(plain.copy(limitsLike = SUNDAY)))
        assertNull(left(plain.copy(unrestricted = true)))
        assertEquals(minutes(90), left(plain.copy(unrestricted = true), day = 26))
    }

    @Test fun specialDatesKeepPausedAppsPaused() {
        val rules = Rules(blocked = setOf("paint"), dates = listOf(holiday.copy(unrestricted = true)))
        assertEquals(Reason.BLOCKED, decide(paint, rules).reason)
    }

    @Test fun theDateThatStartsLaterWins() {
        val rules = Rules(windows = listOf(school), budgets = budgets(Amounts(minutes(30))), dates = listOf(
            SpecialDate("Test day", date(28), date(28)), holiday.copy(first = date(20), unrestricted = true)))
        assertEquals("School", decide(paint, rules, at(28, 9)).window)
        assertEquals(minutes(30), decide(paint, rules, at(28, 16)).left)
        assertEquals(minutes((5 * 24 + 16) * 60), decide(paint, rules, at(29, 16)).left)
        val sameStart = rules.copy(windows = emptyList(), dates = listOf(SpecialDate("First", date(28), date(28)), SpecialDate("Second", date(28), date(28), unrestricted = true)))
        assertNull(decide(paint, sameStart, at(28, 16)).left)
    }

    @Test fun aHeldDayKeepsItsSpecialLimits() {
        val child = ada.copy(rules = Rules(budgets = budgets(Amounts(minutes(30))), dates = listOf(SpecialDate("Day off", date(28), date(28), unrestricted = true))))
        val used = Used(device = minutes(30))
        assertEquals(setOf("paint", "maths"), child.open(at(29, 16), spent(used, day = 28)))
        assertEquals(emptySet<String>(), child.open(at(29, 16), spent(used, day = 29)))
    }

    @Test fun movingTheClockToAHolidayDoesNotSwitchTimesOff() {
        val child = ada.copy(rules = Rules(windows = listOf(school.copy(days = everyDay)), dates = listOf(holiday)))
        val ordinary = spent(Used(), day = 27)
        assertEquals(emptySet<String>(), child.open(at(28, 9), ordinary.copy(held = true)) - "maths")
        assertEquals("School", child.decide("paint", 10, at(28, 9), ordinary.copy(held = true)).window)
        assertTrue(child.decide("paint", 10, at(28, 9), spent(Used())).allowed)
    }

    @Test fun aClockBehindTheMeasuredDayDoesNotSwitchTimesOff() {
        val child = ada.copy(rules = Rules(windows = listOf(school.copy(days = everyDay)), dates = listOf(holiday)))
        assertEquals("School", child.decide("paint", 10, at(30, 9), spent(Used(), day = 31)).window)
    }

    @Test fun aSwitchedOffNightStaysOffWhileMidnightPasses() {
        val child = ada.copy(rules = Rules(windows = listOf(bedtime), dates = listOf(SpecialDate("Party", date(30), date(30), setOf(bedtime.id)))))
        assertTrue(child.decide("paint", 10, at(31, 0), spent(Used(), day = 30)).allowed)
    }

    @Test fun anUntrustedDateNeverLiftsLimitsWithoutMeasuring() {
        val child = ada.copy(rules = Rules(budgets = budgets(Amounts(minutes(30))), dates = listOf(holiday.copy(unrestricted = true))))
        assertTrue(child.decide("paint", 10, at(28, 16), unmeasured).allowed)
        assertEquals(Reason.USAGE_UNKNOWN, child.decide("paint", 10, at(28, 16), unmeasured.copy(held = true)).reason)
        assertTrue(child.decide("paint", 10, at(29, 16), spent(Used()).copy(held = true)).allowed)
    }

    @Test fun removingATimeCleansUpSpecialDates() {
        val rules = Rules(windows = listOf(school, bedtime), dates = listOf(holiday.copy(skipped = setOf(school.id, bedtime.id))))
        val left = rules.withoutWindow(school.id)
        assertEquals(listOf(bedtime), left.windows)
        assertEquals(setOf(bedtime.id), left.dates.single().skipped)
    }

    @Test fun specialDatesSurviveSaving() {
        val child = ada.copy(rules = Rules(windows = listOf(school), dates = listOf(holiday.copy(limitsLike = SATURDAY, unrestricted = true))))
        assertEquals(child, Json.decodeFromString<Profile>(Json.encodeToString(child)))
        assertEquals(child.rules, child.portable().rules)
    }

    @Test fun timesSavedBeforeSpecialDatesGetTheirOwnId() {
        val old = """{"windows":[{"name":"A","days":["MONDAY"],"start":"08:00","end":"09:00"},{"name":"B","days":["MONDAY"],"start":"08:00","end":"09:00"}]}"""
        val rules = Json.decodeFromString<Rules>(old)
        assertEquals(2, rules.windows.map { it.id }.toSet().size)
        assertEquals(emptyList<SpecialDate>(), rules.dates)
        assertEquals(rules, Json.decodeFromString<Rules>(Json.encodeToString(rules)))
    }
}
