package space.opsio.kidszone

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import java.time.ZonedDateTime
import java.util.Date
import kotlinx.coroutines.delay

@Composable
fun ChildHome(host: MainActivity, child: Profile?, session: Session) = with(host) {
    var left by remember(session) { mutableLongStateOf(zone.left(session)) }
    LaunchedEffect(session) {
        while (left > 0) {
            delay(250)
            left = zone.left(session)
        }
    }
    if (child == null || left <= 0 || (state!!.managed && !zone.owner.locked)) {
        Panel(if (!session.timed) "Kids Zone is locked" else if (left <= 0) "Time is up" else "Session paused") {
            Text("Ask a parent to unlock Kids Zone.")
            if (left <= 0 && zone.owner.dedicated) state!!.nextAutomatic(ZonedDateTime.now())?.let { Text("Opens again ${it.span.describe(host)}.") }
        }
        return@with
    }
    val prefs = state!!
    val seconds = (left + 999) / 1000
    var destination by remember(child.id) { mutableStateOf<Profile?>(null) }
    var input by remember { mutableStateOf("") }
    var finished by remember(child.id) { mutableStateOf<String?>(null) }
    val spent by zone.spent.collectAsState()
    val current = spent?.takeIf { it.child == child.id } ?: zone.spentBy(child)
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
    val theme = listOf(pine, Color(0xff2258a5), Color(0xff853f73))[child.theme]
    val family = listOf(FontFamily.SansSerif, FontFamily.Serif, FontFamily.Monospace)[child.font]
    val camera = remember(child.camera, apps) { if (child.camera) zone.owner.camera() else null }
    val visible = remember(approved, group, camera) {
        val allowed = approved.filter { group.isEmpty() || child.groups[it.pkg] == group }
        (if (child.descending) allowed.reversed() else allowed).sortedByDescending { it.pkg == camera }
    }
    val now = remember(seconds) { ZonedDateTime.now() }
    val clock = remember { android.text.format.DateFormat.getTimeFormat(host) }
    fun decide(pkg: String, stamp: Long?, time: ZonedDateTime) =
        child.decide(pkg, stamp, time, current, zone.left(session))
    fun explain(decision: Decision) = decision.explain { clock.format(Date.from(it.toInstant())) }
    Box(Modifier.fillMaxSize().background(theme.copy(alpha = .08f))) {
        if (child.photos.isNotEmpty()) {
            val index = if (child.rotate) ((seconds - 1) / 60 % child.photos.size).toInt() else 0
            Wallpaper(zone, child.photos[index], child.crop, Modifier.fillMaxSize())
        }
        Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Surface(shape = RoundedCornerShape(26.dp), color = theme, contentColor = Color.White) {
                Column(Modifier.fillMaxWidth().padding(20.dp)) {
                    Text(if (prefs.managed) "KIDS ZONE" else "SUPERVISED", letterSpacing = 2.sp, fontSize = 12.sp)
                    Text("Hello, ${child.name}!", fontFamily = family, fontSize = 28.sp, fontWeight = FontWeight.Bold)
                    Text("${countdown(seconds)} left", fontSize = 20.sp, color = gold)
                    if (seconds <= 60) Text("Wrap up soon • Last minute", color = gold)
                }
            }
            if (categories.isNotEmpty()) Choices(listOf("All") + categories, group.ifEmpty { "All" }) {
                choice = if (it == "All") "" else it
            }
            LazyVerticalGrid(GridCells.Adaptive(96.dp), Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(visible, key = { it.pkg }) { item ->
                    val shown = decide(item.pkg, item.stamp, now)
                    val closed = shown.takeIf { !it.allowed }
                    val limit = shown.left?.takeIf { shown.allowed && it < left - 1000 }
                    Surface(onClick = {
                        val intent = packageManager.getLaunchIntentForPackage(item.pkg)
                        val decision = decide(item.pkg, zone.owner.stamp(item.pkg), ZonedDateTime.now())
                        if (!decision.allowed) zone.note(child.id, AppRefused(item.pkg, decision.reason, decision.window),
                            zone.eachMinute("refused:${child.id}:${item.pkg}:${decision.reason}"))
                        if (decision.reason in listOf(Reason.APP_BUDGET, Reason.CATEGORY_BUDGET, Reason.DEVICE_BUDGET)) {
                            message = ""
                            finished = item.pkg
                        } else if (!decision.allowed) message = explain(decision)
                        else if (intent == null) message = "Ask a parent to review this app"
                        else try {
                            message = ""
                            startActivity(intent)
                        } catch (_: android.content.ActivityNotFoundException) { message = "App unavailable" }
                    }, color = Color.White, shape = RoundedCornerShape(22.dp)) {
                        Column(Modifier.padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Image(remember(item) { item.icon.toBitmap(144, 144).asImageBitmap() }, null,
                                Modifier.size(62.dp), alpha = if (closed == null) 1f else .35f)
                            Spacer(Modifier.height(8.dp))
                            Text(item.label, color = ink, fontFamily = family, textAlign = TextAlign.Center, maxLines = 2)
                            val note = if (closed != null) explain(closed) else limit?.let { duration(it) + " left" }
                            if (note != null) Text(note, color = ink, fontSize = 12.sp, textAlign = TextAlign.Center)
                        }
                    }
                }
            }
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                profiles.forEachIndexed { index, profile ->
                    if (profile.id != child.id) FilledTonalButton({ destination = profile }) {
                        Text(if (prefs.hideNames) "Child ${index + 1}" else profile.name)
                    }
                }
            }
        }
    }
}
