package com.hellfire.ass.memory

import android.content.Context
import androidx.room.*
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.work.*
import com.hellfire.ass.Diagnostics
import com.hellfire.ass.HellFireApp
import com.hellfire.ass.R
import com.hellfire.ass.ui.Fmt
import com.hellfire.ass.data.EventDatabase
import com.hellfire.ass.insights.Handles
import com.hellfire.ass.security.PayloadCipher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

/** Owner-approved groups of numbers worth finding again. Nothing outside these labels is ever stored. */
enum class RefLabel(val group: String) {
    LUKU_METER("UTILITY"), DAWASA_ACCOUNT("UTILITY"), TV_ACCOUNT("UTILITY"), GEPG_CONTROL("UTILITY"),
    NIDA("ID"), TIN("ID"), PASSPORT("ID"), DRIVING_LICENCE("ID"), VEHICLE_PLATE("ID"), NSSF("ID"), NHIF("ID"),
    BANK_ACCOUNT("BANK"), WALLET("BANK"), CARD_LAST4("BANK"),
    PLOT_TITLE("PROPERTY"), POLICY("PROPERTY"), STUDENT_ID("PROPERTY"), ORDER_REF("PROPERTY"),
}

fun RefLabel.title(context: Context): String = context.getString(when (this) {
    RefLabel.LUKU_METER -> R.string.ref_label_luku_meter; RefLabel.DAWASA_ACCOUNT -> R.string.ref_label_dawasa_account
    RefLabel.TV_ACCOUNT -> R.string.ref_label_tv_account; RefLabel.GEPG_CONTROL -> R.string.ref_label_gepg_control
    RefLabel.NIDA -> R.string.ref_label_nida; RefLabel.TIN -> R.string.ref_label_tin; RefLabel.PASSPORT -> R.string.ref_label_passport
    RefLabel.DRIVING_LICENCE -> R.string.ref_label_driving_licence; RefLabel.VEHICLE_PLATE -> R.string.ref_label_vehicle_plate
    RefLabel.NSSF -> R.string.ref_label_nssf; RefLabel.NHIF -> R.string.ref_label_nhif
    RefLabel.BANK_ACCOUNT -> R.string.ref_label_bank_account; RefLabel.WALLET -> R.string.ref_label_wallet; RefLabel.CARD_LAST4 -> R.string.ref_label_card_last4
    RefLabel.PLOT_TITLE -> R.string.ref_label_plot_title; RefLabel.POLICY -> R.string.ref_label_policy
    RefLabel.STUDENT_ID -> R.string.ref_label_student_id; RefLabel.ORDER_REF -> R.string.ref_label_order_ref
})

/**
 * A reference number kept with where it came from. [encryptedPayload] is the value under the device key (same envelope as
 * captured events); [tail] is its last four characters for masking. Deleting the source event deletes the reference.
 */
@Entity(tableName = "reference_item", indices = [Index("label"), Index("sourceId")],
    foreignKeys = [ForeignKey(entity = com.hellfire.ass.data.SourceEvent::class, parentColumns = ["id"], childColumns = ["sourceId"], onDelete = ForeignKey.CASCADE)])
data class ReferenceItem(@PrimaryKey val id: String = UUID.randomUUID().toString(), val label: String, val tail: String,
    val encryptedPayload: ByteArray, val sourceId: String, val personKey: String?, val origin: String, val firstSeen: Long, val lastSeen: Long)

@Dao
interface ReferenceDao {
    @Insert suspend fun insert(item: ReferenceItem)
    @Query("SELECT * FROM reference_item ORDER BY lastSeen DESC") suspend fun all(): List<ReferenceItem>
    @Query("SELECT * FROM reference_item WHERE label = :label") suspend fun byLabel(label: String): List<ReferenceItem>
    @Query("SELECT * FROM reference_item WHERE id = :id") suspend fun find(id: String): ReferenceItem?
    @Query("UPDATE reference_item SET lastSeen = :seen, sourceId = :sourceId, origin = :origin, personKey = COALESCE(:personKey, personKey) WHERE id = :id")
    suspend fun seenAgain(id: String, seen: Long, sourceId: String, origin: String, personKey: String?)
    @Query("UPDATE reference_item SET label = :label WHERE id = :id") suspend fun relabel(id: String, label: String)
    @Query("DELETE FROM reference_item WHERE id = :id") suspend fun delete(id: String)
    @Query("DELETE FROM reference_item WHERE sourceId = :sourceId") suspend fun deleteBySource(sourceId: String)
    @Query("DELETE FROM reference_item") suspend fun deleteAll()
}

