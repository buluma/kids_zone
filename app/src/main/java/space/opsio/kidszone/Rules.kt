package space.opsio.kidszone

import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import java.util.UUID
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/** What a child is trying to reach. */
sealed interface Target {
    data object Emergency : Target
    data object ParentExit : Target
    data class App(val pkg: String, val installed: Long?) : Target
}

object LocalTimeSerializer : KSerializer<LocalTime> {
    override val descriptor = PrimitiveSerialDescriptor("space.opsio.kidszone.LocalTime", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: LocalTime) = encoder.encodeString(value.toString())
    override fun deserialize(decoder: Decoder): LocalTime = LocalTime.parse(decoder.decodeString())
}

object LocalDateSerializer : KSerializer<LocalDate> {
    override val descriptor = PrimitiveSerialDescriptor("space.opsio.kidszone.LocalDate", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: LocalDate) = encoder.encodeString(value.toString())
    override fun deserialize(decoder: Decoder): LocalDate = LocalDate.parse(decoder.decodeString())
}

/**
 * A weekly bedtime, blocked period or school time. Only [apps] stay available during it.
 * When [end] is not after [start], it runs past midnight and still belongs to the day it starts.
 */
@Serializable
data class Window(
    val name: String,
    val days: Set<DayOfWeek>,
    @Serializable(with = LocalTimeSerializer::class) val start: LocalTime,
    @Serializable(with = LocalTimeSerializer::class) val end: LocalTime,
    val apps: Set<String> = emptySet(),
    val id: String = UUID.randomUUID().toString()
)

/** One run of a weekly time. [day] is the day it starts. */
data class Span(val day: LocalDate, val from: ZonedDateTime, val until: ZonedDateTime) {
    fun covers(now: ZonedDateTime) = !now.isBefore(from) && now.isBefore(until)
}

/** Every run from yesterday, which may still be going on, to the same weekday next week. */
fun spans(days: Set<DayOfWeek>, start: LocalTime, end: LocalTime, now: ZonedDateTime) = (-1L..7L).asSequence()
    .map { now.toLocalDate().plusDays(it) }
    .filter { it.dayOfWeek in days }
    .map { day ->
        val lastDay = if (end > start) day else day.plusDays(1)
        Span(day, day.atTime(start).atZone(now.zone), lastDay.atTime(end).atZone(now.zone))
    }

/**
 * Days that differ from the usual week, such as a holiday. The times in [skipped] do not start on them.
 * [unrestricted] lifts the daily limits. Otherwise [limitsLike] borrows another weekday's limits.
 */
@Serializable
data class SpecialDate(
    val name: String,
    @Serializable(with = LocalDateSerializer::class) val first: LocalDate,
    @Serializable(with = LocalDateSerializer::class) val last: LocalDate,
    val skipped: Set<String> = emptySet(),
    val limitsLike: DayOfWeek? = null,
    val unrestricted: Boolean = false
)

/** Milliseconds for the whole device, each category and each app. A missing limit means no limit. */
@Serializable
data class Amounts(
    val device: Long? = null,
    val categories: Map<String, Long> = emptyMap(),
    val apps: Map<String, Long> = emptyMap()
) {
    operator fun plus(other: Amounts): Amounts {
        fun Map<String, Long>.and(more: Map<String, Long>) = (keys + more.keys).associateWith { (this[it] ?: 0) + (more[it] ?: 0) }
        return Amounts(if (device == null && other.device == null) null else (device ?: 0) + (other.device ?: 0),
            categories.and(other.categories), apps.and(other.apps))
    }
}

enum class Reason {
    ALLOWED, UNAPPROVED, BLOCKED, WINDOW, SESSION, USAGE_UNKNOWN, APP_BUDGET, CATEGORY_BUDGET, DEVICE_BUDGET
}

/**
 * [left] is the time until the earliest limit, zero when denied and null when nothing limits the app.
 * It uses today's budgets, so decide again when the day changes.
 */
data class Decision(val reason: Reason, val left: Long?, val window: String? = null, val until: ZonedDateTime? = null) {
    val allowed get() = reason == Reason.ALLOWED

    /** Tells a child why an app is closed. */
    fun explain(time: (ZonedDateTime) -> String) = when (reason) {
        Reason.ALLOWED -> ""
        Reason.UNAPPROVED -> "Ask a parent to review this app"
        Reason.BLOCKED -> "Paused by a parent"
        Reason.WINDOW -> window + until?.let { " until " + time(it) }.orEmpty()
        Reason.SESSION -> "Time is up"
        Reason.USAGE_UNKNOWN -> "Ask a parent to check usage access"
        Reason.APP_BUDGET -> "App limit reached"
        Reason.CATEGORY_BUDGET -> "Category limit reached"
        Reason.DEVICE_BUDGET -> "Screen time used up today"
    }

