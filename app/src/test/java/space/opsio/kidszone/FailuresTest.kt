package space.opsio.kidszone

import java.io.IOException
import javax.crypto.AEADBadTagException
import org.junit.Assert.*
import org.junit.Test

class FailuresTest {
    @Test fun parentsCanTellFailuresApart() {
        val messages = listOf(AEADBadTagException(), BackupTooLarge(), DevicePolicyFailure(SecurityException()),
            IOException(), IllegalStateException()).map(::failureMessage)
        assertEquals(messages.size, messages.distinct().size)
        assertTrue(messages[0].contains("passphrase"))
        assertTrue(messages[1].contains("24 MiB"))
        assertTrue(messages[2].contains("device"))
    }

    @Test fun diagnosticsKeepTheCauseWithoutItsMessage() {
        val text = diagnostics(DevicePolicyFailure(IllegalStateException("child name Zuri")))
        assertTrue(text.contains("DevicePolicyFailure"))
        assertTrue(text.contains("java.lang.IllegalStateException"))
        assertTrue(text.contains("FailuresTest"))
        assertFalse(text.contains("Zuri"))
    }
}
