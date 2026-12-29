package space.opsio.kidszone

import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.text.format.DateFormat
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

/** Tells Kids Zone that a session started by itself. */
const val STARTED = "started"

/**
 * A weekly time when a session starts without a parent, on managed devices only.
 * When [end] is not after [start], it runs past midnight and still belongs to the day it starts.
 */
@Serializable
data class AutoStart(
    val child: String,
    val days: Set<DayOfWeek>,
    @Serializable(with = LocalTimeSerializer::class) val start: LocalTime,
    @Serializable(with = LocalTimeSerializer::class) val end: LocalTime,
    /** The last day a parent ended this time early. It does not start again on that day. */
    @Serializable(with = LocalDateSerializer::class) val done: LocalDate? = null
) {
    fun spans(now: ZonedDateTime) = spans(days, start, end, now)

    fun complete(children: Set<String>): Boolean {
        val minutes = Duration.between(start, end).toMinutes()
        return child in children && days.isNotEmpty() && (if (minutes > 0) minutes else minutes + 24 * 60) <= LONGEST_MINUTES
    }
}

data class Automatic(val start: AutoStart, val span: Span)

private fun Settings.planned(now: ZonedDateTime) = starts
    .flatMap { start -> start.spans(now).filter { it.day != skipped && it.day != start.done }.map { Automatic(start, it) } }
    .sortedBy { it.span.from }

/** The session that should be running now. The last minute is not worth a new session. */
fun Settings.automatic(now: ZonedDateTime) =
    planned(now).firstOrNull { it.span.covers(now) && Duration.between(now, it.span.until) >= Duration.ofMinutes(1) }

fun Settings.nextAutomatic(now: ZonedDateTime) = planned(now).firstOrNull { it.span.from.isAfter(now) }

/** Keeps what is running now from starting again after a parent exit. */
fun Settings.endAutomatic(now: ZonedDateTime) = copy(starts = starts.map { start ->
    start.spans(now).firstOrNull { it.covers(now) }?.let { start.copy(done = it.day) } ?: start
})

fun Settings.continueAutomatic() = copy(starts = starts.map { it.copy(done = null) })

/** Like [automatic], but null while the clock cannot be trusted, because moving it could start extra sessions. */
fun Settings.dueStart(now: ZonedDateTime, log: UsageLog, reading: Reading): Automatic? {
    val today = log.at(reading)
    if (today.held || now.toLocalDate() < LocalDate.parse(today.day!!.date)) return null
    return automatic(now)
}

/**
 * Starts the session that is due and returns its child, or null when nothing should start now. Always finishes, even
 * if the caller is cancelled, because a saved session without its timer would leave the device unlocked.
 */
suspend fun Zone.startAutomatic(): Profile? = withContext(NonCancellable) {
    val before = settings.first()
    if (!owner.dedicated || before.starts.isEmpty() || before.session?.let { left(it) > 0 } == true) return@withContext null
    val now = ZonedDateTime.now()
    val due = before.dueStart(now, usage.first(), reading()) ?: return@withContext null
    val child = profiles().find { it.id == due.start.child } ?: return@withContext null
    if (owner.inCall || !atHome && owner.emergencyOpen(child)) return@withContext null
    val length = Duration.between(now, due.span.until).toMillis()
    val session = Session(child.id, boot(), SystemClock.elapsedRealtime() + length, length)
    var started = false
    change {
        // A parent or another caller may have been faster.
        started = it.session == before.session && it.starts == before.starts && it.skipped == before.skipped
        if (started) it.copy(session = session, managed = true) else it
    }
    if (!started) return@withContext null
    startForegroundService(Intent(this@startAutomatic, SessionTimer::class.java))
    owner.prepare(child)
    before.session?.let(::noteEnd)
    note(child.id, SessionStarted(((length + 59_999) / 60_000).toInt(), managed = true, automatic = true))
    beginUsage(session, currentScreen())
    child
}

