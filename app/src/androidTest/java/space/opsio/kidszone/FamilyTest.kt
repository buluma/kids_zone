package space.opsio.kidszone

import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.SystemClock
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.work.WorkManager
import java.io.File
import java.io.IOException
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FamilyTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val zone = instrumentation.targetContext.applicationContext as Zone
    private val address = "https://sync.example.com"
    private val child = Profile(name = "Ada", pin = "child-pin-hash", photos = listOf("photo-name"))
    private val sent = mutableListOf<Triple<String, String?, JsonObject>>()
    private var answer: (String) -> Answer = { Answer(200, """{"stored":0}""") }

    @Before fun prepare() = runBlocking {
        check(zone.profiles().isEmpty() && zone.settings.first() == Settings() && !zone.family.first().paired) { "Run on an empty test installation" }
        zone.send = { url, token, body ->
            sent += Triple(url, token, Json.parseToJsonElement(body).jsonObject)
            if (url.endsWith("/v1/pair")) Answer(200, """{"device":1,"token":"device-token"}""") else answer(url)
        }
        zone.save(listOf(child))
    }

    @After fun clean() = runBlocking {
        zone.unpair()
        zone.send = ::post
        zone.change { Settings() }
        zone.profiles().forEach { zone.remove(it.id) }
    }

    /**
     * Pairs, then stops the background sending that pairing starts and undoes what it already sent. Android runs it at
     * once on Wi-Fi that is not metered, and a test has to count only its own batches.
     */
    private suspend fun pairAlone(code: String = "ABCDE-FGHJK") {
        assertEquals(Paired.YES, zone.pair(address, code))
        withContext(Dispatchers.IO) {
            val work = WorkManager.getInstance(zone)
            assertEquals(1, work.getWorkInfosForUniqueWork("family").get().size)
            work.cancelUniqueWork("family").result.get()
        }
        zone.syncing.withLock {
            sent.clear()
            zone.history.unsendAll()
        }
    }

    private fun event(id: String) = event(child.id, LockRestored, id, zone.reading(), zone.reading().date)
    private fun batches() = sent.filter { it.first.endsWith("/v1/sync") }
    private fun JsonObject.ids() = getValue("events").jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.content }

    @Test fun nothingIsSentUntilAParentPairs() = runBlocking {
        zone.history.add(listOf(event("one")))
        zone.sync()
        assertEquals(emptyList<Any>(), sent)
    }

    @Test fun eachEventIsSentUntilTheServerHasIt() = runBlocking {
        zone.history.add(listOf(event("one")))
        pairAlone()
        answer = { throw IOException("offline") }
        zone.sync()
        assertEquals(Trouble.OFFLINE, zone.family.first().trouble)
        answer = { Answer(500, "") }
        zone.sync()
        assertEquals(Trouble.SERVER, zone.family.first().trouble)
        answer = { Answer(200, """{"stored":1}""") }
        zone.sync()
        zone.history.add(listOf(event("two")))
        zone.sync()
        val ids = batches().map { it.third.ids() }
        assertEquals(4, ids.size)
        assertTrue(ids.take(3).all { "one" in it })
        assertTrue("one" !in ids[3] && "two" in ids[3])
        val numbers = batches().map { it.third.getValue("batch").jsonPrimitive.long }
        assertEquals(numbers.sorted().distinct(), numbers)
        assertTrue(batches().all { it.first == "$address/v1/sync" && it.second == "device-token" })
        assertNull(zone.family.first().trouble)
        assertNotNull(zone.family.first().syncedAt)
    }

    @Test fun aLongAbsenceIsSentInSeveralBatches() = runBlocking {
        pairAlone()
        zone.history.add((1..1100).map { event("event $it") })
        zone.sync()
        val ids = batches().flatMap { it.third.ids() }
        assertEquals(3, batches().size)
        assertTrue(ids.containsAll((1..1100).map { "event $it" }))
        assertEquals(ids.distinct(), ids)
    }

    @Test fun secretsStayOnTheDevice() = runBlocking {
        zone.change { it.copy(pin = "parent-pin-hash", recovery = "recovery-hash") }
        pairAlone()
        zone.sync()
        val body = batches().single().third.toString()
        assertTrue(child.id in body)
        for (secret in listOf("child-pin-hash", "photo-name", "parent-pin-hash", "recovery-hash", "device-token", "ABCDE")) assertFalse(secret, secret in body)
        assertFalse("device-token" in zone.family.first().toString())
        val saved = File(zone.filesDir, "datastore").listFiles()!!.joinToString { it.readBytes().toString(Charsets.ISO_8859_1) }
        assertFalse("device-token" in saved)
        val file = File(zone.cacheDir, "family.kz")
        val pass = Secrets.recovery()
        try {
            zone.save(listOf(child.copy(photos = emptyList())))
            zone.export(Uri.fromFile(file), pass)
            val exported = Secrets.decrypt(pass, file.readBytes()).decodeToString()
            assertFalse("device-token" in exported || address in exported)
        } finally {
            file.delete()
        }
    }

    @Test fun aRevokedDeviceStopsAndASecondPairingSendsEverythingAgain() = runBlocking {
        pairAlone()
        zone.history.add(listOf(event("one")))
        zone.sync()
        answer = { Answer(401, "") }
        zone.sync()
        assertFalse(zone.family.first().paired)
        assertEquals(Trouble.REVOKED, zone.family.first().trouble)
        val count = batches().size
        zone.sync()
        assertEquals(count, batches().size)
        answer = { Answer(200, """{"stored":1}""") }
        pairAlone()
        zone.sync()
        assertTrue("one" in batches().last().third.ids())
    }

    @Test fun aWrongCodeOrAnotherWebsiteDoesNotPair() = runBlocking {
        for ((reply, expected) in listOf(Answer(401, "") to Paired.WRONG_CODE, Answer(200, "<html>") to Paired.NOT_A_SERVER,
            Answer(404, "") to Paired.NOT_A_SERVER)) {
            zone.send = { _, _, _ -> reply }
            assertEquals(expected, zone.pair(address, "ABCDE-FGHJK"))
        }
        zone.send = { _, _, _ -> throw IOException("offline") }
        assertEquals(Paired.UNREACHABLE, zone.pair(address, "ABCDE-FGHJK"))
        assertFalse(zone.family.first().paired)
    }

    @Test fun eventsWaitForTheServerForNinetyDays() = runBlocking {
        val database = Room.inMemoryDatabaseBuilder(zone, History::class.java).build()
        val history = database.events()
        try {
            val days = (1..100).map { LocalDate.of(2026, 1, 1).plusDays(it.toLong()).toString() }
            history.add(days.map { event("ada", LockRestored, it, zone.reading(), it) })
            history.sent(history.unsent(100).filter { it.id == days[60] }.map { it.seq })
            history.prune(paired = true)
            // The sent day is gone already, so 99 days are left and the oldest 9 go.
            assertEquals(9, history.pruneUnsent())
            assertEquals((days - days[60]).takeLast(90), history.unsent(500).map { it.id })
            assertEquals(31, history.days("ada").size)
            history.prune(paired = false)
            assertEquals(days.takeLast(31), history.unsent(500).map { it.id })
        } finally {
            database.close()
        }
    }

    @Test fun historyFromTheVersionBeforeSyncIsKept() = runBlocking {
        val name = "migration-test"
        zone.deleteDatabase(name)
        SQLiteDatabase.openOrCreateDatabase(zone.getDatabasePath(name), null).use {
            it.execSQL("CREATE TABLE `Event` (`id` TEXT NOT NULL, `type` TEXT NOT NULL, `child` TEXT, `day` TEXT NOT NULL, `at` TEXT NOT NULL, " +
                "`data` TEXT NOT NULL, `seq` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL)")
            it.execSQL("CREATE UNIQUE INDEX `index_Event_id` ON `Event` (`id`)")
            it.execSQL("CREATE INDEX `index_Event_day` ON `Event` (`day`)")
            it.execSQL("INSERT INTO Event VALUES ('old', 'lock.restored', 'ada', '2026-12-28', '{}', '{}', 7)")
            it.version = 1
        }
        val database = openHistory(zone, name)
        try {
            assertEquals(listOf("old" to 7L), database.events().unsent(10).map { it.id to it.seq })
        } finally {
            database.close()
            zone.deleteDatabase(name)
        }
    }

    @Test fun parentPairsAndUnpairsInParentControls() = runBlocking {
        val device = UiDevice.getInstance(instrumentation)
        val screen = ScreenDriver(device)
        fun pin(value: String) = screen.enter("Confirm parent PIN", value)
        zone.save(listOf(child.copy(photos = emptyList())))
        zone.change { it.copy(pin = Secrets.hash("135790")) }
        zone.startActivity(Intent(zone, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        screen.await("Welcome back")
        device.findObject(By.clazz("android.widget.EditText")).text = "135790"
        screen.press("Unlock")
        screen.await("Parent controls")
        screen.press("Settings")
        screen.press("Family server")
        screen.enter("Server address", "sync.example.com")
        screen.enter("Pairing code", "ABCDE-FGHJK")
        pin("111111")
        screen.press("Pair")
        screen.await("Incorrect code. Try again.")
        assertEquals(emptyList<Any>(), sent)
        pin("135790")
        screen.press("Pair")
        screen.await("Paired with sync.example.com")
        assertTrue(zone.family.first().paired)
        pin("135790")
        screen.press("Unpair")
        screen.find("Server address")
        assertFalse(zone.family.first().paired)
    }

    /**
     * Optional test against a real server from `server/`. Start it on the computer, make a code and pass
     * `-e familyServer 10.0.2.2:8790 -e familyCode CODE`. The app only speaks HTTPS, so the test carries the messages itself.
     */
    @Test fun aRealServerAcceptsWhatTheAppSends() = runBlocking {
        val arguments = InstrumentationRegistry.getArguments()
        val server = arguments.getString("familyServer")
        assumeTrue("No server given", server != null)
        val (host, port) = server!!.split(":")
        val answers = mutableListOf<Answer>()
        zone.send = { url, token, body ->
            java.net.Socket(host, port.toInt()).use { socket ->
                val bytes = body.toByteArray()
                socket.getOutputStream().apply {
                    write(("POST ${Uri.parse(url).path} HTTP/1.1\r\nHost: $host\r\nConnection: close\r\nContent-Length: ${bytes.size}\r\n" +
                        (if (token != null) "Authorization: Bearer $token\r\n" else "") + "\r\n").toByteArray())
                    write(bytes)
                    flush()
                }
                val reply = socket.getInputStream().readBytes().decodeToString()
                Answer(reply.split(" ")[1].toInt(), reply.substringAfter("\r\n\r\n"))
            }.also(answers::add)
        }
        val session = Session(child.id, zone.boot(), SystemClock.elapsedRealtime() + 60_000)
        zone.beginUsage(session)
        zone.changeUsage { it.give(child.id, Amounts(device = 60_000)) }
        zone.history.add((1..700).map { event("real $it") })
        pairAlone(arguments.getString("familyCode")!!)
        answers.clear()
        zone.sync()
        assertEquals(answers.toString(), listOf(200, 200), answers.map { it.status })
        assertNull(zone.family.first().trouble)
        assertEquals(0, zone.history.waiting())
    }
}
