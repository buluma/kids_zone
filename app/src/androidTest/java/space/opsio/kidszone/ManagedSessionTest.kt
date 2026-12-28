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
}
