package space.opsio.kidszone

import java.util.UUID
import kotlinx.serialization.Serializable

@Serializable
data class Profile(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val pin: String = "",
    val apps: Map<String, Long> = emptyMap(),
    val groups: Map<String, String> = emptyMap(),
    val startGroup: String = "",
    val descending: Boolean = false,
    val fullscreen: Boolean = false,
    val camera: Boolean = false,
    val theme: Int = 0,
    val font: Int = 0,
    val photos: List<String> = emptyList(),
    val rotate: Boolean = false,
    val crop: Float = 0.5f
) {
    fun allows(pkg: String, installed: Long?) = installed != null && apps[pkg] == installed
    fun portable() = copy(pin = "", apps = apps.mapValues { -1L })
    fun categories() = groups.values.filter { it.isNotBlank() }.distinct().sorted()
}

@Serializable
data class Session(val id: String, val boot: Int, val deadline: Long) {
    fun remaining(currentBoot: Int, elapsed: Long) =
        if (boot == currentBoot && boot >= 0) (deadline - elapsed).coerceAtLeast(0) else 0L
}

@Serializable
data class Settings(
    val pin: String = "",
    val recovery: String = "",
    val biometric: Boolean = false,
    val failures: Attempts = Attempts(),
    val session: Session? = null,
    val managed: Boolean = false,
    val hideNames: Boolean = true
)