object ReferenceSchema {
    fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS `reference_item` (`id` TEXT NOT NULL, `label` TEXT NOT NULL, `tail` TEXT NOT NULL, `encryptedPayload` BLOB NOT NULL, `sourceId` TEXT NOT NULL, `personKey` TEXT, `origin` TEXT NOT NULL, `firstSeen` INTEGER NOT NULL, `lastSeen` INTEGER NOT NULL, PRIMARY KEY(`id`), FOREIGN KEY(`sourceId`) REFERENCES `source_event`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_reference_item_label` ON `reference_item` (`label`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_reference_item_sourceId` ON `reference_item` (`sourceId`)")
    }
}

/** Label cue + value shape per type, English and Swahili. Pure text in, found numbers out; OTPs, PINs and codes are never returned. */
object ReferenceExtractor {
    data class Found(val label: RefLabel, val value: String, /** A name written next to the number ("Asha's account number"), if any. */ val name: String? = null)

    // Anything within this distance of a code word is skipped, whatever the label.
    private val codeWord = Regex("(?i)(?<![\\p{L}])(?:otp|pin|cvv|cvc|passcode|password|code|verification|verify|token|nenosiri|nywila|msimbo|nambari ya siri|namba ya siri)(?![\\p{L}])")
    private const val NEAR = 40
    // Words that may sit between a label and its number ("LUKU meter number is", "akaunti yangu ya DTB ni").
    private const val FILLER = "(?:\\s|[:#=,.\\-]|ya\\s+\\p{L}{2,20}(?![\\p{L}\\p{N}])|(?:no|number|namba|nambari|ni|is|ya|yako|yangu|wangu|changu|my|your|for|kwa|of|la|cha|account|akaunti|acc|customer|mteja|member|mwanachama|meter|mita|card|kadi|control|wallet|pochi|" +
        "money|pesa|crdb|nmb|nbc|dtb|stanbic|equity|exim|absa|bank|benki)(?![\\p{L}\\p{N}]))*"
    private const val NUMBER_WORD = "(?:no|number|namba|nambari|id|ref|reference|#)(?![\\p{L}])"
    private const val ALNUM = "(?=[A-Za-z0-9/-]*\\d)[A-Za-z0-9][A-Za-z0-9/-]{3,23}"
    private val bankWord = Regex("(?i)(?<![\\p{L}])(?:crdb|nmb|nbc|dtb|diamond\\s+trust|stanbic|equity|exim|absa|tpb|azania|kcb|akiba|bancabc|ncba|i&m|bank|benki)(?![\\p{L}])")
    private val cardWord = Regex("(?i)(?<![\\p{L}])(?:card|kadi|visa|mastercard|debit|credit|pan)(?![\\p{L}])")
    private val cardRun = Regex("(?<![\\p{L}\\p{N}])\\d(?:[ -]?\\d){12,18}(?![\\p{L}\\p{N}])")
    private val grouped = Regex("\\d{4}([ -])\\d{4}\\1\\d{4}\\1\\d{1,7}")
    private val possessive = Regex("(\\p{Lu}\\p{L}{1,20})['\u2019]s\\s*$")
    private val yaName = Regex("(?<![\\p{L}])ya\\s+(\\p{Lu}\\p{L}{1,20})\\s*(?:ni|is|:)?\\s*$")

