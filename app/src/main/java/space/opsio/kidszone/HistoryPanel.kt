package space.opsio.kidszone

import android.text.format.DateFormat
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.util.Date

private const val SHOWN = 300

/** What happened to one child and to the device, one day at a time. */
@Composable
fun HistoryPanel(host: MainActivity, child: Profile, done: () -> Unit) = with(host) {
    var days by remember { mutableStateOf<List<String>?>(null) }
    var day by remember { mutableStateOf("") }
    var events by remember { mutableStateOf<List<Event>>(emptyList()) }
    val time = remember { DateFormat.getTimeFormat(host) }
    LaunchedEffect(Unit) {
        optional(zone::report) {
            days = zone.history.days(child.id)
            day = days!!.firstOrNull().orEmpty()
        }
    }
    LaunchedEffect(day) { optional(zone::report) { events = zone.history.on(day, child.id, SHOWN) } }
    Panel("History for ${child.name}") {
        Text("This device keeps 31 days of use.")
        days?.let { if (it.isEmpty()) Text("Nothing has happened yet.") else Choices(it, day) { chosen -> day = chosen } }
        val rows = remember(events) {
            events.mapNotNull { event -> event.what()?.let { event.reading().wall to it } }.sortedByDescending { it.first }
        }
        rows.forEach { (wall, what) ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(time.format(Date(wall)), Modifier.widthIn(min = 64.dp), color = MaterialTheme.colorScheme.primary)
                Text(what.describe(zone.owner::label) { id -> profiles.find { it.id == id }?.name ?: "a removed child" })
            }
        }
        if (events.size == SHOWN) Text("Only the last $SHOWN events of this day are shown.")
        TextButton({ done() }) { Text("Back") }
    }
}
