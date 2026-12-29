package space.opsio.kidszone

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import java.time.LocalDate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TrendsTest {
    @Test fun parentComparesDaysAndRanges() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val zone = instrumentation.targetContext.applicationContext as Zone
        check(zone.profiles().isEmpty() && zone.settings.first() == Settings()) { "Run on an empty test installation" }
        val device = UiDevice.getInstance(instrumentation)
        val screen = ScreenDriver(device)
        val clock = "com.android.deskclock"
        val child = Profile(name = "Ada", apps = mapOf(clock to requireNotNull(zone.owner.stamp(clock))))
        val minute = 60_000L
        fun used(minutes: Long, gap: Long = 0) = Used(mapOf(clock to minutes * minute), minutes * minute, gap * minute)
        try {
            zone.save(listOf(child))
            zone.change { it.copy(pin = Secrets.hash("135790")) }
            zone.changeUsage { log ->
                val now = log.at(zone.reading())
                val today = LocalDate.parse(now.day!!.date)
                val days = mapOf(0L to used(30), 1L to used(90), 2L to used(30, gap = 80), 20L to used(60))
                now.copy(children = mapOf(child.id to days.mapKeys { today.minusDays(it.key).toString() }))
            }
            zone.startActivity(Intent(zone, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            screen.await("Welcome back")
            screen.enter("Parent PIN", "135790")
            screen.press("Unlock")
            screen.press("Activity")
            screen.press("Trends")
            screen.await("Trends for Ada")
            screen.find("Daily average • 20 min")
            screen.find("Total • 2 h 30 min")
            screen.find("Longest day • 1 h 30 min")
            screen.find("Clock • 2 h 30 min")
            screen.find("Not measured • 1 h 20 min")
            assertEquals(1, device.findObjects(By.descContains("1 h 20 min not measured")).size)
            screen.press("30 days")
            screen.find("Daily average • 9 min")
            screen.find("Total • 3 h 30 min")
            device.pressBack()
            screen.await("Parent controls")
            screen.find("Trends")
        } finally {
            zone.change { Settings() }
            zone.remove(child.id)
        }
        assertNull(zone.usage.first().children[child.id])
    }
}
