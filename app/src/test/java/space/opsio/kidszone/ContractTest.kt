package space.opsio.kidszone

import java.io.File
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.descriptors.elementNames
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

/** The server's tests read the same examples, so neither side can change the format alone. */
class ContractTest {
    private val example = Json.parseToJsonElement(File("../contract/sync-request.json").readText()).jsonObject
    private fun list(name: String) = example.getValue(name).jsonArray.map { it.jsonObject }

    @OptIn(ExperimentalSerializationApi::class)
    @Test fun everyEventInTheExampleIsOneTheAppRecords() {
        val events = list("events")
        events.forEach { event ->
            val data = event.getValue("data")
            val what = Json.decodeFromJsonElement<Happening>(data)
            assertEquals(data, Json.encodeToJsonElement(Happening.serializer(), what))
            val at = event.getValue("at")
            assertEquals(at, Json.encodeToJsonElement(Json.decodeFromJsonElement<Reading>(at)))
        }
        val types = events.map { it.getValue("data").jsonObject.getValue("type").jsonPrimitive.content }
        val known = Happening.serializer().descriptor.getElementDescriptor(1).elementNames.toSet()
        assertEquals(known, types.toSet())
    }

    @Test fun profilesAndTotalsHaveTheAppsFormat() {
        list("profiles").forEach { assertEquals(it, Json.encodeToJsonElement(Json.decodeFromJsonElement<Profile>(it))) }
        list("days").forEach { day ->
            val used = JsonObject(day - setOf("profile", "date", "extra"))
            assertEquals(used, Json.encodeToJsonElement(Json.decodeFromJsonElement<Used>(used)))
            day["extra"]?.let { assertEquals(it, Json.encodeToJsonElement(Json.decodeFromJsonElement<Amounts>(it))) }
        }
    }

    /** Takes the example apart into what the app keeps and expects the app to send exactly the example again. */
    @Test fun theAppSendsExactlyTheExample() {
        val children = list("days").groupBy({ it.text("profile") }) { it }
        fun <T> days(read: (JsonObject) -> T?) = children.mapValues { (_, days) ->
            days.mapNotNull { day -> read(day)?.let { day.text("date") to it } }.toMap()
        }
        val log = UsageLog(
            children = days { Json.decodeFromJsonElement<Used>(JsonObject(it - setOf("profile", "date", "extra"))) },
            extras = days { day -> day["extra"]?.let { Json.decodeFromJsonElement<Amounts>(it) } })
        val events = list("events").map {
            Event(it.text("id"), it.getValue("data").jsonObject.text("type"), it["profile"]?.jsonPrimitive?.content, it.text("day"),
                it.getValue("at").toString(), it.getValue("data").toString())
        }
        val profiles = list("profiles").map { Json.decodeFromJsonElement<Profile>(it) }
        val sent = syncBody(1, Json.decodeFromJsonElement(example.getValue("sentAt")), Json.decodeFromJsonElement(example.getValue("device")),
            profiles.map { it.copy(pin = "secret", photos = listOf("photo")) },
            list("apps").map { Json.decodeFromJsonElement<AppName>(it) }, log, events)
        assertEquals(example, Json.parseToJsonElement(sent))
    }

    @Test fun pairingHasTheAgreedFormat() {
        fun read(name: String) = File("../contract/$name").readText()
        assertEquals(Json.parseToJsonElement(read("pair-request.json")), Json.parseToJsonElement(pairBody("ABCDE-FGHJK")))
        assertEquals("example-token-shown-once", readToken(read("pair-response.json")))
        assertNull(readToken("<html>Welcome to the hotel Wi-Fi</html>"))
        assertNull(readToken("""{"token":""}"""))
    }

    private fun JsonObject.text(name: String) = getValue(name).jsonPrimitive.content
}
