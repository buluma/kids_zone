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
class ParentNavigationTest {
    @Test fun firstProfileUndoPreviewAndBack() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val zone = instrumentation.targetContext.applicationContext as Zone
        check(zone.profiles().isEmpty() && zone.settings.first() == Settings())
        val device = UiDevice.getInstance(instrumentation)
        val screen = ScreenDriver(device)
        try {
            zone.change { it.copy(pin = Secrets.hash("135790")) }
            zone.startActivity(Intent(zone, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            screen.await("Welcome back")
            assertFalse(device.hasObject(By.text("Use PIN")))
            screen.find("Use recovery code")
            screen.enter("Parent PIN", "135790")
            screen.press("Unlock")
            screen.press("Add child")
            screen.enter("Child name", "Ada")
            screen.enter("Search apps", "Clock")
            screen.toggle("Clock")
            screen.enter("Category for Clock", "Tools")
            screen.toggle("Clock")
            screen.press("Undo")
            screen.find("Category for Clock")
            screen.press("Appearance")
            screen.toggle("Large icons for younger children")
            screen.press("Rules")
            screen.press("Preview as child")
            screen.find("1 of 1 apps available")
            assertNull(zone.settings.first().session)
            screen.press("Review and save")
            screen.enter("Confirm parent PIN", "135790")
            screen.press("Save profile")
            screen.await("Profile saved for Ada.")
            val child = zone.profiles().single()
            assertTrue(child.largeIcons)
            assertEquals("Tools", child.groups["com.android.deskclock"])
            screen.press("Choose session length")
            screen.find("1 available now • 0 restricted")
            device.pressBack()
            screen.await("Profile saved for Ada.")
            screen.press("Go to Home")
            screen.press("Edit profile")
            screen.enter("Child name", "Bob")
            screen.press("Cancel")
            screen.press("Keep editing")
            device.pressBack()
            screen.press("Discard")
            screen.await("Parent controls")
            assertEquals(child, zone.profiles().single())
        } finally {
            zone.change { Settings() }
            zone.profiles().forEach { zone.remove(it.id) }
        }
    }
}
