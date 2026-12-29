package space.opsio.kidszone

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.TextStyle
import java.util.Locale
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RulesTabTest {
    @Test fun parentAddsBedtimeAndALimitAndPausesAnApp() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val zone = instrumentation.targetContext.applicationContext as Zone
        check(zone.profiles().isEmpty() && zone.settings.first() == Settings()) { "Run on an empty test installation" }
        val device = UiDevice.getInstance(instrumentation)
        val clock = "com.android.deskclock"
        val child = Profile(name = "Ada", apps = mapOf(clock to requireNotNull(zone.owner.stamp(clock))))
        val screen = ScreenDriver(device)
        try {
            zone.save(listOf(child))
            zone.change { it.copy(pin = Secrets.hash("135790")) }
            zone.startActivity(Intent(zone, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            screen.await("Welcome back")
            screen.enter("Parent PIN", "135790")
            screen.press("Unlock")
            screen.await("Parent controls")
            screen.press("Edit profile")
            screen.press("Rules")
            screen.press("Add bedtime")
            screen.toggle("Allow Clock")
            screen.press("Individual app limits (0)")
            screen.enter("Clock • minutes", "30")
            screen.press("Use ${LocalDate.now().dayOfWeek.getDisplayName(TextStyle.FULL, Locale.getDefault())}'s limits every day")
            screen.toggle("Pause Clock")
            screen.press("Review and save")
            screen.enter("Confirm parent PIN", "135790")
            screen.press("Save profile")
            screen.await("Parent controls")
            val saved = zone.profiles().single().rules
            val bedtime = Window("Bedtime", DayOfWeek.entries.toSet(), LocalTime.of(21, 0), LocalTime.of(7, 0), setOf(clock), saved.windows.single().id)
            val limits = DayOfWeek.entries.associateWith { Amounts(apps = mapOf(clock to 30 * 60_000L)) }
            assertEquals(Rules(blocked = setOf(clock), windows = listOf(bedtime), budgets = limits), saved)
        } finally {
            zone.change { Settings() }
            zone.remove(child.id)
        }
    }
}
