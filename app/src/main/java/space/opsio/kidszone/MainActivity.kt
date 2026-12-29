package space.opsio.kidszone

import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.*
import androidx.lifecycle.ViewModel
import androidx.lifecycle.lifecycleScope
import java.time.ZonedDateTime
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

private const val HANDOVER = "handover"

/** A new PIN and recovery code that take effect only after the parent confirms storing the code. */
class Issued(val code: String, val pin: String, val recovery: String)

/** Survives rotation. Never written to disk because it holds the readable recovery code. */
class Unconfirmed : ViewModel() {
    var issued by mutableStateOf<Issued?>(null)
}

enum class Notice { SUCCESS, WARNING, ERROR }

class MainActivity : ComponentActivity() {
    val zone get() = application as Zone
    var page by mutableStateOf("locked")
    var apps by mutableStateOf<List<Installed>>(emptyList())
    var profiles by mutableStateOf<List<Profile>>(emptyList())
    var state by mutableStateOf<Settings?>(null)
    var notice by mutableStateOf(Notice.ERROR)
    var message by mutableStateOf("")
    fun notifyParent(text: String, kind: Notice) {
        message = text
        notice = kind
    }
    var busy by mutableStateOf(false)
    var file by mutableStateOf<android.net.Uri?>(null)
    var operation = ""
    var photoId = ""
    var pick: (String) -> Unit = {}
    val unconfirmed by viewModels<Unconfirmed>()
    var generation by mutableIntStateOf(0)
    private var refresh: Job? = null
    private var activeWork: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        savedInstanceState?.let {
            operation = it.getString("operation").orEmpty()
            photoId = it.getString("photoId").orEmpty()
            file = it.getString("file")?.let(android.net.Uri::parse)
        }
        continueExit(intent)
        setContent { Launcher(this) }
    }

    // The file picker can outlive this activity, so its result needs the request that opened it.
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("operation", operation)
        outState.putString("photoId", photoId)
        outState.putString("file", file?.toString())
    }

    override fun onPause() {
        super.onPause()
        zone.atHome = false
    }

    override fun onResume() {
        super.onResume()
        zone.atHome = true
        zone.owner.returnedHome()
        zone.noteAccess()
        refresh()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Parent controls may still be open when a session starts by itself.
        if (intent.getBooleanExtra(STARTED, false)) closeParent()
        continueExit(intent)
    }

    /** Opens parent controls after a parent exit that closed the screen where the parent entered the PIN. */
    private fun continueExit(intent: Intent) {
        if (zone.handover == null || intent.getStringExtra(HANDOVER) != zone.handover) return
        zone.handover = null
        page = "parent"
    }

    fun refresh() {
        refresh?.cancel()
        refresh = lifecycleScope.launch {
            optional(zone::report) {
                if (zone.startAutomatic() != null) closeParent()
                zone.setStartAlarm()
            }
            val settings = zone.settings.first()
            val children = zone.profiles()
            val current = settings.session
            val active = children.find { it.id == current?.id }?.takeIf { current != null && zone.left(current) > 0 }
            // Until the day is measured it is not trusted, which would briefly close apps on a special date.
            if (active != null) zone.measure(active, current!!)
            if (settings.managed && zone.owner.dedicated) zone.owner.enter(this@MainActivity, active)
            // A managed device needs the timer after time is up too, because it keeps the device locked.
            if (current != null && (zone.left(current) > 0 || current.shared || settings.managed && zone.owner.dedicated)) startTimer()
            profiles = children
            state = settings
            apps = withContext(Dispatchers.IO) { zone.owner.installed() }
        }
    }

    override fun onStop() {
        super.onStop()
        refresh?.cancel()
        closeParent()
    }

    /** Leaves nothing a child should not see, such as a new recovery code. */
    private fun closeParent() {
        activeWork?.cancel()
        generation++
        page = "locked"
        message = ""
        notice = Notice.ERROR
        if (!isChangingConfigurations && unconfirmed.issued != null) {
            unconfirmed.issued = null
            message = "PIN not saved because the recovery code was not confirmed. Try again."
        }
    }

    fun work(block: suspend MainActivity.() -> Unit) {
        if (busy) return
        busy = true
        message = ""
        notice = Notice.ERROR
        val initial = generation
        activeWork = lifecycleScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                zone.report(e)
                notifyParent(failureMessage(e), Notice.ERROR)
            } finally {
                if (initial != generation) page = "locked"
                busy = false
            }
        }
    }

    suspend fun update(change: (Settings) -> Settings) {
        state = zone.change(change)
    }

    suspend fun authenticate(input: String, hash: String, credential: String): Boolean {
        val ok = withContext(Dispatchers.Default) { zone.verify(input, hash, credential) }
        state = zone.settings.first()
        if (!ok) notifyParent(if (zone.allowed(state!!.attempts(credential)))
            "Incorrect code. Try again." else "Too many attempts. Wait two minutes.", Notice.ERROR)
        return ok
    }

    fun startTimer() {
        startForegroundService(Intent(this, SessionTimer::class.java))
    }

    fun requestPinning() {
        if (!zone.atHome || zone.owner.dedicated || zone.owner.pinned || zone.owner.locked) return
        if (state?.session?.requirePinning != true) return
        message = ""
        try {
            startLockTask()
        } catch (e: SecurityException) {
            notifyParent("Android refused screen pinning. Check Pin app in Android settings.", Notice.ERROR)
        }
    }

    suspend fun endSession() {
        val unpin = state?.session?.requirePinning == true && !zone.owner.dedicated && zone.owner.pinned
        state?.session?.let(zone::noteEnd)
        update { it.copy(session = null, managed = false).endAutomatic(ZonedDateTime.now()) }
        stopService(Intent(this, SessionTimer::class.java))
        SessionTimer.cancelAlarms(this)
        val locked = zone.owner.locked
        devicePolicy {
            if (unpin) stopLockTask()
            zone.owner.release()
        }
        page = "parent"
        // Android closes Kids Zone when it leaves the lock allowlist or stops being the Home app.
        if (locked) {
            val code = UUID.randomUUID().toString()
            zone.handover = code
            zone.startActivity(Intent(zone, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(HANDOVER, code))
        }
    }
}
