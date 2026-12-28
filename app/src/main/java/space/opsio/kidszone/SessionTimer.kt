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

class SessionTimer : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val zone get() = application as Zone
    private val notices get() = getSystemService(NotificationManager::class.java)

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
                val session = state.session
                cancelAlarms(this@SessionTimer)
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
                        val minutes = (left + 59_999) / 60_000
                        if (minutes != lastMinutes) {
                            notices.notify(1, notice("timer", "$minutes min remaining"))
                            lastMinutes = minutes
                        }
                        if (left <= 60_000 && !warned) {
                            notices.notify(2, notice("warning", "One minute left"))
                            warned = true
                        }
                        rules?.check(left)
                        usage?.check()
                        delay(minOf(left, 1000L))
                    }
                    cancelAlarms(this@SessionTimer)
                    // An emergency dialer must stay available across the deadline.
                    // Returning to Home reapplies the expired policy in onResume.
                    if (state.managed && zone.owner.dedicated && !zone.owner.emergencyActive) {
                        zone.owner.restrict(null)
                        showHome()
                    }
                    notices.notify(3, notice("warning", "Time is up"))
                    stopSelf()
                } finally {
                    // Runs last so measuring never delays closing the child's apps.
                    usage?.finish()
                }
            }
        }
    }

    private fun showHome() = startActivity(Intent(this, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))

    /** Closes apps when bedtime or another window starts, and opens them again when it ends. */
    private inner class RuleWatch(private val child: Profile, private val managed: Boolean) {
        private var open: Set<String>? = null
        private var warned = false

        fun check(sessionLeft: Long) {
            val now = ZonedDateTime.now()
            val current = child.open(now)
            val previous = open
            if (current != previous) {
                // After a restart only a stale allowlist needs work. Anything else could cut off an emergency call.
                val closed = if (previous != null) previous - current
                    else if (managed) zone.owner.stillAllowed(child.apps.keys - current) else emptySet()
                if (managed && (previous != null || closed.isNotEmpty())) {
                    zone.owner.followRules(child)
                    // Android blocks a closed app from opening again but leaves it on screen if it is already there.
                    if (closed.isNotEmpty() && !zone.owner.emergencyActive) showHome()
                }
                closed.firstNotNullOfOrNull { child.windowClosing(it, now) }?.let {
                    notices.cancel(4)
                    notices.notify(5, notice("warning", "$it has started"))
                }
                if (closed.isEmpty()) notices.cancel(5)
                open = current
                warned = false
                val next = child.nextClosing(now)?.takeIf { it < sessionLeft }
                if (next != null) setAlarm(RULES, SystemClock.elapsedRealtime() + next + 2_000)
            }
            if (warned) return
            val soon = now.plusMinutes(1)
            (current - child.open(soon)).firstNotNullOfOrNull { child.windowClosing(it, soon) }?.let {
                notices.notify(4, notice("warning", "$it starts in one minute"))
                warned = true
            }
        }
    }

    private fun setAlarms(session: Session) {
        setAlarm(WARNING, session.deadline - 60_000)
        // A running service finishes first and cancels this alarm.
        setAlarm(EXPIRY, session.deadline + 2_000)
    }

    private fun setAlarm(request: Int, time: Long) {
        if (time <= SystemClock.elapsedRealtime()) return
        val alarms = getSystemService(AlarmManager::class.java)
        val type = AlarmManager.ELAPSED_REALTIME_WAKEUP
        if (Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms())
            alarms.setExactAndAllowWhileIdle(type, time, wake(this, request))
        else alarms.setAndAllowWhileIdle(type, time, wake(this, request))
    }

    companion object {
        private const val WARNING = 1
        private const val EXPIRY = 2
        private const val RULES = 3

        private fun wake(context: Context, request: Int) = PendingIntent.getForegroundService(context, request,
            Intent(context, SessionTimer::class.java), PendingIntent.FLAG_IMMUTABLE)

        fun cancelAlarms(context: Context) {
            val alarms = context.getSystemService(AlarmManager::class.java)
            listOf(WARNING, EXPIRY, RULES).forEach { alarms.cancel(wake(context, it)) }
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
