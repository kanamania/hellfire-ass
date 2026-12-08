package com.hellfire.ass

import android.app.Application
import androidx.room.Room
import com.hellfire.ass.data.EventDatabase
import com.hellfire.ass.data.EventRepository
import com.hellfire.ass.events.NotificationSnapshot
import com.hellfire.ass.memory.*
import com.hellfire.ass.processing.EventProcessor
import com.hellfire.ass.security.BackupTables
import com.hellfire.ass.security.PayloadCipher
import com.hellfire.ass.sync.WebProjectionPolicy
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.KeyGenerator

/** Reference finder: every number below is synthetic. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ReferenceFinderTest {
    private val context = RuntimeEnvironment.getApplication()
    private lateinit var db: EventDatabase
    private lateinit var cipher: PayloadCipher
    private lateinit var book: ReferenceBook
    private val own = "com.hellfire.ass"

    @Before fun setup() {
        db = Room.inMemoryDatabaseBuilder(context, EventDatabase::class.java).build()
        cipher = PayloadCipher(KeyGenerator.getInstance("AES").apply { init(256) }.generateKey())
        book = ReferenceBook(db) { cipher }
    }
    @After fun close() { db.close() }

    private fun one(text: String) = ReferenceExtractor.extract(text).also { assertEquals(text, 1, it.size) }.single()
    private fun none(text: String) = assertTrue(text, ReferenceExtractor.extract(text).isEmpty())
    private fun check(label: RefLabel, value: String, text: String) { val f = one(text); assertEquals(text, label, f.label); assertEquals(text, value, f.value) }

    @Test fun `utility labels in English and Swahili`() {
        check(RefLabel.LUKU_METER, "01234567890", "Your LUKU meter number is 01234567890")
        check(RefLabel.LUKU_METER, "01234567890", "Namba ya mita ya LUKU: 01234567890")
        check(RefLabel.DAWASA_ACCOUNT, "123456789", "DAWASA account number 123456789")
        check(RefLabel.DAWASA_ACCOUNT, "123456789", "Namba ya akaunti ya DAWASA ni 123456789")
        check(RefLabel.TV_ACCOUNT, "4012345678", "DSTV smartcard number 4012345678")
        check(RefLabel.GEPG_CONTROL, "991234567890", "GePG control number 991234567890")
        check(RefLabel.GEPG_CONTROL, "991234567890", "Namba ya control 991234567890 inaisha leo")
    }

    @Test fun `identity labels in English and Swahili`() {
        check(RefLabel.NIDA, "19900101123456789012", "NIDA number 19900101123456789012")
        check(RefLabel.NIDA, "19900101123456789012", "Kitambulisho changu ni 19900101-12345-67890-12")
        check(RefLabel.TIN, "123456789", "My TIN is 123-456-789")
        check(RefLabel.TIN, "123456789", "TIN yangu 123456789")
        check(RefLabel.PASSPORT, "TAE123456", "Passport no: tae123456")
        check(RefLabel.PASSPORT, "AB1234567", "Namba ya pasipoti AB1234567")
        check(RefLabel.DRIVING_LICENCE, "4012345678", "Driving licence number 4012345678")
        check(RefLabel.DRIVING_LICENCE, "4012345678", "Leseni ya udereva namba 4012345678")
        check(RefLabel.VEHICLE_PLATE, "T123ABC", "Plate number T123 ABC")
        check(RefLabel.VEHICLE_PLATE, "T123ABC", "Namba ya gari ni T123ABC")
        check(RefLabel.NSSF, "1234567", "NSSF member number 1234567")
        check(RefLabel.NHIF, "12345678901", "Namba ya mwanachama wa NHIF ni 12345678901")
    }

    @Test fun `bank and wallet labels, cards keep only the last four`() {
        check(RefLabel.BANK_ACCOUNT, "0152345678901", "CRDB account number 0152345678901")
        check(RefLabel.BANK_ACCOUNT, "0123456789", "Akaunti yangu ya DTB ni 0123456789")
        check(RefLabel.WALLET, "0712345678", "Selcom wallet number 0712345678")
        check(RefLabel.WALLET, "0712345678", "Namba ya Selcom ni 0712345678")
        val card = one("My Visa card 4111 1111 1111 1111 expires next year")
        assertEquals(RefLabel.CARD_LAST4, card.label); assertEquals("1111", card.value)
        val grouped = one("Kadi 5500-0000-0000-0004")
        assertEquals("0004", grouped.value)
    }

    @Test fun `property and policy labels in English and Swahili`() {
        check(RefLabel.PLOT_TITLE, "45/12", "Plot number 45/12 Mbezi")
        check(RefLabel.PLOT_TITLE, "45/12", "Namba ya kiwanja ni 45/12")
        check(RefLabel.POLICY, "POL-2024-1234", "Insurance policy number POL-2024-1234")
        check(RefLabel.POLICY, "POL-123456", "Namba ya bima ni POL-123456")
        check(RefLabel.STUDENT_ID, "PS1234567/0012", "Student ID: PS1234567/0012")
        check(RefLabel.STUDENT_ID, "S1234-0001", "Namba ya mwanafunzi: S1234-0001")
        check(RefLabel.ORDER_REF, "ABC12345", "Booking reference ABC12345")
        check(RefLabel.ORDER_REF, "12345678", "Namba ya oda ni 12345678")
    }

    @Test fun `codes and secrets are never kept`() {
        none("Your OTP is 123456. LUKU meter number 01234567890")
        none("LUKU meter number 01234567890. Do not share your PIN")
        none("Namba ya mita ya LUKU 01234567890, msimbo wako ni 4821")
        none("Verification code for TIN 123456789")
        none("Password: hunter2 CRDB account number 0152345678901")
        none("CVV 123 Visa card 4111 1111 1111 1111")
        none("Nenosiri lako ni 5588, akaunti ya NMB 0152345678901")
        assertTrue(ReferenceExtractor.extract("pin 4821 plot number 45/12").isEmpty())
    }

    @Test fun `a full card number is reduced and never reaches another label`() {
        val found = ReferenceExtractor.extract("CRDB account number 4111 1111 1111 1111 Visa card")
        assertEquals(listOf(RefLabel.CARD_LAST4 to "1111"), found.map { it.label to it.value })
        assertTrue(found.none { it.value.length > 4 })
        none("Order number 4111111111111111")
    }

    @Test fun `numbers without a label or with the wrong shape are ignored`() {
        none("Call me on 0712345678 or 0765432109")
        none("Your balance is TZS 150000 on 2026-12-08")
        none("meter 123")
        none("Random 01234567890 with no cue")
        none("Confirmed. M-PESA sent to JUMA 0712345678")
        none("Order 5 items")
        none("A card number 4111111111111112 was lost")
    }

    @Test fun `names beside a number are read`() {
        assertEquals("Asha", one("Asha's account number 0123456789 at CRDB").name)
        assertEquals("Asha", one("Akaunti ya Asha ni 0123456789 DTB").name)
        assertNull(one("CRDB account number 0123456789").name)
    }

    private val sms = NotificationSnapshot(key = "k1", packageName = "synthetic.sms", postedAt = 100, receivedAt = 200, source = "android_sms",
        fields = mapOf("text" to listOf("Namba yangu ya mita ya LUKU ni 01234567890"), "sender_hint" to listOf("+255700000001")))

    private suspend fun captureAndProcess(snapshot: NotificationSnapshot, collect: Boolean = true) {
        EventRepository(db.events()) { cipher }.capture(snapshot, own)
        EventProcessor(db.events(), collectReferences = { id, at, sender, text -> if (collect) book.collect(id, at, sender, text) }) { cipher }.drain()
    }

    @Test fun `live processing keeps the number with its source, dedupes and stores it encrypted`() = runBlocking {
        captureAndProcess(sms)
        captureAndProcess(sms.copy(key = "k2", postedAt = 300, receivedAt = 400))
        val item = db.references().all().single()
        assertEquals("LUKU_METER", item.label); assertEquals("7890", item.tail)
        assertEquals("01234567890", book.read(item))
        assertFalse(String(item.encryptedPayload, Charsets.ISO_8859_1).contains("01234567890"))
        assertEquals(300L, item.lastSeen); assertEquals(100L, item.firstSeen)
        assertEquals("+255700000001", item.origin)
        assertNotNull(db.events().find(item.sourceId))
    }

    @Test fun `OTP messages are never read, and the setting off keeps nothing`() = runBlocking {
        captureAndProcess(sms.copy(fields = mapOf("text" to listOf("Your OTP is 482913. LUKU meter number 01234567890"))))
        assertTrue(db.references().all().isEmpty())
        captureAndProcess(sms.copy(key = "k3"), collect = false)
        assertTrue(db.references().all().isEmpty())
    }

    @Test fun `deleting the source record deletes what was derived from it`() = runBlocking {
        captureAndProcess(sms)
        val item = db.references().all().single()
        db.references().deleteBySource(item.sourceId)
        assertTrue(db.references().all().isEmpty())
        captureAndProcess(sms.copy(key = "k9"))
        val again = db.references().all().single()
        db.events().deleteIds(listOf(again.sourceId))
        assertTrue(db.references().all().isEmpty())
    }

    @Test fun `correcting a label merges with an identical number`() = runBlocking {
        captureAndProcess(sms)
        val item = db.references().all().single()
        book.relabel(item.id, RefLabel.DAWASA_ACCOUNT)
        assertEquals("DAWASA_ACCOUNT", db.references().all().single().label)
        book.collect(item.sourceId, 900, "x", "DAWASA account number 01234567890")
        assertEquals(1, db.references().all().size)
    }

    @Test fun `person is the saved contact of the sender, and a named person narrows Ask`() = runBlocking {
        db.people().save(com.hellfire.ass.insights.PersonAlias("tel:700000001", "Asha", 1, "person:asha"))
        captureAndProcess(sms.copy(fields = mapOf("text" to listOf("My CRDB account number 0152345678901"), "sender_hint" to listOf("+255700000001"))))
        captureAndProcess(sms.copy(key = "k5", fields = mapOf("text" to listOf("DTB account number 0987654321"), "sender_hint" to listOf("+255700000002"))))
        val asha = db.references().byLabel("BANK_ACCOUNT").single { book.read(it) == "0152345678901" }
        assertEquals("person:asha", asha.personKey)
        val found = book.find(ReferenceAsk.parse("asha's account number")!!)
        assertEquals(listOf(asha.id), found.map { it.id })
        assertEquals(2, book.find(ReferenceAsk.parse("what's my account number")!!).size)
    }

    @Test fun `Ask routing in English and Swahili`() {
        fun labels(q: String) = ReferenceAsk.parse(q)?.labels
        assertEquals(setOf(RefLabel.LUKU_METER), labels("what's my luku meter number"))
        assertEquals(setOf(RefLabel.LUKU_METER), labels("namba ya mita ya luku"))
        assertEquals(setOf(RefLabel.TIN), labels("tin yangu"))
        assertEquals(setOf(RefLabel.NIDA), labels("namba ya nida"))
        assertEquals(setOf(RefLabel.NIDA), labels("my nida number"))
        assertEquals(setOf(RefLabel.BANK_ACCOUNT), labels("asha's account number"))
        assertEquals("asha", ReferenceAsk.parse("asha's account number")!!.name)
        assertEquals("juma", ReferenceAsk.parse("namba ya akaunti ya juma")!!.name)
        assertNull(ReferenceAsk.parse("how much did i spend on luku this month"))
        assertNull(ReferenceAsk.parse("nimelipa luku shilingi ngapi"))
        assertNull(ReferenceAsk.parse("what is my account balance"))
        assertNull(ReferenceAsk.parse("what tasks do i have tomorrow"))
        assertNull(ReferenceAsk.parse("luku"))
    }

    @Test fun `answers are masked and carry the source, revealing returns the exact value`() = runBlocking {
        captureAndProcess(sms)
        val item = db.references().all().single()
        val masked = book.lines(listOf(item.id), false, context)
        assertTrue(masked, masked.contains("••••7890"))
        assertFalse(masked, masked.contains("01234567890"))
        assertTrue(masked, masked.contains("+255700000001"))
        assertTrue(book.lines(listOf(item.id), true, context).contains("01234567890"))
    }

    @Test fun `references never reach the AI router or the web mirror`() {
        assertTrue("reference_item" in WebProjectionPolicy.neverMirrored)
        assertTrue(WebProjectionPolicy.allKinds.none { it.contains("reference") })
        assertTrue(runCatching { WebProjectionPolicy.validate(setOf("reference_item")) }.isFailure)
        val forbidden = Regex("reference_item|ReferenceItem|ReferenceBook|ReferenceDao|\\.references\\(\\)|app\\.references")
        for (dir in listOf("src/main/java/com/hellfire/ass/ai", "src/main/java/com/hellfire/ass/sync", "src/main/java/com/hellfire/ass/sharing"))
            File(dir).walkTopDown().filter { it.extension == "kt" && it.name != "WebProjectionPolicy.kt" }.forEach {
                assertFalse("${it.name} must not read references", forbidden.containsMatchIn(it.readText()))
            }
    }

    @Test fun `backup round trip re-encrypts the value under the restoring key`() = runBlocking {
        captureAndProcess(sms)
        val archive = ByteArrayOutputStream()
        ZipOutputStream(archive).use { BackupTables.write(db.openHelper.writableDatabase, it, cipher) }
        assertFalse(String(archive.toByteArray(), Charsets.ISO_8859_1).contains("01234567890"))
        val fresh = PayloadCipher(KeyGenerator.getInstance("AES").apply { init(256) }.generateKey())
        val target = Room.inMemoryDatabaseBuilder(context, EventDatabase::class.java).build()
        try {
            ZipInputStream(ByteArrayInputStream(archive.toByteArray())).use { zip ->
                for (table in BackupTables.tables) { assertEquals("tables/$table.jsonl", zip.nextEntry!!.name); BackupTables.readTable(target.openHelper.writableDatabase, zip, table, fresh) }
            }
            val restored = target.references().all().single()
            assertEquals("01234567890", ReferenceBook(target) { fresh }.read(restored))
            assertTrue(runCatching { cipher.decrypt(restored.encryptedPayload) }.isFailure)
            assertEquals("LUKU_METER", restored.label)
        } finally { target.close() }
        // Archives written before schema 26 still restore; they simply hold no reference table.
        assertFalse("reference_item" in BackupTables.tablesFor(25))
        listOf(8, 10, 11, 14, 17, 18, 19, 20, 23, 24, 25, 26).forEach { assertTrue(BackupTables.tablesFor(it).isNotEmpty()) }
    }

    @Test fun `setting is backed up`() {
        assertTrue("references" in com.hellfire.ass.security.BackupPlanner.settings.single { it.first == "capture" }.second)
    }
}
