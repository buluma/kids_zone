package space.opsio.kidszone

import android.graphics.Bitmap
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PhotoTest {
    @Test fun unusedWallpapersAreDeleted() = runBlocking {
        val zone = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Zone
        check(zone.profiles().isEmpty()) { "Use an empty disposable installation" }
        val source = File(zone.cacheDir, "wallpaper.png")
        val unrelated = File(zone.filesDir, "keep.txt")
        val child = Profile(name = "Ada")
        fun stored(name: String) = zone.getFileStreamPath(name).exists()
        try {
            source.outputStream().use {
                Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it)
            }
            unrelated.writeText("keep")
            zone.save(listOf(child))
            repeat(2) { zone.addPhoto(child.id, Uri.fromFile(source)) }
            val (first, second) = zone.profiles().single().photos
            assertTrue(stored(first) && stored(second))

            zone.changePhotos { zone.save(listOf(child.copy(photos = listOf(second)))) }
            assertFalse(stored(first))
            assertTrue(stored(second))

            var orphan = ""
            try {
                zone.changePhotos {
                    orphan = zone.storePhoto(byteArrayOf(1))
                    error("Stopped before saving")
                }
                fail("Expected the change to fail")
            } catch (_: IllegalStateException) {
                assertFalse(stored(orphan))
                assertTrue(stored(second))
            }

            zone.changePhotos { zone.remove(child.id) }
            assertFalse(stored(second))
            assertTrue(unrelated.exists())
        } finally {
            zone.changePhotos { zone.remove(child.id) }
            source.delete()
            unrelated.delete()
        }
    }
}
