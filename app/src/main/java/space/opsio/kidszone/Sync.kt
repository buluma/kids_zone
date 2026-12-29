package space.opsio.kidszone

import android.app.role.RoleManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.util.Log
import androidx.datastore.preferences.core.edit
import androidx.work.*
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.net.URL
import java.security.GeneralSecurityException
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*

enum class Trouble { OFFLINE, SERVER, REVOKED }

/** The family server this device sends its history to. [token] is encrypted with a key that never leaves the device. */
@Serializable
data class Family(val address: String = "", val token: String = "", val batch: Long = 0, val syncedAt: Long? = null, val trouble: Trouble? = null) {
    val paired get() = token.isNotEmpty()
}

data class Answer(val status: Int, val text: String)

enum class Paired { YES, WRONG_CODE, NOT_A_SERVER, UNREACHABLE }

@Serializable
data class DeviceState(
    val model: String,
    val android: String,
    val app: String,
    val managed: Boolean,
    val locked: Boolean,
    val home: Boolean,
    val usageAccess: Boolean,
    val alerts: Boolean,
    val heldDay: String? = null
)

@Serializable
data class AppName(val pkg: String, val label: String, val stamp: Long)

private const val EVENTS = 500
// The server takes 1 MB, and profiles, apps and totals need room too.
private const val EVENT_BYTES = 500_000
private const val ANSWER_BYTES = 65_536

/** The start of an HTTPS address, or null when [input] is anything else. */
fun serverAddress(input: String): String? {
    val text = input.trim()
    val uri = try {
        URI(if ("://" in text) text else "https://$text")
    } catch (_: URISyntaxException) {
        return null
    }
    if (uri.scheme?.lowercase() != "https" || uri.host == null || uri.rawUserInfo != null || uri.port > 65_535 ||
        uri.rawQuery != null || uri.rawFragment != null || uri.rawPath !in listOf("", "/")) return null
    return "https://" + uri.host.lowercase() + if (uri.port > 0) ":${uri.port}" else ""
}

/** Sends JSON and waits for the answer. Redirects are not followed, so the token only goes to the paired server. */
fun post(url: String, token: String?, body: String): Answer {
    require(url.startsWith("https://"))
    val connection = URL(url).openConnection() as HttpsURLConnection
    try {
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 10_000
        connection.readTimeout = 20_000
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", "application/json")
        if (token != null) connection.setRequestProperty("Authorization", "Bearer $token")
        val bytes = body.toByteArray()
        connection.setFixedLengthStreamingMode(bytes.size)
        connection.outputStream.use { it.write(bytes) }
        val status = connection.responseCode
        if (status != 200) return Answer(status, "")
        val text = ByteArray(ANSWER_BYTES)
        var size = 0
        connection.inputStream.use {
            while (size < text.size) {
                val read = it.read(text, size, text.size - size)
                if (read < 0) break
                size += read
            }
        }
        return Answer(status, text.decodeToString(0, size))
    } finally {
        connection.disconnect()
    }
}

fun pairBody(code: String) = buildJsonObject { put("code", code) }.toString()

/** Null when the answer did not come from a family server. */
fun readToken(answer: String): String? = try {
    (Json.parseToJsonElement(answer) as? JsonObject)?.get("token")?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
} catch (_: IllegalArgumentException) {
    null
}

/** The first events that fit in one batch. */
fun List<Event>.fitting(): List<Event> {
    var bytes = 0
    return take(EVENTS).filterIndexed { index, event ->
        bytes += event.data.toByteArray().size + event.at.length + event.id.length
        index == 0 || bytes <= EVENT_BYTES
    }
}

/** One message to the server. PINs and photos are left out. `contract/sync-request.json` has an example. */
fun syncBody(batch: Long, now: Reading, device: DeviceState, profiles: List<Profile>, apps: List<AppName>, log: UsageLog, events: List<Event>) =
    buildJsonObject {
        put("version", 1)
        put("batch", batch)
        put("sentAt", Json.encodeToJsonElement(now))
        put("device", Json.encodeToJsonElement(device))
        put("profiles", Json.encodeToJsonElement(profiles.map { it.copy(pin = "", photos = emptyList()) }))
        put("apps", Json.encodeToJsonElement(apps))
        putJsonArray("days") {
            (log.children.keys + log.extras.keys).forEach { child ->
                val used = log.children[child].orEmpty()
                val extras = log.extras[child].orEmpty()
                (used.keys + extras.keys).forEach { date ->
                    addJsonObject {
                        put("profile", child)
                        put("date", date)
                        used[date]?.let { Json.encodeToJsonElement(it).jsonObject.forEach(::put) }
                        extras[date]?.let { put("extra", Json.encodeToJsonElement(it)) }
                    }
                }
            }
        }
        putJsonArray("events") {
            events.forEach { event ->
                addJsonObject {
                    put("id", event.id)
                    event.child?.let { put("profile", it) }
                    put("day", event.day)
                    put("at", Json.parseToJsonElement(event.at))
                    put("data", Json.parseToJsonElement(event.data))
                }
            }
        }
    }.toString()

private suspend fun Zone.changeFamily(update: (Family) -> Family) {
    familyStore.edit { store ->
        store[familyKey] = Json.encodeToString(update(readFamily(store[familyKey])))
    }
}

