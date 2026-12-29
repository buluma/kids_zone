package space.opsio.kidszone

import android.accessibilityservice.AccessibilityService
import android.graphics.PixelFormat
import android.os.SystemClock
import android.provider.Settings as AndroidSettings
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.TextView
import java.time.ZonedDateTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

const val SHARED_GUIDANCE = "Shared device opens approved apps normally. Usage access detects other apps and Appear on top covers them while Kids Zone returns. Some screens may appear briefly or escape detection. Keep a parent nearby."

fun Zone.sharedReady() = usageAccess() && AndroidSettings.canDrawOverlays(this)

fun Profile.permitsForeground(pkg: String, stamp: Long?, now: ZonedDateTime, spent: Spent, left: Long) =
    decide(pkg, stamp, now, spent, left).allowed

// Samsung can resume Recents before pausing Kids Zone. Read across the transition.
internal fun foregroundPackage(events: List<ScreenEvent>?, previous: String?): String? {
    if (events == null) return null
    return events.lastOrNull { it.type == ScreenEvent.Type.OPENED }?.activity?.substringBefore('/') ?: previous
}

class WindowMonitor : AccessibilityService() {
    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        val changed = (application as Zone).windowChanged ?: return
        event.packageName?.toString()?.let(changed)
    }

    override fun onInterrupt() = Unit
}

/** Runs on the main thread for one shared session, including the wait for a parent after expiry. */
class SharedGuard(private val zone: Zone, private val session: Session, private val child: Profile?,
    private val showHome: () -> Unit) {
    private val windows = zone.getSystemService(WindowManager::class.java)
    private val cover = TextView(zone).apply {
        setText(R.string.return_home)
        setBackgroundColor(0xff195b50.toInt())
        setTextColor(android.graphics.Color.WHITE)
        gravity = Gravity.CENTER
        textSize = 22f
        setOnClickListener { showHome() }
    }
    private var covered = false
    private var retry = 0L
    private var front: String? = null
    private var unknownSince = 0L

    suspend fun watch() {
        val changes = Channel<String>(Channel.CONFLATED)
        zone.windowChanged = { changes.trySend(it) }
        try {
            var hint: String? = null
            while (true) {
                val ready = zone.sharedReady()
                zone.guarding = session.takeIf { ready }
                if (zone.atHome || zone.owner.screenLocked || zone.owner.inCall) {
                    front = null
                    unknownSince = 0L
                    uncover()
                } else {
                    val now = System.currentTimeMillis()
                    val events = withContext(Dispatchers.IO) {
                        try {
                            zone.screenEvents(now - 5000, now + 1)
                        } catch (_: SecurityException) {
                            null
                        }
                    }
                    front = foregroundPackage(events, front)
                    val pkg = front
                    val elapsed = SystemClock.elapsedRealtime()
                    if (pkg == null || pkg == zone.packageName) {
                        if (unknownSince == 0L) unknownSince = elapsed
                    } else unknownSince = 0L
                    val outside = hint != null && hint != zone.packageName && hint != "com.android.systemui" &&
                        zone.packageManager.getLaunchIntentForPackage(hint) != null && hint !in child?.apps.orEmpty()
                    val emergency = zone.owner.emergencyActive && pkg in zone.owner.phonePackages()
                    val allowed = ready && pkg != null && child != null &&
                        child.permitsForeground(pkg, zone.owner.stamp(pkg), ZonedDateTime.now(), zone.spentBy(child), zone.left(session))
                    if (zone.atHome || zone.owner.inCall || zone.owner.screenLocked || emergency || allowed && !outside) uncover()
                    else if (!ready || outside || unknownSince == 0L || elapsed - unknownSince >= 500L || zone.left(session) <= 0) block()
                }
                hint = withTimeoutOrNull(250L) { changes.receive() }
            }
        } finally {
            zone.windowChanged = null
            zone.guarding = null
            uncover()
        }
    }

    private fun block() {
        if (SystemClock.elapsedRealtime() < retry) return
        retry = SystemClock.elapsedRealtime() + 1000
        if (!covered && AndroidSettings.canDrawOverlays(zone)) {
            try {
                windows.addView(cover, WindowManager.LayoutParams(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.OPAQUE))
                covered = true
            } catch (e: WindowManager.BadTokenException) {
                zone.report(e)
            } catch (e: SecurityException) {
                zone.report(e)
            }
        }
        showHome()
    }

    private fun uncover() {
        retry = 0
        if (covered) windows.removeView(cover)
        covered = false
    }
}
