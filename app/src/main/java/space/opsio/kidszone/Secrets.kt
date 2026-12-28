package space.opsio.kidszone

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.Serializable

@Serializable
data class Attempts(val count: Int = 0, val retryAt: Long = 0, val boot: Int = -1) {
    /** Uses time since boot because a child can change the clock. A reboot restarts the wait. */
    fun allowed(currentBoot: Int, elapsed: Long) = retryAt == 0L ||
        elapsed >= if (boot == currentBoot && retryAt <= elapsed + WAIT) retryAt else WAIT

    fun fail(currentBoot: Int, elapsed: Long) =
        if (count >= 2) Attempts(0, elapsed + WAIT, currentBoot) else Attempts(count + 1)

    private companion object { const val WAIT = 120_000L }
}

object Secrets {
    private val random = SecureRandom()
    private val magic = "KZ01".toByteArray()
    private fun bytes(size: Int) = ByteArray(size).also(random::nextBytes)
    fun recovery() = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes(18))

    private fun derive(secret: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(secret.toCharArray(), salt, 600_000, 256)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    fun hash(secret: String): String {
        val salt = bytes(16)
        return Base64.getEncoder().encodeToString(salt + derive(secret, salt))
    }

    fun matches(secret: String, hash: String): Boolean {
        val data = Base64.getDecoder().decode(hash)
        return data.size == 48 && MessageDigest.isEqual(data.copyOfRange(16, 48), derive(secret, data.copyOf(16)))
    }

    private fun cipher(mode: Int, pass: String, salt: ByteArray, iv: ByteArray) =
        Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(derive(pass, salt), "AES"), GCMParameterSpec(128, iv))
            updateAAD(magic)
        }

    fun encrypt(pass: String, payload: ByteArray): ByteArray {
        val salt = bytes(16)
        val iv = bytes(12)
        return magic + salt + iv + cipher(Cipher.ENCRYPT_MODE, pass, salt, iv).doFinal(payload)
    }

    fun decrypt(pass: String, file: ByteArray): ByteArray {
        require(file.size >= 48 && file.copyOf(4).contentEquals(magic))
        return cipher(Cipher.DECRYPT_MODE, pass, file.copyOfRange(4, 20), file.copyOfRange(20, 32))
            .doFinal(file, 32, file.size - 32)
    }
}

/** Encrypts with a key Android keeps for this installation. The key cannot be read or copied to another device. */
object DeviceKey {
    private const val ALIAS = "family"
    private const val IV = 12
    private fun cipher() = Cipher.getInstance("AES/GCM/NoPadding")
    private fun existing() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.getKey(ALIAS, null) as SecretKey?

    private fun create() = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
        init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
    }.generateKey()

    fun encrypt(text: String): String {
        val cipher = cipher().apply { init(Cipher.ENCRYPT_MODE, existing() ?: create()) }
        return Base64.getEncoder().encodeToString(cipher.iv + cipher.doFinal(text.toByteArray()))
    }

    fun decrypt(sealed: String): String {
        val data = Base64.getDecoder().decode(sealed)
        val key = existing() ?: throw GeneralSecurityException("No key")
        return cipher().apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, data, 0, IV)) }
            .doFinal(data, IV, data.size - IV).decodeToString()
    }
}
