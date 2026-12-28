package space.opsio.kidszone

import android.content.Intent
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HandoverTest {
    @Test fun twoProfilesShareADeadlineWithoutSharingApps() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val zone = instrumentation.targetContext.applicationContext as Zone
        check(zone.profiles().isEmpty() && zone.settings.first() == Settings()) {
            "Run on an empty test installation"
        }
        val device = UiDevice.getInstance(instrumentation)
        fun profile(name: String, pkg: String) = Profile(name = name, apps = mapOf(pkg to requireNotNull(zone.owner.stamp(pkg))))
        val first = profile("Ada", "com.android.deskclock")
        val childPin = (100000 + java.security.SecureRandom().nextInt(900000)).toString()
        val second = profile("Zuri", "com.android.calendar").copy(pin = Secrets.hash(childPin))
        val children = listOf(first, second)
        val secret = Secrets.recovery()
        val hash = Secrets.hash(secret)
        val session = Session(first.id, zone.boot(), SystemClock.elapsedRealtime() + 300_000)
        try {
            zone.save(children)
            zone.change { it.copy(pin = hash, session = session) }
            fun home() {
                zone.startActivity(Intent(zone, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            device.executeShellCommand("appops set ${zone.packageName} GET_USAGE_STATS allow")
            home()
            assertTrue(device.wait(Until.hasObject(By.text("Hello, Ada!")), 15000))
            assertTrue(device.wait(Until.hasObject(By.text("Clock")), 10000))
            assertFalse(device.hasObject(By.text("Calendar")))
            assertFalse(device.hasObject(By.text("Parent controls")))
            val launched = SystemClock.elapsedRealtime()
            device.findObject(By.text("Clock")).click()
            assertTrue(device.wait(Until.hasObject(By.pkg("com.android.deskclock")), 10000))
            val drawn = SystemClock.elapsedRealtime()
            kotlinx.coroutines.delay(6_000)
            val shortest = SystemClock.elapsedRealtime() - drawn
            home()
            assertTrue(device.wait(Until.hasObject(By.text("Child 2")), 15000))
            val longest = SystemClock.elapsedRealtime() - launched
            device.wait(Until.findObject(By.text("Child 2")), 15000).click()
            val input = device.wait(Until.findObject(By.clazz("android.widget.EditText")), 10000)
            input.text = childPin
            if (device.hasObject(By.pkg("com.android.inputmethod.latin"))) device.pressBack()
            device.wait(Until.findObject(By.text("Switch")), 10000).click()
            assertTrue(device.wait(Until.hasObject(By.text("Hello, Zuri!")), 120000))
            assertTrue(device.wait(Until.hasObject(By.text("Calendar")), 10000))
            assertFalse(device.hasObject(By.text("Clock")))
            assertEquals(session.deadline, zone.settings.first().session!!.deadline)
            val used = zone.usage.first()
            val time = used.used(first.id).apps.getValue("com.android.deskclock")
            assertTrue("$time not in $shortest..$longest", time in shortest - 500..longest + 500)
            assertEquals(emptyMap<String, Long>(), used.used(second.id).apps)
            device.findObject(By.text("Calendar")).click()
            assertTrue(device.wait(Until.hasObject(By.pkg("com.android.calendar")), 10000))
        } finally {
            zone.change { Settings() }
            children.forEach { zone.remove(it.id) }
            device.executeShellCommand("appops set ${zone.packageName} GET_USAGE_STATS default")
        }
    }
}
