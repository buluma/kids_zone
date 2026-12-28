package space.opsio.kidszone

import android.app.*
import android.content.Intent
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
        startForeground(1, notice("timer", "Checking time"))
        scope.launch {
            zone.settings.collectLatest { state ->
                val session = state.session
                if (session == null) {
                    stopSelf()
                    return@collectLatest
                }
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
