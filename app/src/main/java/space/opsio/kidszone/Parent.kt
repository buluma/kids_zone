package space.opsio.kidszone

import android.Manifest
import android.app.NotificationManager
import android.app.role.RoleManager
import android.content.Intent
import android.os.Build
import android.provider.Settings as SystemSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.ZonedDateTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun Choices(options: List<String>, value: String, select: (String) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { label -> FilterChip(value == label, { select(label) }, { Text(label) }) }
    }
}

@Composable
fun Parent(host: MainActivity) = with(host) {
    var edit by remember { mutableStateOf<Profile?>(null) }
    var start by remember { mutableStateOf<Profile?>(null) }
    var extra by remember { mutableStateOf<Profile?>(null) }
    var history by remember { mutableStateOf<Profile?>(null) }
    var family by remember { mutableStateOf(false) }
    var starts by remember { mutableStateOf(false) }
    var choice by remember { mutableStateOf(SessionChoice()) }
    var pin by remember { mutableStateOf("") }
    val prefs = state!!
    val log by zone.usage.collectAsState(UsageLog())
    val today = remember(log) { log.at(zone.reading()) }
    val permissions = rememberLauncherForActivityResult(RequestPermission()) {
        message = if (it) "Timer alerts enabled." else "Notifications are off. Warnings appear in Kids Zone only."
    }
    if (edit != null) {
        Editor(host, edit!!) { edit = null }
    } else if (extra != null) {
        ExtraTime(host, extra!!, today.spent(extra!!), null, null) { extra = null }
    } else if (history != null) {
        HistoryPanel(host, history!!) { history = null }
    } else if (family) {
        FamilyPanel(host) { family = false }
    } else if (starts) {
        StartEditor(host) { starts = false }
    } else if (start != null) {
        val profile = start!!
        Panel("Time for ${profile.name}") {
            SessionLength(host, choice) { choice = it }
            if (zone.owner.dedicated) Text("Managed Home will stay active until parent exit. This device should be dedicated to Kids Zone.")
            else Text("Supervised use only. Home, Recents, Assistant, notifications, split screen and links can leave Kids Zone. The timer locks this launcher only.")
            if (profile.rules.budgets.isNotEmpty() && !zone.usageAccess())
                Text("Usage access is off, so apps with a daily limit stay closed. Turn it on under Device checks.")
            Field("Confirm parent PIN", pin, true, true) { pin = it }
            Action("Start session", !busy && pin.isNotEmpty() && choice.length(ZonedDateTime.now()) != null) {
                work {
                    if (!authenticate(pin, prefs.pin, PARENT)) return@work
                    val length = choice.length(ZonedDateTime.now())
                    if (length == null) message = "That time has just passed. Choose another." else begin(profile, length)
                }
            }
            TextButton({ start = null; pin = "" }) { Text("Cancel") }
        }
    } else Panel("Parent controls") {
        Text(if (zone.owner.dedicated) "Dedicated device • Managed mode" else "Shared device • Supervised only")
        if (today.held) {
            Text("The clock was changed, so today's app time is still counting towards ${today.day?.date}. Turn on automatic time, or confirm that the date is right.")
            Action("The date is right", !busy) { work { zone.changeUsage { it.confirmDate(zone.reading()) } } }
        }
        if (profiles.isEmpty()) Text("Create a child profile, then choose the apps they can open.")
        profiles.forEach { profile ->
            Card(shape = RoundedCornerShape(22.dp), colors = CardDefaults.cardColors(containerColor = Color.White)) {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    Text(profile.name, fontWeight = FontWeight.Bold, fontSize = 22.sp)
                    val count = apps.count { profile.allows(it.pkg, it.stamp) }
                    Text(if (count == 1) "1 approved app" else "$count approved apps")
                    UsageSummary(today.used(profile.id), apps)
                    val spent = today.spent(profile)
                    spent.extra.describe(apps)?.let { Text("Extra time • $it", fontSize = 14.sp) }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Button({ start = profile }, enabled = count > 0) { Text("Start") }
                        TextButton({ edit = profile }) { Text("Edit profile") }
                        if (profile.limitsToday(spent).isNotEmpty()) TextButton({ extra = profile }) { Text("Extra time") }
                    }
                    TextButton({ history = profile }) { Text("History") }
                }
            }
        }
        Action("Add child") { edit = Profile(name = "") }
        AutomaticStarts(host) { starts = true }
        Text("Security", style = MaterialTheme.typography.titleLarge)
        TextButton({ page = "change" }) { Text("Change PIN and recovery code") }
        if (canUseBiometrics()) {
            Text("Every strong biometric enrolled on this device can end a session, including a child's.")
            Field("PIN for biometric changes", pin, true, true) { pin = it }
            Toggle("Biometric parent exit", prefs.biometric) { enabled ->
                work {
                    if (authenticate(pin, prefs.pin, PARENT)) update { it.copy(biometric = enabled) }
                    pin = ""
                }
            }
        } else Text("Strong biometrics unavailable or not enrolled")
        Toggle("Hide child names during switching", prefs.hideNames) { hide ->
            work { update { it.copy(hideNames = hide) } }
        }
        Action("Export or restore profiles") { page = "backup" }
        Action("Family server") { family = true }
        Text("Device checks", style = MaterialTheme.typography.titleLarge)
        val notifications = getSystemService(NotificationManager::class.java).areNotificationsEnabled()
        Text("Timer alerts • " + if (notifications) "Allowed" else "Off")
        if (!notifications) TextButton({
            if (Build.VERSION.SDK_INT >= 33) permissions.launch(Manifest.permission.POST_NOTIFICATIONS)
            else startActivity(Intent(SystemSettings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(SystemSettings.EXTRA_APP_PACKAGE, packageName))
        }) { Text("Enable timer alerts") }
        val measuring = zone.usageAccess()
        Text("App time • " + if (measuring) "Measured during sessions" else "Off")
        if (!measuring) {
            Text("Turn on usage access for Kids Zone to see how long each app is used. It stays on this device unless you pair a family server.")
            TextButton({
                try { startActivity(Intent(SystemSettings.ACTION_USAGE_ACCESS_SETTINGS)) }
                catch (_: android.content.ActivityNotFoundException) { message = "Open Android Settings and search for usage access." }
            }) { Text("Usage access settings") }
        }
        val role = getSystemService(RoleManager::class.java)
        Text("Home role • " + when {
            !role.isRoleAvailable(RoleManager.ROLE_HOME) -> "Unavailable"
            role.isRoleHeld(RoleManager.ROLE_HOME) -> "Active"
            else -> "Optional"
        })
        if (!zone.owner.dedicated) {
            Text("Device owner unavailable. Keep a parent nearby. To undo a Home selection, choose your original launcher in Android's Home settings.")
            TextButton({ zone.owner.enableHome(true); startActivity(Intent(SystemSettings.ACTION_HOME_SETTINGS)) }) { Text("Home settings") }
        }
        Text("Privacy & support", style = MaterialTheme.typography.titleLarge)
        Text("Everything stays on this device unless you pair a family server. Profiles share Android accounts and app data. No accessibility or overlay access required. If locked out, use the recovery code stored off this device.")
        Text("Android ${Build.VERSION.RELEASE} • ${apps.size} launchable apps • Lock task ${if (zone.owner.locked) "on" else "off"}")
    }
}

