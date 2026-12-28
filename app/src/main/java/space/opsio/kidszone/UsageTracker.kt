package space.opsio.kidszone

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.os.Process
import android.os.SystemClock
import android.provider.Settings.Global
import android.util.Log
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

fun Zone.reading() = Reading(System.currentTimeMillis(), ZoneId.systemDefault().id, SystemClock.elapsedRealtime(), boot(),
    Global.getInt(contentResolver, Global.AUTO_TIME, 0) == 1)

@Suppress("DEPRECATION")
fun Zone.usageAccess() = getSystemService(AppOpsManager::class.java)
    .unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName) == AppOpsManager.MODE_ALLOWED

/** Null when access is off or Android will not answer. */
@Suppress("DEPRECATION")
private fun Zone.screenEvents(from: Long, until: Long): List<ScreenEvent>? {
    if (!usageAccess()) return null
    val events = getSystemService(UsageStatsManager::class.java).queryEvents(from, until) ?: return null
    val event = UsageEvents.Event()
    return buildList {
        while (events.getNextEvent(event)) {
            val type = when (event.eventType) {
                UsageEvents.Event.ACTIVITY_RESUMED -> ScreenEvent.Type.OPENED
                UsageEvents.Event.ACTIVITY_PAUSED -> ScreenEvent.Type.CLOSED
                UsageEvents.Event.SCREEN_INTERACTIVE -> ScreenEvent.Type.SCREEN_ON
                UsageEvents.Event.SCREEN_NON_INTERACTIVE -> ScreenEvent.Type.SCREEN_OFF
                else -> continue
            }
            add(ScreenEvent(event.timeStamp, type, "${event.packageName}/${event.className}"))
        }
    }
}

private fun Zone.unmeasured(child: Profile) = Spent(child.id, ZonedDateTime.now().dayOfWeek, null, null)

/** What the child has used so far, or unmeasured when nobody has looked yet. */
fun Zone.spentBy(child: Profile) = spent.value?.takeIf { it.child == child.id } ?: unmeasured(child)

/** Apps whose time never counts for this child. */
private fun Zone.ignored(child: Profile) = owner.phonePackages() - child.apps.keys + packageName

suspend fun Zone.beginUsage(session: Session) = optional({ Log.e(TAG, diagnostics(it)) }) {
    changeUsage { it.begin(session.id, session.deadline, reading()) }
}

/**
 * Updates [Zone.spent] up to this moment without saving it. Any failure counts as unmeasured, which closes apps
 * with a daily limit instead of giving them free time.
 */
suspend fun Zone.measure(child: Profile, session: Session) {
    val before = spent.value
    spent.value = try {
        withContext(Dispatchers.IO) {
            val log = usage.first()
            val now = reading()
            val events = log.mark?.takeIf { it.measures(session) }?.let { screenEvents(it.at.wall, now.wall) }
            if (events == null) return@withContext unmeasured(child)
            val ignored = ignored(child)
            val live = log.follow(events, now, ignored, child.apps.keys)
            val front = live.mark!!.screen.takeIf { it.on }?.front?.substringBefore('/')
            Spent(child.id, LocalDate.parse(live.day!!.date).dayOfWeek, live.used(child.id).amounts(child),
                front?.takeIf { it.isNotEmpty() && it !in ignored })
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        if (before?.used != null) Log.e(TAG, diagnostics(e))
        unmeasured(child)
    }
}

/** Measures one child's session. */
class UsageTracker(private val zone: Zone, private val session: Session, private val child: Profile) {
    private var next = 0L

    private suspend fun attempt(block: suspend () -> Unit) = optional({ Log.e(TAG, diagnostics(it)) }, block)

    suspend fun start() = zone.beginUsage(session)

    /** Leaves out the last seconds because Android can report events late. The next check counts them. */
    suspend fun check() {
        val elapsed = SystemClock.elapsedRealtime()
        if (elapsed < next) return
        next = elapsed + 15_000
        attempt {
            if (zone.usage.first().mark?.measures(session) != true) start()
            save(zone.reading().earlier(5_000))
        }
    }

    suspend fun finish() = withContext(NonCancellable) { attempt { save(zone.reading()) } }

    private suspend fun save(now: Reading) = withContext(Dispatchers.IO) {
        // A delayed restart must not count what happens after the session.
        val until = now.earlier((now.elapsed - session.deadline).coerceAtLeast(0))
        val mark = zone.usage.first().mark?.takeIf { it.measures(session) } ?: return@withContext
        if (until.elapsed <= mark.at.elapsed) return@withContext
        val events = zone.screenEvents(mark.at.wall, until.wall)
        val ignored = zone.ignored(child)
        zone.changeUsage { it.follow(events, until, ignored, child.apps.keys) }
    }
}