    /** [numberWord] rules need "number"/"namba" either after the cue ("policy number P1") or before it ("namba ya bima P1"). */
    private class Rule(val label: RefLabel, cue: String, value: String, numberWord: Boolean = false, val needs: Regex? = null, val digits: Boolean = true) {
        private val start = "(?i)(?<![\\p{L}\\p{N}])"
        private val tail = "$FILLER($value)(?![\\p{L}\\p{N}])"
        val regex = Regex(if (!numberWord) "$start(?:$cue)(?![\\p{L}])$tail"
            else "$start(?:(?:$cue)(?![\\p{L}])$FILLER$NUMBER_WORD|$NUMBER_WORD$FILLER(?:$cue)(?![\\p{L}]))$tail")
    }
    private val rules = listOf(
        Rule(RefLabel.GEPG_CONTROL, "control\\s*(?:no\\.?|number)|gepg|namba\\s+ya\\s+(?:kumbukumbu|malipo|control)", "\\d{12}"),
        Rule(RefLabel.LUKU_METER, "luku(?:\\s+(?:meter|mita))?|meter|mita", "\\d{11,12}"),
        Rule(RefLabel.DAWASA_ACCOUNT, "dawasa|dawasco|water\\s+account|akaunti\\s+ya\\s+maji", "\\d{6,12}"),
        Rule(RefLabel.TV_ACCOUNT, "dstv|gotv|startimes|azam\\s*tv|zuku|smart\\s*card|decoder|king'?amuzi|(?:tv|internet|wifi|fiber)\\s+account|akaunti\\s+ya\\s+(?:tv|intaneti)", "\\d{8,12}"),
        Rule(RefLabel.NIDA, "nida|nin|national\\s+id|kitambulisho(?:\\s+cha\\s+taifa)?", "\\d{20}|\\d{8}-\\d{5}-\\d{5}-\\d{2}"),
        Rule(RefLabel.TIN, "tin|taxpayer|mlipakodi", "\\d{3}[- ]?\\d{3}[- ]?\\d{3}"),
        Rule(RefLabel.PASSPORT, "passport|pasipoti|hati\\s+ya\\s+kusafiria", "[A-Za-z]{1,3}\\d{6,8}", digits = false),
        Rule(RefLabel.DRIVING_LICENCE, "driving\\s+licen[cs]e|licen[cs]e|leseni(?:\\s+ya\\s+udereva)?", "\\d{10}"),
        Rule(RefLabel.VEHICLE_PLATE, "plate|number\\s+plate|namba\\s+(?:ya|za)\\s+gari|gari|registration|usajili", "[TZ]\\s?\\d{3}\\s?[A-Z]{2,3}", digits = false),
        Rule(RefLabel.NSSF, "nssf", "\\d{6,12}"),
        Rule(RefLabel.NHIF, "nhif", "\\d{6,12}"),
        Rule(RefLabel.BANK_ACCOUNT, "account|akaunti|acct|acc|a/c", "\\d{8,16}", needs = bankWord),
        Rule(RefLabel.WALLET, "selcom|m-?pesa|tigo\\s*pesa|mixx|airtel\\s+money|halo\\s*pesa|azam\\s*pesa|lipa\\s+namba|till|wallet|pochi", "(?:\\+?255|0)[67]\\d{8}|\\d{5,10}", numberWord = true),
        Rule(RefLabel.PLOT_TITLE, "plot|kiwanja|title(?:\\s+deed)?|hati\\s+miliki|hati\\s+ya\\s+kiwanja", "(?=[A-Za-z0-9/-]*\\d)[A-Za-z0-9][A-Za-z0-9/-]{1,15}", numberWord = true, digits = false),
        Rule(RefLabel.POLICY, "policy|bima|insurance", ALNUM, numberWord = true, digits = false),
        Rule(RefLabel.STUDENT_ID, "student|admission|mwanafunzi", ALNUM, numberWord = true, digits = false),
        Rule(RefLabel.ORDER_REF, "order|booking|oda|tiketi|ticket|reservation|pnr", ALNUM, numberWord = true, digits = false),
    )

    private fun luhn(digits: String): Boolean {
        var sum = 0
        digits.reversed().forEachIndexed { i, c -> var d = c - '0'; if (i % 2 == 1) { d *= 2; if (d > 9) d -= 9 }; sum += d }
        return sum % 10 == 0
    }
    private fun nearCode(text: String, start: Int, end: Int) = codeWord.containsMatchIn(text.substring(maxOf(0, start - NEAR), minOf(text.length, end + NEAR)))

