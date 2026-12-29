package space.opsio.kidszone

import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import android.os.SystemClock
import android.view.WindowInsets
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.ZonedDateTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

val pine = Color(0xff195b50)
val ink = Color(0xff172e31)
val mist = Color(0xfff3f6ef)
val gold = Color(0xffffd585)

@Composable
fun Field(label: String, value: String, secret: Boolean = false, digits: Boolean = false, set: (String) -> Unit) {
    OutlinedTextField(value, { text ->
        if (text.length <= 128 && (!digits || text.all { it in '0'..'9' })) set(text)
    }, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true,
        shape = RoundedCornerShape(16.dp),
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = when {
            digits -> KeyboardType.NumberPassword
            secret -> KeyboardType.Password
            else -> KeyboardType.Text
        }))
}

@Composable
fun Action(label: String, enabled: Boolean = true, run: () -> Unit) {
    Button(run, Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = enabled,
        shape = RoundedCornerShape(16.dp)) { Text(label, fontWeight = FontWeight.Bold) }
}

@Composable
fun Panel(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(22.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("KIDS  /  ZONE", color = MaterialTheme.colorScheme.primary, fontSize = 13.sp, letterSpacing = 2.sp, fontWeight = FontWeight.Bold)
        Text(title, fontSize = 30.sp, lineHeight = 36.sp, fontWeight = FontWeight.Bold)
        content()
    }
}

@Composable
fun Toggle(label: String, value: Boolean, set: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(value, role = Role.Switch, onValueChange = set), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(value, null)
    }
}

@Composable
fun Launcher(host: MainActivity) = with(host) {
    val dark = isSystemInDarkTheme()
    MaterialTheme(colorScheme = if (dark) darkColorScheme(primary = Color(0xff8cdeca), onPrimary = ink,
        background = Color(0xff101716), surface = Color(0xff18211f)) else lightColorScheme(primary = pine, background = mist, onBackground = ink,
        secondaryContainer = gold, surface = Color.White)) {
        FileActions(host)
        val settings = state
        val issued = unconfirmed.issued
        val child = profiles.find { it.id == settings?.session?.id }
        val route = when {
            settings == null -> "loading"
            issued != null -> "code"
            settings.pin.isEmpty() -> "setup"
            page == "locked" && settings.session != null -> "child"
            else -> page
        }
        val full = route == "child" && child?.fullscreen == true
        LaunchedEffect(full) {
            val controller = window.insetsController
            if (full) controller?.hide(WindowInsets.Type.systemBars())
            else controller?.show(WindowInsets.Type.systemBars())
        }
        val settingsReturn = remember(generation) { mutableStateOf(false) }
        BackHandler(route != "locked" || settings?.session != null) {
            when (route) {
                "change", "backup" -> {
                    settingsReturn.value = true
                    page = "parent"
                }
                "recover" -> page = if (settings?.session == null) "locked" else "unlock"
                "parent" -> if (file != null) file = null else page = "locked"
                "child", "setup", "code" -> Unit
                else -> page = "locked"
            }
            message = ""
        }
        LaunchedEffect(route) {
            if (route != "parent") settingsReturn.value = false
        }
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.safeDrawingPadding().imePadding()) {
                if (busy) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(when (route) {
                        "setup", "recover", "change" -> "Preparing recovery code…"
                        "code" -> "Saving PIN…"
                        "unlock", "locked" -> "Checking PIN…"
                        else -> "Applying changes…"
                    }, Modifier.padding(horizontal = 16.dp))
                }
                if (message.isNotEmpty()) {
                    val colors = MaterialTheme.colorScheme
                    val (background, foreground) = when (notice) {
                        Notice.SUCCESS -> colors.primary to colors.onPrimary
                        Notice.WARNING -> gold to ink
                        Notice.ERROR -> colors.errorContainer to colors.onErrorContainer
                    }
                    Text(message, Modifier.fillMaxWidth().background(background).padding(12.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite }, color = foreground)
                }
                Box(Modifier.weight(1f)) {
                    key(route, generation) {
                        when (route) {
                            "loading" -> CircularProgressIndicator()
                            "setup", "recover", "change" -> Credentials(host, route)
                            "code" -> Panel("Your recovery code") {
                                if (settings?.pin.isNullOrEmpty()) Text("2 of 6 • Protect your recovery code")
                                Text("Save this code off your phone. It appears once. Confirming replaces your PIN and recovery code.")
                                Text(issued!!.code, fontWeight = FontWeight.Bold, fontSize = 20.sp)
                                Action("Confirm and save PIN", !busy) { work { confirm(issued) } }
                            }
                            "parent" -> file?.let { PendingFile(host, it) } ?: Parent(host, settingsReturn.value)
                            "child" -> ChildHome(host, child, settings!!.session!!)
                            "backup" -> BackupPanel(host)
                            else -> Unlock(host, settings!!)
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    // Children press it for fun. Parent exit leads to it without a PIN.
                    if (route == "child") Spacer(Modifier) else TextButton(onClick = {
                        try {
                            zone.owner.emergency(host)
                            zone.note(settings?.session?.id, EmergencyOpened)
                        } catch (_: android.content.ActivityNotFoundException) {
                            notifyParent("Emergency dialer unavailable on this device.", Notice.ERROR)
                        } catch (_: SecurityException) { notifyParent("Emergency dialer blocked by device policy.", Notice.ERROR) }
                    }) { Text("Emergency", color = MaterialTheme.colorScheme.error) }
                    when (route) {
                        "child" -> TextButton({ page = "unlock"; message = "" }) { Text("Parent exit") }
                        "unlock", "recover", "change", "parent", "backup" ->
                            TextButton({ page = "locked"; message = "" }) { Text("Close") }
                    }
                }
            }
        }
    }
}

