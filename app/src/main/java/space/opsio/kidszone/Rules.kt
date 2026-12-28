package space.opsio.kidszone

import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalTime
import java.time.ZonedDateTime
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
    val apps: Set<String> = emptySet()
)

/** Milliseconds for the whole device, each category and each app. A missing limit means no limit. */
@Serializable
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
        Reason.APP_BUDGET, Reason.CATEGORY_BUDGET, Reason.DEVICE_BUDGET -> "No time left today"
    }
}

@Serializable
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
        closed.forEach { window ->
            window.activeUntil(now)?.let { return Decision(Reason.WINDOW, 0, window.name, it) }
        }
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

private fun Window.activeUntil(now: ZonedDateTime) =
    occurrences(now).firstOrNull { (from, until) -> !now.isBefore(from) && now.isBefore(until) }?.second

private fun Window.nextStart(now: ZonedDateTime) =
    occurrences(now).firstOrNull { (from, _) -> from.isAfter(now) }?.let { (from, _) -> Duration.between(now, from).toMillis() }

// Budgets need usage tracking, which does not exist yet. Passing unknown usage keeps an app with a budget closed.
private fun Profile.decide(pkg: String, now: ZonedDateTime) =
    rules.decide(this, Target.App(pkg, apps[pkg]), now, sessionLeft = null, used = null)

/** Approved apps the rules leave open. The caller checks that each one is still the approved installation. */
fun Profile.open(now: ZonedDateTime): Set<String> = apps.keys.filterTo(mutableSetOf()) { decide(it, now).allowed }

/** Milliseconds until the rules close an app that is open now. */
fun Profile.nextClosing(now: ZonedDateTime): Long? = apps.keys.mapNotNull { pkg -> decide(pkg, now).takeIf { it.allowed }?.left }.minOrNull()

fun Profile.windowClosing(pkg: String, now: ZonedDateTime): String? = decide(pkg, now).window
