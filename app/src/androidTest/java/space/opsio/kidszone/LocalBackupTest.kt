package space.opsio.kidszone

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.security.GeneralSecurityException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalBackupTest {
    @Test fun encryptedRoundTripPreservesLocalCredentialsAndRequiresAppReview() = runBlocking {
        val zone = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Zone
        val before = zone.settings.first()
        val original = zone.profiles()
        check(original.isEmpty()) { "Use an empty disposable installation" }
        val profile = Profile(name = "Ada", pin = Secrets.hash(Secrets.recovery()),
            apps = mapOf("com.example.absent" to 34L, "com.android.deskclock" to 55L),
            groups = mapOf("com.example.absent" to "Play"), theme = 2)
        val file = File(zone.cacheDir, "export.kz")
        val pass = Secrets.recovery()
        try {
            zone.save(listOf(profile))
            zone.export(Uri.fromFile(file), pass)
            zone.remove(profile.id)
            try {
                zone.restore(Uri.fromFile(file), Secrets.recovery())
                fail("Accepted the wrong passphrase")
            } catch (_: GeneralSecurityException) {
                assertEquals(original, zone.profiles())
            }
            zone.restore(Uri.fromFile(file), pass)
            val restored = zone.profiles().single()
            assertEquals(profile.portable().copy(id = restored.id), restored)
            assertFalse(restored.allows("com.example.absent", null))
            assertFalse(restored.allows("com.android.deskclock", 55L))
            assertEquals(before, zone.settings.first())
        } finally {
            zone.profiles().forEach { zone.remove(it.id) }
            file.delete()
        }
    }
}
