package space.opsio.kidszone

import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class EventsTest {
    private val at = Reading(1_798_470_600_000, "Africa/Nairobi", 81_000, 5, true)
    private fun Happening.text() = describe({ "App $it" }, { "Child $it" })

    @Test fun savedEventsKeepTheirTypeAndDetails() {
        val event = event("ada", AppRefused("paint", Reason.WINDOW, "Bedtime"), "one", at, "2026-12-28")
        assertEquals("app.refused", event.type)
        assertEquals(at, Json.decodeFromString<Reading>(event.at))
        assertEquals(AppRefused("paint", Reason.WINDOW, "Bedtime"), event.what())
    }

    @Test fun eventsFromAnotherVersionAreSkipped() {
        val event = event("ada", LockRestored, "one", at, "2026-12-28")
        assertNull(event.copy(data = """{"type":"later.version"}""").what())
    }

    @Test fun theSameUseAlwaysHasTheSameId() {
        val use = Stretch("ada", "2026-12-28", "paint", true, at, 60_000)
        assertEquals(use.event().id, use.copy(time = 65_000).event().id)
        assertNotEquals(use.event().id, use.copy(start = at.copy(boot = 6)).event().id)
        assertNotEquals(use.event().id, use.copy(child = "zuri").event().id)
        assertEquals("2026-12-28", use.event().day)
        assertEquals(AppUsed("paint", 60_000, true), use.event().what())
    }

    @Test fun parentsCanReadWhatHappened() {
        assertEquals("Session started • 30 min", SessionStarted(30, true).text())
        assertEquals("Session moved from Child ada to Child zuri", SessionSwitched("ada", "zuri").text())
        assertEquals("Session ended • Time was up", SessionEnded(Ending.TIME).text())
        assertEquals("App paint • 5 min", AppUsed("paint", 300_000, true).text())
        assertEquals("App paint • 5 min • not approved", AppUsed("paint", 300_000, false).text())
        assertEquals("Tried to open App paint • Bedtime", AppRefused("paint", Reason.WINDOW, "Bedtime").text())
        assertEquals("Closed App paint, App maths • Daily limit reached",
            AppsClosed(setOf("paint", "maths"), Reason.DEVICE_BUDGET).text())
        assertEquals("Extra time given • All screen time 15 min, App paint 5 min",
            ExtraGiven(Amounts(device = 900_000, apps = mapOf("paint" to 300_000)), true).text())
        assertEquals("Wrong parent PIN • Locked for two minutes", PinFailed(PARENT, true).text())
        assertEquals("Wrong child PIN", PinFailed("child", false).text())
        assertEquals("Clock changed by 5 h 0 min • Day held", ClockHeld(-18_000_000).text())
        assertEquals("3 events were deleted before the family server got them", EventsDropped(3).text())
        assertEquals("Usage access off • Alerts on • Supervised", AccessChanged(false, true, false).text())
    }
}
