package space.opsio.kidszone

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
        val attempts = Attempts().fail(1).fail(2).fail(3)
        assertFalse(attempts.allowed(4))
        assertTrue(attempts.allowed(120_004))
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