    /** Says what just closed an app called [app]. */
    fun notice(app: String) = when (reason) {
        Reason.WINDOW -> "$window has started"
        Reason.APP_BUDGET, Reason.CATEGORY_BUDGET -> "No time left today for $app"
        Reason.DEVICE_BUDGET -> "No screen time left today"
        Reason.USAGE_UNKNOWN -> "App time is not being measured"
        else -> null
    }

    /** Says what will close an app called [app] in a minute. */
    fun warning(app: String) = when (reason) {
        Reason.WINDOW -> "$window starts in one minute"
        Reason.APP_BUDGET, Reason.CATEGORY_BUDGET -> "One minute left today for $app"
        Reason.DEVICE_BUDGET -> "One minute of screen time left today"
        else -> null
    }
}

@Serializable
data class Rules(
    val blocked: Set<String> = emptySet(),
    val windows: List<Window> = emptyList(),
    val unrestricted: Set<DayOfWeek> = emptySet(),
    val budgets: Map<DayOfWeek, Amounts> = emptyMap(),
    val dates: List<SpecialDate> = emptyList()
) {
    /**
     * Checks the rules in order and stops at the first denial.
     * [sessionLeft] is null without a session timer. [used] covers today and is null when usage access is lost.
     * [bonus] holds today's bonus and rollover time, and raises only the budgets it names.
     * [day] picks the budgets and differs from [now] while a clock change holds the day.
     * [held] means the clock was changed by hand, so its date cannot switch weekly times off.
     */
    fun decide(
        profile: Profile,
        target: Target,
        now: ZonedDateTime,
        sessionLeft: Long?,
        used: Amounts?,
        bonus: Amounts = Amounts(),
        day: LocalDate = now.toLocalDate(),
        held: Boolean = false
    ): Decision {
        if (target !is Target.App) return Decision(Reason.ALLOWED, null)
        val pkg = target.pkg
        if (!profile.allows(pkg, target.installed)) return Decision(Reason.UNAPPROVED, 0)
        if (pkg in blocked) return Decision(Reason.BLOCKED, 0)

        val closed = windows.filter { pkg !in it.apps }
        val trusted = !held && now.toLocalDate() >= day
        closed.forEach { window ->
            activeUntil(window, now, trusted)?.let { return Decision(Reason.WINDOW, 0, window.name, it) }
        }
        if (sessionLeft != null && sessionLeft <= 0) return Decision(Reason.SESSION, 0)

        // Without a trusted day or measured use, a special date must not lift the limits.
        val limits = limits(day, special = !held || used != null)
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

        val nextWindow = closed.mapNotNull { nextStart(it, now, trusted) }.minOrNull()
        return Decision(Reason.ALLOWED, listOfNotNull(shortest?.second, sessionLeft, nextWindow).minOrNull())
    }

    /** The special date for a day. When several match, the one that starts last wins, then the one listed last. */
    fun specialDate(day: LocalDate) = dates.filter { day >= it.first && day <= it.last }.sortedBy { it.first }.lastOrNull()

    fun limits(day: LocalDate, special: Boolean = true): Amounts {
        val date = if (special) specialDate(day) else null
        val weekday = date?.limitsLike ?: day.dayOfWeek
        return if (date?.unrestricted == true || weekday in unrestricted) Amounts() else budgets[weekday] ?: Amounts()
    }

    fun withoutWindow(id: String) = copy(windows = windows.filter { it.id != id },
        dates = dates.map { it.copy(skipped = it.skipped - id) })

    /** Only the start of another window can narrow the intersection. Include overnight carry-in. */
    fun firstConflict(approved: Set<String>, now: ZonedDateTime): ZonedDateTime? {
        if (approved.isEmpty() || windows.size < 2) return null
        val end = now.toLocalDate().plusDays(7)
        val runs = windows.flatMap { window ->
            occurrences(window, now, true).filter { it.day < end && it.until > now }.map { it to window }
        }
        val starts = runs.map { (span, _) -> maxOf(span.from, now) }.distinct().sorted()
        return starts.firstOrNull { at ->
            val active = runs.filter { it.first.covers(at) }.map { it.second }
            active.size > 1 && approved.none { pkg -> active.all { pkg in it.apps } }
        }
    }

    fun activeWindows(now: ZonedDateTime) = windows.filter { activeUntil(it, now, true) != null }

    private fun occurrences(window: Window, now: ZonedDateTime, trusted: Boolean) = spans(window.days, window.start, window.end, now)
        .filter { !(trusted && specialDate(it.day)?.skipped?.contains(window.id) == true) }

    private fun activeUntil(window: Window, now: ZonedDateTime, trusted: Boolean) =
        occurrences(window, now, trusted).firstOrNull { it.covers(now) }?.until

    private fun nextStart(window: Window, now: ZonedDateTime, trusted: Boolean) = occurrences(window, now, trusted)
        .firstOrNull { it.from.isAfter(now) }?.let { Duration.between(now, it.from).toMillis() }

    private fun left(reason: Reason, limit: Long?, bonus: Long?, used: Long?) =
        limit?.let { reason to (it + (bonus ?: 0) - (used ?: 0)).coerceAtLeast(0) }
}

