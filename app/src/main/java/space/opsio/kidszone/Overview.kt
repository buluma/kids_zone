package space.opsio.kidszone

import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import java.time.ZonedDateTime
import java.util.Date

fun Profile.accent() = listOf(pine, Color(0xff2258a5), Color(0xff853f73))[theme]
fun Profile.typeface() = listOf(FontFamily.SansSerif, FontFamily.Serif, FontFamily.Monospace)[font]

@Composable
fun Avatar(child: Profile) {
    val animals = remember { listOf("🐼", "🐯", "🐸", "🐨", "🦊", "🐳", "🐵", "🐧") }
    Box(Modifier.size(46.dp).background(child.accent(), CircleShape), contentAlignment = Alignment.Center) {
        Text(animals[Math.floorMod(child.id.hashCode(), animals.size)], fontSize = 25.sp)
    }
}

@Composable
fun AppIcon(item: Installed, modifier: Modifier, alpha: Float = 1f) {
    Image(remember(item) { item.icon.toBitmap(144, 144).asImageBitmap() }, null, modifier, alpha = alpha)
}

@Composable
fun AppearancePreview(host: MainActivity, child: Profile) {
    val approved = host.apps.filter { child.allows(it.pkg, it.stamp) }
    val size = if (child.largeIcons) 84.dp else 62.dp
    Text("Home preview", style = MaterialTheme.typography.titleMedium)
    Box(Modifier.fillMaxWidth().background(child.accent().copy(alpha = .08f))) {
        child.photos.firstOrNull()?.let { Wallpaper(host.zone, it, child.crop, Modifier.matchParentSize()) }
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Surface(color = child.accent(), contentColor = Color.White, shape = MaterialTheme.shapes.large) {
                Text("Hello, ${child.name.ifBlank { "friend" }}!", Modifier.fillMaxWidth().padding(12.dp),
                    fontFamily = child.typeface(), fontSize = 22.sp)
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                child.homeApps(approved, child.startGroup, if (child.camera) host.zone.owner.camera() else null).take(4).forEach {
                    Surface(color = Color.White, shape = MaterialTheme.shapes.large) {
                        Column(Modifier.padding(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            AppIcon(it, Modifier.size(size))
                            Text(it.label, color = ink, fontFamily = child.typeface())
                        }
                    }
                }
            }
        }
    }
}

fun Profile.homeApps(approved: List<Installed>, group: String, cameraPackage: String?): List<Installed> {
    val category = group.takeIf { it in categories(approved.map { app -> app.pkg }) }
    val visible = approved.filter { category == null || groups[it.pkg] == category }
    return (if (descending) visible.reversed() else visible).sortedByDescending { it.pkg == cameraPackage }
}

@Composable
fun Allowance(child: Profile, spent: Spent, used: Used) {
    val limit = child.rules.limits(spent.day).device
    if (limit == null) {
        Text("Today • " + if (used.device == 0L) "No measured use" else duration(used.device))
        return
    }
    if (spent.used == null) {
        Text("Usage access needed for daily limits")
        return
    }
    val total = limit + (spent.extra.device ?: 0)
    val left = (total - used.device).coerceAtLeast(0)
    Text(if (left == 0L) "Screen time used up today" else "${duration(left)} left today")
    LinearProgressIndicator(progress = { if (total == 0L) 1f else 1f - left.toFloat() / total },
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
}

@Composable
fun Availability(host: MainActivity, profile: Profile, spent: Spent, now: ZonedDateTime, compact: Boolean = false) {
    val approved = host.apps.filter { profile.allows(it.pkg, it.stamp) }
    val open = approved.filter { profile.decide(it.pkg, it.stamp, now, spent).allowed }
    if (!compact || open.size != approved.size) {
        Text("${open.size} available now • ${approved.size - open.size} restricted",
            color = if (open.isEmpty()) MaterialTheme.colorScheme.error else LocalContentColor.current)
    }
    val next = profile.rules.windows.filter { w -> open.any { it.pkg !in w.apps } }.mapNotNull { w ->
        spans(w.days, w.start, w.end, now).firstOrNull {
            it.from.isAfter(now) && (spent.held || w.id !in profile.rules.specialDate(it.day)?.skipped.orEmpty())
        }?.let { it.from to w.name }
    }.minByOrNull { it.first }
    if (next != null) {
        val time = DateFormat.getTimeFormat(host).format(Date.from(next.first.toInstant()))
        Text("Next • ${next.second} · ${next.first.dayOfWeek.short()} $time", style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
fun rememberEditorExit(changed: Boolean, busy: Boolean, done: () -> Unit): () -> Unit {
    var asking by remember { mutableStateOf(false) }
    val leave: () -> Unit = {
        if (!busy) {
            if (changed) asking = true else done()
        }
    }
    BackHandler(onBack = leave)
    if (asking) AlertDialog(onDismissRequest = { asking = false }, title = { Text("Discard changes?") },
        text = { Text("Your unsaved edits will be lost.") },
        dismissButton = { TextButton({ asking = false }) { Text("Keep editing") } },
        confirmButton = { TextButton(done) { Text("Discard", color = MaterialTheme.colorScheme.error) } })
    return leave
}
