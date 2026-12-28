package space.opsio.kidszone

import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class SecurityTest {
    @Test fun saltsAndVerification() {
        val hash = Secrets.hash("123456")
        assertNotEquals(hash, Secrets.hash("123456"))
        assertTrue(Secrets.matches("123456", hash))
        assertFalse(Secrets.matches("654321", hash))
    }

    @Test fun thirdFailureLocksAllAttemptsUntilTimeout() {
        val attempts = Attempts().fail(5, 1).fail(5, 2).fail(5, 3)
        assertFalse(attempts.allowed(5, 4))
        assertFalse(attempts.allowed(5, 120_002))
        assertTrue(attempts.allowed(5, 120_003))
    }

    @Test fun rebootRestartsTheWaitWithoutStretchingIt() {
        val attempts = Attempts().fail(5, 900_000).fail(5, 900_000).fail(5, 900_000)
        assertFalse(attempts.allowed(6, 119_999))
        assertTrue(attempts.allowed(6, 120_000))
    }

    @Test fun unknownBootCountStillLocksAndRecovers() {
        val attempts = Attempts().fail(-1, 900_000).fail(-1, 900_000).fail(-1, 900_000)
        assertFalse(attempts.allowed(-1, 900_001))
        assertTrue(attempts.allowed(-1, 1_020_000))
        assertFalse(attempts.allowed(-1, 1_000))
        assertTrue(attempts.allowed(-1, 120_000))
    }

    @Test fun wallClockLockFromAnEarlierVersionCannotLastForYears() {
        val saved = Json.decodeFromString<Settings>("""{"failures":{"count":0,"retryAt":1893456000000}}""")
        assertFalse(saved.attempts(PARENT).allowed(5, 1_000))
        assertTrue(saved.attempts(PARENT).allowed(5, 120_000))
    }

    @Test fun credentialsKeepSeparateAttempts() {
        val settings = Settings().withAttempts(PARENT, Attempts(2)).withAttempts("ada", Attempts(1))
        val childSucceeded = settings.withAttempts("ada", Attempts())
        assertEquals(2, childSucceeded.attempts(PARENT).count)
        assertEquals(0, childSucceeded.attempts("ada").count)
        assertEquals(0, settings.attempts(RECOVERY).count)
        assertEquals(Settings(), Settings().withAttempts("ada", Attempts(1)).withAttempts("ada", Attempts()))
    }

    @Test fun backupRejectsIncorrectPassphraseAndModification() {
        val pass = "twelve words here"
        val file = Secrets.encrypt(pass, "profile data".toByteArray())
        assertArrayEquals("profile data".toByteArray(), Secrets.decrypt(pass, file))
        assertThrows(java.security.GeneralSecurityException::class.java) { Secrets.decrypt("incorrect", file) }
        file[file.lastIndex] = (file.last().toInt() xor 1).toByte()
        assertThrows(java.security.GeneralSecurityException::class.java) { Secrets.decrypt(pass, file) }
    }
}
