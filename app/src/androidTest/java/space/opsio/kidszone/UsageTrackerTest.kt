package space.opsio.kidszone

import android.content.Intent
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UsageTrackerTest {
    @Test fun measuresAnAppDuringASession() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val zone = instrumentation.targetContext.applicationContext as Zone
        check(zone.profiles().isEmpty() && zone.settings.first() == Settings()) { "Run on an empty test installation" }
        val device = UiDevice.getInstance(instrumentation)
        val clock = "com.android.deskclock"
        val child = Profile(name = "Ada", apps = mapOf(clock to requireNotNull(zone.owner.stamp(clock))))
        fun home() = zone.startActivity(Intent(zone, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        try {
            device.executeShellCommand("appops set ${zone.packageName} GET_USAGE_STATS allow")
            assertTrue(zone.usageAccess())
            zone.save(listOf(child))
            zone.change { it.copy(pin = Secrets.hash("135790"),
                session = Session(child.id, zone.boot(), SystemClock.elapsedRealtime() + 300_000)) }
            home()
            // Android counts from the launch, which can be seconds before the app is drawn.
            val icon = device.wait(Until.findObject(By.text("Clock")), 20000)
            val launched = SystemClock.elapsedRealtime()
            icon.click()
            assertTrue(device.wait(Until.hasObject(By.pkg(clock)), 10000))
            val drawn = SystemClock.elapsedRealtime()
            delay(20_000)
            val shortest = SystemClock.elapsedRealtime() - drawn
            home()
            assertTrue(device.wait(Until.hasObject(By.text("Hello, Ada!")), 15000))
            val left = SystemClock.elapsedRealtime()
            delay(3_000)
            zone.change { it.copy(session = null) }
            val used = withTimeout(15_000) { zone.usage.first { it.used(child.id).device > 0 && it.mark!!.at.elapsed > left } }.used(child.id)
            val time = used.apps.getValue(clock)
            assertTrue("$time not in $shortest..${left - launched}", time in shortest - 500..left - launched + 500)
            assertEquals(used.apps.getValue(clock).toDouble(), used.device.toDouble(), 2_000.0)
            assertEquals(0L, used.untracked)
        } finally {
            zone.change { Settings() }
            zone.remove(child.id)
            device.executeShellCommand("appops set ${zone.packageName} GET_USAGE_STATS default")
        }
    }
}
