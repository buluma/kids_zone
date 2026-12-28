package space.opsio.kidszone

import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import kotlin.math.abs

/** Drives long pages in short overlapping swipes, because UiScrollable gives up early on a slow emulator. */
class ScreenDriver(private val device: UiDevice) {
    fun find(selector: BySelector): UiObject2 {
        device.wait(Until.findObject(selector), 3000)?.let { return it }
        for (direction in listOf(-1, 1)) repeat(15) {
            val middle = device.displayHeight / 2
            val reach = device.displayHeight / 6 * direction
            device.swipe(device.displayWidth / 2, middle - reach, device.displayWidth / 2, middle + reach, 40)
            device.waitForIdle()
            device.wait(Until.findObject(selector), 700)?.let { return it }
        }
        throw AssertionError("No $selector. On screen: " + device.findObjects(By.textContains("")).mapNotNull { it.text })
    }

    fun find(text: String) = find(By.text(text))

    /** Buttons can stay disabled for a moment after their fields are filled. */
    fun press(text: String) {
        find(By.clickable(true).enabled(true).hasDescendant(By.text(text))).click()
        device.waitForIdle()
    }

    fun toggle(label: String) {
        val row = find(label).visibleCenter
        device.findObjects(By.checkable(true)).minBy { abs(it.visibleCenter.y - row.y) }.click()
        device.waitForIdle()
    }

    fun enter(label: String, text: String) {
        find(By.clazz("android.widget.EditText").hasDescendant(By.text(label))).text = text
        device.waitForIdle()
    }

    fun await(text: String, timeout: Long = 60_000) {
        if (!device.wait(Until.hasObject(By.text(text)), timeout))
            throw AssertionError("No $text. On screen: " + device.findObjects(By.textContains("")).mapNotNull { it.text })
    }
}
