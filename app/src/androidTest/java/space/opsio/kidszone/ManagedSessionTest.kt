package space.opsio.kidszone

import android.content.Intent
import android.os.SystemClock
import android.os.UserManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import java.time.DayOfWeek
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Runs only where Kids Zone is device owner. See the managed emulator steps in the README. */
@RunWith(AndroidJUnit4::class)
class ManagedSessionTest {
    @Test fun clockAndSafeModeAreBlockedUntilAParentEndsTheSession() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val zone = instrumentation.targetContext.applicationContext as Zone
        assumeTrue("Not a managed device", zone.owner.dedicated)
        check(zone.profiles().isEmpty() && zone.settings.first() == Settings()) { "Run on an empty test installation" }
        val users = zone.getSystemService(UserManager::class.java)
        val expected = setOf(UserManager.DISALLOW_CONFIG_DATE_TIME, UserManager.DISALLOW_SAFE_BOOT)
        fun blocked() = expected.filter(users::hasUserRestriction).toSet()
        // Checking a PIN can take half a minute on a busy emulator.
        suspend fun waitFor(restrictions: Set<String>) {
            withTimeoutOrNull(90_000) { while (blocked() != restrictions) delay(200) }
            assertEquals(restrictions, blocked())
        }
        val clock = "com.android.deskclock"
        val child = Profile(name = "Ada", apps = mapOf(clock to requireNotNull(zone.owner.stamp(clock))))
        val screen = ScreenDriver(UiDevice.getInstance(instrumentation))
        try {
            assertEquals(emptySet<String>(), blocked())
            zone.save(listOf(child))
            zone.change { it.copy(pin = Secrets.hash("135790"), managed = true,
                session = Session(child.id, zone.boot(), SystemClock.elapsedRealtime() + 300_000)) }
            zone.startActivity(Intent(zone, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            screen.await("Hello, Ada!")
            waitFor(expected)
            screen.find("Parent exit").click()
            screen.enter("Parent PIN", "135790")
            screen.press("Unlock")
            waitFor(emptySet())
        } finally {
            zone.change { Settings() }
            zone.owner.release()
            zone.remove(child.id)
        }
    }

    @Test fun aSessionStartsAtItsTimeAndStaysEndedAfterAParentExit() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val zone = instrumentation.targetContext.applicationContext as Zone
        assumeTrue("Not a managed device", zone.owner.dedicated)
        check(zone.profiles().isEmpty() && zone.settings.first() == Settings()) { "Run on an empty test installation" }
        val clock = "com.android.deskclock"
        val child = Profile(name = "Ada", apps = mapOf(clock to requireNotNull(zone.owner.stamp(clock))))
        val device = UiDevice.getInstance(instrumentation)
        val screen = ScreenDriver(device)
        suspend fun left() = zone.settings.first().session?.let(zone::left) ?: 0
        try {
            val start = ZonedDateTime.now().plusSeconds(75).truncatedTo(ChronoUnit.MINUTES)
            zone.save(listOf(child))
            zone.change { it.copy(pin = Secrets.hash("135790"), starts = listOf(AutoStart(child.id, DayOfWeek.entries.toSet(),
                start.toLocalTime(), start.toLocalTime().plusHours(1)))) }
            zone.setStartAlarm()
            // Another app is on screen and Kids Zone was never opened.
            device.pressHome()
            screen.await("Hello, Ada!", 180_000)
            assertFalse("Started early", ZonedDateTime.now().isBefore(start))
            withTimeoutOrNull(30_000) { while (!zone.owner.locked) delay(200) }
            assertTrue(zone.owner.locked)
            assertTrue("${left()}", left() in 55 * 60_000L..60 * 60_000L)

            screen.find("Parent exit").click()
            screen.enter("Parent PIN", "135790")
            screen.press("Unlock")
            withTimeoutOrNull(90_000) { while (zone.owner.locked) delay(200) }
            assertFalse(zone.owner.locked)
            assertNull(zone.startAutomatic())
            // Android closes Kids Zone when it unlocks the device, so a parent opens it again.
            zone.startActivity(Intent(zone, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            screen.await("Welcome back")
            screen.enter("Parent PIN", "135790")
            screen.press("Unlock")
            screen.await("Parent controls", 90_000)
            screen.press(screen.find(By.textStartsWith("Continue for Ada until")).text)
            screen.await("Hello, Ada!")
            assertTrue("${left()}", left() in 50 * 60_000L..60 * 60_000L)
        } finally {
            zone.change { Settings() }
            zone.setStartAlarm()
            zone.owner.release()
            zone.remove(child.id)
        }
    }
}
