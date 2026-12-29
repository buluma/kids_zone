package space.opsio.kidszone

import android.app.ActivityManager
import android.app.ActivityManager.RunningAppProcessInfo
import android.app.ApplicationExitInfo
import android.app.NotificationManager
import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import java.util.UUID
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

enum class Ending { PARENT, TIME, REBOOT }

/** What the history records. It never holds a PIN, a code or anything a child typed. */
@Serializable
sealed interface Happening

@Serializable @SerialName("session.started")
data class SessionStarted(val minutes: Int, val managed: Boolean, val automatic: Boolean = false) : Happening

@Serializable @SerialName("session.switched")
data class SessionSwitched(val from: String, val to: String) : Happening

@Serializable @SerialName("session.ended")
data class SessionEnded(val how: Ending) : Happening

@Serializable @SerialName("app.used")
data class AppUsed(val pkg: String, val time: Long, val approved: Boolean) : Happening

@Serializable @SerialName("app.refused")
data class AppRefused(val pkg: String, val reason: Reason, val window: String? = null) : Happening

@Serializable @SerialName("app.closed")
data class AppsClosed(val apps: Set<String>, val reason: Reason, val window: String? = null) : Happening

@Serializable @SerialName("extra.given")
data class ExtraGiven(val extra: Amounts, val duringSession: Boolean) : Happening

@Serializable @SerialName("extra.removed")
data object ExtraRemoved : Happening

@Serializable @SerialName("pin.failed")
data class PinFailed(val credential: String, val locked: Boolean) : Happening

@Serializable @SerialName("emergency.opened")
data object EmergencyOpened : Happening

@Serializable @SerialName("access.changed")
data class AccessChanged(val usage: Boolean, val alerts: Boolean, val managed: Boolean) : Happening

@Serializable @SerialName("lock.restored")
data object LockRestored : Happening

/** [shift] is how far the clock moved apart from real time, negative when it moved back. */
@Serializable @SerialName("clock.held")
data class ClockHeld(val shift: Long) : Happening

@Serializable @SerialName("clock.settled")
data class ClockSettled(val automatic: Boolean) : Happening

@Serializable @SerialName("device.booted")
data object DeviceBooted : Happening

@Serializable @SerialName("app.exited")
data class AppExited(val reason: String) : Happening

/** Events that waited too long for the family server, so a gap there can be explained. */
@Serializable @SerialName("events.dropped")
data class EventsDropped(val count: Int) : Happening

@Serializable @SerialName("error")
data class Failure(val trace: String) : Happening

private fun Reason.because(window: String?) = when (this) {
    Reason.WINDOW -> window ?: "Closed at this time"
    Reason.BLOCKED -> "Paused by a parent"
    Reason.UNAPPROVED -> "Needs review"
    Reason.USAGE_UNKNOWN -> "App time not measured"
    Reason.SESSION -> "Time was up"
    Reason.APP_BUDGET, Reason.CATEGORY_BUDGET, Reason.DEVICE_BUDGET -> "Daily limit reached"
    Reason.ALLOWED -> "Allowed"
}

/** Tells a parent what happened. [label] names an app and [name] a child. */
fun Happening.describe(label: (String) -> String, name: (String) -> String): String = when (this) {
    is SessionStarted -> "Session started ${if (automatic) "automatically " else ""}• $minutes min"
    is SessionSwitched -> "Session moved from ${name(from)} to ${name(to)}"
    is SessionEnded -> "Session ended • " + when (how) {
        Ending.PARENT -> "By a parent"
        Ending.TIME -> "Time was up"
        Ending.REBOOT -> "The device restarted"
    }
    is AppUsed -> "${label(pkg)} • ${duration(time)}" + if (approved) "" else " • not approved"
    is AppRefused -> "Tried to open ${label(pkg)} • ${reason.because(window)}"
    is AppsClosed -> "Closed ${apps.joinToString { label(it) }} • ${reason.because(window)}"
    is ExtraGiven -> "Extra time given • ${extra.describe(label)}"
    ExtraRemoved -> "Today's extra time removed"
    is PinFailed -> when (credential) {
        PARENT -> "Wrong parent PIN"
        RECOVERY -> "Wrong recovery code"
        else -> "Wrong child PIN"
    } + if (locked) " • Locked for two minutes" else ""
    EmergencyOpened -> "Emergency dialer opened"
    is AccessChanged -> listOf("Usage access " + if (usage) "on" else "off", "Alerts " + if (alerts) "on" else "off",
        if (managed) "Managed" else "Supervised").joinToString(" • ")
    LockRestored -> "Kids Zone locked the device again"
    is ClockHeld -> "Clock changed by ${duration(abs(shift))} • Day held"
    is ClockSettled -> if (automatic) "Automatic time is on again" else "Date confirmed by a parent"
    DeviceBooted -> "Device started"
    is AppExited -> "Kids Zone stopped • $reason"
    is EventsDropped -> "$count events were deleted before the family server got them"
    is Failure -> "Something went wrong • ${trace.lineSequence().first().substringAfterLast('.')}"
}