/** Starts what is due while Kids Zone may not be on screen, then waits for the next one. */
suspend fun Zone.followStarts() {
    if (startAutomatic() != null) {
        // The session timer opens Kids Zone as soon as someone unlocks the screen.
        if (!owner.screenLocked) startActivity(Intent(this, MainActivity::class.java).putExtra(STARTED, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            ActivityOptions.makeBasic().setLockTaskEnabled(true).toBundle())
    }
    setStartAlarm()
}

suspend fun Zone.setStartAlarm() {
    val settings = settings.first()
    val now = ZonedDateTime.now()
    val running = settings.session?.let { left(it) > 0 } == true
    val next = when {
        !owner.dedicated -> null
        // A call or an untrusted clock can hold back a start that is due.
        !running && settings.automatic(now) != null -> now.plusMinutes(1)
        else -> settings.nextAutomatic(now)?.span?.from
    }
    val wake = PendingIntent.getBroadcast(this, 0, Intent(this, StartReceiver::class.java), PendingIntent.FLAG_IMMUTABLE)
    if (next == null) getSystemService(AlarmManager::class.java).cancel(wake)
    else setExactAlarm(AlarmManager.RTC_WAKEUP, next.toInstant().toEpochMilli(), wake)
}

/** Runs at each start, and when a restart, an update or a clock change makes the alarm for it wrong. */
class StartReceiver : BroadcastReceiver() {
    // Not exported, and starting too often does nothing, so the reason for waking up does not matter.
    @SuppressLint("UnsafeProtectedBroadcastReceiver")
    override fun onReceive(context: Context, intent: Intent) {
        val zone = context.applicationContext as Zone
        val result = goAsync()
        zone.notes.launch(Dispatchers.Main) {
            try {
                optional(zone::report) { zone.followStarts() }
            } finally {
                result.finish()
            }
        }
    }
}

/** Locks a managed device without a parent having to start a session. Continues the time a parent ended, if it is still on. */
suspend fun MainActivity.lockUntilNext(child: String) {
    update { it.continueAutomatic().copy(session = Session(child, zone.boot(), 0), managed = true) }
    page = "locked"
    refresh()
}

private fun Context.clock(time: ZonedDateTime) = DateFormat.getTimeFormat(this).format(Date.from(time.toInstant()))

fun Span.describe(context: Context) = "${day.dayOfWeek.short()} ${context.clock(from)} to ${context.clock(until)}"

@Composable
fun AutomaticStarts(host: MainActivity, edit: () -> Unit) = with(host) {
    Text("Automatic start", style = MaterialTheme.typography.titleLarge)
    if (!zone.owner.dedicated) {
        Text("Sessions can start by themselves only on a managed device.")
        return@with
    }
    val prefs = state!!
    val now = ZonedDateTime.now()
    val today = now.toLocalDate()
    fun name(automatic: Automatic) = profiles.find { it.id == automatic.start.child }?.name.orEmpty()
    val ended = prefs.continueAutomatic().automatic(now)
    val next = prefs.nextAutomatic(now)
    if (prefs.starts.isEmpty()) Text("Start sessions at set times without a parent. The device stays locked in between.")
    if (next != null) Text("Next • ${name(next)} • ${next.span.describe(host)}")
    if (ended != null) Action("Continue for ${name(ended)} until ${clock(ended.span.until)}", !busy) { work { lockUntilNext(ended.start.child) } }
    else if (next != null) Action("Lock until then", !busy) { work { lockUntilNext(next.start.child) } }
    if (prefs.skipped == today) {
        Text("Nothing starts by itself today.")
        TextButton({ work { update { it.copy(skipped = null).endAutomatic(ZonedDateTime.now()) }; zone.setStartAlarm() } }) { Text("Undo skip") }
    } else if (listOfNotNull(ended, next).any { it.span.day == today })
        TextButton({ work { update { it.copy(skipped = LocalDate.now()) }; zone.setStartAlarm() } }) { Text("Skip today") }
    TextButton(edit, enabled = profiles.isNotEmpty()) { Text("Change automatic start") }
}

@Composable
fun StartEditor(host: MainActivity, done: () -> Unit) = with(host) {
    var draft by remember { mutableStateOf(state!!.starts) }
    var pin by remember { mutableStateOf("") }
    fun replace(index: Int, start: AutoStart) { draft = draft.mapIndexed { i, old -> if (i == index) start else old } }
    val leave = rememberEditorExit(draft != state!!.starts, busy, done)
    Panel("Automatic start") {
        Text("A session starts at the first time and ends at the second. Afterwards the device stays locked until the next one or a parent exit. Rules and daily limits still apply.")
        draft.forEachIndexed { index, start ->
            Card(shape = RoundedCornerShape(22.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        profiles.forEach { child ->
                            FilterChip(child.id == start.child, { replace(index, start.copy(child = child.id)) }, { Text(child.name) })
                        }
                    }
                    DayChips(start.days) { replace(index, start.copy(days = it)) }
                    Row {
                        TimeButton(host, "From", start.start) { replace(index, start.copy(start = it)) }
                        TimeButton(host, "To", start.end) { replace(index, start.copy(end = it)) }
                    }
                    if (start.end <= start.start) Text("Ends the next day")
                    TextButton({ draft = draft.filterIndexed { i, _ -> i != index } }) { Text("Remove this start") }
                }
            }
        }
        TextButton({
            draft = draft + AutoStart(profiles.first().id, DayOfWeek.entries.toSet(), LocalTime.of(15, 0), LocalTime.of(18, 0))
        }) { Text("Add a start") }
        if (draft.size > 1) Text("If two overlap, the earlier one runs to its end first.")
        val children = profiles.map { it.id }.toSet()
        val complete = draft.all { it.complete(children) }
        if (!complete) Text("Give every start a child, at least one day and no more than 12 hours.")
        Field("Confirm parent PIN", pin, true, true) { pin = it }
        Action("Save automatic start", !busy && complete && pin.isNotEmpty()) {
            work {
                if (!authenticate(pin, state!!.pin, PARENT)) return@work
                // A time that is already on waits for the parent, so saving does not lock them out.
                update { it.copy(starts = draft).continueAutomatic().endAutomatic(ZonedDateTime.now()) }
                zone.setStartAlarm()
                done()
            }
        }
        TextButton(leave) { Text("Cancel") }
    }
}
