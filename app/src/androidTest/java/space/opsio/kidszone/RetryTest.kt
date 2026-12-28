package space.opsio.kidszone

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RetryTest {
    @Test fun repeatedFailuresPreventCredentialChecksUntilTimeout() = runBlocking {
        val zone = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Zone
        check(zone.profiles().isEmpty() && zone.settings.first() == Settings())
        val pin = (100000 + java.security.SecureRandom().nextInt(900000)).toString()
        val hash = Secrets.hash(pin)
        try {
            repeat(3) { assertFalse(zone.verify(pin.reversed() + "0", hash, PARENT)) }
            val locked = zone.settings.first().failures
            assertFalse(zone.allowed(locked))
            assertFalse(zone.verify(pin, hash, PARENT))
            assertEquals(locked, zone.settings.first().failures)
        } finally {
            zone.change { Settings() }
        }
    }

    @Test fun childPinAttemptsNeverTouchParentAttempts() = runBlocking {
        val zone = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Zone
        check(zone.profiles().isEmpty() && zone.settings.first() == Settings())
        val pin = Secrets.hash("135790")
        val child = Secrets.hash("2468")
        try {
            repeat(2) { assertFalse(zone.verify("0", pin, PARENT)) }
            assertTrue(zone.verify("2468", child, "ada"))
            assertEquals(2, zone.settings.first().attempts(PARENT).count)
            repeat(3) { assertFalse(zone.verify("0", child, "ada")) }
            assertFalse(zone.verify("2468", child, "ada"))
            assertTrue(zone.verify("135790", pin, PARENT))
            assertTrue(zone.verify("135790", pin, RECOVERY))
        } finally {
            zone.change { Settings() }
        }
    }
}
