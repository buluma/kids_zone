package space.opsio.kidszone

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** The device clock at one moment. [automatic] means Android sets the time from the network. */
@Serializable
data class Reading(val wall: Long, val zone: String, val elapsed: Long, val boot: Int, val automatic: Boolean) {
    val date get() = Instant.ofEpochMilli(wall).atZone(ZoneId.of(zone)).toLocalDate().toString()
    fun earlier(time: Long) = copy(wall = wall - time, elapsed = elapsed - time)

    /** How far the clock moved apart from real time since [other], when both are from the same boot. */
    fun shiftSince(other: Reading) = abs(movedSince(other))

    fun movedSince(other: Reading) = if (boot != other.boot) 0 else (wall - other.wall) - (elapsed - other.elapsed)
}

data class ScreenEvent(val time: Long, val type: Type, val activity: String) {
    enum class Type { OPENED, CLOSED, SCREEN_ON, SCREEN_OFF }
}

/**
 * What Android last reported on screen. Only the last opened activity counts, so in split screen one of the
 * two apps is missed. A crashed app needs no close event because something else opens in its place.
 * When [known] is false, evidence was lost and [front] means nothing until the next app opens.
 */
@Serializable
data class Screen(val on: Boolean = true, val front: String = "", val known: Boolean = true) {
    fun after(event: ScreenEvent) = when (event.type) {
        ScreenEvent.Type.OPENED -> copy(front = event.activity, known = true)
        ScreenEvent.Type.CLOSED -> if (event.activity == front) copy(front = "") else this
        ScreenEvent.Type.SCREEN_ON -> copy(on = true)
        ScreenEvent.Type.SCREEN_OFF -> copy(on = false)
    }
}

/** Milliseconds used in a day. [untracked] is session time Android gave no evidence for. */
@Serializable
data class Used(val apps: Map<String, Long> = emptyMap(), val device: Long = 0, val untracked: Long = 0) {
    operator fun plus(other: Used) = Used(
        (apps.keys + other.apps.keys).associateWith { (apps[it] ?: 0) + (other.apps[it] ?: 0) },
        device + other.device, untracked + other.untracked)
}

/**
 * A child's use on each day up to today, oldest first. [first] is the first day with any record. Quiet days after it
 * count as no use, and earlier ones say nothing.
 */
data class Trend(val days: List<Pair<LocalDate, Used>>, val first: LocalDate?) {
    val total get() = days.fold(Used()) { sum, (_, used) -> sum + used }

    /** Leaves out today, which is not over. Null until a recorded day has ended. */
    val average get() = days.dropLast(1).filter { (date, _) -> first != null && date >= first }
        .takeIf { it.isNotEmpty() }?.let { ended -> ended.sumOf { it.second.device } / ended.size }
}

@Serializable
data class Day(val date: String, val zone: String) {
    val end get() = LocalDate.parse(date).plusDays(1).atStartOfDay(ZoneId.of(zone)).toInstant().toEpochMilli()
}

/** One use of an app. [time] leaves out short moments away from it and always adds up to the day's total. */
@Serializable
data class Stretch(val child: String, val day: String, val pkg: String, val approved: Boolean, val start: Reading,
    val time: Long = 0, val away: Long = 0)

/** Where measuring stopped, so a restarted process continues without losing or repeating time. */
@Serializable
data class Mark(val child: String, val deadline: Long, val at: Reading, val screen: Screen = Screen(), val open: Stretch? = null) {
    fun measures(session: Session) = child == session.id && deadline == session.deadline && at.boot == session.boot
}

private const val CLOCK_CHANGE = 60_000L
private const val EVENT_SHIFT = 5_000L
private const val DAYS_KEPT = 31
// Moving between two screens of one app leaves a short moment without either.
private const val SAME_USE = 1_000L
private const val USES_KEPT = 500

