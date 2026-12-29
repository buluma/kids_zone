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
            closeKeyboard()
            val middle = device.displayHeight / 2
            val reach = device.displayHeight / 6 * direction
            device.swipe(device.displayWidth / 2, middle - reach, device.displayWidth / 2, middle + reach, 40)
            device.waitForIdle()
            device.wait(Until.findObject(selector), 700)?.let { return it }
        }
        throw AssertionError("No $selector. On screen: " + device.findObjects(By.textContains("")).mapNotNull { it.text })
    }

    fun find(text: String) = find(By.text(text))

    /** Waits until the page stops coasting after a swipe. A tap on a moving button lands beside it. */
    private fun settled(selector: BySelector): UiObject2 {
        var last = find(selector).visibleBounds
        repeat(20) {
            Thread.sleep(150)
            val now = find(selector)
            if (now.visibleBounds == last) return now
            last = now.visibleBounds
        }
        throw AssertionError("$selector never stopped moving")
    }

    /** Buttons can stay disabled for a moment after their fields are filled. */
    fun press(text: String) {
        closeKeyboard()
        settled(By.clickable(true).enabled(true).hasDescendant(By.text(text))).click()
        device.waitForIdle()
    }

    fun toggle(label: String) {
        closeKeyboard()
        val row = settled(By.text(label)).visibleCenter
        device.findObjects(By.checkable(true)).minBy { abs(it.visibleCenter.y - row.y) }.click()
        device.waitForIdle()
    }

    fun enter(label: String, text: String) {
        find(By.clazz("android.widget.EditText").hasDescendant(By.text(label))).text = text
        device.waitForIdle()
    }

    /** The keyboard can appear late. It covers buttons, moves the page and takes swipes meant for the page. */
    private fun closeKeyboard() {
        fun shown() = "mInputShown=true" in device.executeShellCommand("dumpsys input_method")
        if (!shown()) return
        device.pressBack()
        repeat(20) { if (shown()) Thread.sleep(100) }
        device.waitForIdle()
    }

    fun await(text: String, timeout: Long = 60_000) {
        if (!device.wait(Until.hasObject(By.text(text)), timeout))
            throw AssertionError("No $text. On screen: " + device.findObjects(By.textContains("")).mapNotNull { it.text })
    }
}
