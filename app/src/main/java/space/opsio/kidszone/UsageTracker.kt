package space.opsio.kidszone

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.os.Process
import android.os.SystemClock
import android.provider.Settings.Global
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

/** Used when the usage log could not say which day it is. Keeps the last known day and does not trust the clock. */
private fun Zone.unknown(child: Profile) =
    Spent(child.id, spent.value?.day ?: ZonedDateTime.now().toLocalDate(), null, null, held = true)

/** What the child has used so far, or unmeasured when nobody has looked yet. */
fun Zone.spentBy(child: Profile) = spent.value?.takeIf { it.child == child.id } ?: unknown(child)

/** Apps whose time never counts for this child. */
private fun Zone.ignored(child: Profile) = owner.phonePackages() - child.apps.keys + packageName

/** Starts measuring while Kids Zone itself is on screen. */
suspend fun Zone.beginUsage(session: Session, screen: Screen = Screen()) = optional(::report) {
    changeUsage { it.begin(session.id, session.deadline, reading(), screen) }
}

/** What is on screen now, from recent events. Unknown when nothing opened in that time. */
private suspend fun Zone.currentScreen() = withContext(Dispatchers.IO) {
    if (atHome) return@withContext Screen()
    val now = System.currentTimeMillis()
    screenEvents(now - 2 * 3_600_000, now + 1).orEmpty().fold(Screen(known = false), Screen::after)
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
            if (events == null) return@withContext log.at(now).unmeasured(child.id)
            val ignored = ignored(child)
            val live = log.follow(events, now, ignored, child.apps.keys).let { if (atHome) it.atHome() else it }
            val screen = live.mark!!.screen
            if (!screen.known) return@withContext live.unmeasured(child.id)
            val front = screen.takeIf { it.on }?.front?.substringBefore('/')
            live.spent(child).copy(front = front?.takeIf { it.isNotEmpty() && it !in ignored })
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        if (before?.used != null) report(e)
        unknown(child)
    }
}

/** Measures one child's session. */
class UsageTracker(private val zone: Zone, private val session: Session, private val child: Profile) {
    private var next = 0L

    private suspend fun attempt(block: suspend () -> Unit) = optional(zone::report, block)

    /** A missing checkpoint can mean the session is already running with any app on screen. */
    suspend fun start() = attempt {
        if (zone.usage.first().mark?.measures(session) != true) zone.beginUsage(session, zone.currentScreen())
    }

    /** Leaves out the last seconds because Android can report events late. The next check counts them. */
    suspend fun check() {
        val elapsed = SystemClock.elapsedRealtime()
        if (elapsed < next) return
        next = elapsed + 15_000
        attempt {
            start()
            save(zone.reading().earlier(5_000))
            zone.recordUses()
        }
    }

    suspend fun finish() = withContext(NonCancellable) {
        attempt { save(zone.reading()) }
        attempt {
            zone.changeUsage { if (it.mark?.measures(session) == true) it.close() else it }
            zone.recordUses()
        }
    }

    private suspend fun save(now: Reading) = withContext(Dispatchers.IO) {
        // A delayed restart must not count what happens after the session.
        val until = now.earlier((now.elapsed - session.deadline).coerceAtLeast(0))
        val mark = zone.usage.first().mark?.takeIf { it.measures(session) } ?: return@withContext
        if (until.elapsed <= mark.at.elapsed) return@withContext
        val events = zone.screenEvents(mark.at.wall, until.wall)
        val ignored = zone.ignored(child)
        zone.changeUsage { log ->
            log.follow(events, until, ignored, child.apps.keys).let { if (zone.atHome) it.atHome() else it }
        }
    }
}
