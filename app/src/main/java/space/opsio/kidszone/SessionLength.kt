package space.opsio.kidszone

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.*
import java.time.Duration
import java.time.LocalTime
import java.time.ZonedDateTime
import java.util.Date
import kotlinx.coroutines.delay

/** Stops a typing mistake from leaving a device in a session for days. */
const val LONGEST_MINUTES = 12 * 60L

/** Milliseconds for typed minutes, or null when they are not between 1 minute and 12 hours. */
fun sessionMinutes(text: String): Long? = text.toLongOrNull()?.takeIf { it in 1..LONGEST_MINUTES }?.times(60_000)

/** Milliseconds until the clock next shows [end], or null when that is more than 12 hours away. */
fun sessionUntil(end: LocalTime, now: ZonedDateTime): Long? {
    val today = now.toLocalDate().atTime(end).atZone(now.zone)
    val next = if (today.isAfter(now)) today else now.toLocalDate().plusDays(1).atTime(end).atZone(now.zone)
    // Rounded up, because losing part of a millisecond would show the end as a minute early.
    return Duration.between(now, next).plusNanos(999_999).toMillis().takeIf { it <= LONGEST_MINUTES * 60_000 }
}

/** Counts a started minute as a whole one, like the session timer. */
fun sessionDuration(length: Long) = duration((length + 59_999) / 60_000 * 60_000)

fun countdown(seconds: Long): String =
    if (seconds < 3600) "%d:%02d".format(seconds / 60, seconds % 60)
    else "%d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60)

/** What a parent chose. [length] is worked out again at the start, so an end time stays exact while the PIN is checked. */
data class SessionChoice(val minutes: String = "30", val until: LocalTime? = null) {
    fun length(now: ZonedDateTime) = if (until == null) sessionMinutes(minutes) else sessionUntil(until, now)
}

internal val sessionDurations = mapOf(
    "30 min" to SessionChoice(),
    "1 hr" to SessionChoice("60"),
    "2 hr" to SessionChoice("120"),
    "3 hr" to SessionChoice("180")
)

@Composable
fun DurationPicker(selected: SessionChoice, select: (SessionChoice) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        sessionDurations.forEach { (label, choice) ->
            FilterChip(selected == choice, { select(choice) }, { Text(label) })
        }
    }
}

@Composable
fun SessionLength(host: MainActivity, choice: SessionChoice, set: (SessionChoice) -> Unit) {
    val now by produceState(ZonedDateTime.now()) {
        while (true) {
            delay(1000)
            value = ZonedDateTime.now()
        }
    }
    val clock = remember { DateFormat.getTimeFormat(host) }
    fun show(time: ZonedDateTime) = clock.format(Date.from(time.toInstant()))
    Choices(listOf("For a number of minutes", "Until a time"), if (choice.until == null) "For a number of minutes" else "Until a time") {
        val nextHour = LocalTime.of(now.hour, 0).plusHours(1)
        set(choice.copy(until = if (it == "Until a time") choice.until ?: nextHour else null))
    }
    if (choice.until == null) {
        DurationPicker(choice, set)
        Field("Minutes • 1 to $LONGEST_MINUTES", choice.minutes, digits = true) { set(choice.copy(minutes = it.take(4))) }
    } else {
        Text("The clock says ${show(now)}. Check that it is right.")
        TimeButton(host, "Until", choice.until) { set(choice.copy(until = it)) }
    }
    val length = choice.length(now)
    Text(when {
        length != null -> "${sessionDuration(length)} • Ends at ${show(now.plusNanos(length * 1_000_000))}"
        choice.until == null -> "Enter 1 to $LONGEST_MINUTES minutes."
        else -> "That is more than 12 hours away. Choose an earlier time."
    })
}
