package space.opsio.kidszone

import android.content.Intent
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
class RecoveryCodeTest {
    @Test fun unconfirmedCodeSurvivesRotationAndIsNeverSavedUnseen() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val zone = instrumentation.targetContext.applicationContext as Zone
        check(zone.profiles().isEmpty() && zone.settings.first() == Settings())
        val device = UiDevice.getInstance(instrumentation)
        fun open() = zone.startActivity(Intent(zone, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        fun setUp() {
            assertTrue(device.wait(Until.hasObject(By.text("Set up Kids Zone")), 15000))
            repeat(2) { index ->
                val field = device.wait(Until.findObjects(By.clazz("android.widget.EditText")), 10000)[index]
                field.text = "135790"
            }
            if (device.hasObject(By.pkg("com.android.inputmethod.latin"))) device.pressBack()
            device.wait(Until.findObject(By.text("Continue")), 10000).click()
            assertTrue(device.wait(Until.hasObject(By.text("Your recovery code")), 60000))
        }
        try {
            open()
            setUp()
            assertEquals("", zone.settings.first().pin)
            device.setOrientationLeft()
            assertTrue(device.wait(Until.hasObject(By.text("Your recovery code")), 15000))
            device.setOrientationNatural()

            device.pressHome()
            assertTrue(device.wait(Until.gone(By.text("Your recovery code")), 10000))
            open()
            setUp()
            device.wait(Until.findObject(By.text("Confirm and save PIN")), 10000).click()
            assertTrue(device.wait(Until.hasObject(By.text("Welcome back")), 15000))
            assertTrue(zone.settings.first().pin.isNotEmpty())
        } finally {
            device.unfreezeRotation()
            zone.change { Settings() }
        }
    }
}
