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
}