fun duration(time: Long) = when {
    time < 60_000 -> "under 1 min"
    time < 3_600_000 -> "${time / 60_000} min"
    else -> "${time / 3_600_000} h ${time / 60_000 % 60} min"
}

@Composable
private fun UsageSummary(used: Used, apps: List<Installed>) {
    if (used.device > 0) Text("Today • ${duration(used.device)}")
    used.apps.entries.sortedByDescending { it.value }.forEach { (pkg, time) ->
        Text("${apps.find { it.pkg == pkg }?.label ?: pkg} • ${duration(time)}", fontSize = 14.sp)
    }
    if (used.untracked >= 60_000) Text("Not measured • ${duration(used.untracked)}", fontSize = 14.sp)
}

@Composable
private fun Editor(host: MainActivity, original: Profile, done: () -> Unit) = with(host) {
    var draft by remember { mutableStateOf(original) }
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("All") }
    var pin by remember { mutableStateOf("") }
    var profilePin by remember { mutableStateOf("") }
    var tab by remember { mutableStateOf("Apps") }
    var deleting by remember { mutableStateOf(false) }
    val selected = draft.apps
    Panel(if (original.name.isBlank()) "Add child" else "Edit profile") {
        Field("Child name", draft.name) { draft = draft.copy(name = it.take(32)) }
        Choices(listOf("Apps", "Rules", "Appearance", "Access"), tab) { tab = it }
        when (tab) {
            "Apps" -> {
                Field("Search apps", query) { query = it }
                Choices(listOf("All", "Approved", "Other"), filter) { filter = it }
                apps.filter { app ->
                    val allowed = draft.allows(app.pkg, app.stamp)
                    (app.label.contains(query, true) || app.pkg.contains(query, true)) &&
                        (filter == "All" || allowed == (filter == "Approved"))
                }.forEach { app ->
                    val allowed = draft.allows(app.pkg, app.stamp)
                    Toggle(app.label, allowed) { on ->
                        draft = if (on) draft.copy(apps = selected + (app.pkg to app.stamp)) else draft.unapprove(app.pkg)
                    }
                    if (allowed) Field("Category for ${app.label}", draft.groups[app.pkg].orEmpty()) {
                        draft = draft.copy(groups = draft.groups + (app.pkg to it.take(24)))
                    } else if (app.pkg in selected) Text("Review before approving this installation")
                }
                val missing = selected.keys - apps.map { it.pkg }.toSet()
                if (missing.isNotEmpty()) Text("Unavailable • ${missing.joinToString()}")
            }
            "Rules" -> RulesTab(host, draft) { draft = draft.copy(rules = it) }
            "Appearance" -> {
                Text("Opening category")
                val categories = draft.categories(apps.filter { draft.allows(it.pkg, it.stamp) }.map { it.pkg })
                Choices(listOf("All") + categories, draft.startGroup.takeIf { it in categories } ?: "All") {
                    draft = draft.copy(startGroup = if (it == "All") "" else it)
                }
                val colors = listOf("Forest", "Ocean", "Berry")
                val fonts = listOf("Sans", "Serif", "Mono")
                Choices(colors, colors[draft.theme]) { draft = draft.copy(theme = colors.indexOf(it)) }
                Choices(fonts, fonts[draft.font]) { draft = draft.copy(font = fonts.indexOf(it)) }
                Toggle("Reverse alphabetical order", draft.descending) { draft = draft.copy(descending = it) }
                Toggle("Fullscreen", draft.fullscreen) { draft = draft.copy(fullscreen = it) }
                Toggle("Pin approved camera first", draft.camera) { draft = draft.copy(camera = it) }
                PhotoEditor(host, draft) { draft = it }
            }
            else -> {
                Text("Switching to this child needs their PIN. Without one, a parent must approve.")
                Field("Optional child PIN • 4–12 digits", profilePin, true, true) { profilePin = it }
                if (draft.pin.isNotEmpty()) TextButton({ draft = draft.copy(pin = "") }) { Text("Remove existing child PIN") }
                if (original.name.isNotBlank()) Toggle("Delete this profile", deleting) { deleting = it }
            }
        }
        val complete = draft.rules.windows.all { it.name.isNotBlank() && it.days.isNotEmpty() } && draft.rules.dates.all { it.name.isNotBlank() }
        if (!complete) Text("Under Rules, give every time a name and at least one day, and every special date a name.")
        Field("Confirm parent PIN", pin, true, true) { pin = it }
        Action(if (deleting) "Delete profile" else "Save profile", !busy && draft.name.isNotBlank() && (complete || deleting) &&
            pin.isNotEmpty() && (profilePin.isEmpty() || profilePin.length in 4..12)) {
            work {
                if (!authenticate(pin, state!!.pin, PARENT)) return@work
                val hash = if (profilePin.isBlank()) draft.pin else withContext(Dispatchers.Default) { Secrets.hash(profilePin) }
                zone.changePhotos {
                    if (deleting) zone.remove(original.id)
                    else zone.save(listOf(draft.copy(name = draft.name.trim(), pin = hash)))
                }
                profiles = zone.profiles()
                done()
            }
        }
        TextButton({ done() }) { Text("Cancel") }
    }
}
