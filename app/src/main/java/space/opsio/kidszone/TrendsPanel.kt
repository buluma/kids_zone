package space.opsio.kidszone

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.time.format.DateTimeFormatter

private val RANGES = mapOf("7 days" to 7, "30 days" to 30)

/** How one child's app time changed over the days this device still keeps. [log] is already at the current day. */
@Composable
fun TrendsPanel(host: MainActivity, child: Profile, log: UsageLog, done: () -> Unit) {
    var range by remember { mutableStateOf(RANGES.keys.first()) }
    val trend = remember(log, range) { log.trend(child.id, RANGES.getValue(range)) }
    val total = trend.total
    Panel("Trends for ${child.name}") {
        Choices(RANGES.keys.toList(), range) { range = it }
        if (total.device == 0L && total.untracked == 0L) Text("No measured activity in the last $range.")
        else {
            trend.average?.let { Text("Daily average • ${if (it == 0L) "none" else duration(it)}", style = MaterialTheme.typography.titleLarge) }
            Text("Total • ${if (total.device == 0L) "none" else duration(total.device)}")
            DayBars(trend)
            Text("Apps", style = MaterialTheme.typography.titleLarge)
            AppTimes(total, host.apps)
            Text("The average leaves out today and days before the first record.", style = MaterialTheme.typography.bodySmall)
        }
        TextButton(done) { Text("Back") }
    }
}

/** One bar a day. Time that was not measured is stacked on top, so a gap never looks like less use. */
@Composable
private fun DayBars(trend: Trend) {
    val colors = MaterialTheme.colorScheme
    val gap = colors.outline.copy(alpha = .5f)
    val format = remember { DateTimeFormatter.ofPattern("EEE d MMM") }
    val most = trend.days.maxOf { (_, used) -> used.device + used.untracked }
    val week = trend.days.size == 7
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        trend.days.maxOf { it.second.device }.takeIf { it > 0 }?.let {
            Text("Longest day • ${duration(it)}", style = MaterialTheme.typography.bodySmall)
        }
        Row(Modifier.fillMaxWidth().height(140.dp), horizontalArrangement = Arrangement.spacedBy(if (week) 8.dp else 2.dp)) {
            trend.days.forEach { (date, used) ->
                val text = listOfNotNull(date.format(format), if (used.device == 0L) "No measured use" else duration(used.device),
                    if (used.untracked >= 60_000) "${duration(used.untracked)} not measured" else null).joinToString(" • ")
                Column(Modifier.weight(1f).fillMaxHeight().semantics { contentDescription = text }, verticalArrangement = Arrangement.Bottom) {
                    Box(Modifier.fillMaxWidth().height(140.dp * (used.untracked.toFloat() / most)).background(gap))
                    Box(Modifier.fillMaxWidth().height(140.dp * (used.device.toFloat() / most)).background(colors.primary))
                }
            }
        }
        HorizontalDivider()
        if (week) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            trend.days.forEach { (date, _) ->
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    Text(date.dayOfWeek.short(), style = MaterialTheme.typography.bodySmall, maxLines = 1)
                }
            }
        } else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(trend.days.first().first.format(format), style = MaterialTheme.typography.bodySmall)
            Text("Today", style = MaterialTheme.typography.bodySmall)
        }
        if (trend.total.untracked >= 60_000) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.size(12.dp).background(gap))
            Text("Not measured", style = MaterialTheme.typography.bodySmall)
        }
    }
}