    fun extract(input: String): List<Found> {
        val found = mutableListOf<Found>()
        // A card number is reduced to its last four digits, and removed from the text so no other label can keep any of it.
        var text = input
        for (run in cardRun.findAll(input).toList()) {
            val digits = run.value.filter(Char::isDigit)
            if (digits.length !in 13..19 || !luhn(digits)) continue
            text = text.replaceRange(run.range, " ".repeat(run.value.length))
            if ((cardWord.containsMatchIn(input) || grouped.containsMatchIn(run.value)) && !nearCode(input, run.range.first, run.range.last + 1))
                found += Found(RefLabel.CARD_LAST4, digits.takeLast(4))
        }
        val taken = mutableListOf<IntRange>()
        for (rule in rules) {
            if (rule.needs != null && !rule.needs.containsMatchIn(text)) continue
            for (match in rule.regex.findAll(text)) {
                val group = match.groups[1]!!
                if (taken.any { group.range.first <= it.last && it.first <= group.range.last }) continue
                if (nearCode(text, match.range.first, match.range.last + 1)) continue
                var value = if (rule.digits) group.value.filter(Char::isDigit) else group.value.uppercase(Locale.ROOT).replace(" ", "")
                if (rule.label == RefLabel.DRIVING_LICENCE && Regex("0[67]\\d{8}").matches(value)) continue // a phone number
                if (value.isEmpty()) continue
                taken += group.range
                val owner = (possessive.find(text.substring(maxOf(0, match.range.first - 30), match.range.first))
                    ?: yaName.find(text.substring(match.range.first, group.range.first)))?.groupValues?.get(1)
                found += Found(rule.label, value, owner)
            }
        }
        return found.distinctBy { it.label to it.value }
    }
}

/** What an Ask question is after: a label (or null for "which?") and the person it belongs to by name. */
data class ReferenceQuery(val labels: Set<RefLabel>, val name: String?)

object ReferenceAsk {
    private val spend = Regex("\\b(spend|spent|spending|paid|pay|balance|salio|total|how much|kiasi|matumizi|nimelipa|nililipa|budget|bajeti|income|mapato|expiry|expires?|due)\\b")
    private val asks = Regex("\\b(number|no\\.?|namba|nambari|id|account|akaunti|plate|policy|yangu|wangu|my|mine|nipe|what'?s|what is|ni ipi|ni nini|give me|show me|find)\\b")
    private val cues: List<Pair<RefLabel, Regex>> = listOf(
        RefLabel.LUKU_METER to Regex("\\b(luku|meter|mita|umeme)\\b"),
        RefLabel.DAWASA_ACCOUNT to Regex("\\b(dawasa|dawasco|water account|akaunti ya maji)\\b"),
        RefLabel.TV_ACCOUNT to Regex("\\b(dstv|gotv|startimes|azam tv|zuku|king'?amuzi|smart ?card|decoder|tv account|internet account|wifi account)\\b"),
        RefLabel.GEPG_CONTROL to Regex("\\b(control (?:no|number)|gepg|namba ya control|namba ya kumbukumbu)\\b"),
        RefLabel.NIDA to Regex("\\b(nida|nin|national id|kitambulisho)\\b"),
        RefLabel.TIN to Regex("\\b(tin|tra number|taxpayer)\\b"),
        RefLabel.PASSPORT to Regex("\\b(passport|pasipoti)\\b"),
        RefLabel.DRIVING_LICENCE to Regex("\\b(driving licen[cs]e|licen[cs]e|leseni)\\b"),
        RefLabel.VEHICLE_PLATE to Regex("\\b(number plate|plate|namba ya gari|namba za gari|registration)\\b"),
        RefLabel.NSSF to Regex("\\b(nssf)\\b"), RefLabel.NHIF to Regex("\\b(nhif)\\b"),
        RefLabel.BANK_ACCOUNT to Regex("\\b(account|akaunti|bank|benki|crdb|nmb|nbc|dtb|a/c)\\b"),
        RefLabel.WALLET to Regex("\\b(selcom|m-?pesa|tigo ?pesa|mixx|airtel money|halo ?pesa|azam ?pesa|lipa namba|wallet|pochi)\\b"),
        RefLabel.CARD_LAST4 to Regex("\\b(card|kadi)\\b"),
        RefLabel.PLOT_TITLE to Regex("\\b(plot|kiwanja|title deed|title number|hati miliki|hati ya kiwanja)\\b"),
        RefLabel.POLICY to Regex("\\b(policy|bima|insurance)\\b"),
        RefLabel.STUDENT_ID to Regex("\\b(student|mwanafunzi|admission)\\b"),
        RefLabel.ORDER_REF to Regex("\\b(order|booking|oda|tiketi|ticket|reservation|pnr)\\b"),
    )
    private val person = Regex("(\\p{L}{2,20})['\u2019]s\\b|\\b(?:ya|wa|cha|la)\\s+(\\p{L}{2,20})\\b")
    private val notNames = setOf("luku", "dawasa", "dawasco", "nida", "tin", "mita", "gari", "umeme", "maji", "akaunti", "mtu", "mwanafunzi", "kiwanja", "bima", "benki", "nssf", "nhif", "tra",
        "my", "the", "your", "what", "that", "this", "it", "his", "her")

