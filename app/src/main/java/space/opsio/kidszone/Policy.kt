package space.opsio.kidszone

import java.time.LocalDate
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
    val crop: Float = 0.5f,
    val rules: Rules = Rules(),
    val largeIcons: Boolean = false
) {
    fun allows(pkg: String, installed: Long?) = installed != null && apps[pkg] == installed
    fun portable() = copy(pin = "", apps = apps.mapValues { -1L })
    fun unapprove(pkg: String) = copy(apps = apps - pkg, groups = groups - pkg, rules = rules.without(pkg))
    fun categories(allowed: Collection<String>) =
        allowed.mapNotNull(groups::get).filter { it.isNotBlank() }.distinct().sorted()
}

@Serializable
data class Session(val id: String, val boot: Int, val deadline: Long, val duration: Long = 0) {
    /** False when this only keeps the device locked until the next automatic start. */
    val timed get() = deadline > 0

    fun remaining(currentBoot: Int, elapsed: Long) =
        if (boot == currentBoot && boot >= 0) (deadline - elapsed).coerceAtLeast(0) else 0L
}

const val PARENT = "parent"
const val RECOVERY = "recovery"

@Serializable
data class Settings(
    val pin: String = "",
    val recovery: String = "",
    val biometric: Boolean = false,
    val failures: Attempts = Attempts(),
    val session: Session? = null,
    val managed: Boolean = false,
    val hideNames: Boolean = true,
    val otherFailures: Map<String, Attempts> = emptyMap(),
    val starts: List<AutoStart> = emptyList(),
    /** Nothing starts by itself on this day. */
    @Serializable(with = LocalDateSerializer::class) val skipped: LocalDate? = null
) {
    /** Child profiles use their id, so no child PIN attempt affects the parent PIN or recovery code. */
    fun attempts(credential: String) =
        if (credential == PARENT) failures else otherFailures[credential] ?: Attempts()

    fun withAttempts(credential: String, attempts: Attempts) = when {
        credential == PARENT -> copy(failures = attempts)
        attempts == Attempts() -> copy(otherFailures = otherFailures - credential)
        else -> copy(otherFailures = otherFailures + (credential to attempts))
    }
}
