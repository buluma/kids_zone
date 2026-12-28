package space.opsio.kidszone

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
private data class Archive(val version: Int, val children: List<Profile>, val photos: Map<String, String>)

private const val MAX_BYTES = 24 * 1024 * 1024

fun Zone.readPhoto(uri: Uri): ByteArray {
    val image = ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver, uri)) { decoder, info, _ ->
        val scale = maxOf(info.size.width, info.size.height) / 1280f
        if (scale > 1) decoder.setTargetSize((info.size.width / scale).toInt().coerceAtLeast(1),
            (info.size.height / scale).toInt().coerceAtLeast(1))
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
    }
    return ByteArrayOutputStream().use {
        check(image.compress(Bitmap.CompressFormat.JPEG, 85, it))
        it.toByteArray()
    }
}

fun Zone.storePhoto(bytes: ByteArray): String {
    val name = UUID.randomUUID().toString()
    openFileOutput(name, 0).use { it.write(bytes) }
    return name
}

suspend fun Zone.addPhoto(id: String, uri: Uri) = changePhotos {
    val child = profiles().first { it.id == id }
    save(listOf(child.copy(photos = child.photos + storePhoto(readPhoto(uri)))))
}

suspend fun Zone.export(uri: Uri, password: String) {
    val children = profiles().map { it.portable() }
    require(children.isNotEmpty() && password.length >= 12)
    var size = 0L
    val photos = children.flatMap { it.photos }.distinct().associateWith {
        val file = getFileStreamPath(it)
        size += file.length()
        if (size > MAX_BYTES * 3 / 4) throw BackupTooLarge()
        Base64.getEncoder().encodeToString(file.readBytes())
    }
    val data = Json.encodeToString(Archive(1, children, photos)).toByteArray()
    if (data.size + 48 > MAX_BYTES) throw BackupTooLarge()
    val encrypted = Secrets.encrypt(password, data)
    requireNotNull(contentResolver.openOutputStream(uri, "wt")).use { it.write(encrypted) }
}

suspend fun Zone.restore(uri: Uri, password: String) {
    val bytes = requireNotNull(contentResolver.openInputStream(uri)).use { input ->
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            if (out.size() + n > MAX_BYTES) throw BackupTooLarge()
            out.write(buf, 0, n)
        }
        out.toByteArray()
    }
    val archive = Json.decodeFromString<Archive>(Secrets.decrypt(password, bytes).decodeToString())
    require(archive.version == 1 && archive.children.isNotEmpty())
    archive.children.forEach {
        require(it.name.isNotBlank() && it.theme in 0..2 && it.font in 0..2 && it.crop in 0f..1f)
        require(it.photos.all(archive.photos::containsKey))
    }
    changePhotos {
        val photos = archive.photos.mapValues {
            val image = Base64.getDecoder().decode(it.value)
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(image, 0, image.size, options)
            require(options.outWidth in 1..1280 && options.outHeight in 1..1280)
            storePhoto(image)
        }
        save(archive.children.map { child ->
            child.portable().copy(id = UUID.randomUUID().toString(), photos = child.photos.map(photos::getValue))
        })
    }
}
