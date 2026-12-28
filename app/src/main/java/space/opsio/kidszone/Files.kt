package space.opsio.kidszone

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun FileActions(host: MainActivity) = with(host) {
    val create = rememberLauncherForActivityResult(CreateDocument("application/octet-stream")) { result ->
        file = result
    }
    val open = rememberLauncherForActivityResult(OpenDocument()) { result -> file = result }
    val photo = rememberLauncherForActivityResult(GetContent()) { result -> file = result }
    pick = { kind ->
        file = null
        operation = kind
        when (kind) {
            "Export" -> create.launch("KidsZone.kz")
            "Restore" -> open.launch(arrayOf("*/*"))
            else -> photo.launch("image/*")
        }
    }
}

@Composable
fun BackupPanel(host: MainActivity) = with(host) {
    Panel("Local backup") {
        Text("Export child profiles, categories and wallpapers. Keep the passphrase separately. PINs, recovery codes, usage grants and device settings stay here.")
        Text("Restore creates additional profiles. Review every app before use. Backups are limited to 24 MiB.")
        Text("Choose a file, unlock again, then enter a passphrase.")
        Action("Choose export destination", profiles.isNotEmpty()) { pick("Export") }
        Action("Choose backup file") { pick("Restore") }
    }
}

@Composable
fun PendingFile(host: MainActivity, uri: Uri) = with(host) {
    var pass by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var pin by remember { mutableStateOf("") }
    val kind = operation
    val photo = kind == "Wallpaper"
    Panel(kind) {
        if (!photo) {
            Field("Passphrase • 12+ characters", pass, true) { pass = it }
            if (kind == "Export") Field("Repeat passphrase", confirm, true) { confirm = it }
        } else Text("Add this wallpaper to the saved profile. Adjust its crop under Appearance.")
        Field("Confirm parent PIN", pin, true, true) { pin = it }
        Action("Confirm $kind", !busy && pin.isNotBlank() &&
            (photo || pass.length >= 12 && (kind != "Export" || pass == confirm))) {
            work {
                if (!authenticate(pin, state!!.pin)) return@work
                withContext(Dispatchers.IO) {
                    when (kind) {
                        "Export" -> zone.export(uri, pass)
                        "Restore" -> zone.restore(uri, pass)
                        else -> {
                            val child = zone.profiles().first { it.id == photoId }
                            val name = zone.storePhoto(zone.readPhoto(uri))
                            zone.save(listOf(child.copy(photos = child.photos + name)))
                        }
                    }
                }
                profiles = zone.profiles()
                file = null
                message = "$kind complete"
            }
        }
        TextButton({ file = null }) { Text("Cancel") }
    }
}

@Composable
fun Wallpaper(zone: Zone, name: String, crop: Float, modifier: Modifier) {
    val image by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, name) {
        value = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(zone.getFileStreamPath(name).path)?.asImageBitmap() }
    }
    image?.let {
        val bias = crop * 2 - 1
        Image(it, null, modifier, contentScale = ContentScale.Crop, alignment = androidx.compose.ui.BiasAlignment(bias, bias))
    }
}

@Composable
fun PhotoEditor(host: MainActivity, child: Profile, set: (Profile) -> Unit) = with(host) {
    if (profiles.any { it.id == child.id }) {
        Text("Save edits before choosing an image. Picking a file closes this editor.")
        TextButton({ photoId = child.id; pick("Wallpaper") }) { Text("Add wallpaper") }
    } else Text("Save this profile before adding a wallpaper.")
    if (child.photos.isNotEmpty()) {
        Wallpaper(zone, child.photos.first(), child.crop, Modifier.width(130.dp).height(215.dp))
        Text("Crop position")
        Slider(child.crop, { set(child.copy(crop = it)) })
        Toggle("Rotate every minute", child.rotate) { set(child.copy(rotate = it)) }
        TextButton({ set(child.copy(photos = child.photos.drop(1))) }) { Text("Remove first wallpaper") }
    }
}
