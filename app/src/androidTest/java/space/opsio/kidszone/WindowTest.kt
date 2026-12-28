package space.opsio.kidszone

import android.content.Intent
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import java.time.DayOfWeek
import java.time.LocalTime
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WindowTest {
    @Test fun closedAppsShowTheReasonAndDoNotOpen() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val zone = instrumentation.targetContext.applicationContext as Zone
        check(zone.profiles().isEmpty() && zone.settings.first() == Settings()) { "Run on an empty test installation" }
        val device = UiDevice.getInstance(instrumentation)
        val clock = "com.android.deskclock"
        val calendar = "com.android.calendar"
        val now = LocalTime.now()
        val rest = Window("Rest", DayOfWeek.entries.toSet(), now.minusHours(1), now.plusHours(1), setOf(calendar))
        val child = Profile(name = "Ada", apps = listOf(clock, calendar).associateWith { requireNotNull(zone.owner.stamp(it)) },
            rules = Rules(windows = listOf(rest)))
        try {
            zone.save(listOf(child))
            zone.change { it.copy(pin = Secrets.hash("135790"),
                session = Session(child.id, zone.boot(), SystemClock.elapsedRealtime() + 300_000)) }
            zone.startActivity(Intent(zone, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            assertTrue(device.wait(Until.hasObject(By.textStartsWith("Rest until")), 15000))
            assertEquals(1, device.findObjects(By.textStartsWith("Rest until")).size)
            device.findObject(By.text("Clock")).click()
            assertTrue(device.wait(Until.hasObject(By.text("Hello, Ada!")), 5000))
            assertFalse(device.wait(Until.hasObject(By.pkg(clock)), 3000))
            device.findObject(By.text("Calendar")).click()
            assertTrue(device.wait(Until.hasObject(By.pkg(calendar)), 10000))
        } finally {
            zone.change { Settings() }
            zone.remove(child.id)
        }
    }
}
