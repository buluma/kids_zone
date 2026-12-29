package space.opsio.kidszone

import android.app.*
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.util.Log
import java.time.ZonedDateTime
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest

fun Context.setExactAlarm(type: Int, time: Long, wake: PendingIntent) {
    val alarms = getSystemService(AlarmManager::class.java)
    if (Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()) alarms.setExactAndAllowWhileIdle(type, time, wake)
    else alarms.setAndAllowWhileIdle(type, time, wake)
}

class SessionTimer : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val zone get() = application as Zone
    private val notices get() = getSystemService(NotificationManager::class.java)
    private var nextGuard = 0L

    override fun onCreate() {
        super.onCreate()
        notices.createNotificationChannel(NotificationChannel("timer", "Session timer", NotificationManager.IMPORTANCE_LOW))
        notices.createNotificationChannel(NotificationChannel("warning", "One minute left", NotificationManager.IMPORTANCE_HIGH))
        try {
            startForeground(1, notice("timer", "Checking time"))
        } catch (e: IllegalStateException) {
            // Android 12+ can refuse a restart from the background. The alarms start this service when it matters.
            Log.w(TAG, diagnostics(e))
            stopSelf()
            return
        }
        scope.launch {
            zone.settings.collectLatest { state ->
                val session = state.session ?: return@collectLatest
                if (session.shared && !state.managed) {
                    val child = zone.profiles().find { it.id == session.id }
                    SharedGuard(zone, session, child, ::showHome).watch()
                }
            }
        }
        scope.launch {
            zone.settings.collectLatest { state ->
                val session = state.session
                cancelAlarms(this@SessionTimer)
                nextGuard = 0
                if (session == null) {
                    stopSelf()
                    return@collectLatest
                }
                if (zone.left(session) > 0) setAlarms(session)
                notices.cancel(3)
                val child = zone.profiles().find { it.id == session.id }
                val rules = child?.let { RuleWatch(it, state.managed) }
                val usage = child?.let { UsageTracker(zone, session, it) }
                var warned = false
                var lastMinutes = 0L
                try {
                    usage?.start()
                    while (true) {
                        val left = zone.left(session)
                        if (left <= 0) break
                        if (state.managed) keepLocked(child)
                        val minutes = (left + 59_999) / 60_000
                        if (minutes != lastMinutes) {
                            notices.notify(1, notice("timer", "${duration(minutes * 60_000)} remaining"))
                            lastMinutes = minutes
                            zone.noteAccess()
                        }
                        if (left <= 60_000 && !warned) {
                            notices.notify(2, notice("warning", "One minute left"))
                            warned = true
                        }
                        if (child != null && child.rules != Rules()) {
                            zone.measure(child, session)
                            rules?.check(left, zone.spentBy(child))
                        }
                        usage?.check()
                        delay(minOf(left, 1000L))
                    }
                    cancelAlarms(this@SessionTimer)
                    nextGuard = 0
                    // An emergency dialer must stay available across the deadline.
                    // Returning to Home reapplies the expired policy in onResume.
                    if (state.managed && zone.owner.dedicated && !zone.owner.emergencyOpen(child)) {
                        zone.owner.restrict(null)
                        showHome()
                    }
                    if (session.timed) notices.notify(3, notice("warning", "Time is up"))
                    zone.noteEnd(session)
                } finally {
                    // Runs last so measuring never delays closing the child's apps.
                    usage?.finish()
                }
                if (session.shared && !state.managed) {
                    notices.notify(1, notice("timer", "Waiting for a parent"))
                    awaitCancellation()
                }
                if (state.managed && zone.owner.dedicated) notices.notify(1, notice("timer", "Waiting for a parent"))
                // A managed device stays locked until a parent ends the session or the next one starts by itself.
                var nextLook = 0L
                while (state.managed && zone.owner.dedicated) {
                    keepLocked(child)
                    val elapsed = SystemClock.elapsedRealtime()
                    if (elapsed >= nextLook) {
                        nextLook = elapsed + 15_000
                        // A new session restarts this block, which must not stop it from being shown.
                        withContext(NonCancellable) { optional(zone::report) { zone.followStarts() } }
                    }
                    delay(1000)
                }
                stopSelf()
            }
        }
    }

    /**
     * Android drops lock task and shows the normal launcher if Kids Zone dies while it is on screen.
     * Bringing Kids Zone back locks the device again. Android can wait an hour before it restarts a service that
     * crashed more than once, so an alarm that is always a few seconds away starts it instead.
     */
    private fun keepLocked(child: Profile?) {
        val elapsed = SystemClock.elapsedRealtime()
        if (elapsed >= nextGuard) {
            nextGuard = elapsed + 5_000
            setAlarm(GUARD, elapsed + 10_000, AlarmManager.ELAPSED_REALTIME)
        }
        if (zone.owner.dedicated && !zone.owner.locked && !zone.atHome && !zone.owner.screenLocked && !zone.owner.emergencyOpen(child)) {
            zone.note(child?.id, LockRestored, zone.eachMinute("lock"))
            showHome()
        }
    }

    private fun showHome() = startActivity(Intent(this, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))

    /** Closes apps when a window starts or a daily limit runs out, and opens them again afterwards. */
    private inner class RuleWatch(private val child: Profile, private val managed: Boolean) {
        private var open: Set<String>? = null
        private var warned: String? = null
        private var alarm = Long.MAX_VALUE
        private var extra: Amounts? = null

        fun check(sessionLeft: Long, spent: Spent) {
            val now = ZonedDateTime.now()
            val current = child.open(now, spent)
            val previous = open
            fun reason(pkg: String, time: ZonedDateTime, spent: Spent) = child.decide(pkg, child.apps[pkg], time, spent)
            fun Set<String>.shownFirst() = spent.front?.takeIf { it in this } ?: firstOrNull()
            if (current != previous) {
                // After a restart the allowlist shows what was open before.
                val closed = if (previous != null) previous - current
                    else if (managed) zone.owner.stillAllowed(child.apps.keys - current) else emptySet()
                if (managed) {
                    zone.owner.followRules(child)
                    // Without measuring, the app on screen is unknown and may be one that closed.
                    if (closed.isNotEmpty() && spent.used == null) leaveApp()
                }
                closed.groupBy { reason(it, now, spent).let { why -> why.reason to why.window } }.forEach { (why, apps) ->
                    zone.note(child.id, AppsClosed(apps.toSet(), why.first, why.second))
                }
                closed.shownFirst()?.let { reason(it, now, spent).notice(zone.owner.label(it)) }?.let {
                    notices.cancel(4)
                    notices.notify(5, notice("warning", it))
                }
                if (closed.isEmpty()) notices.cancel(5)
                open = current
                warned = null
            }
            // Android blocks a closed app from opening again but leaves it on screen if it is already there.
            if (managed && spent.front in child.apps && spent.front !in current) leaveApp()
            setClosingAlarm(child.nextClosing(now, spent)?.takeIf { it < sessionLeft })
            if (spent.extra != extra) {
                // Extra time makes the last warning out of date.
                extra = spent.extra
                warned = null
                notices.cancel(4)
            }
            val soon = now.plusMinutes(1)
            val ahead = spent.ahead(60_000, child)
            (current - child.open(soon, ahead)).shownFirst()?.let { reason(it, soon, ahead).warning(zone.owner.label(it)) }?.let {
                if (it != warned) notices.notify(4, notice("warning", it))
                warned = it
            }
        }

        private fun leaveApp() {
            if (!zone.owner.emergencyOpen(child)) showHome()
        }

        /** Unused time moves a limit later, so an alarm that is early only needs replacing once it has passed. */
        private fun setClosingAlarm(left: Long?) {
            val elapsed = SystemClock.elapsedRealtime()
            val time = left?.let { elapsed + it + 2_000 } ?: return
            if (time >= alarm && elapsed < alarm) return
            alarm = time
            setAlarm(RULES, time)
        }
    }

    private fun setAlarms(session: Session) {
        setAlarm(WARNING, session.deadline - 60_000)
        // A running service finishes first and cancels this alarm.
        setAlarm(EXPIRY, session.deadline + 2_000)
    }

    private fun setAlarm(request: Int, time: Long, type: Int = AlarmManager.ELAPSED_REALTIME_WAKEUP) {
        if (time > SystemClock.elapsedRealtime()) setExactAlarm(type, time, wake(this, request))
    }

    companion object {
        private const val WARNING = 1
        private const val EXPIRY = 2
        private const val RULES = 3
        private const val GUARD = 4

        private fun wake(context: Context, request: Int) = PendingIntent.getForegroundService(context, request,
            Intent(context, SessionTimer::class.java), PendingIntent.FLAG_IMMUTABLE)

        fun cancelAlarms(context: Context) {
            val alarms = context.getSystemService(AlarmManager::class.java)
            listOf(WARNING, EXPIRY, RULES, GUARD).forEach { alarms.cancel(wake(context, it)) }
        }
    }

    private fun notice(channel: String, message: String) = Notification.Builder(this, channel)
        .setSmallIcon(R.drawable.zone).setContentTitle("Kids Zone").setContentText(message)
        .setOnlyAlertOnce(true).setContentIntent(PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)).build()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_STICKY
    override fun onBind(intent: Intent?) = null
    override fun onDestroy() {
        scope.cancel()
        listOf(2, 4, 5).forEach(notices::cancel)
        super.onDestroy()
    }
}
