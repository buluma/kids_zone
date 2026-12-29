package space.opsio.kidszone

import org.junit.Assert.*
import org.junit.Test

class PolicyTest {
    private val ada = Profile(name = "Ada", apps = mapOf("paint" to 10L))
    private val zuri = Profile(name = "Zuri", apps = mapOf("notes" to 20L))

    @Test fun approvalsAreIsolatedAndBoundToInstall() {
        assertTrue(ada.allows("paint", 10))
        assertTrue(zuri.allows("notes", 20))
        assertFalse(ada.allows("notes", 20))
        assertFalse(zuri.allows("paint", 10))
        assertFalse(ada.allows("new.game", 30))
        assertFalse(ada.allows("paint", null))
        assertFalse(ada.allows("paint", 11))
    }

    @Test fun rebootAndDeadlineCloseTheSession() {
        val session = Session(ada.id, boot = 2, deadline = 1000)
        assertEquals(100L, session.remaining(2, 900))
        assertEquals(0L, session.remaining(2, 1000))
        assertEquals(0L, session.remaining(3, 100))
    }

    @Test fun sharedProtectionRequiresAndroidConfirmationEvenAfterSwitchingOrRestart() {
        val session = Session(ada.id, boot = 2, deadline = 1000)
        assertTrue(session.canOpenApps(managed = false, locked = false, pinned = false))
        val requested = session.copy(requirePinning = true)
        assertFalse(requested.canOpenApps(false, false, false))
        assertTrue(requested.canOpenApps(false, false, true))
        val saved = kotlinx.serialization.json.Json.encodeToString(Session.serializer(), requested.copy(id = zuri.id))
        val restored = kotlinx.serialization.json.Json.decodeFromString(Session.serializer(), saved)
        assertFalse(restored.canOpenApps(false, false, false))
        assertEquals(session.deadline, restored.deadline)
        assertFalse(session.canOpenApps(managed = true, locked = false, pinned = true))
        assertTrue(session.canOpenApps(managed = true, locked = true, pinned = false))
    }

    @Test fun biometricStartDefaultsToProtectionAndCannotReplaceAnotherSession() {
        val enabled = Settings(pin = "saved", biometric = true)
        val request = Session(ada.id, 2, 900)
        val shared = enabled.startSession(request, enabled, managedDevice = false, byBiometric = true)
        assertTrue(shared.session!!.requirePinning)
        assertFalse(shared.managed)
        val dedicated = enabled.startSession(request, enabled, managedDevice = true, byBiometric = true)
        assertTrue(dedicated.managed)
        assertFalse(dedicated.session!!.requirePinning)
        for (changed in listOf(enabled.copy(biometric = false), enabled.copy(pin = "changed"), shared)) {
            assertSame(changed, changed.startSession(request, enabled, managedDevice = false, byBiometric = true))
        }
        val pinOnly = enabled.copy(biometric = false)
        assertFalse(pinOnly.startSession(request, pinOnly, false, byBiometric = false, pinScreen = false).session!!.requirePinning)
    }

    @Test fun sharedGuardRequiresLiveProtectionAndNeverPinsApprovedTasks() {
        val prefs = Settings(pin = "saved", biometric = true)
        val request = Session(ada.id, 2, 900, shared = true)
        val active = prefs.startSession(request, prefs, false, true).session!!
        assertTrue(active.shared)
        assertFalse(active.requirePinning)
        assertFalse(active.canOpenApps(false, false, false))
        assertTrue(active.canOpenApps(false, false, false, guarding = true))
        assertFalse(prefs.startSession(request, prefs, true, true).session!!.shared)
        val now = java.time.ZonedDateTime.now()
        val spent = Spent(ada.id, now.toLocalDate(), null, null)
        assertTrue(ada.permitsForeground("paint", 10, now, spent, 100))
        assertFalse(ada.permitsForeground("paint", 11, now, spent, 100))
        assertFalse(ada.permitsForeground("settings", 20, now, spent, 100))
        assertFalse(ada.permitsForeground("paint", 10, now, spent, 0))
    }

    @Test fun recentsCanResumeBeforeKidsZonePauses() {
        val events = listOf(
            ScreenEvent(100, ScreenEvent.Type.OPENED, "zone/Main"),
            ScreenEvent(130, ScreenEvent.Type.OPENED, "launcher/Recents"),
            ScreenEvent(160, ScreenEvent.Type.CLOSED, "zone/Main")
        )
        assertEquals("launcher", foregroundPackage(events, null))
        assertEquals("paint", foregroundPackage(emptyList(), "paint"))
        assertNull(foregroundPackage(null, "paint"))
    }

    @Test fun onlyAnOptedInActiveSessionPromptsAutomaticallyOnParentExit() {
        val prefs = Settings(biometric = true)
        val active = prefs.copy(session = Session(ada.id, 2, 900))
        assertFalse(prefs.promptOnExit(true))
        assertTrue(active.promptOnExit(true))
        assertFalse(active.promptOnExit(false))
        assertFalse(active.copy(biometric = false).promptOnExit(true))
    }

    @Test fun categoriesComeOnlyFromAllowedApps() {
        val child = ada.copy(groups = mapOf("paint" to "Art", "notes" to "School", "blank" to " "))
        assertEquals(listOf("Art"), child.categories(listOf("paint", "blank")))
        assertEquals(emptyList<String>(), child.categories(emptyList()))
    }

    @Test fun unapprovingAnAppDropsItsCategory() {
        val child = ada.copy(groups = mapOf("paint" to "Art"))
        val removed = child.unapprove("paint")
        assertFalse(removed.allows("paint", 10))
        assertEquals(emptyMap<String, String>(), removed.groups)
    }
}
