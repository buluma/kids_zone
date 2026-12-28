package space.opsio.kidszone

import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalTime
import java.time.ZonedDateTime

/** What a child is trying to reach. */
sealed interface Target {
    data object Emergency : Target
    data object ParentExit : Target
    data class App(val pkg: String, val installed: Long?) : Target
}

/**
 * A weekly bedtime, blocked period or school time. Only [apps] stay available during it.
 * When [end] is not after [start], it runs past midnight and still belongs to the day it starts.
 */
data class Window(
    val name: String,
    val days: Set<DayOfWeek>,
    val start: LocalTime,
    val end: LocalTime,
    val apps: Set<String> = emptySet()
)

/** Milliseconds for the whole device, each category and each app. A missing limit means no limit. */
data class Amounts(
    val device: Long? = null,
    val categories: Map<String, Long> = emptyMap(),
    val apps: Map<String, Long> = emptyMap()
)

enum class Reason {
    ALLOWED, UNAPPROVED, BLOCKED, WINDOW, SESSION, USAGE_UNKNOWN, APP_BUDGET, CATEGORY_BUDGET, DEVICE_BUDGET
}

/**
 * [left] is the time until the earliest limit, zero when denied and null when nothing limits the app.
 * It uses today's budgets, so decide again when the day changes.
 */
data class Decision(val reason: Reason, val left: Long?, val window: String? = null) {
    val allowed get() = reason == Reason.ALLOWED
}

data class Rules(
    val blocked: Set<String> = emptySet(),
    val windows: List<Window> = emptyList(),
    val unrestricted: Set<DayOfWeek> = emptySet(),
    val budgets: Map<DayOfWeek, Amounts> = emptyMap()
) {
    /**
     * Checks the rules in order and stops at the first denial.
     * [sessionLeft] is null without a session timer. [used] covers today and is null when usage access is lost.
     * [bonus] holds today's bonus and rollover time, and raises only the budgets it names.
     */
    fun decide(
        profile: Profile,
        target: Target,
        now: ZonedDateTime,
        sessionLeft: Long?,
        used: Amounts?,
        bonus: Amounts = Amounts()
    ): Decision {
        if (target !is Target.App) return Decision(Reason.ALLOWED, null)
        val pkg = target.pkg
        if (!profile.allows(pkg, target.installed)) return Decision(Reason.UNAPPROVED, 0)
        if (pkg in blocked) return Decision(Reason.BLOCKED, 0)

        val closed = windows.filter { pkg !in it.apps }
        closed.firstOrNull { it.activeAt(now) }?.let { return Decision(Reason.WINDOW, 0, it.name) }
        if (sessionLeft != null && sessionLeft <= 0) return Decision(Reason.SESSION, 0)

        val limits = if (now.dayOfWeek in unrestricted) Amounts() else budgets[now.dayOfWeek] ?: Amounts()
        val category = profile.groups[pkg].orEmpty()
        val spent = used ?: Amounts()
        val remaining = listOfNotNull(
            left(Reason.APP_BUDGET, limits.apps[pkg], bonus.apps[pkg], spent.apps[pkg]),
            left(Reason.CATEGORY_BUDGET, limits.categories[category], bonus.categories[category], spent.categories[category]),
            left(Reason.DEVICE_BUDGET, limits.device, bonus.device, spent.device)
        )
        if (used == null && remaining.isNotEmpty()) return Decision(Reason.USAGE_UNKNOWN, 0)
        val shortest = remaining.minByOrNull { it.second }
        if (shortest != null && shortest.second == 0L) return Decision(shortest.first, 0)

        val nextWindow = closed.mapNotNull { it.nextStart(now) }.minOrNull()
        return Decision(Reason.ALLOWED, listOfNotNull(shortest?.second, sessionLeft, nextWindow).minOrNull())
    }

    private fun left(reason: Reason, limit: Long?, bonus: Long?, used: Long?) =
        limit?.let { reason to (it + (bonus ?: 0) - (used ?: 0)).coerceAtLeast(0) }
}

/** Starts and ends from yesterday, which may still be running, to the same weekday next week. */
private fun Window.occurrences(now: ZonedDateTime) = (-1L..7L).asSequence()
    .map { now.toLocalDate().plusDays(it) }
    .filter { it.dayOfWeek in days }
    .map { day ->
        val lastDay = if (end > start) day else day.plusDays(1)
        day.atTime(start).atZone(now.zone) to lastDay.atTime(end).atZone(now.zone)
    }

private fun Window.activeAt(now: ZonedDateTime) =
    occurrences(now).any { (from, until) -> !now.isBefore(from) && now.isBefore(until) }

private fun Window.nextStart(now: ZonedDateTime) =
    occurrences(now).firstOrNull { (from, _) -> from.isAfter(now) }?.let { (from, _) -> Duration.between(now, from).toMillis() }