    /** Null unless the question names one of the label groups and asks for the number itself (not spending on it). */
    fun parse(lower: String): ReferenceQuery? {
        if (spend.containsMatchIn(lower) || !asks.containsMatchIn(lower)) return null
        val labels = cues.filter { it.second.containsMatchIn(lower) }.map { it.first }.toSet()
        if (labels.isEmpty()) return null
        // "account" alone is bank; a named wallet or bank word narrows it, so "meter" never also asks for an account.
        val owner = person.findAll(lower).map { it.groups[1]?.value ?: it.groups[2]?.value }.firstOrNull { it != null && it !in notNames && cues.none { c -> c.second.containsMatchIn(it) } }
        return ReferenceQuery(labels, owner)
    }
}

/** Stores and finds references. Values are encrypted with the device key; nothing here logs, mirrors to the web, or reaches an AI provider. */
class ReferenceBook(private val db: EventDatabase, private val cipher: () -> PayloadCipher) {
    private val dao get() = db.references()

    /** Finds numbers in one captured text and keeps new ones. [sender] is the raw sender (phone number, name or package). */
    suspend fun collect(sourceId: String, at: Long, sender: String, text: String) {
        val found = ReferenceExtractor.extract(text)
        if (found.isEmpty()) return
        val handle = Handles.key(sender.trim())
        val person = handle?.let { h -> db.people().all().firstOrNull { it.handle == h } }?.let { it.personKey ?: com.hellfire.ass.insights.People.namedKey(it.name) }
        for (item in found) {
            val owner = item.name?.let { nameKey(it) } ?: person
            val existing = dao.byLabel(item.label.name).firstOrNull { read(it) == item.value }
            if (existing != null) dao.seenAgain(existing.id, maxOf(at, existing.lastSeen), if (at >= existing.lastSeen) sourceId else existing.sourceId, sender.take(80), owner)
            else dao.insert(ReferenceItem(label = item.label.name, tail = item.value.takeLast(4), encryptedPayload = cipher().encrypt(item.value.toByteArray(Charsets.UTF_8)),
                sourceId = sourceId, personKey = owner, origin = sender.take(80), firstSeen = at, lastSeen = at))
        }
    }

    private suspend fun nameKey(name: String): String? = db.contacts().byName(name).singleOrNull()?.personKey
        ?: db.people().all().filter { it.name.equals(name, true) }.map { it.personKey ?: com.hellfire.ass.insights.People.namedKey(it.name) }.distinct().singleOrNull()

    fun read(item: ReferenceItem): String = cipher().decrypt(item.encryptedPayload).toString(Charsets.UTF_8)

    /** The owner's wording for a correction: changes the label; merges into an identical existing reference. */
    suspend fun relabel(id: String, label: RefLabel) = db.withTransaction {
        val item = dao.find(id) ?: return@withTransaction
        val value = read(item)
        val twin = dao.byLabel(label.name).firstOrNull { it.id != id && read(it) == value }
        if (twin != null) { dao.seenAgain(twin.id, maxOf(item.lastSeen, twin.lastSeen), if (item.lastSeen >= twin.lastSeen) item.sourceId else twin.sourceId, item.origin, item.personKey); dao.delete(id) }
        else dao.relabel(id, label.name)
    }

    /** References matching a question, newest first. A named person narrows by saved person or by who sent it. */
    suspend fun find(query: ReferenceQuery): List<ReferenceItem> {
        val keys = query.name?.let { n -> db.contacts().byName(n).map { it.personKey } + db.people().all().filter { it.name.equals(n, true) }.map { it.personKey ?: com.hellfire.ass.insights.People.namedKey(it.name) } }.orEmpty().toSet()
        return dao.all().filter { it.label in query.labels.map(RefLabel::name) && (query.name == null || it.personKey in keys || it.origin.contains(query.name, true)) }
    }

