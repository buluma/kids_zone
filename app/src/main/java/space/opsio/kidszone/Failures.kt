package space.opsio.kidszone

import java.io.IOException
import java.security.GeneralSecurityException

const val TAG = "KidsZone"

class BackupTooLarge : IllegalArgumentException()
class DevicePolicyFailure(cause: RuntimeException) : RuntimeException(cause)

inline fun <T> devicePolicy(block: () -> T): T = try {
    block()
} catch (e: RuntimeException) {
    // CancellationException is a RuntimeException on the JVM and must keep its type.
    throw if (e is java.util.concurrent.CancellationException) e else DevicePolicyFailure(e)
}

fun failureMessage(e: Exception) = when (e) {
    is GeneralSecurityException -> "Wrong passphrase, or the backup file is damaged."
    is BackupTooLarge -> "This backup is over the 24 MiB limit."
    is DevicePolicyFailure -> "Android refused a device control. Check the device mode before handing over the phone."
    is IOException -> "Could not read or write the file. Check that it is still available."
    else -> "Could not complete this action. Check permissions or choose another file."
}

/** Omits exception messages because parser errors can quote profile data. */
fun diagnostics(e: Throwable): String = generateSequence(e) { it.cause }.take(5).joinToString("\nCaused by: ") {
    it.javaClass.name + it.stackTrace.joinToString("") { frame -> "\n\tat $frame" }
}