@Composable
private fun Credentials(host: MainActivity, mode: String) = with(host) {
    val recovery = mode == "recover"
    var previous by remember { mutableStateOf("") }
    var pin by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    Panel(when (mode) {
        "setup" -> "Set up Kids Zone"
        "recover" -> "Recover access"
        else -> "Change parent PIN"
    }) {
        if (mode == "setup") Text("1 of 6 • Set a PIN to manage apps and end sessions.")
        else Field(if (recovery) "One-time recovery code" else "Current PIN", previous, true, !recovery) { previous = it }
        Field("Parent PIN • 6–12 digits", pin, true, true) { pin = it }
        Field("Repeat PIN", confirm, true, true) { confirm = it }
        if (pin.isNotEmpty() && pin.length !in 6..12) Text("Use 6 to 12 digits.", color = MaterialTheme.colorScheme.error)
        if (confirm.isNotEmpty() && pin != confirm) Text("PINs don’t match.", color = MaterialTheme.colorScheme.error)
        Action("Continue", !busy && pin.length in 6..12 && pin == confirm && (mode == "setup" || previous.isNotBlank())) {
            work {
                val current = state!!
                if (mode != "setup" && !authenticate(previous, if (recovery) current.recovery else current.pin,
                        if (recovery) RECOVERY else PARENT)) return@work
                val token = Secrets.recovery()
                val hashes = withContext(Dispatchers.Default) { Secrets.hash(pin) to Secrets.hash(token) }
                unconfirmed.issued = Issued(token, hashes.first, hashes.second)
            }
        }
    }
}

@Composable
private fun Unlock(host: MainActivity, settings: Settings) = with(host) {
    var pin by remember { mutableStateOf("") }
    val biometrics = settings.biometric && canUseBiometrics()
    var showPin by remember(settings.session, biometrics) { mutableStateOf(!biometrics || settings.session != null) }
    var pending by remember { mutableStateOf<CancellationSignal?>(null) }
    DisposableEffect(settings.session, biometrics) {
        onDispose { pending?.cancel(); pending = null }
    }
    fun prompt() {
        if (pending != null || busy || !biometrics) return
        val signal = CancellationSignal()
        val initial = generation
        pending = signal
        BiometricPrompt.Builder(host).setTitle("Parent access")
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .setNegativeButton("Use PIN", mainExecutor) { _, _ ->
                if (pending === signal) {
                    pending = null
                    showPin = true
                }
            }
            .build().authenticate(signal, mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationError(code: Int, error: CharSequence) {
                    if (pending === signal) pending = null
                }

                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    if (pending !== signal || signal.isCanceled || generation != initial) return
                    pending = null
                    if (state?.session == settings.session && state?.biometric == true && state?.pin == settings.pin)
                        work { endSession() }
                }
            })
    }
    LaunchedEffect(settings.session, biometrics) {
        if (settings.promptOnExit(biometrics)) prompt()
    }
    Panel(if (settings.session == null) "Welcome back" else "Parent access") {
        if (settings.session == null && biometrics && file == null) QuickStart(host, settings)
        if (biometrics) {
            val label = if (settings.session == null) "Parent controls" else "Use biometrics"
            OutlinedButton({ prompt() }, Modifier.fillMaxWidth().heightIn(min = 52.dp),
                enabled = !busy && pending == null, shape = RoundedCornerShape(16.dp)) { Text(label) }
        }
        if (showPin) {
            if (settings.session != null) Text("Unlock to end this session.")
            else if (profiles.isEmpty()) Text("Unlock to add your first child.")
            Field("Parent PIN", pin, true, true) { pin = it }
            Action("Unlock", pin.isNotEmpty() && !busy) {
                work {
                    if (authenticate(pin, settings.pin, PARENT)) endSession()
                    pin = ""
                }
            }
        }
        val active = settings.session
        if (active != null && !settings.managed && !active.requirePinning && !active.shared && zone.left(active) > 0) {
            Text(PINNING_GUIDANCE)
            Action("Pin current session", pin.isNotEmpty() && !busy) {
                work {
                    val allowed = authenticate(pin, settings.pin, PARENT)
                    pin = ""
                    if (!allowed || zone.left(active) <= 0) return@work
                    update { if (it.session == active && !it.managed) it.copy(session = active.copy(requirePinning = true)) else it }
                    page = "locked"
                    requestPinning()
                }
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!showPin) TextButton({ showPin = true }) { Text("Use PIN") }
            TextButton({ page = "recover"; message = "" }) { Text("Use recovery code") }
        }
    }
}