private fun Zone.state(log: UsageLog, now: Reading): DeviceState {
    val today = log.at(now)
    return DeviceState(Build.MODEL, Build.VERSION.RELEASE, packageManager.getPackageInfo(packageName, 0).versionName.orEmpty(),
        owner.dedicated, owner.locked, getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_HOME), usageAccess(),
        getSystemService(android.app.NotificationManager::class.java).areNotificationsEnabled(), today.day?.date?.takeIf { today.held })
}

/** Trades a one-time code for this device's token. Everything still in the history goes to the new server. */
suspend fun Zone.pair(address: String, code: String): Paired = syncing.withLock {
    val answer = try {
        withContext(Dispatchers.IO) { send("$address/v1/pair", null, pairBody(code)) }
    } catch (e: IOException) {
        Log.w(TAG, diagnostics(e))
        return@withLock Paired.UNREACHABLE
    }
    if (answer.status == 401) return@withLock Paired.WRONG_CODE
    val token = readToken(answer.text)?.takeIf { answer.status == 200 } ?: return@withLock Paired.NOT_A_SERVER
    history.unsendAll()
    val sealed = withContext(Dispatchers.IO) { DeviceKey.encrypt(token) }
    changeFamily { Family(address, sealed) }
    val often = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES).setConstraints(onWifi).build()
    WorkManager.getInstance(this).enqueueUniquePeriodicWork("family", ExistingPeriodicWorkPolicy.UPDATE, often)
    Paired.YES
}

/** Forgets the server. What it already has stays there until a parent deletes it on the server. */
suspend fun Zone.unpair() {
    changeFamily { Family() }
    stopSyncing()
}

private fun Zone.stopSyncing() {
    WorkManager.getInstance(this).cancelUniqueWork("family")
    WorkManager.getInstance(this).cancelUniqueWork("family now")
}

/**
 * Sends everything the server does not have yet. Nothing here can change a rule or the session. A batch without an
 * answer is sent again, and the server ignores what it already has.
 */
suspend fun Zone.sync() = syncing.withLock {
    while (true) {
        val current = family.first()
        if (!current.paired) return@withLock
        // Leaves alone what a parent changed while this was sending.
        suspend fun note(update: (Family) -> Family) = changeFamily { if (it.token == current.token) update(it) else it }
        val token = try {
            withContext(Dispatchers.IO) { DeviceKey.decrypt(current.token) }
        } catch (e: GeneralSecurityException) {
            report(e)
            note { it.copy(token = "", trouble = Trouble.REVOKED) }
            return@withLock stopSyncing()
        }
        val events = history.unsent(EVENTS).fitting()
        val batch = current.batch + 1
        // Saved first, so a number is never used for two different batches.
        note { it.copy(batch = batch) }
        val answer = try {
            withContext(Dispatchers.IO) {
                val log = usage.first()
                val now = reading()
                send("${current.address}/v1/sync", token, syncBody(batch, now, state(log, now), profiles(), owner.names(), log, events))
            }
        } catch (e: IOException) {
            Log.w(TAG, diagnostics(e))
            return@withLock note { it.copy(trouble = Trouble.OFFLINE) }
        }
        when (answer.status) {
            200 -> {
                history.sent(events.map { it.seq })
                note { it.copy(syncedAt = System.currentTimeMillis(), trouble = null) }
            }
            401 -> {
                note { it.copy(token = "", trouble = Trouble.REVOKED) }
                return@withLock stopSyncing()
            }
            else -> {
                Log.w(TAG, "The family server answered ${answer.status}")
                return@withLock note { it.copy(trouble = Trouble.SERVER) }
            }
        }
        if (history.waiting() == 0) return@withLock
    }
}

private val onWifi = Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build()

/** One upload per burst. A change during the upload stays queued for the next pass. */
internal suspend fun Channel<Unit>.processSyncRequests(send: suspend () -> Unit) {
    for (request in this) {
        delay(1000)
        tryReceive()
        send()
    }
}

suspend fun Zone.requestSync() {
    optional({ Log.e(TAG, diagnostics(it)) }) {
        if (family.first().paired) syncRequests.trySend(Unit)
    }
}

fun Zone.startLiveSync() {
    notes.launch {
        syncRequests.processSyncRequests {
            // Recording a sync failure as a history event here would trigger another upload.
            optional({ Log.e(TAG, diagnostics(it)) }) {
                if (!family.first().paired) return@optional
                val network = getSystemService(ConnectivityManager::class.java)
                val capabilities = network.getNetworkCapabilities(network.activeNetwork)
                if (capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true) sync()
                else syncSoon()
            }
        }
    }
}

/** Sends soon, for example after a session. The delay lets the last events reach the history. */
fun Zone.syncSoon() {
    notes.launch {
        optional(::report) {
            if (!family.first().paired) return@optional
            val soon = OneTimeWorkRequestBuilder<SyncWorker>().setConstraints(onWifi).setInitialDelay(5, TimeUnit.SECONDS).build()
            WorkManager.getInstance(this@syncSoon).enqueueUniqueWork("family now", ExistingWorkPolicy.KEEP, soon)
        }
    }
}

class SyncWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    /** Always succeeds, because the next regular run tries again. */
    override suspend fun doWork(): Result {
        val zone = applicationContext as Zone
        optional(zone::report) { zone.sync() }
        return Result.success()
    }
}