/**
 * What a child used today. [day] picks the limits and can lag behind the clock while the day is held.
 * [used] is null when it could not be measured. [front] is the app on screen, or null for Kids Zone or unknown.
 * [extra] is the extra time a parent gave today. [held] is true when the clock cannot be trusted.
 */
data class Spent(val child: String, val day: LocalDate, val used: Amounts?, val front: String?, val extra: Amounts = Amounts(),
    val held: Boolean = false) {
    /** The same day after [time] more of the app on screen. */
    fun ahead(time: Long, profile: Profile): Spent {
        if (used == null || front == null) return this
        val category = profile.groups[front]?.takeIf { it.isNotBlank() }
        fun Map<String, Long>.more(key: String) = this + (key to (this[key] ?: 0) + time)
        return copy(used = Amounts((used.device ?: 0) + time,
            if (category == null) used.categories else used.categories.more(category), used.apps.more(front)))
    }
}

fun Used.amounts(profile: Profile) = Amounts(device, apps.entries
    .filter { profile.groups[it.key]?.isNotBlank() == true }
    .groupingBy { profile.groups.getValue(it.key) }.fold(0L) { sum, app -> sum + app.value }, apps)

fun Profile.decide(pkg: String, installed: Long?, now: ZonedDateTime, spent: Spent, sessionLeft: Long? = null) =
    rules.decide(this, Target.App(pkg, installed), now, sessionLeft, spent.used, spent.extra, spent.day, spent.held)

private fun Profile.decide(pkg: String, now: ZonedDateTime, spent: Spent) = decide(pkg, apps[pkg], now, spent)

/** Approved apps the rules leave open. The caller checks that each one is still the approved installation. */
fun Profile.open(now: ZonedDateTime, spent: Spent): Set<String> =
    apps.keys.filterTo(mutableSetOf()) { decide(it, now, spent).allowed }

/** Milliseconds until the rules can close an app that is open now. */
fun Profile.nextClosing(now: ZonedDateTime, spent: Spent): Long? =
    apps.keys.mapNotNull { pkg -> decide(pkg, now, spent).takeIf { it.allowed }?.left }.minOrNull()

/** Keeps days without limits out of the saved rules. */
fun Rules.withLimits(day: DayOfWeek, limits: Amounts) =
    copy(budgets = if (limits == Amounts()) budgets - day else budgets + (day to limits))

fun Rules.copyLimits(day: DayOfWeek): Rules {
    val limits = budgets[day]
    val days = DayOfWeek.entries
    return copy(budgets = if (limits == null) emptyMap() else days.associateWith { limits },
        unrestricted = if (day in unrestricted) days.toSet() else emptySet())
}

fun Rules.without(pkg: String): Rules = budgets.entries.fold(copy(blocked = blocked - pkg,
    windows = windows.map { it.copy(apps = it.apps - pkg) })) { rules, (day, limits) ->
    rules.withLimits(day, limits.copy(apps = limits.apps - pkg))
}

/** One daily limit and the time left on it. [key] is the category or package. */
data class Limit(val reason: Reason, val key: String, val left: Long)

/** Today's limits, or only the ones that apply to [pkg]. Leaves out limits no approved app can use. */
fun Profile.limitsToday(spent: Spent, pkg: String? = null): List<Limit> {
    val limits = rules.limits(spent.day)
    val packages = if (pkg == null) apps.keys else setOf(pkg)
    fun limit(reason: Reason, key: String, amount: Long, find: (Amounts) -> Long?) =
        Limit(reason, key, (amount + (find(spent.extra) ?: 0) - (spent.used?.let(find) ?: 0)).coerceAtLeast(0))
    return listOfNotNull(limits.device?.let { limit(Reason.DEVICE_BUDGET, "", it, Amounts::device) }) +
        categories(packages).mapNotNull { key -> limits.categories[key]?.let { limit(Reason.CATEGORY_BUDGET, key, it) { it.categories[key] } } } +
        packages.mapNotNull { key -> limits.apps[key]?.let { limit(Reason.APP_BUDGET, key, it) { it.apps[key] } } }
}

fun List<Limit>.extra(time: Long): Amounts {
    fun keys(reason: Reason) = filter { it.reason == reason }.associate { it.key to time }
    return Amounts(time.takeIf { any { it.reason == Reason.DEVICE_BUDGET } }, keys(Reason.CATEGORY_BUDGET), keys(Reason.APP_BUDGET))
}
