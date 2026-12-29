package space.opsio.kidszone

import android.content.Intent
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EmergencyTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val zone = instrumentation.targetContext.applicationContext as Zone
    private val device = UiDevice.getInstance(instrumentation)
    private val screen = ScreenDriver(device)

    private fun opensWithoutAPin(length: Long, title: String) = runBlocking {
        check(zone.profiles().isEmpty() && zone.settings.first() == Settings()) { "Run on an empty test installation" }
        val clock = "com.android.deskclock"
        val child = Profile(name = "Ada", apps = mapOf(clock to requireNotNull(zone.owner.stamp(clock))))
        try {
            zone.save(listOf(child))
            val session = Session(child.id, zone.boot(), SystemClock.elapsedRealtime() + length)
            zone.change { it.copy(pin = Secrets.hash("135790"), session = session) }
            zone.startActivity(Intent(zone, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            screen.await(title)
            assertTrue(device.hasObject(By.text("Parent exit")))
            assertFalse("Emergency is on the child's screen", device.hasObject(By.text("Emergency")))
            screen.press("Parent exit")
            screen.press("Emergency")
            assertTrue("The emergency dialer did not open",
                device.wait(Until.gone(By.pkg(zone.packageName)), 20_000))
            assertTrue(zone.owner.emergencyOpen(child))
            assertEquals(session, zone.settings.first().session)
        } finally {
            device.pressHome()
            zone.change { Settings() }
            zone.remove(child.id)
        }
    }

    @Test fun parentExitLeadsToItDuringASession() = opensWithoutAPin(300_000, "Hello, Ada!")

    @Test fun parentExitLeadsToItWhenTimeIsUp() = opensWithoutAPin(1_000, "Time is up")
}
