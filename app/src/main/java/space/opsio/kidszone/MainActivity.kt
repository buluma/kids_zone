package space.opsio.kidszone

import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.*
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

class MainActivity : ComponentActivity() {
    val zone get() = application as Zone
    var page by mutableStateOf("locked")
    var apps by mutableStateOf<List<Installed>>(emptyList())
    var profiles by mutableStateOf<List<Profile>>(emptyList())
    var state by mutableStateOf<Settings?>(null)
    var message by mutableStateOf("")
    var busy by mutableStateOf(false)
    var file by mutableStateOf<android.net.Uri?>(null)
    var operation = ""
    var photoId = ""
    var pick: (String) -> Unit = {}
    var code by mutableStateOf("")
    var generation by mutableIntStateOf(0)
    private var refresh: Job? = null
    private var activeWork: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        setContent { Launcher(this) }
    }

    override fun onResume() {
        super.onResume()
        refresh?.cancel()
        refresh = lifecycleScope.launch {
            val settings = zone.settings.first()
            val children = zone.profiles()
            val current = settings.session
            if (settings.managed && zone.owner.dedicated) {
                val active = children.find { it.id == current?.id }
                zone.owner.enter(this@MainActivity, active?.takeIf { current != null && zone.left(current) > 0 })
            }
            if (current != null && zone.left(current) > 0) startTimer()
            profiles = children
            state = settings
            apps = withContext(Dispatchers.IO) { zone.owner.installed() }
        }
    }

    override fun onStop() {
        super.onStop()
        activeWork?.cancel()
        refresh?.cancel()
        generation++
        page = "locked"
        code = ""
        message = ""
    }

    fun work(block: suspend MainActivity.() -> Unit) {
        if (busy) return
        busy = true
        message = ""
        val initial = generation
        activeWork = lifecycleScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = "Could not complete this action. Check permissions, file or passphrase."
            } finally {
                if (initial != generation) {
                    page = "locked"
                    code = ""
                }
                busy = false
            }
        }
    }

    suspend fun update(change: (Settings) -> Settings) {
        state = zone.change(change)
    }

    suspend fun authenticate(input: String, hash: String): Boolean {
        val ok = withContext(Dispatchers.Default) { zone.verify(input, hash) }
        state = zone.settings.first()
        if (!ok) message = if (state!!.failures.allowed(System.currentTimeMillis()))
            "Incorrect code. Try again." else "Too many attempts. Wait two minutes."
        return ok
    }

    fun startTimer() {
        startForegroundService(Intent(this, SessionTimer::class.java))
    }

    suspend fun endSession() {
        update { it.copy(session = null, managed = false) }
        stopService(Intent(this, SessionTimer::class.java))
        zone.owner.release()
        page = "parent"
    }
}
