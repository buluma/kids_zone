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
            repeat(3) { assertFalse(zone.verify(pin.reversed() + "0", hash)) }
            val locked = zone.settings.first().failures
            assertFalse(locked.allowed(System.currentTimeMillis()))
            assertFalse(zone.verify(pin, hash))
            assertEquals(locked, zone.settings.first().failures)
        } finally {
            zone.change { Settings() }
        }
    }
}
