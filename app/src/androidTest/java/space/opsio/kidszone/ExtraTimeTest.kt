package space.opsio.kidszone

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import java.time.DayOfWeek
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ExtraTimeTest {
    @Test fun parentGivesExtraTimeAndTakesItBack() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val zone = instrumentation.targetContext.applicationContext as Zone
        check(zone.profiles().isEmpty() && zone.settings.first() == Settings()) { "Run on an empty test installation" }
        val device = UiDevice.getInstance(instrumentation)
        val clock = "com.android.deskclock"
        val limits = DayOfWeek.entries.associateWith { Amounts(device = 3_600_000, apps = mapOf(clock to 1_800_000L)) }
        val child = Profile(name = "Ada", rules = Rules(budgets = limits), apps = mapOf(clock to requireNotNull(zone.owner.stamp(clock))))
        fun see(text: String) = assertTrue("No $text", device.wait(Until.hasObject(By.text(text)), 60000))
        fun press(text: String) {
            val button = By.clickable(true).enabled(true).hasDescendant(By.text(text))
            requireNotNull(device.wait(Until.findObject(button), 10000)) { "No $text to press" }.click()
        }
        fun pin() { device.findObject(By.clazz("android.widget.EditText")).text = "135790" }
        try {
            zone.save(listOf(child))
            zone.change { it.copy(pin = Secrets.hash("135790")) }
            zone.startActivity(Intent(zone, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            see("Welcome back")
            pin()
            press("Unlock")
            see("Parent controls")

            press("Extra time")
            see("All screen time • 1 h 0 min left")
            val row = device.findObject(By.text("Clock • 30 min left")).visibleCenter
            device.findObjects(By.checkable(true)).minBy { kotlin.math.abs(it.visibleCenter.y - row.y) }.click()
            pin()
            press("Add 15 min")
            see("15 minutes added for today")
            see("Extra time • Clock 15 min")
            assertEquals(Amounts(apps = mapOf(clock to 900_000L)), zone.usage.first().extra(child.id))

            press("Extra time")
            see("Clock • 45 min left")
            pin()
            press("Remove today's extra time")
            see("Extra time removed")
            assertEquals(Amounts(), zone.usage.first().extra(child.id))
        } finally {
            zone.change { Settings() }
            zone.remove(child.id)
        }
    }
}
