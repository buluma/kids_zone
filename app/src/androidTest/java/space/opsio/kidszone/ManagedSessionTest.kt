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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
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

            // The Home key opens Kids Zone again as the Home app, which Android closes at the exit.
            device.pressHome()
            delay(2_000)
            screen.await("Hello, Ada!")
            exit(screen)
            assertNull(zone.startAutomatic())
            screen.press("Schedules")
            screen.press(screen.find(By.textStartsWith("Continue for Ada until")).text)
            screen.await("Hello, Ada!")
            assertTrue("${left()}", left() in 50 * 60_000L..60 * 60_000L)
            exit(screen)
            // Another app cannot use the same way in. Parent controls lock once Android says they left the screen.
            device.pressHome()
            delay(5_000)
            zone.startActivity(Intent(zone, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("handover", "guess"))
            screen.await("Welcome back")
        } finally {
            zone.change { Settings() }
            zone.setStartAlarm()
            zone.owner.release()
            zone.remove(child.id)
        }
    }

    /** One PIN is enough to end the session and reach parent controls, which stay open. */
    private suspend fun exit(screen: ScreenDriver) {
        screen.find("Parent exit").click()
        screen.enter("Parent PIN", "135790")
        screen.press("Unlock")
        withTimeoutOrNull(90_000) { while (zone.owner.locked) delay(200) }
        assertFalse(zone.owner.locked)
        delay(3_000)
        screen.await("Parent controls", 5_000)
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val zone = instrumentation.targetContext.applicationContext as Zone

    /** Runs with a start that is due now but has not happened yet. */
    private fun withDueStart(block: suspend (ScreenDriver) -> Unit) = runBlocking {
        assumeTrue("Not a managed device", zone.owner.dedicated)
        check(zone.profiles().isEmpty() && zone.settings.first() == Settings()) { "Run on an empty test installation" }
        val child = Profile(name = "Ada")
        try {
            zone.save(listOf(child))
            zone.change { it.copy(pin = Secrets.hash("135790")) }
            block(ScreenDriver(UiDevice.getInstance(instrumentation)))
        } finally {
            zone.change { Settings() }
            zone.setStartAlarm()
            zone.owner.release()
            zone.remove(child.id)
        }
    }

    private suspend fun makeDue() {
        val now = ZonedDateTime.now().toLocalTime()
        val child = zone.profiles().single().id
        zone.change { it.copy(starts = listOf(AutoStart(child, DayOfWeek.entries.toSet(), now.minusMinutes(1), now.plusHours(1)))) }
    }

    @Test fun aSavedStartLocksTheDeviceEvenIfKidsZoneIsLeftAtOnce() = withDueStart { screen ->
        makeDue()
        // Leaving Kids Zone cancels everything it still had to do after this.
        assertNotNull(zone.startAutomatic())
        screen.await("Hello, Ada!", 20_000)
        withTimeoutOrNull(10_000) { while (!zone.owner.locked) delay(200) }
        assertTrue(zone.owner.locked)
    }

    @Test fun aStartHidesANewRecoveryCode() = withDueStart { screen ->
        zone.startActivity(Intent(zone, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        screen.await("Welcome back")
        screen.enter("Parent PIN", "135790")
        screen.press("Unlock")
        screen.await("Parent controls", 90_000)
        screen.press("Settings")
        screen.press("Change PIN and recovery code")
        screen.enter("Current PIN", "135790")
        screen.enter("Parent PIN • 6–12 digits", "246800")
        screen.enter("Repeat PIN", "246800")
        screen.press("Continue")
        screen.await("Your recovery code", 120_000)
        makeDue()
        instrumentation.runOnMainSync { zone.notes.launch(Dispatchers.Main) { zone.followStarts() } }
        screen.await("Hello, Ada!", 20_000)
    }
}
