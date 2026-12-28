package space.opsio.kidszone

import android.content.Intent
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import java.time.DayOfWeek
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LimitTest {
    @Test fun aLimitedAppClosesUntilAParentAddsTime() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val zone = instrumentation.targetContext.applicationContext as Zone
        check(zone.profiles().isEmpty() && zone.settings.first() == Settings()) { "Run on an empty test installation" }
        val device = UiDevice.getInstance(instrumentation)
        val clock = "com.android.deskclock"
        val calendar = "com.android.calendar"
        val limits = DayOfWeek.entries.associateWith { Amounts(apps = mapOf(clock to 10_000L)) }
        val child = Profile(name = "Ada", rules = Rules(budgets = limits),
            apps = listOf(clock, calendar).associateWith { requireNotNull(zone.owner.stamp(it)) })
        fun home() = zone.startActivity(Intent(zone, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        try {
            device.executeShellCommand("appops set ${zone.packageName} GET_USAGE_STATS ignore")
            zone.save(listOf(child))
            zone.change { it.copy(pin = Secrets.hash("135790"),
                session = Session(child.id, zone.boot(), SystemClock.elapsedRealtime() + 1_800_000)) }
            home()
            assertTrue(device.wait(Until.hasObject(By.text("Ask a parent to check usage access")), 20000))
            assertEquals(1, device.findObjects(By.text("Ask a parent to check usage access")).size)

            device.executeShellCommand("appops set ${zone.packageName} GET_USAGE_STATS allow")
            assertTrue(device.wait(Until.hasObject(By.text("under 1 min left")), 15000))
            device.findObject(By.text("Clock")).click()
            assertTrue(device.wait(Until.hasObject(By.pkg(clock)), 10000))
            delay(13_000)
            home()
            assertTrue(device.wait(Until.hasObject(By.text("No time left today")), 15000))
            device.findObject(By.text("Clock")).click()
            assertTrue(device.wait(Until.hasObject(By.text("Extra time for Ada")), 5000))
            assertFalse(device.hasObject(By.pkg(clock)))

            fun add(pin: String, result: String) {
                device.findObject(By.clazz("android.widget.EditText")).text = pin
                // The button is enabled only once the PIN has been drawn.
                val button = By.clickable(true).enabled(true).hasDescendant(By.text("Add 15 min"))
                device.wait(Until.findObject(button), 10000).click()
                assertTrue(device.wait(Until.hasObject(By.text(result)), 60000))
            }
            add("111111", "Incorrect code. Try again.")
            assertEquals(Amounts(), zone.usage.first().extra(child.id))
            assertTrue(device.hasObject(By.text("Extra time for Ada")))
            add("135790", "15 minutes added for today")
            assertEquals(Amounts(apps = mapOf(clock to 15 * 60_000L)), zone.usage.first().extra(child.id))
            assertTrue(device.wait(Until.hasObject(By.textEndsWith("min left")), 15000))
            device.findObject(By.text("Clock")).click()
            assertTrue(device.wait(Until.hasObject(By.pkg(clock)), 10000))
            home()
            assertTrue(device.wait(Until.hasObject(By.text("Calendar")), 15000))
            device.findObject(By.text("Calendar")).click()
            assertTrue(device.wait(Until.hasObject(By.pkg(calendar)), 10000))
        } finally {
            zone.change { Settings() }
            zone.remove(child.id)
            device.executeShellCommand("appops set ${zone.packageName} GET_USAGE_STATS default")
        }
    }
}
