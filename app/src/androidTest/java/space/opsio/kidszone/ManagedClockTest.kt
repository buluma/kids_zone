package space.opsio.kidszone

import android.content.Intent
import android.os.SystemClock
import android.os.UserManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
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
class ManagedClockTest {
    @Test fun theClockIsLockedUntilAParentEndsTheSession() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val zone = instrumentation.targetContext.applicationContext as Zone
        assumeTrue("Not a managed device", zone.owner.dedicated)
        check(zone.profiles().isEmpty() && zone.settings.first() == Settings()) { "Run on an empty test installation" }
        val users = zone.getSystemService(UserManager::class.java)
        fun locked() = users.hasUserRestriction(UserManager.DISALLOW_CONFIG_DATE_TIME)
        // Checking a PIN can take half a minute on a busy emulator.
        suspend fun becomes(expected: Boolean) = withTimeoutOrNull(90_000) { while (locked() != expected) delay(200); true } == true
        val clock = "com.android.deskclock"
        val child = Profile(name = "Ada", apps = mapOf(clock to requireNotNull(zone.owner.stamp(clock))))
        val screen = ScreenDriver(UiDevice.getInstance(instrumentation))
        try {
            assertFalse(locked())
            zone.save(listOf(child))
            zone.change { it.copy(pin = Secrets.hash("135790"), managed = true,
                session = Session(child.id, zone.boot(), SystemClock.elapsedRealtime() + 300_000)) }
            zone.startActivity(Intent(zone, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            screen.await("Hello, Ada!")
            assertTrue("The clock can still be changed", becomes(true))
            screen.find("Parent exit").click()
            screen.enter("Parent PIN", "135790")
            screen.press("Unlock")
            assertTrue("The clock is still locked", becomes(false))
        } finally {
            zone.change { Settings() }
            zone.owner.release()
            zone.remove(child.id)
        }
    }
}
