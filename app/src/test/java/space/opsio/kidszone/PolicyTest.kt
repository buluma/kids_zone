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