@Serializable
data class UsageLog(
    val day: Day? = null,
    val clock: Reading? = null,
    val held: Boolean = false,
    val mark: Mark? = null,
    val children: Map<String, Map<String, Used>> = emptyMap(),
    val extras: Map<String, Map<String, Amounts>> = emptyMap(),
    /** Uses that ended and still have to be written to the history. */
    val finished: List<Stretch> = emptyList()
) {
    fun used(child: String) = children[child]?.get(day?.date) ?: Used()
    fun extra(child: String) = extras[child]?.get(day?.date) ?: Amounts()

    /** The last [length] days, ending with the current one. Call [at] first. */
    fun trend(child: String, length: Int): Trend {
        val last = LocalDate.parse(day!!.date)
        val recorded = children[child].orEmpty()
        return Trend((length - 1L downTo 0L).map { last.minusDays(it) }.map { it to (recorded[it.toString()] ?: Used()) },
            recorded.keys.minOrNull()?.let(LocalDate::parse))
    }

    /** Gives a child extra time for the current day. Call [at] first. */
    fun give(child: String, extra: Amounts): UsageLog {
        if (day == null) return this
        val days = extras[child].orEmpty() + (day.date to extra(child) + extra)
        return copy(extras = extras + (child to days.recent()))
    }

    fun takeBack(child: String): UsageLog {
        val days = extras[child].orEmpty() - day?.date.orEmpty()
        return copy(extras = if (days.isEmpty()) extras - child else extras + (child to days))
    }

    fun spent(child: Profile) = unmeasured(child.id).copy(used = used(child.id).amounts(child), extra = extra(child.id))

    /** Today without any measured use. Call [at] first. */
    fun unmeasured(child: String) = Spent(child, LocalDate.parse(day!!.date), null, null, held = held)

    /**
     * Moves to a new day at local midnight. A manual clock change holds the current day until Android sets the
     * time or a parent confirms it. An earlier clock or another time zone never starts or repeats a day.
     */
    fun at(now: Reading): UsageLog {
        val changed = clock != null && now.shiftSince(clock) > CLOCK_CHANGE
        val hold = (held || changed) && !now.automatic
        val next = Day(now.date, now.zone)
        val current = if (day == null || !hold && now.wall >= day.end && next.date > day.date) next else day
        return copy(day = current, clock = now, held = hold)
    }

    /** The day for something that happened at [time]. Never after the current day, so a clock moved forward adds no days. */
    fun dayOf(time: Reading, now: Reading) = minOf(time.date, at(now).day!!.date)

    fun confirmDate(now: Reading) = copy(held = false, clock = now).at(now)

    /** Starts measuring a child's session with [screen] showing, or continues it after a restart. */
    fun begin(child: String, deadline: Long, now: Reading, screen: Screen = Screen()): UsageLog {
        val same = mark != null && mark.child == child && mark.deadline == deadline && mark.at.boot == now.boot
        return if (same) at(now) else close().at(now).copy(mark = Mark(child, deadline, now, screen))
    }

    /** Ends the open use, because the session stopped or moved to another child. */
    fun close() = if (mark?.open == null) this else copy(mark = mark.copy(open = null), finished = finished.with(mark.open))

    private fun List<Stretch>.with(more: Stretch) = (this + more.copy(away = 0)).takeLast(USES_KEPT)

    /**
     * Counts the time since the mark. [events] is null when Android would not report usage.
     * [ignored] apps never count. Others count towards the device, and [approved] ones also on their own.
     */
    fun follow(events: List<ScreenEvent>?, until: Reading, ignored: Set<String>, approved: Set<String>): UsageLog {
        if (mark == null || until.elapsed <= mark.at.elapsed) return this
        val from = mark.at
        var screen = mark.screen
        var used = Used()
        var open = mark.open
        var finished = finished
        fun end() {
            open?.let { finished = finished.with(it) }
            open = null
        }
        fun away(time: Long) {
            open = open?.let { it.copy(away = it.away + time) }
            if ((open?.away ?: 0) > SAME_USE) end()
        }
        fun count(time: Long, since: Long) {
            if (!screen.known) {
                used += Used(untracked = time.coerceAtLeast(0))
                away(time.coerceAtLeast(0))
                return
            }
            if (time <= 0) return
            val pkg = screen.front.substringBefore('/')
            if (!screen.on || pkg.isEmpty() || pkg in ignored) return away(time)
            used += Used(if (pkg in approved) mapOf(pkg to time) else emptyMap(), time)
            val date = day?.date.orEmpty()
            if (open?.pkg != pkg || open?.day != date) end()
            val current = open ?: Stretch(mark.child, date, pkg, pkg in approved, from.earlier(-since))
            open = current.copy(time = current.time + time, away = 0)
        }
        val span = until.elapsed - from.elapsed
        if (events == null) {
            used = Used(untracked = span)
            away(span)
        }
        // Event times follow the clock, so they cannot be placed when it changes.
        else if (until.shiftSince(from) > EVENT_SHIFT) {
            count(span, 0)
            screen = Screen(known = false)
        } else {
            var last = from.wall
            events.filter { it.time >= from.wall && it.time < until.wall }.sortedBy { it.time }.forEach {
                count(it.time - last, last - from.wall)
                last = it.time
                screen = screen.after(it)
            }
            count(until.wall - last, last - from.wall)
        }
        return add(mark.child, used).at(until)
            .copy(mark = mark.copy(at = until, screen = screen, open = open), finished = finished)
    }

    /** Settles an unknown screen when Kids Zone itself is showing. */
    fun atHome() = if (mark?.screen?.known == false) copy(mark = mark.copy(screen = Screen())) else this

    private fun add(child: String, used: Used): UsageLog {
        if (day == null || used == Used()) return this
        val days = children[child].orEmpty()
        val updated = days + (day.date to (days[day.date] ?: Used()) + used)
        return copy(children = children + (child to updated.recent()))
    }

    private fun <T> Map<String, T>.recent(): Map<String, T> {
        val kept = keys.sorted().takeLast(DAYS_KEPT)
        return filterKeys { it in kept }
    }

    fun forget(child: String) = copy(children = children - child, extras = extras - child, mark = mark?.takeIf { it.child != child },
        finished = finished.filter { it.child != child })
}

/** Starts a new log when the saved one is damaged, because parent controls and the session timer both read it. */
fun readUsage(saved: String?, report: (Exception) -> Unit): UsageLog = try {
    saved?.let { Json.decodeFromString<UsageLog>(it) } ?: UsageLog()
} catch (e: IllegalArgumentException) {
    report(e)
    UsageLog()
}

/** Runs work the session can do without. A failure here must not stop the timer that enforces the rules. */
suspend fun optional(report: (Exception) -> Unit, block: suspend () -> Unit) = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    report(e)
}
