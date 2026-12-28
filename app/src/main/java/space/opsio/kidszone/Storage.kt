package space.opsio.kidszone

import android.app.Application
import android.content.Context
import android.os.SystemClock
import android.provider.Settings.Global
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.room.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock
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
private val key = stringPreferencesKey("settings")

class Zone : Application() {
    private val db by lazy { Room.databaseBuilder(this, Profiles::class.java, "profiles").build().children() }
    val settings by lazy { preferences.data.map { it[key]?.let { value -> Json.decodeFromString<Settings>(value) } ?: Settings() } }
    val owner by lazy { Device(this) }

    suspend fun change(update: (Settings) -> Settings): Settings {
        val result = preferences.edit { store ->
            val previous = store[key]?.let { Json.decodeFromString<Settings>(it) } ?: Settings()
            store[key] = Json.encodeToString(update(previous))
        }
        return Json.decodeFromString(result[key]!!)
    }

    suspend fun profiles() = db.all().map { Json.decodeFromString<Profile>(it.data) }
    suspend fun save(profiles: List<Profile>) = db.save(profiles.map { Child(it.id, Json.encodeToString(it)) })
    suspend fun remove(id: String) = db.remove(id)
    fun boot() = Global.getInt(contentResolver, Global.BOOT_COUNT, -1)
    fun left(session: Session) = session.remaining(boot(), SystemClock.elapsedRealtime())

    private val verification = kotlinx.coroutines.sync.Mutex()

    suspend fun verify(input: String, expected: String): Boolean = verification.withLock {
        if (expected.isEmpty() || !settings.first().failures.allowed(System.currentTimeMillis())) return@withLock false
        val success = Secrets.matches(input, expected)
        change { it.copy(failures = if (success) Attempts() else it.failures.fail(System.currentTimeMillis())) }
        success
    }
}