/** [day] is the day the time counts towards, which can lag behind the clock in [at] while a day is held. */
@Entity(indices = [Index("id", unique = true), Index("day")])
data class Event(
    val id: String,
    val type: String,
    val child: String?,
    val day: String,
    val at: String,
    val data: String,
    @PrimaryKey(autoGenerate = true) val seq: Long = 0,
    /** Whether the family server has it. */
    @ColumnInfo(defaultValue = "0") val sent: Boolean = false
) {
    /** Null when another version of Kids Zone wrote something this one does not know. */
    fun what(): Happening? = try {
        Json.decodeFromString<Happening>(data)
    } catch (_: IllegalArgumentException) {
        null
    }

    fun reading() = Json.decodeFromString<Reading>(at)
}

fun event(child: String?, what: Happening, id: String, at: Reading, day: String): Event {
    val data = Json.encodeToJsonElement(Happening.serializer(), what)
    return Event(id, data.jsonObject.getValue("type").jsonPrimitive.content, child, day, Json.encodeToString(at), data.toString())
}

/** Always the same id for the same use, so writing it again after a crash changes nothing. */
fun Stretch.event() = event(child, AppUsed(pkg, time, approved), "used:${start.boot}:${start.elapsed}:$child:$pkg", start, day)

@Dao
interface Events {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun add(events: List<Event>)

    /**
     * Counts days and not hours, so moving the clock forward does not empty the history. While the device is
     * [paired], events the server does not have yet stay longer.
     */
    @Query("DELETE FROM Event WHERE (sent OR NOT :paired) AND day NOT IN (SELECT DISTINCT day FROM Event ORDER BY day DESC LIMIT 31)")
    suspend fun prune(paired: Boolean)

    @Query("DELETE FROM Event WHERE day NOT IN (SELECT DISTINCT day FROM Event ORDER BY day DESC LIMIT 90)")
    suspend fun pruneUnsent(): Int

    @Query("SELECT * FROM Event WHERE NOT sent ORDER BY seq LIMIT :limit")
    suspend fun unsent(limit: Int): List<Event>

    @Query("SELECT count(*) FROM Event WHERE NOT sent")
    suspend fun waiting(): Int

    @Query("UPDATE Event SET sent = 1 WHERE seq IN (:events)")
    suspend fun sent(events: List<Long>)

    @Query("UPDATE Event SET sent = 0")
    suspend fun unsendAll()

    @Query("SELECT DISTINCT day FROM Event WHERE child = :child OR child IS NULL OR instr(data, :child) ORDER BY day DESC LIMIT 31")
    suspend fun days(child: String): List<String>

    /** Includes events of the whole device and sessions that moved from or to this child. */
    @Query("SELECT * FROM Event WHERE day = :day AND (child = :child OR child IS NULL OR instr(data, :child)) ORDER BY seq DESC LIMIT :limit")
    suspend fun on(day: String, child: String, limit: Int): List<Event>

    @Query("SELECT * FROM Event WHERE type = :type ORDER BY seq DESC LIMIT 1")
    suspend fun last(type: String): Event?

    @Query("DELETE FROM Event WHERE child = :child OR instr(data, :child)")
    suspend fun forget(child: String)
}

@Database(entities = [Event::class], version = 2, exportSchema = false)
abstract class History : RoomDatabase() {
    abstract fun events(): Events
}

