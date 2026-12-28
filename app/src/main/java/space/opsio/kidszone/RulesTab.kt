package space.opsio.kidszone

import android.app.TimePickerDialog
import android.text.format.DateFormat
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import java.time.DayOfWeek
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

private val everyDay = DayOfWeek.entries.toSet()
private val presets = listOf(
    Window("Bedtime", everyDay, LocalTime.of(21, 0), LocalTime.of(7, 0)),
    Window("School", everyDay - DayOfWeek.SATURDAY - DayOfWeek.SUNDAY, LocalTime.of(8, 0), LocalTime.of(15, 0)),
    Window("Break", everyDay, LocalTime.of(12, 0), LocalTime.of(13, 0))
)

@Composable
fun RulesTab(host: MainActivity, draft: Profile, set: (Rules) -> Unit) = with(host) {
    val rules = draft.rules
    val approved = apps.filter { draft.allows(it.pkg, it.stamp) }
    fun replace(index: Int, window: Window) =
        set(rules.copy(windows = rules.windows.mapIndexed { i, old -> if (i == index) window else old }))
    Text(if (zone.owner.dedicated) "Apps close when one of these times starts, even if they are open."
        else "On a shared device these times close apps inside Kids Zone only. An app that is already open stays open.")
    rules.windows.forEachIndexed { index, window ->
        Card(shape = RoundedCornerShape(22.dp), colors = CardDefaults.cardColors(containerColor = Color.White)) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Field("Name", window.name) { replace(index, window.copy(name = it.take(24))) }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    DayOfWeek.entries.forEach { day ->
                        val on = day in window.days
                        FilterChip(on, { replace(index, window.copy(days = if (on) window.days - day else window.days + day)) },
                            { Text(day.getDisplayName(TextStyle.SHORT, Locale.getDefault())) })
                    }
                }
                Row {
                    TimeButton(host, "From", window.start) { replace(index, window.copy(start = it)) }
                    TimeButton(host, "To", window.end) { replace(index, window.copy(end = it)) }
                }
                if (window.end <= window.start) Text("Ends the next day")
                approved.forEach { app ->
                    val on = app.pkg in window.apps
                    Toggle("Allow ${app.label}", on) {
                        replace(index, window.copy(apps = if (on) window.apps - app.pkg else window.apps + app.pkg))
                    }
                }
                TextButton({ set(rules.copy(windows = rules.windows.filterIndexed { i, _ -> i != index })) }) {
                    Text("Remove ${window.name}")
                }
            }
        }
    }
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        presets.forEach { preset ->
            TextButton({ set(rules.copy(windows = rules.windows + preset)) }) { Text("Add ${preset.name.lowercase()}") }
        }
    }
    Text("Paused apps stay approved but closed until you turn this off.")
    if (approved.isEmpty()) Text("Approve apps first.")
    approved.forEach { app ->
        val on = app.pkg in rules.blocked
        Toggle("Pause ${app.label}", on) {
            set(rules.copy(blocked = if (on) rules.blocked - app.pkg else rules.blocked + app.pkg))
        }
    }
}

@Composable
private fun TimeButton(host: MainActivity, label: String, time: LocalTime, set: (LocalTime) -> Unit) {
    val is24Hour = DateFormat.is24HourFormat(host)
    val text = time.format(DateTimeFormatter.ofPattern(if (is24Hour) "HH:mm" else "h:mm a"))
    TextButton({
        TimePickerDialog(host, { _, hour, minute -> set(LocalTime.of(hour, minute)) }, time.hour, time.minute, is24Hour).show()
    }) { Text("$label $text") }
}
