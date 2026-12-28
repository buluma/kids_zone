package space.opsio.kidszone

import android.app.Application
import android.content.Context
import android.os.SystemClock
import android.provider.Settings.Global
import android.util.Log
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.room.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import java.io.IOException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Entity
data class Child(@PrimaryKey val id: String, val data: String)

@Dao
interface Children {
    @Query("SELECT * FROM Child ORDER BY rowid")
    suspend fun all(): List<Child>

    @Upsert
    suspend fun save(rows: List<Child>)

    @Query("DELETE FROM Child WHERE id = :id")
    suspend fun remove(id: String)
}

@Database(entities = [Child::class], version = 1, exportSchema = false)
abstract class Profiles : RoomDatabase() {
    abstract fun children(): Children
}

private val Context.preferences by preferencesDataStore("parent")
// Kept apart from settings because every settings change restarts the session timer.
private val Context.usageStore by preferencesDataStore("usage", ReplaceFileCorruptionHandler {
    Log.e(TAG, diagnostics(it))
    emptyPreferences()
})
private val key = stringPreferencesKey("settings")
private val usageKey = stringPreferencesKey("log")
private val photoName = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")

class Zone : Application() {
    private val db by lazy { Room.databaseBuilder(this, Profiles::class.java, "profiles").build().children() }
    val settings by lazy { preferences.data.map { it[key]?.let { value -> Json.decodeFromString<Settings>(value) } ?: Settings() } }
    private fun usageLog(saved: String?) = readUsage(saved) { Log.e(TAG, diagnostics(it)) }
    val usage by lazy {
        usageStore.data.catch {
            if (it !is IOException) throw it
            Log.e(TAG, diagnostics(it))
            emit(emptyPreferences())
        }.map { usageLog(it[usageKey]) }
    }
    val owner by lazy { Device(this) }

    /** Today's use for the child in session. Kept in memory and refreshed while the session runs. */
    val spent = kotlinx.coroutines.flow.MutableStateFlow<Spent?>(null)

    /** Whether Kids Zone itself is on screen. Known without usage access. */
    @Volatile var atHome = false

    suspend fun changeUsage(update: (UsageLog) -> UsageLog) {
        usageStore.edit { store ->
            store[usageKey] = Json.encodeToString(update(usageLog(store[usageKey])))
        }
    }

    suspend fun change(update: (Settings) -> Settings): Settings {
        val result = preferences.edit { store ->
            val previous = store[key]?.let { Json.decodeFromString<Settings>(it) } ?: Settings()
            store[key] = Json.encodeToString(update(previous))
        }
        return Json.decodeFromString(result[key]!!)
    }

    suspend fun profiles() = db.all().map { Json.decodeFromString<Profile>(it.data) }
    suspend fun save(profiles: List<Profile>) = db.save(profiles.map { Child(it.id, Json.encodeToString(it)) })
    suspend fun remove(id: String) {
        db.remove(id)
        change { it.withAttempts(id, Attempts()) }
        changeUsage { it.forget(id) }
    }
    fun boot() = Global.getInt(contentResolver, Global.BOOT_COUNT, -1)
    fun left(session: Session) = session.remaining(boot(), SystemClock.elapsedRealtime())

    private val photoChanges = kotlinx.coroutines.sync.Mutex()

    /** Runs a change that may add or drop wallpapers, then deletes photo files no profile uses, even on failure. */
    suspend fun <T> changePhotos(block: suspend () -> T): T = photoChanges.withLock {
        try {
            block()
        } finally {
            withContext(NonCancellable + Dispatchers.IO) {
                val used = profiles().flatMap { it.photos }.toSet()
                filesDir.listFiles { file -> file.isFile && photoName.matches(file.name) && file.name !in used }
                    ?.forEach { it.delete() }
            }
        }
    }

    private val verification = kotlinx.coroutines.sync.Mutex()

    fun allowed(attempts: Attempts) = attempts.allowed(boot(), SystemClock.elapsedRealtime())

    suspend fun verify(input: String, expected: String, credential: String): Boolean = verification.withLock {
        if (expected.isEmpty() || !allowed(settings.first().attempts(credential))) return@withLock false
        val success = Secrets.matches(input, expected)
        change {
            it.withAttempts(credential, if (success) Attempts()
                else it.attempts(credential).fail(boot(), SystemClock.elapsedRealtime()))
        }
        success
    }
}
