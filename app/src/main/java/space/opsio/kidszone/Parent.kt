package space.opsio.kidszone

import android.Manifest
import android.app.NotificationManager
import android.app.role.RoleManager
import android.content.Intent
import android.os.Build
import android.provider.Settings as SystemSettings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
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
fun Parent(host: MainActivity, returnToSettings: Boolean) = with(host) {
    var section by remember { mutableStateOf(if (returnToSettings) "Settings" else "Home") }
    var editTab by remember { mutableStateOf("Apps") }
    var first by remember { mutableStateOf<Profile?>(null) }
    var edit by remember { mutableStateOf<Profile?>(null) }
    var start by remember { mutableStateOf<Profile?>(null) }
    var extra by remember { mutableStateOf<Profile?>(null) }
    var history by remember { mutableStateOf<Profile?>(null) }
    var trends by remember { mutableStateOf<Profile?>(null) }
    var family by remember { mutableStateOf(false) }
    var starts by remember { mutableStateOf(false) }
    var pin by remember { mutableStateOf("") }
    val prefs = state!!
    val log by zone.usage.collectAsState(UsageLog())
    val now by produceState(ZonedDateTime.now()) {
        while (true) {
            kotlinx.coroutines.delay(15_000)
            value = ZonedDateTime.now()
        }
    }
    val today = remember(log, now) { log.at(zone.reading()) }
    val measuring = zone.usageAccess()
    fun usage(child: Profile) = if (measuring) today.spent(child) else today.unmeasured(child.id)
    val permissions = rememberLauncherForActivityResult(RequestPermission()) {
        if (it) notifyParent("Timer alerts enabled.", Notice.SUCCESS)
        else notifyParent("Notifications are off. Warnings appear in Kids Zone only.", Notice.WARNING)
    }
    BackHandler(extra != null || history != null || trends != null || family || start != null || first != null || section != "Home") {
        when {
            extra != null -> extra = null
            history != null -> history = null
            trends != null -> trends = null
            family -> family = false
            start != null -> start = null
            first != null -> first = null
            else -> section = "Home"
        }
        message = ""
        pin = ""
    }
    if (edit != null) {
        Editor(host, edit!!, editTab, { saved ->
            if (profiles.size == 1 && edit!!.name.isBlank()) first = saved
        }) { edit = null }
    } else if (extra != null) {
        ExtraTime(host, extra!!, today.spent(extra!!), null, null) { extra = null }
    } else if (history != null) {
        HistoryPanel(host, history!!) { history = null }
    } else if (trends != null) {
        TrendsPanel(host, trends!!, today) { trends = null }
    } else if (family) {
        FamilyPanel(host) { family = false }
    } else if (starts) {
        StartEditor(host) { starts = false }
    } else if (start != null) {
        val profile = start!!
        var choice by remember(profile.id) { mutableStateOf(SessionChoice()) }
        val available = !zone.owner.dedicated && zone.sharedReady()
        var shared by remember(profile.id, available) { mutableStateOf(available) }
        var pinScreen by remember(profile.id) { mutableStateOf(true) }
        var usePin by remember(profile.id) { mutableStateOf(false) }
        val biometric = prefs.biometric && canUseBiometrics() && (shared || pinScreen || zone.owner.dedicated)
        Panel("Time for ${profile.name}") {
            if (first != null) Text("6 of 6 • Start your first session")
            SessionLength(host, choice) { choice = it }
            Availability(host, profile, usage(profile), now)
            if (zone.owner.dedicated) Text("Managed mode stays locked until parent exit.")
            else {
                if (available) Toggle("Shared device", shared) { shared = it; pin = "" }
                if (!shared) Toggle("Pin Kids Zone", pinScreen) { pinScreen = it; pin = "" }
                if (shared) Text(SHARED_GUIDANCE)
                else if (pinScreen) Text(PINNING_GUIDANCE)
                else {
                    val home = getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_HOME)
                    Text(if (home) "Supervised only. Recents and links can leave Kids Zone."
                        else "Supervised only. Home and Recents can leave Kids Zone.", color = MaterialTheme.colorScheme.error)
                }
            }
            if (profile.rules.budgets.isNotEmpty() && !zone.usageAccess())
                Text("Apps with daily limits need Usage access. Enable it in Device checks.")
            if (biometric && !usePin) {
                BiometricStart(host, prefs, profile, profile.name, choice, shared)
                TextButton({ usePin = true }) { Text("Use parent PIN instead") }
            } else {
                Field("Confirm parent PIN", pin, true, true) { pin = it }
                Action("Start session", !busy && pin.isNotEmpty() && choice.length(ZonedDateTime.now()) != null) {
                    work {
                        if (!authenticate(pin, prefs.pin, PARENT)) return@work
                        val length = choice.length(ZonedDateTime.now())
                        if (length == null) message = "That time has just passed. Choose another." else begin(profile, length, prefs, byBiometric = false, pinScreen = pinScreen, shared = shared)
                    }
                }
            }
            TextButton({ start = null; pin = "" }) { Text("Cancel") }
        }
    } else if (first != null) {
        val child = first!!
        Panel("5 of 6 • Device checks") {
            Text("Profile saved for ${child.name}.")
            DeviceChecks(host) { permissions.launch(Manifest.permission.POST_NOTIFICATIONS) }
            Action("Choose session length", apps.any { child.allows(it.pkg, it.stamp) }) { start = child }
            TextButton({ first = null }) { Text("Go to Home") }
        }
    } else key(section) {
        Panel("Parent controls") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("Home", "Activity", "Schedules", "Settings").forEach { label ->
                    FilterChip(section == label, { section = label; pin = ""; message = "" }, { Text(label) })
                }
            }
            if (section == "Home") {
                Text(if (zone.owner.dedicated) "Managed device" else "Shared device")
                if (today.held) {
                    Text("Clock changed. Usage still counts toward ${today.day?.date}. Enable automatic time or confirm the date.")
                    Action("The date is right", !busy) { work { zone.changeUsage { it.confirmDate(zone.reading()) } } }
                }
                if (profiles.isEmpty()) {
                    Text("3 of 6 • Add your first child", style = MaterialTheme.typography.titleLarge)
                    Text("Choose apps, then check protection.")
                }
                profiles.forEach { profile ->
                    Card(shape = RoundedCornerShape(22.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                        Column(Modifier.fillMaxWidth().padding(16.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Avatar(profile)
                                Text(profile.name, fontWeight = FontWeight.Bold, fontSize = 22.sp)
                            }
                            val count = apps.count { profile.allows(it.pkg, it.stamp) }
                            Text(if (count == 1) "1 approved app" else "$count approved apps")
                            Allowance(profile, usage(profile), today.used(profile.id))
                            Availability(host, profile, usage(profile), now, compact = true)
                            val spent = today.spent(profile)
                            spent.extra.describe(apps)?.let { Text("Extra time • $it", fontSize = 14.sp) }
                            FlowRow {
                                Button({ pin = ""; start = profile }, enabled = count > 0) { Text("Start") }
                                TextButton({ editTab = "Apps"; edit = profile }) { Text("Edit profile") }
                                if (profile.limitsToday(spent).isNotEmpty()) TextButton({ extra = profile }) { Text("Extra time") }
                            }
                        }
                    }
                }
                Action("Add child") { editTab = "Apps"; edit = Profile(name = "") }
            } else if (section == "Activity") {
                if (profiles.isEmpty()) Text("Add a child on Home to see their activity.")
                profiles.forEach { child ->
                    Text(child.name, style = MaterialTheme.typography.titleLarge)
                    UsageSummary(today.used(child.id), apps)
                    Row {
                        TextButton({ trends = child }) { Text("Trends") }
                        TextButton({ history = child }) { Text("History") }
                    }
                }
            } else if (section == "Schedules") {
                AutomaticStarts(host) { starts = true }
                Text("Weekly rules and special dates", style = MaterialTheme.typography.titleLarge)
                if (profiles.isEmpty()) Text("Add a child on Home to set a schedule.")
                profiles.forEach { child ->
                    Text(child.name, fontWeight = FontWeight.Bold)
                    Timetable(child.rules)
                    child.rules.dates.sortedBy { it.first }.forEach {
                        Text("${it.name} • ${it.first} – ${it.last}")
                    }
                    OutlinedButton({ editTab = "Rules"; edit = child }) { Text("Edit rules for ${child.name}") }
                }
            } else {
                Text("Security", style = MaterialTheme.typography.titleLarge)
                TextButton({ page = "change" }) { Text("Change PIN and recovery code") }
                if (canUseBiometrics()) {
                    Text("Any enrolled strong biometric grants parent access, including a child’s.")
                    Field("PIN for biometric changes", pin, true, true) { pin = it }
                    Toggle("Biometric access", prefs.biometric) { enabled ->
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
                DeviceChecks(host) { permissions.launch(Manifest.permission.POST_NOTIFICATIONS) }
                Text("Privacy & support", style = MaterialTheme.typography.titleLarge)
                Text("Profiles share accounts and app data. Sync requires pairing. Keep your recovery code off this phone.")
                Text("Android ${Build.VERSION.RELEASE} • ${apps.size} launchable apps • Lock task ${if (zone.owner.locked) "on" else "off"}")
            }
        }
    }
}