    /** One line per reference: the label, the value (masked to its last four characters unless [reveal]) and where and when it was seen. */
    suspend fun lines(ids: List<String>, reveal: Boolean, context: Context): String = ids.mapNotNull { dao.find(it) }.joinToString("\n") { item ->
        val label = RefLabel.valueOf(item.label).title(context)
        label + ": " + (if (reveal) read(item) else mask(item.tail)) + " \u00b7 " + context.getString(R.string.ref_from, item.origin.ifBlank { "-" }, Fmt.dayTime(item.lastSeen))
    }

    companion object {
        const val PREFS = "capture"
        const val ENABLED = "references"
        fun enabled(context: Context) = context.getSharedPreferences(PREFS, 0).getBoolean(ENABLED, true)
        fun mask(tail: String): String = "\u2022\u2022\u2022\u2022" + tail
    }
}

/** Charging-only pass over events captured before the extractor existed (or after it was switched back on). */
object ReferenceBackfill {
    private const val PREFS = "reference-backfill"
    private const val VERSION = 1
    private const val NAME = "reference-backfill"

    fun schedule(context: Context) {
        if (!ReferenceBook.enabled(context) || context.getSharedPreferences(PREFS, 0).getInt("version", 0) == VERSION) return
        WorkManager.getInstance(context).enqueueUniqueWork(NAME, ExistingWorkPolicy.KEEP, OneTimeWorkRequestBuilder<ReferenceBackfillWorker>()
            .setConstraints(Constraints.Builder().setRequiresCharging(true).setRequiresBatteryNotLow(true).build()).build())
    }

    /** Turning the extractor back on rescans from the start. */
    fun reset(context: Context) { context.getSharedPreferences(PREFS, 0).edit().clear().commit(); schedule(context) }

    suspend fun run(app: HellFireApp) {
        val prefs = app.getSharedPreferences(PREFS, 0)
        if (prefs.getInt("version", 0) == VERSION || !ReferenceBook.enabled(app)) return
        val events = app.database.events()
        var started = prefs.getLong("started", 0)
        if (started == 0L) { started = System.currentTimeMillis(); check(prefs.edit().putLong("started", started).putLong("at", -1).putString("id", "").commit()) }
        var at = prefs.getLong("at", -1)
        var id = prefs.getString("id", "").orEmpty()
        while (true) {
            currentCoroutineContext().ensureActive()
            val batch = events.olderThan(started, at, id, 200)
            if (batch.isEmpty()) break
            for (event in batch) {
                if (!event.contentAvailable || event.securitySensitive || event.kind == "REMOVED" || event.source in ReferenceSources.skipped) continue
                runCatching {
                    val fields = JSONObject(app.cipher.decrypt(event.encryptedPayload).toString(Charsets.UTF_8)).getJSONObject("fields")
                    app.references.collect(event.id, event.occurredAt, ReferenceSources.sender(fields, event.packageName), ReferenceSources.text(fields))
                }.onFailure { if (it is CancellationException) throw it; Diagnostics.warn(it) }
            }
            at = batch.last().receivedAt; id = batch.last().id
            prefs.edit().putLong("at", at).putString("id", id).apply()
        }
        check(prefs.edit().putInt("version", VERSION).commit())
    }
}

/** Which captured events are read and how their text and sender are taken from the stored fields. */
object ReferenceSources {
    val skipped = setOf("owner_skill_use", "media_summary", "device_calendar")
    private val textFields = listOf("title", "text", "big_text", "text_lines", "sub_text", "messages")
    fun text(fields: JSONObject): String = textFields.flatMap { name -> fields.optJSONArray(name)?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty() }.joinToString("\n")
    fun sender(fields: JSONObject, packageName: String): String = fields.optJSONArray("sender_hint")?.optString(0)?.takeIf { it.isNotBlank() } ?: packageName
}

class ReferenceBackfillWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try { ReferenceBackfill.run(applicationContext as HellFireApp); Result.success() }
    catch (e: CancellationException) { throw e }
    catch (caught: Exception) { Diagnostics.warn(caught); Result.retry() }
}
