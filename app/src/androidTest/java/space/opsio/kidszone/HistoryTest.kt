package space.opsio.kidszone

import android.content.Intent
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import java.util.regex.Pattern
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HistoryTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val zone = instrumentation.targetContext.applicationContext as Zone

    private suspend fun stored(child: String) = zone.history.days(child).flatMap { zone.history.on(it, child, 100) }

    @Test fun keepsEachEventOnceForThirtyOneDays() = runBlocking {
        val database = Room.inMemoryDatabaseBuilder(zone, History::class.java).build()
        val history = database.events()
        try {
            val days = (1..40).map { java.time.LocalDate.of(2026, 12, 1).plusDays(it.toLong()).toString() }
            val events = days.map { event("ada", LockRestored, "id $it", zone.reading(), it) }
            history.add(events)
            history.add(events)
            assertEquals(1, history.on(days.last(), "ada", 10).size)
            history.prune(paired = false)
            assertEquals(days.takeLast(31).reversed(), history.days("ada"))
            history.add(listOf(event("zuri", SessionSwitched("ada", "zuri"), "switch", zone.reading(), days.last()),
                event(null, DeviceBooted, "boot", zone.reading(), days.last())))
            assertEquals(3, history.on(days.last(), "ada", 10).size)
            history.forget("ada")
            assertEquals(listOf("boot"), history.on(days.last(), "zuri", 10).map { it.id })
        } finally {
            database.close()
        }
    }

    @Test fun usesReachTheHistoryOnceAndLeaveTheLog() = runBlocking {
        check(zone.profiles().isEmpty()) { "Run on an empty test installation" }
        val child = "history-test"
        val use = Stretch(child, zone.reading().date, "paint", true, zone.reading(), 60_000)
        try {
            zone.changeUsage { it.copy(finished = listOf(use)) }
            zone.recordUses()
            assertEquals(emptyList<Stretch>(), zone.usage.first().finished)
            // The process can die after the history has a use and before the log lets go of it.
            zone.changeUsage { it.copy(finished = listOf(use)) }
            zone.recordUses()
            assertEquals(listOf(AppUsed("paint", 60_000, true)), stored(child).map { it.what() }.filterIsInstance<AppUsed>())
        } finally {
            zone.changeUsage { it.copy(finished = emptyList()) }
            zone.history.forget(child)
        }
    }

    @Test fun parentReadsWhatHappenedInASession() = runBlocking {
        check(zone.profiles().isEmpty() && zone.settings.first() == Settings()) { "Run on an empty test installation" }
        val device = UiDevice.getInstance(instrumentation)
        val clock = "com.android.deskclock"
        val child = Profile(name = "Ada", apps = mapOf(clock to requireNotNull(zone.owner.stamp(clock)),
            "com.android.calendar" to requireNotNull(zone.owner.stamp("com.android.calendar"))),
            rules = Rules(blocked = setOf("com.android.calendar")))
        fun see(text: String) = assertTrue("No $text", device.wait(Until.hasObject(By.textContains(text)), 60000))
        fun press(text: String) {
            val button = By.clickable(true).enabled(true).hasDescendant(By.text(text))
            requireNotNull(device.wait(Until.findObject(button), 20000)) { "No $text to press" }.click()
        }
        val field = By.clazz("android.widget.EditText").hasDescendant(By.text(Pattern.compile("Parent PIN|Confirm parent PIN")))
        fun pin(value: String) { device.wait(Until.findObject(field), 20000).text = value }
        fun home() = zone.startActivity(Intent(zone, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        try {
            device.executeShellCommand("appops set ${zone.packageName} GET_USAGE_STATS allow")
            zone.save(listOf(child))
            zone.change { it.copy(pin = Secrets.hash("135790")) }
            home()
            see("Welcome back")
            pin("135790")
            press("Unlock")
            see("Parent controls")
            press("Start")
            see("Time for Ada")
            if (!zone.owner.dedicated) ScreenDriver(device).toggle("Pin Kids Zone")
            pin("135790")
            press("Start session")
            see("Hello, Ada!")

            device.wait(Until.findObject(By.text("Calendar")), 20000).click()
            see("Paused by a parent")
            device.findObject(By.text("Clock")).click()
            assertTrue(device.wait(Until.hasObject(By.pkg(clock)), 20000))
            delay(5_000)
            home()
            see("Hello, Ada!")
            press("Parent exit")
            pin("975310")
            press("Unlock")
            see("Incorrect code")
            pin("135790")
            press("Unlock")
            see("Parent controls")
            withTimeout(30_000) { while (stored(child.id).none { it.type == "app.used" }) delay(200) }

            press("Activity")
            press("History")
            see("Session started • 15 min")
            see("Tried to open Calendar • Paused by a parent")
            see("Wrong parent PIN")
            see("Session ended • By a parent")
            see("Clock • ")
            val used = zone.usage.first().used(child.id).apps
            val uses = stored(child.id).map { it.what() }.filterIsInstance<AppUsed>().filter { it.approved }
            assertEquals(used, uses.groupBy { it.pkg }.mapValues { (_, all) -> all.sumOf { it.time } })
        } finally {
            zone.change { Settings() }
            zone.remove(child.id)
            device.executeShellCommand("appops set ${zone.packageName} GET_USAGE_STATS default")
        }
        assertEquals(emptyList<Event>(), stored(child.id).filter { it.child == child.id })
    }
}
