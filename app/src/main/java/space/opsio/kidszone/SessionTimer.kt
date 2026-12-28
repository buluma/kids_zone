package space.opsio.kidszone

import android.app.*
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.util.Log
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
                var warned = false
                var lastMinutes = 0L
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
                    delay(minOf(left, 1000L))
                }
                cancelAlarms(this@SessionTimer)
                // An emergency dialer must stay available across the deadline.
                // Returning to Home reapplies the expired policy in onResume.
                if (state.managed && zone.owner.dedicated && !zone.owner.emergencyActive) {
                    zone.owner.restrict(null)
                    startActivity(Intent(this@SessionTimer, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
                }
                notices.notify(3, notice("warning", "Time is up"))
                stopSelf()
            }
        }
    }

    private fun setAlarms(session: Session) {
        val alarms = getSystemService(AlarmManager::class.java)
        val exact = Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()
        fun set(request: Int, time: Long) {
            if (time <= SystemClock.elapsedRealtime()) return
            val type = AlarmManager.ELAPSED_REALTIME_WAKEUP
            if (exact) alarms.setExactAndAllowWhileIdle(type, time, wake(this, request))
            else alarms.setAndAllowWhileIdle(type, time, wake(this, request))
        }
        set(WARNING, session.deadline - 60_000)
        // A running service finishes first and cancels this alarm.
        set(EXPIRY, session.deadline + 2_000)
    }

    companion object {
        private const val WARNING = 1
        private const val EXPIRY = 2

        private fun wake(context: Context, request: Int) = PendingIntent.getForegroundService(context, request,
            Intent(context, SessionTimer::class.java), PendingIntent.FLAG_IMMUTABLE)

        fun cancelAlarms(context: Context) {
            val alarms = context.getSystemService(AlarmManager::class.java)
            listOf(WARNING, EXPIRY).forEach { alarms.cancel(wake(context, it)) }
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
        notices.cancel(2)
        super.onDestroy()
    }
}
