package space.opsio.kidszone

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Optional two-installation test. Only synthetic profiles travel between clean emulators. */
@RunWith(AndroidJUnit4::class)
class TransferTest {
    @Test fun portableArchive() = runBlocking {
        val zone = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Zone
        check(zone.profiles().isEmpty() && zone.settings.first() == Settings())
        val archive = File(zone.cacheDir, "fixture.kz")
        val pass = File(zone.cacheDir, "fixture.pass")
        val child = Profile(name = "Zuri", apps = mapOf("uninstalled.fixture" to 110L), theme = 2)
        if (archive.exists()) {
            try {
                zone.restore(Uri.fromFile(archive), pass.readText())
                val restored = zone.profiles().single()
                assertEquals(child.portable().copy(id = restored.id), restored)
                assertEquals(Settings(), zone.settings.first())
            } finally {
                zone.profiles().forEach { zone.remove(it.id) }
                archive.delete()
                pass.delete()
            }
        } else {
            try {
                zone.save(listOf(child))
                pass.writeText(Secrets.recovery())
                zone.export(Uri.fromFile(archive), pass.readText())
                assertTrue(archive.length() > 48)
            } finally {
                zone.remove(child.id)
            }
        }
    }
}