@Composable
private fun QuickStart(host: MainActivity, settings: Settings) = with(host) {
    val eligible = remember(profiles, apps) {
        profiles.withIndex().filter { (_, profile) -> apps.any { profile.allows(it.pkg, it.stamp) } }
    }
    if (eligible.isEmpty()) return@with
    var selected by remember { mutableStateOf(eligible.first().value.id) }
    var duration by remember { mutableStateOf(SessionChoice()) }
    val child = eligible.firstOrNull { it.value.id == selected } ?: eligible.first()
    fun label(entry: IndexedValue<Profile>) = if (settings.hideNames) "Child ${entry.index + 1}" else entry.value.name
    if (eligible.size > 1) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            eligible.forEach { entry ->
                FilterChip(entry == child, { selected = entry.value.id }, { Text(label(entry)) })
            }
        }
    }
    DurationPicker(duration) { duration = it }
    val shared = !zone.owner.dedicated && zone.sharedReady()
    BiometricStart(host, settings, child.value, label(child), duration, shared)
    if (shared) Text(SHARED_GUIDANCE, style = MaterialTheme.typography.bodyMedium)
    else if (!zone.owner.dedicated) Text("Wait for SCREEN PINNED. Unpinning can bypass the parent PIN.",
        style = MaterialTheme.typography.bodyMedium)
    HorizontalDivider()
}

@Composable
fun BiometricStart(host: MainActivity, settings: Settings, child: Profile, label: String, choice: SessionChoice, shared: Boolean) = with(host) {
    var pending by remember { mutableStateOf<CancellationSignal?>(null) }
    DisposableEffect(child.id, choice, generation, shared) {
        onDispose { pending?.cancel(); pending = null }
    }
    Action("Start session", !busy && pending == null && choice.length(ZonedDateTime.now()) != null) {
        val duration = choice.length(ZonedDateTime.now()) ?: return@Action
        val signal = CancellationSignal()
        val currentGeneration = generation
        pending = signal
        message = ""
        BiometricPrompt.Builder(host)
            .setTitle("Start session")
            .setSubtitle("$label • ${sessionDuration(duration)}")
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .setNegativeButton("Cancel", mainExecutor) { _, _ -> if (pending === signal) pending = null }
            .build().authenticate(signal, mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationError(code: Int, error: CharSequence) {
                    if (pending !== signal) return
                    pending = null
                    if (code != BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED && code != BiometricPrompt.BIOMETRIC_ERROR_CANCELED)
                        notifyParent(error.toString(), Notice.WARNING)
                }

                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    if (pending !== signal || signal.isCanceled || generation != currentGeneration) return
                    pending = null
                    work {
                        val length = choice.length(ZonedDateTime.now())
                        if (length == null) message = "That time has just passed. Choose another."
                        else begin(child, length, settings, byBiometric = true, shared = shared)
                    }
                }
            })
    }
}

fun MainActivity.canUseBiometrics() = getSystemService(BiometricManager::class.java)
    .canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS

suspend fun MainActivity.confirm(issued: Issued) {
    // Leaving the screen must not discard credentials the parent already confirmed.
    withContext(NonCancellable) {
        update {
            it.copy(pin = issued.pin, recovery = issued.recovery, biometric = false)
                .withAttempts(PARENT, Attempts()).withAttempts(RECOVERY, Attempts())
        }
        unconfirmed.issued = null
    }
    page = "locked"
}

const val PINNING_GUIDANCE = "Wait for SCREEN PINNED. Require the device lock to unpin or children can exit without your PIN. Some apps won’t open. The timer can’t close other apps."

suspend fun MainActivity.begin(child: Profile, length: Long, authorized: Settings, byBiometric: Boolean,
    pinScreen: Boolean = true, shared: Boolean = false) {
    val managed = zone.owner.dedicated
    if (shared && !zone.sharedReady()) {
        notifyParent("Check Usage access and Appear on top before starting.", Notice.WARNING)
        return
    }
    val request = Session(child.id, zone.boot(), SystemClock.elapsedRealtime() + length, length, shared = shared)
    var started = false
    update { previous ->
        previous.startSession(request, authorized, managed, byBiometric, pinScreen).also { started = it !== previous }
    }
    if (!started) {
        notifyParent("Session or security settings changed. Try again.", Notice.WARNING)
        return
    }
    val session = checkNotNull(state!!.session)
    page = "locked"
    zone.note(child.id, SessionStarted(((length + 59_999) / 60_000).toInt(), managed))
    zone.beginUsage(session)
    zone.measure(child, session)
    if (managed) devicePolicy { zone.owner.enter(this, child) }
    startTimer()
    if (session.requirePinning) requestPinning()
}
