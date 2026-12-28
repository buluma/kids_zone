package space.opsio.kidszone

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiScrollable
import androidx.test.uiautomator.UiSelector
import androidx.test.uiautomator.Until
import java.time.DayOfWeek
import java.time.LocalTime
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RulesTabTest {
    @Test fun parentAddsBedtimeAndALimitAndPausesAnApp() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val zone = instrumentation.targetContext.applicationContext as Zone
        check(zone.profiles().isEmpty() && zone.settings.first() == Settings()) { "Run on an empty test installation" }
        val device = UiDevice.getInstance(instrumentation)
        val clock = "com.android.deskclock"
        val child = Profile(name = "Ada", apps = mapOf(clock to requireNotNull(zone.owner.stamp(clock))))
        val page = UiScrollable(UiSelector().scrollable(true)).apply { setMaxSearchSwipes(12) }
        fun tap(text: String) {
            if (!device.wait(Until.hasObject(By.text(text)), 5000)) page.scrollTextIntoView(text)
            requireNotNull(device.wait(Until.findObject(By.text(text)), 10000)) {
                "No $text on screen. Found " + device.findObjects(By.textContains("")).mapNotNull { it.text }
            }.click()
            device.waitForIdle()
        }
        fun turnOn(label: String) {
            if (!device.hasObject(By.text(label))) page.scrollTextIntoView(label)
            val row = device.wait(Until.findObject(By.text(label)), 10000).visibleCenter
            device.findObjects(By.checkable(true)).minBy { kotlin.math.abs(it.visibleCenter.y - row.y) }.click()
            device.waitForIdle()
        }
        fun enterPin() {
            page.scrollToEnd(12)
            device.wait(Until.findObjects(By.clazz("android.widget.EditText")), 10000).last().text = "135790"
            device.waitForIdle()
        }
        try {
            zone.save(listOf(child))
            zone.change { it.copy(pin = Secrets.hash("135790")) }
            zone.startActivity(Intent(zone, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            assertTrue(device.wait(Until.hasObject(By.text("Welcome back")), 15000))
            device.findObject(By.clazz("android.widget.EditText")).text = "135790"
            tap("Unlock")
            assertTrue(device.wait(Until.hasObject(By.text("Parent controls")), 60000))
            tap("Edit profile")
            tap("Rules")
            tap("Add bedtime")
            turnOn("Allow Clock")
            page.scrollTextIntoView("Clock • minutes")
            tap("Clock • minutes")
            device.executeShellCommand("input text 30")
            device.waitForIdle()
            if ("mInputShown=true" in device.executeShellCommand("dumpsys input_method")) device.pressBack()
            device.waitForIdle()
            tap("Use ${java.time.LocalDate.now().dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.getDefault())}'s limits every day")
            turnOn("Pause Clock")
            enterPin()
            tap("Save profile")
            assertTrue(device.wait(Until.hasObject(By.text("Parent controls")), 60000))
            val bedtime = Window("Bedtime", DayOfWeek.entries.toSet(), LocalTime.of(21, 0), LocalTime.of(7, 0), setOf(clock))
            val limits = DayOfWeek.entries.associateWith { Amounts(apps = mapOf(clock to 30 * 60_000L)) }
            assertEquals(Rules(blocked = setOf(clock), windows = listOf(bedtime), budgets = limits), zone.profiles().single().rules)
        } finally {
            zone.change { Settings() }
            zone.remove(child.id)
        }
    }
}