fun openHistory(context: Context, name: String = "history") = Room.databaseBuilder(context, History::class.java, name)
    .addMigrations(object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) = db.execSQL("ALTER TABLE Event ADD COLUMN sent INTEGER NOT NULL DEFAULT 0")
    }).build()

private suspend fun Zone.write(events: List<Event>) = withContext(Dispatchers.IO) {
    history.add(events)
    val paired = family.first().paired
    history.prune(paired)
    val dropped = history.pruneUnsent()
    if (dropped > 0) note(null, EventsDropped(dropped))
    if (paired && events.isNotEmpty() && history.waiting() > 0) requestSync()
}

/**
 * Records something without making the caller wait. A failure is logged and never reaches the caller, because
 * the history must not stop a rule, the lock or a parent exit. An event with a known [id] is recorded once.
 */
fun Zone.note(child: String?, what: Happening, id: String = UUID.randomUUID().toString(), at: Reading = reading()) {
    notes.launch {
        optional({ Log.e(TAG, diagnostics(it)) }) { write(listOf(event(child, what, id, at, usage.first().at(at).day!!.date))) }
    }
}

/** An id that repeats within a minute, for things that can happen many times in a row. */
fun Zone.eachMinute(what: String) = "$what:${boot()}:${SystemClock.elapsedRealtime() / 60_000}"

/** Logs a failure and records it once an hour. */
fun Zone.report(e: Exception) {
    val trace = diagnostics(e)
    Log.e(TAG, trace)
    note(null, Failure(trace), "error:${boot()}:${SystemClock.elapsedRealtime() / 3_600_000}:${trace.hashCode()}")
}

/** Records how a session ended. Only the first call for a session counts. */
fun Zone.noteEnd(session: Session) {
    if (!session.timed) return
    note(session.id, SessionEnded(when {
        session.boot != boot() -> Ending.REBOOT
        left(session) == 0L -> Ending.TIME
        else -> Ending.PARENT
    }), "ended:${session.boot}:${session.deadline}")
    syncSoon()
}

/** Moves finished uses from the usage log to the history. They stay in the log until the history has them. */
suspend fun Zone.recordUses() {
    val finished = usage.first().finished
    if (finished.isEmpty()) return
    write(finished.map { it.event() })
    changeUsage { it.copy(finished = it.finished - finished.toSet()) }
}

/** Records lost or returned permissions. */
fun Zone.noteAccess() {
    val now = AccessChanged(usageAccess(), getSystemService(NotificationManager::class.java).areNotificationsEnabled(), owner.dedicated)
    if (now == access) return
    access = now
    notes.launch {
        optional({ Log.e(TAG, diagnostics(it)) }) {
            if (history.last("access.changed")?.what() != now) note(null, now)
        }
    }
}

/** Records what happened while Kids Zone was not running. */
fun Zone.noteStart() {
    noteAccess()
    val now = reading()
    note(null, DeviceBooted, "booted:${now.boot}", now.earlier(now.elapsed))
    notes.launch {
        optional({ Log.e(TAG, diagnostics(it)) }) {
            settings.first().session?.takeIf { it.boot != now.boot }?.let(::noteEnd)
            val exits = getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(null, 0, 0)
            val log = usage.first()
            // Syncing starts Kids Zone in the background, and Android stopping it there again means nothing.
            write(exits.filter { it.importance < RunningAppProcessInfo.IMPORTANCE_CACHED || it.failed() }.map {
                val ago = now.wall - it.timestamp
                // Time since boot is unknown when Kids Zone stopped before the last restart.
                val at = if (ago <= now.elapsed) now.earlier(ago) else Reading(it.timestamp, now.zone, 0, -1, now.automatic)
                event(null, AppExited(it.cause()), "exited:${it.timestamp}:${it.pid}", at, log.dayOf(at, now))
            })
        }
    }
}

private fun ApplicationExitInfo.failed() =
    reason in listOf(ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE, ApplicationExitInfo.REASON_ANR)

private fun ApplicationExitInfo.cause() = when (reason) {
    ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE -> "It crashed"
    ApplicationExitInfo.REASON_ANR -> "It stopped responding"
    ApplicationExitInfo.REASON_LOW_MEMORY -> "Android needed memory"
    ApplicationExitInfo.REASON_USER_REQUESTED -> "Stopped from Android settings or updated"
    ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "A permission changed"
    else -> "Stopped by Android ($reason)"
}
