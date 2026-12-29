package space.opsio.kidszone

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.text.format.DateFormat
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.util.Locale
import java.util.UUID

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
    Timetable(rules)
    val packages = approved.map { it.pkg }.toSet()
    val conflict = remember(rules, packages) { rules.firstConflict(packages, java.time.ZonedDateTime.now()) }
    conflict?.let {
        val time = it.format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT))
        Text("Overlapping times leave no apps available at $time.", color = MaterialTheme.colorScheme.error)
    }
    RulePreview(host, draft, approved)
    rules.windows.forEachIndexed { index, window ->
        Card(shape = RoundedCornerShape(22.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Field("Name", window.name) { replace(index, window.copy(name = it.take(24))) }
                DayChips(window.days) { replace(index, window.copy(days = it)) }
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
                TextButton({ set(rules.withoutWindow(window.id)) }) {
                    Text("Remove ${window.name}")
                }
            }
        }
    }
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        presets.forEach { preset ->
            TextButton({ set(rules.copy(windows = rules.windows + preset.copy(id = UUID.randomUUID().toString()))) }) { Text("Add ${preset.name.lowercase()}") }
        }
    }
    LimitEditor(host, draft, approved, set)
    SpecialDates(host, rules, set)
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
fun DayChips(days: Set<DayOfWeek>, set: (Set<DayOfWeek>) -> Unit) {
    val weekend = setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY)
    FlowRow {
        TextButton({ set(everyDay - weekend) }) { Text("Weekdays") }
        TextButton({ set(weekend) }) { Text("Weekends") }
        TextButton({ set(everyDay) }) { Text("Every day") }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        DayOfWeek.entries.forEach { day ->
            val on = day in days
            FilterChip(on, { set(if (on) days - day else days + day) }, { Text(day.short()) })
        }
    }
}

@Composable
private fun LimitEditor(host: MainActivity, draft: Profile, approved: List<Installed>, set: (Rules) -> Unit) = with(host) {
    val rules = draft.rules
    var day by remember { mutableStateOf(LocalDate.now().dayOfWeek) }
    val limits = rules.budgets[day] ?: Amounts()
    val name = day.getDisplayName(TextStyle.FULL, Locale.getDefault())
    fun change(limits: Amounts) = set(rules.withLimits(day, limits))
    fun Map<String, Long>.with(key: String, time: Long?) = if (time == null) this - key else this + (key to time)
    Text("Daily limits", style = MaterialTheme.typography.titleLarge)
    Text("Minutes allowed each day. Leave a box empty for no limit, or enter 0 to keep it closed. The shortest limit applies.")
    if (rules.budgets.isNotEmpty() && !zone.usageAccess())
        Text("Usage access is off, so apps with a daily limit stay closed. Turn it on under Device checks.")
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        DayOfWeek.entries.forEach {
            FilterChip(it == day, { day = it }, { Text(it.getDisplayName(TextStyle.SHORT, Locale.getDefault())) })
        }
    }
    val free = day in rules.unrestricted
    Toggle("No limits on $name", free) {
        set(rules.copy(unrestricted = if (free) rules.unrestricted - day else rules.unrestricted + day))
    }
    if (!free) {
        MinutesField("All screen time", limits.device) { change(limits.copy(device = it)) }
        // A renamed category keeps its old limit here so it is not forgotten.
        val current = draft.categories(approved.map { it.pkg })
        (current + limits.categories.keys).distinct().sorted().forEach { category ->
            MinutesField(if (category in current) "$category apps" else "$category (no apps)", limits.categories[category]) {
                change(limits.copy(categories = limits.categories.with(category, it)))
            }
        }
        var showApps by remember { mutableStateOf(false) }
        if (approved.isNotEmpty()) TextButton({ showApps = !showApps }) {
            Text(if (showApps) "Hide app limits" else "Individual app limits (${limits.apps.size})")
        }
        if (showApps) approved.forEach { app ->
            MinutesField(app.label, limits.apps[app.pkg]) { change(limits.copy(apps = limits.apps.with(app.pkg, it))) }
        }
    }
    TextButton({ set(rules.copyLimits(day)) }) { Text("Use $name's limits every day") }
}

fun DayOfWeek.short() = getDisplayName(TextStyle.SHORT, Locale.getDefault())

