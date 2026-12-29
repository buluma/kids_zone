package space.opsio.kidszone

import android.text.format.DateUtils
import androidx.compose.material3.*
import androidx.compose.runtime.*

/** Pairs this device with a family server, or shows how sending is going. */
@Composable
fun FamilyPanel(host: MainActivity, done: () -> Unit) = with(host) {
    val family by zone.family.collectAsState(null)
    var address by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var pin by remember { mutableStateOf("") }
    var waiting by remember { mutableIntStateOf(0) }
    val current = family ?: return@with
    LaunchedEffect(current) { optional(zone::report) { waiting = zone.history.waiting() } }
    Panel("Family server") {
        if (current.paired) {
            Text("Paired with ${current.address.removePrefix("https://")}")
            Text("Last sent • " + (current.syncedAt?.let { DateUtils.getRelativeTimeSpanString(it).toString() } ?: "not yet"))
            Text("Waiting • " + if (waiting == 1) "1 event" else "$waiting events")
            when (current.trouble) {
                Trouble.OFFLINE -> Text("The server could not be reached. This is normal away from home. Kids Zone keeps trying.")
                Trouble.SERVER -> Text("The server could not store the last batch. Check it if this stays.")
                else -> Unit
            }
            Action("Send now", !busy) { work { zone.sync() } }
            Text("Unpairing stops sending. What the server already has stays there until you delete it on the server.")
            Field("Confirm parent PIN", pin, true, true) { pin = it }
            Action("Unpair", !busy && pin.isNotEmpty()) {
                work {
                    if (authenticate(pin, state!!.pin, PARENT)) zone.unpair()
                    pin = ""
                }
            }
        } else {
            if (current.trouble == Trouble.REVOKED) Text("The server no longer accepts this device. Pair it again to continue.")
            Text("Optional. Kids Zone can send what it records to a server you run yourself, when this device is on Wi-Fi.")
            Text("It sends child names, approved apps, categories, rules and looks, the names of installed apps, daily app time, extra time, this device's model and settings, and the history, including the days already recorded.")
            Text("It never sends PINs, recovery codes, wallpapers, call details or anything inside an app. The server cannot change rules or unlock this device.")
            Field("Server address", address) { address = it }
            Field("Pairing code", code) { code = it }
            Field("Confirm parent PIN", pin, true, true) { pin = it }
            Action("Pair", !busy && address.isNotBlank() && code.isNotBlank() && pin.isNotEmpty()) {
                work {
                    val server = serverAddress(address)
                    if (server == null) {
                        message = "Enter the server's address, such as sync.example.com. It has to use HTTPS."
                        return@work
                    }
                    val allowed = authenticate(pin, state!!.pin, PARENT)
                    pin = ""
                    if (!allowed) return@work
                    val result = zone.pair(server, code)
                    notifyParent(when (result) {
                        Paired.YES -> "Paired. Sending has started."
                        Paired.WRONG_CODE -> "This code is wrong or no longer valid. Make a new one on the server."
                        Paired.NOT_A_SERVER -> "There is no family server at this address."
                        Paired.UNREACHABLE -> "The server could not be reached securely. Check the address and the Wi-Fi."
                    }, if (result == Paired.YES) Notice.SUCCESS else Notice.ERROR)
                    code = ""
                    zone.sync()
                }
            }
        }
        TextButton({ done() }) { Text("Back") }
    }
}