@Composable
private fun DeviceChecks(host: MainActivity, requestAlerts: () -> Unit) = with(host) {
    Text("Device checks", style = MaterialTheme.typography.titleLarge)
    val notifications = getSystemService(NotificationManager::class.java).areNotificationsEnabled()
    Text("Timer alerts • " + if (notifications) "Allowed" else "Off")
    if (!notifications) TextButton({
        if (Build.VERSION.SDK_INT >= 33) requestAlerts()
        else startActivity(Intent(SystemSettings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(SystemSettings.EXTRA_APP_PACKAGE, packageName))
    }) { Text("Enable timer alerts") }
    val measuring = zone.usageAccess()
    Text("App time • " + if (measuring) "On during sessions" else "Off")
    if (!measuring) {
        Text("Usage access tracks app time and enables daily limits.")
        TextButton({
            try { startActivity(Intent(SystemSettings.ACTION_USAGE_ACCESS_SETTINGS)) }
            catch (_: android.content.ActivityNotFoundException) { notifyParent("Open Android Settings and search for usage access.", Notice.WARNING) }
        }) { Text("Usage access settings") }
    }
    val role = getSystemService(RoleManager::class.java)
    Text("Home role • " + when {
        !role.isRoleAvailable(RoleManager.ROLE_HOME) -> "Unavailable"
        role.isRoleHeld(RoleManager.ROLE_HOME) -> "Active"
        else -> "Optional"
    })
    if (!zone.owner.dedicated) {
        Text("Shared device • " + if (zone.sharedReady()) "Ready for quick start" else "Needs Usage access and Appear on top")
        if (!SystemSettings.canDrawOverlays(host)) {
            Text("Kids Zone covers blocked apps while returning home.")
            TextButton({
                try { startActivity(Intent(SystemSettings.ACTION_MANAGE_OVERLAY_PERMISSION, "package:$packageName".toUri())) }
                catch (_: android.content.ActivityNotFoundException) { notifyParent("Search Android Settings for Appear on top.", Notice.WARNING) }
            }) { Text("Appear on top") }
        }
        Text("Optional accessibility detects app switches faster using app IDs only.")
        TextButton({ startActivity(Intent(SystemSettings.ACTION_ACCESSIBILITY_SETTINGS)) }) { Text("Accessibility settings") }
        Text("Choosing Kids Zone as Home also changes Home outside sessions.")
        TextButton({ zone.owner.enableHome(true); startActivity(Intent(SystemSettings.ACTION_HOME_SETTINGS)) }) { Text("Home settings") }
    }
}

fun duration(time: Long) = when {
    time < 60_000 -> "under 1 min"
    time < 3_600_000 -> "${time / 60_000} min"
    else -> "${time / 3_600_000} h ${time / 60_000 % 60} min"
}

@Composable
private fun UsageSummary(used: Used, apps: List<Installed>) {
    if (used.device == 0L && used.untracked == 0L) Text("No measured activity today.")
    if (used.device > 0) Text("Today • ${duration(used.device)}")
    AppTimes(used, apps)
}

@Composable
fun AppTimes(used: Used, apps: List<Installed>) {
    used.apps.entries.sortedByDescending { it.value }.forEach { (pkg, time) ->
        Text("${apps.find { it.pkg == pkg }?.label ?: pkg} • ${duration(time)}", fontSize = 14.sp)
    }
    if (used.untracked >= 60_000) Text("Not measured • ${duration(used.untracked)}", fontSize = 14.sp)
}

@Composable
private fun Editor(host: MainActivity, original: Profile, initialTab: String, saved: (Profile) -> Unit, done: () -> Unit) = with(host) {
    var draft by remember { mutableStateOf(original) }
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("All") }
    var pin by remember { mutableStateOf("") }
    var profilePin by remember { mutableStateOf("") }
    var tab by remember { mutableStateOf(initialTab) }
    var review by remember { mutableStateOf(false) }
    var removal by remember { mutableStateOf<Pair<Installed, Profile>?>(null) }
    var deleting by remember { mutableStateOf(false) }
    val selected = draft.apps
    val leave = rememberEditorExit(original != draft || profilePin.isNotEmpty() || deleting, busy, done)
    val complete = draft.rules.windows.all { it.name.isNotBlank() && it.days.isNotEmpty() } && draft.rules.dates.all { it.name.isNotBlank() }
    val problem = when {
        deleting -> null
        draft.name.isBlank() -> "Enter a child name."
        !complete -> "Under Rules, give each time a name and days, and each special date a name."
        profilePin.isNotEmpty() && profilePin.length !in 4..12 -> "Under Access, enter 4–12 digits for the child PIN."
        else -> null
    }
    removal?.let { (app, before) ->
        fun undo() { draft = before; removal = null }
        AlertDialog(onDismissRequest = { undo() },
            title = { Text("${app.label} removed") },
            text = { Text("Removal clears its category, pauses, schedule and limits. Pause it under Rules to keep them.") },
            dismissButton = { TextButton({ undo() }) { Text("Undo") } },
            confirmButton = { TextButton({ removal = null }) { Text("Keep removed") } })
    }
    if (!review) Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f)) {
            Panel(if (original.name.isBlank()) "Add child" else "Edit profile") {
                if (profiles.isEmpty()) Text("4 of 6 • Name your child and approve apps")
                Field("Child name", draft.name) { draft = draft.copy(name = it.take(32)) }
                Choices(listOf("Apps", "Rules", "Appearance", "Access"), tab) { tab = it }
                when (tab) {
                    "Apps" -> {
                        Field("Search apps", query) { query = it }
                        Choices(listOf("All", "Approved", "Other"), filter) { filter = it }
                        val matches = apps.filter { app ->
                            val allowed = draft.allows(app.pkg, app.stamp)
                            (app.label.contains(query, true) || app.pkg.contains(query, true)) &&
                                (filter == "All" || allowed == (filter == "Approved"))
                        }
                        if (matches.isEmpty()) Text("No matching apps. Try another name or filter.")
                        matches.forEach { app ->
                            val allowed = draft.allows(app.pkg, app.stamp)
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                AppIcon(app, Modifier.size(36.dp))
                                Toggle(app.label, allowed) { on ->
                                    if (on) draft = draft.copy(apps = selected + (app.pkg to app.stamp)) else {
                                        removal = app to draft
                                        draft = draft.unapprove(app.pkg)
                                    }
                                }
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
                        AppearancePreview(host, draft)
                        Toggle("Large icons for younger children", draft.largeIcons) { draft = draft.copy(largeIcons = it) }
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
                        Text("Without a child PIN, switching requires parent approval.")
                        Field("Optional child PIN • 4–12 digits", profilePin, true, true) { profilePin = it }
                        if (draft.pin.isNotEmpty()) TextButton({ draft = draft.copy(pin = "") }) { Text("Remove existing child PIN") }
                        if (original.name.isNotBlank()) TextButton({ deleting = true; review = true }) {
                            Text("Delete this profile", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(leave) { Text("Cancel") }
            Button({ review = true }, Modifier.weight(1f)) { Text("Review and save") }
        }
    } else Panel(if (deleting) "Delete ${original.name}?" else "Review profile") {
        fun back() { review = false; deleting = false; pin = ""; message = "" }
        BackHandler { if (!busy) back() }
        if (deleting) Text("This permanently removes the profile, its rules and its local history.", color = MaterialTheme.colorScheme.error)
        else {
            Text("${draft.name} • ${apps.count { draft.allows(it.pkg, it.stamp) }} approved apps")
            if (problem != null) Text(problem, color = MaterialTheme.colorScheme.error)
        }
        Field("Confirm parent PIN", pin, true, true) { pin = it }
        Button(enabled = !busy && problem == null && pin.isNotEmpty(),
            colors = ButtonDefaults.buttonColors(containerColor = if (deleting) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary),
            onClick = {
                work {
                    if (!authenticate(pin, state!!.pin, PARENT)) return@work
                    val hash = if (deleting || profilePin.isBlank()) draft.pin else withContext(Dispatchers.Default) { Secrets.hash(profilePin) }
                    val result = draft.copy(name = draft.name.trim(), pin = hash)
                    zone.changePhotos {
                        if (deleting) zone.remove(original.id)
                        else zone.save(listOf(result))
                    }
                    profiles = zone.profiles()
                    if (!deleting) saved(result)
                    done()
                }
            }) { Text(if (deleting) "Delete profile" else "Save profile") }
        TextButton({ back() }, enabled = !busy) { Text("Back to editing") }
    }
}
