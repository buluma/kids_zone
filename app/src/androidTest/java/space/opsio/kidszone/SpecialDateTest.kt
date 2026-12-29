package space.opsio.kidszone

import android.content.Intent
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SpecialDateTest {
    @Test fun aHolidaySwitchesOffATimeAndLiftsLimits() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val zone = instrumentation.targetContext.applicationContext as Zone
        check(zone.profiles().isEmpty() && zone.settings.first() == Settings()) { "Run on an empty test installation" }
        val device = UiDevice.getInstance(instrumentation)
        val clock = "com.android.deskclock"
        val everyDay = DayOfWeek.entries.toSet()
        // Covers the whole day, so the app stays closed unless the special date works.
        val school = Window("School", everyDay, LocalTime.MIDNIGHT, LocalTime.MIDNIGHT)
        val child = Profile(name = "Ada", apps = mapOf(clock to requireNotNull(zone.owner.stamp(clock))),
            rules = Rules(windows = listOf(school), budgets = everyDay.associateWith { Amounts(device = 0) }))
        val screen = ScreenDriver(device)
        fun open() = zone.startActivity(Intent(zone, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        try {
            zone.save(listOf(child))
            zone.change { it.copy(pin = Secrets.hash("135790")) }
            open()
            screen.await("Welcome back")
            screen.enter("Parent PIN", "135790")
            screen.press("Unlock")
            screen.await("Parent controls")
            screen.press("Edit profile")
            screen.press("Rules")
            screen.press("Add special date")
            screen.toggle("Keep School (00:00)")
            screen.press("None")
            screen.press("Review and save")
            screen.enter("Confirm parent PIN", "135790")
            screen.press("Save profile")
            screen.await("Parent controls")
            val saved = zone.profiles().single()
            val today = LocalDate.now()
            assertEquals(listOf(SpecialDate("Holiday", today, today, setOf(school.id), unrestricted = true)), saved.rules.dates)

            screen.press("Close")
            screen.await("Welcome back")
            device.pressHome()
            assertTrue(device.wait(Until.gone(By.pkg(zone.packageName)), 15000))
            zone.change { it.copy(session = Session(child.id, zone.boot(), SystemClock.elapsedRealtime() + 300_000)) }
            open()
            screen.find("Clock").click()
            assertTrue(device.wait(Until.hasObject(By.pkg(clock)), 15000))

            zone.save(listOf(saved.copy(rules = saved.rules.copy(dates = emptyList()))))
            open()
            assertTrue(device.wait(Until.hasObject(By.textStartsWith("School until")), 15000))
        } finally {
            zone.change { Settings() }
            zone.remove(child.id)
        }
    }
}