@Composable
private fun SpecialDates(host: MainActivity, rules: Rules, set: (Rules) -> Unit) {
    Text("Special dates", style = MaterialTheme.typography.titleLarge)
    Text("Change the usual week for a holiday or a single day. If dates overlap, the one that starts later is used.")
    fun replace(index: Int, date: SpecialDate) =
        set(rules.copy(dates = rules.dates.mapIndexed { i, old -> if (i == index) date else old }))
    rules.dates.forEachIndexed { index, date ->
        Card(shape = RoundedCornerShape(22.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Field("Date name", date.name) { replace(index, date.copy(name = it.take(24))) }
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    DateButton(host, "First day", date.first) { replace(index, date.copy(first = it, last = maxOf(it, date.last))) }
                    DateButton(host, "Last day", date.last) { replace(index, date.copy(last = it, first = minOf(it, date.first))) }
                }
                if (date.last < LocalDate.now()) Text("This date has passed.")
                rules.windows.forEach { window ->
                    val on = window.id !in date.skipped
                    Toggle("Keep ${window.name} (${window.start})", on) {
                        replace(index, date.copy(skipped = if (on) date.skipped + window.id else date.skipped - window.id))
                    }
                }
                Text("Daily limits")
                val likes = DayOfWeek.entries.associateBy { "Like ${it.short()}" }
                val current = if (date.unrestricted) "None" else date.limitsLike?.let { "Like ${it.short()}" } ?: "Usual"
                Choices(listOf("Usual", "None") + likes.keys, current) {
                    replace(index, date.copy(unrestricted = it == "None", limitsLike = likes[it]))
                }
                if (date.skipped.isEmpty() && !date.unrestricted && date.limitsLike == null) Text("Nothing changes on this date yet.")
                TextButton({ set(rules.copy(dates = rules.dates.filterIndexed { i, _ -> i != index })) }) { Text("Remove ${date.name}") }
            }
        }
    }
    TextButton({
        val today = LocalDate.now()
        set(rules.copy(dates = rules.dates + SpecialDate("Holiday", today, today)))
    }) { Text("Add special date") }
}

@Composable
private fun DateButton(host: MainActivity, label: String, date: LocalDate, set: (LocalDate) -> Unit) = TextButton({
    DatePickerDialog(host, { _, year, month, day -> set(LocalDate.of(year, month + 1, day)) },
        date.year, date.monthValue - 1, date.dayOfMonth).show()
}) { Text("$label • ${date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))}") }

@Composable
private fun MinutesField(label: String, time: Long?, set: (Long?) -> Unit) =
    Field("$label • minutes", time?.let { (it / 60_000).toString() }.orEmpty(), digits = true) { text ->
        set(text.take(4).toLongOrNull()?.coerceAtMost(24 * 60)?.times(60_000))
    }

@Composable
fun TimeButton(host: MainActivity, label: String, time: LocalTime, set: (LocalTime) -> Unit) {
    val is24Hour = DateFormat.is24HourFormat(host)
    val text = time.format(DateTimeFormatter.ofPattern(if (is24Hour) "HH:mm" else "h:mm a"))
    TextButton({
        TimePickerDialog(host, { _, hour, minute -> set(LocalTime.of(hour, minute)) }, time.hour, time.minute, is24Hour).show()
    }) { Text("$label $text") }
}

@Composable
fun Timetable(rules: Rules) {
    if (rules.windows.isEmpty()) {
        Text("No weekly restrictions")
        return
    }
    Text("Usual week", style = MaterialTheme.typography.titleMedium)
    val colors = MaterialTheme.colorScheme
    val palette = listOf(colors.primaryContainer, colors.tertiaryContainer, colors.secondaryContainer)
    DayOfWeek.entries.forEach { day ->
        val periods = rules.windows.filter { day in it.days }.sortedBy { it.start }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(day.short(), Modifier.widthIn(min = 48.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (periods.isEmpty()) Text("No starts")
                periods.forEach { window ->
                    val next = if (window.end <= window.start) " +1 day" else ""
                    Surface(color = palette[rules.windows.indexOf(window) % palette.size], shape = MaterialTheme.shapes.small) {
                        Text("${window.name}  ${window.start}–${window.end}$next", Modifier.padding(5.dp),
                            style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}

@Composable
private fun RulePreview(host: MainActivity, draft: Profile, approved: List<Installed>) {
    var expanded by remember { mutableStateOf(false) }
    var date by remember { mutableStateOf(LocalDate.now()) }
    var time by remember { mutableStateOf(LocalTime.now().withSecond(0).withNano(0)) }
    OutlinedButton({ expanded = !expanded }) { Text(if (expanded) "Hide preview" else "Preview as child") }
    if (!expanded) return
    Text("Assumes a fresh daily allowance, usage access and no extra time. No session will start.")
    FlowRow {
        DateButton(host, "Date", date) { date = it }
        TimeButton(host, "Time", time) { time = it }
    }
    val now = date.atTime(time).atZone(java.time.ZoneId.systemDefault())
    val rules = draft.rules
    rules.specialDate(date)?.let { Text("Special date • ${it.name}") }
    val active = rules.activeWindows(now)
    if (active.isNotEmpty()) Text("In effect • " + active.joinToString { it.name })
    val decisions = approved.associateWith { rules.decide(draft, Target.App(it.pkg, it.stamp), now, null, Amounts()) }
    val count = decisions.values.count { it.allowed }
    Text("$count of ${approved.size} apps available")
    if (approved.isNotEmpty() && count == 0) {
        val overlap = active.size > 1 && approved.none { app -> active.all { app.pkg in it.apps } }
        Text(if (overlap) "Overlapping times leave no apps available." else "All approved apps are closed at this time.",
            color = MaterialTheme.colorScheme.error)
    }
    decisions.forEach { (app, decision) ->
        val status = if (decision.allowed) decision.left?.let { "Open • ${duration(it)} left" } ?: "Open"
            else decision.explain { it.toLocalTime().toString() }
        Text("${app.label} • $status")
    }
}
