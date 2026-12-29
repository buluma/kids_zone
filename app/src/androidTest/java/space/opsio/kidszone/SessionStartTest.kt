package space.opsio.kidszone

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SessionStartTest {
    @Test fun restoredPinRequestNeedsActualScreenPinning() = runBlocking<Unit> {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val zone = instrumentation.targetContext.applicationContext as Zone
        check(zone.profiles().isEmpty() && zone.settings.first() == Settings())
        val device = UiDevice.getInstance(instrumentation)
        val screen = ScreenDriver(device)
        val clock = "com.android.deskclock"
        val child = Profile(name = "Ada", apps = mapOf(clock to requireNotNull(zone.owner.stamp(clock))))
        val session = Session(child.id, zone.boot(), android.os.SystemClock.elapsedRealtime() + 300_000, requirePinning = true)
        val pin = (100000..999999).random().toString()
        try {
            zone.save(listOf(child))
            zone.change { it.copy(pin = Secrets.hash(pin), session = session) }
            zone.startActivity(Intent(zone, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            screen.await("Screen not pinned")
            assertFalse(device.hasObject(By.text("Clock")))
            assertFalse(device.hasObject(By.text("SCREEN PINNED")))
            assertEquals(session, zone.settings.first().session)
            screen.press("Parent exit")
            screen.enter("Parent PIN", pin)
            screen.press("Unlock")
            screen.await("Parent controls")
            assertNull(zone.settings.first().session)
        } finally {
            zone.change { Settings() }
            zone.remove(child.id)
        }
    }

    @Test fun parentTypesACustomLength() = runBlocking<Unit> {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val zone = instrumentation.targetContext.applicationContext as Zone
        check(zone.profiles().isEmpty() && zone.settings.first() == Settings()) { "Run on an empty test installation" }
        val clock = "com.android.deskclock"
        val child = Profile(name = "Ada", apps = mapOf(clock to requireNotNull(zone.owner.stamp(clock))))
        val device = UiDevice.getInstance(instrumentation)
        val screen = ScreenDriver(device)
        try {
            zone.save(listOf(child))
            zone.change { it.copy(pin = Secrets.hash("135790")) }
            zone.startActivity(Intent(zone, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            screen.await("Welcome back")
            screen.enter("Parent PIN", "135790")
            screen.press("Unlock")
            screen.await("Parent controls")
            screen.press("Start")
            screen.find(By.textStartsWith("30 min • Ends at"))
            screen.press("3 hr")
            screen.find(By.textStartsWith("3 h 0 min • Ends at"))
            if (!zone.owner.dedicated) screen.toggle("Pin Kids Zone")
            screen.enter("Minutes • 1 to 720", "721")
            screen.await("Enter 1 to 720 minutes.")
            screen.enter("Confirm parent PIN", "135790")
            assertFalse(device.hasObject(By.clickable(true).enabled(true).hasDescendant(By.text("Start session"))))
            screen.enter("Minutes • 1 to 720", "95")
            screen.find(By.textStartsWith("1 h 35 min • Ends at"))
            screen.press("Start session")
            screen.await("Hello, Ada!")
            val left = zone.left(zone.settings.first().session!!)
            assertTrue("$left", left in 92 * 60_000L..95 * 60_000L)
            screen.find(By.textStartsWith("1:3"))
        } finally {
            zone.change { Settings() }
            zone.remove(child.id)
        }
    }
}
