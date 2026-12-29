package space.opsio.kidszone

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.text.font.FontWeight

private fun Limit.name(apps: List<Installed>) = when (reason) {
    Reason.DEVICE_BUDGET -> "All screen time"
    Reason.CATEGORY_BUDGET -> "$key apps"
    else -> apps.find { it.pkg == key }?.label ?: key
}

/** Extra time in words, or null without any. */
fun Amounts.describe(apps: List<Installed>) = describe { pkg -> apps.find { it.pkg == pkg }?.label ?: pkg }

fun Amounts.describe(label: (String) -> String): String? = (listOfNotNull(device?.let { "All screen time" to it }) +
    categories.map { "${it.key} apps" to it.value } +
    this.apps.map { (pkg, time) -> label(pkg) to time })
    .joinToString { (name, time) -> "$name ${duration(time)}" }.ifEmpty { null }

/**
 * Lets a parent add minutes for today with their PIN. During a session [pkg] is the app that ran out of time, and
 * [session] is refreshed so it opens straight away.
 */
@Composable
fun ExtraTime(host: MainActivity, child: Profile, spent: Spent, pkg: String?, session: Session?, done: () -> Unit) = with(host) {
    val limits = child.limitsToday(spent, pkg)
    var chosen by remember { mutableStateOf(limits.filter { it.left == 0L }.map { it.reason to it.key }.toSet()) }
    var minutes by remember { mutableIntStateOf(15) }
    var pin by remember { mutableStateOf("") }
    Panel("Extra time for ${child.name}") {
        Text(if (pkg == null) "Add minutes to today's limits. They last until midnight and do not change bedtime or paused apps."
            else "Ask a parent to add more time for today.")
        limits.forEach { limit ->
            val id = limit.reason to limit.key
            Toggle("${limit.name(apps)} • ${if (limit.left == 0L) "no time" else duration(limit.left)} left", id in chosen) { on ->
                chosen = if (on) chosen + id else chosen - id
            }
        }
        Choices(listOf("5", "10", "15", "30", "60"), minutes.toString()) { minutes = it.toInt() }
        spent.extra.describe(apps)?.let { Text("Given today • $it", fontWeight = FontWeight.Bold) }
        Field("Confirm parent PIN", pin, true, true) { pin = it }
        fun change(result: String, what: Happening, update: (UsageLog) -> UsageLog) = work {
            val allowed = authenticate(pin, state!!.pin, PARENT)
            pin = ""
            if (!allowed) return@work
            zone.changeUsage { update(it.at(zone.reading())) }
            zone.note(child.id, what)
            if (session != null) zone.measure(child, session)
            notifyParent(result, Notice.SUCCESS)
            done()
        }
        val ready = !busy && pin.isNotEmpty()
        Action("Add $minutes min", ready && chosen.isNotEmpty()) {
            val extra = limits.filter { it.reason to it.key in chosen }.extra(minutes * 60_000L)
            change("$minutes minutes added for today", ExtraGiven(extra, session != null)) { it.give(child.id, extra) }
        }
        if (pkg == null && spent.extra != Amounts()) TextButton({
            change("Extra time removed", ExtraRemoved) { it.takeBack(child.id) }
        }, enabled = ready) { Text("Remove today's extra time") }
        TextButton({ done() }) { Text("Cancel") }
    }
}
