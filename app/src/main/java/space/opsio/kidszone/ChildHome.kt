package space.opsio.kidszone

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.ZonedDateTime
import java.util.Date
import kotlinx.coroutines.delay

@Composable
fun ChildHome(host: MainActivity, child: Profile?, session: Session) = with(host) {
    var pinned by remember(session) { mutableStateOf(session.requirePinning && zone.owner.pinned) }
    var left by remember(session) { mutableLongStateOf(zone.left(session)) }
    LaunchedEffect(session) {
        while (left > 0) {
            delay(250)
            left = zone.left(session)
            if (session.requirePinning) pinned = zone.owner.pinned
        }
    }
    val prefs = state!!
    val canOpen = session.canOpenApps(prefs.managed, prefs.managed && zone.owner.locked, pinned, zone.guarding == session)
    if (child == null || left <= 0 || ((prefs.managed || session.shared) && !canOpen)) {
        Panel(if (!session.timed) "Kids Zone is locked" else if (left <= 0) "Time is up" else "Session paused") {
            Text(if (session.timed && left <= 0) "🌙  ✨" else "🔒", fontSize = 54.sp)
            if (session.shared && left > 0) Text("Waiting for shared protection. If this continues, ask a parent to check Usage access and Appear on top.")
            else Text("Ask a parent to unlock Kids Zone.")
            Text("Parents can tap Parent exit below.")
            if (left <= 0 && zone.owner.dedicated) state!!.nextAutomatic(ZonedDateTime.now())?.let { Text("Opens again ${it.span.describe(host)}.") }
        }
        return@with
    }
    if (!canOpen) {
        Panel("Screen not pinned") {
            Text("Keep the phone with a parent. Confirm the Android prompt to open apps. The timer is still running.")
            Text("If no prompt appears, check Pin app in Android settings. Use Parent exit to end this session.")
            Action("Request screen pinning") { requestPinning() }
        }
        return@with
    }
    val seconds = (left + 999) / 1000
    var destination by remember(child.id) { mutableStateOf<Profile?>(null) }
    var input by remember { mutableStateOf("") }
    var finished by remember(child.id) { mutableStateOf<String?>(null) }
    val spent by zone.spent.collectAsState()
    val current = spent?.takeIf { it.child == child.id } ?: zone.spentBy(child)
    BackHandler(destination != null || finished != null) {
        destination = null
        finished = null
        input = ""
        message = ""
    }
    finished?.let { pkg ->
        ExtraTime(host, child, current, pkg, session) { finished = null }
        return@with
    }
    val other = destination
    if (other != null) {
        Panel("Switch profile") {
            Field(if (other.pin.isBlank()) "Parent PIN" else "Child PIN", input, true, true) { input = it }
            Action("Switch", !busy && input.isNotBlank()) {
                work {
                    if (authenticate(input, other.pin.ifBlank { prefs.pin }, if (other.pin.isBlank()) PARENT else other.id) && zone.left(session) > 0) {
                        // Save this child's last seconds before measuring moves to the next one.
                        UsageTracker(zone, session, child).finish()
                        val next = session.copy(id = other.id)
                        update { it.copy(session = next) }
                        zone.note(other.id, SessionSwitched(child.id, other.id))
                        zone.beginUsage(next)
                        zone.measure(other, next)
                        if (prefs.managed) zone.owner.restrict(other)
                    }
                    input = ""
                }
            }
            TextButton({ destination = null; input = "" }) { Text("Cancel") }
        }
        return@with
    }
    val approved = remember(apps, child) { apps.filter { child.allows(it.pkg, it.stamp) } }
    val categories = remember(approved) { child.categories(approved.map { it.pkg }) }
    var choice by remember(child.id) { mutableStateOf(child.startGroup) }
    val group = choice.takeIf { it in categories }.orEmpty()
    val theme = child.accent()
    val family = child.typeface()
    val camera = remember(child.camera, apps) { if (child.camera) zone.owner.camera() else null }
    val visible = remember(approved, group, camera) {
        child.homeApps(approved, group, camera)
    }
    val now = remember(seconds) { ZonedDateTime.now() }
    val clock = remember { android.text.format.DateFormat.getTimeFormat(host) }
    fun decide(pkg: String, stamp: Long?, time: ZonedDateTime) =
        child.decide(pkg, stamp, time, current, zone.left(session))
    fun explain(decision: Decision) = decision.explain { clock.format(Date.from(it.toInstant())) }
    val total = remember(session) { session.duration.coerceAtLeast(left).coerceAtLeast(1) }
    Box(Modifier.fillMaxSize().background(theme.copy(alpha = .08f))) {
        if (child.photos.isNotEmpty()) {
            val index = if (child.rotate) ((seconds - 1) / 60 % child.photos.size).toInt() else 0
            Wallpaper(zone, child.photos[index], child.crop, Modifier.fillMaxSize())
        }
        LazyVerticalGrid(GridCells.Adaptive(if (child.largeIcons) 134.dp else 96.dp),
            Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Surface(shape = RoundedCornerShape(26.dp), color = theme, contentColor = Color.White) {
                    Row(Modifier.fillMaxWidth().padding(18.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text(if (prefs.managed) "KIDS ZONE" else if (session.shared) "SHARED DEVICE" else if (pinned) "SCREEN PINNED" else "SUPERVISED", letterSpacing = 2.sp, fontSize = 12.sp)
                            Text("Hello, ${child.name}!", fontFamily = family, fontSize = 28.sp, fontWeight = FontWeight.Bold)
                            Text("${countdown(seconds)} left", fontSize = 20.sp, color = gold)
                            if (seconds <= 60) Text("Wrap up soon • Last minute", color = gold)
                        }
                        Box(contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(progress = { left.toFloat() / total }, modifier = Modifier.size(66.dp),
                                color = gold, trackColor = Color.White.copy(alpha = .2f), strokeWidth = 6.dp)
                            Avatar(child)
                        }
                    }
                }
            }
            if (categories.isNotEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                Surface(shape = MaterialTheme.shapes.large) {
                    Choices(listOf("All") + categories, group.ifEmpty { "All" }) {
                        choice = if (it == "All") "" else it
                    }
                }
            }
            if (visible.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                Surface { Text("Ask a parent to check your apps.", Modifier.padding(16.dp)) }
            }
            items(visible, key = { it.pkg }) { item ->
                val shown = decide(item.pkg, item.stamp, now)
                val closed = shown.takeIf { !it.allowed }
                val limit = shown.left?.takeIf { shown.allowed && it < left - 1000 }
                Surface(onClick = {
                    if (session.shared && (zone.guarding != session || !zone.sharedReady())) return@Surface
                    if (session.requirePinning && !zone.owner.pinned) {
                        pinned = false
                        return@Surface
                    }
                    val intent = packageManager.getLaunchIntentForPackage(item.pkg)
                    val decision = decide(item.pkg, zone.owner.stamp(item.pkg), ZonedDateTime.now())
                    if (!decision.allowed) zone.note(child.id, AppRefused(item.pkg, decision.reason, decision.window),
                        zone.eachMinute("refused:${child.id}:${item.pkg}:${decision.reason}"))
                    if (decision.reason in listOf(Reason.APP_BUDGET, Reason.CATEGORY_BUDGET, Reason.DEVICE_BUDGET)) {
                        message = ""
                        finished = item.pkg
                    } else if (!decision.allowed) notifyParent(explain(decision), Notice.WARNING)
                    else if (intent == null) notifyParent("Ask a parent to review this app", Notice.WARNING)
                    else try {
                        message = ""
                        // A normal launcher starts a separate task, which screen pinning blocks.
                        if (session.requirePinning) intent.removeFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        startActivity(intent)
                    } catch (_: SecurityException) {
                        notifyParent("Android blocked this app.", Notice.WARNING)
                    } catch (_: android.content.ActivityNotFoundException) { notifyParent("App unavailable", Notice.ERROR) }
                }, color = Color.White, shape = RoundedCornerShape(22.dp)) {
                    Column(Modifier.padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Box {
                            AppIcon(item, Modifier.size(if (child.largeIcons) 84.dp else 62.dp), if (closed == null) 1f else .35f)
                            if (closed != null || limit != null) {
                                Text(if (closed != null) "🔒" else "⏱", Modifier.align(Alignment.TopEnd)
                                    .background(Color.White, RoundedCornerShape(12.dp)).padding(3.dp), color = ink)
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        Text(item.label, color = ink, fontFamily = family, textAlign = TextAlign.Center, maxLines = 2)
                        val note = if (closed != null) explain(closed) else limit?.let { duration(it) + " left" }
                        if (note != null) Text(note, color = ink, fontSize = 12.sp, textAlign = TextAlign.Center)
                    }
                }
            }
            if (profiles.size > 1) item(span = { GridItemSpan(maxLineSpan) }) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    profiles.forEachIndexed { index, profile ->
                        if (profile.id != child.id) FilledTonalButton({ destination = profile }) {
                            Avatar(profile)
                            Spacer(Modifier.width(8.dp))
                            Text(if (prefs.hideNames) "Child ${index + 1}" else profile.name)
                        }
                    }
                }
            }
        }
    }
}
