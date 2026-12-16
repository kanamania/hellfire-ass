package com.hellfire.ass.finance

import androidx.room.*
import com.hellfire.ass.data.SourceEvent
import kotlinx.coroutines.flow.Flow
import java.util.UUID

@Entity(tableName = "finance_account")
data class FinanceAccount(@PrimaryKey val id: String = UUID.randomUUID().toString(), val label: String,
    val provider: String = "MANUAL", val currency: String = "TZS", val createdAt: Long = System.currentTimeMillis())

@Entity(tableName = "finance_candidate", indices = [Index(value = ["sourceId", "position"], unique = true), Index(value = ["state", "occurredAt"])],
    foreignKeys = [ForeignKey(entity = SourceEvent::class, parentColumns = ["id"], childColumns = ["sourceId"], onDelete = ForeignKey.RESTRICT)])
data class FinanceCandidate(@PrimaryKey val id: String, val sourceId: String, val position: Int = 0,
    val provider: String, val reference: String?, val kind: String, val amount: Long, val fee: Long,
    val merchant: String?, val evidence: String, val occurredAt: Long, val state: String = "REVIEW",
    val accountId: String? = null, val category: String? = null,
    /** v13: the candidate this one repeats (same payment seen in another source); linked as evidence on approval. */
    val duplicateOf: String? = null)

@Entity(tableName = "ledger_entry", indices = [Index(value = ["dedupeKey"], unique = true), Index(value = ["reversesId"], unique = true), Index("accountId"), Index("occurredAt")],
    foreignKeys = [ForeignKey(entity = FinanceAccount::class, parentColumns = ["id"], childColumns = ["accountId"], onDelete = ForeignKey.RESTRICT)])
data class LedgerEntry(@PrimaryKey val id: String, val accountId: String, val dedupeKey: String,
    val kind: String, val amount: Long, val category: String, val description: String,
    val occurredAt: Long, val createdAt: Long, val groupId: String, val reversesId: String? = null, val personKey: String? = null)

@Entity(tableName = "ledger_evidence", primaryKeys = ["ledgerId", "sourceId"], indices = [Index("sourceId")], foreignKeys = [
    ForeignKey(entity = LedgerEntry::class, parentColumns = ["id"], childColumns = ["ledgerId"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = SourceEvent::class, parentColumns = ["id"], childColumns = ["sourceId"], onDelete = ForeignKey.RESTRICT),
])
data class LedgerEvidence(val ledgerId: String, val sourceId: String)

@Entity(tableName = "merchant_alias", primaryKeys = ["provider", "number"])
data class MerchantAlias(val provider: String, val number: String, val name: String, val category: String, val confirmedAt: Long)

data class EvidenceGroup(val sourceId: String, val groupId: String)

@Dao
interface FinanceDao {
    @Query("UPDATE finance_candidate SET evidence = '' WHERE sourceId = :sourceId") suspend fun clearEvidence(sourceId: String)
    @Query("SELECT * FROM finance_candidate ORDER BY occurredAt DESC LIMIT 100") fun recentCandidates(): kotlinx.coroutines.flow.Flow<List<FinanceCandidate>>

    @Query("SELECT DISTINCT e.sourceId, l.groupId FROM ledger_evidence e JOIN ledger_entry l ON l.id = e.ledgerId WHERE e.sourceId IN (:ids) AND l.reversesId IS NULL")
    suspend fun evidenceGroups(ids: List<String>): List<EvidenceGroup>

    @Query("UPDATE finance_candidate SET accountId = COALESCE(:account, accountId), category = COALESCE(:category, category) WHERE id = :id AND state = 'REVIEW'")
    suspend fun suggestReview(id: String, account: String?, category: String?)

    @Query("UPDATE finance_candidate SET accountId = COALESCE(accountId, :account), category = COALESCE(category, :category) WHERE id = :id AND state = 'REVIEW'")
    suspend fun fillReview(id: String, account: String?, category: String?)

    @Query("UPDATE ledger_entry SET personKey = :key WHERE id = :id") suspend fun setPerson(id: String, key: String?)

    @Insert suspend fun addAccount(account: FinanceAccount)
    @Query("SELECT * FROM finance_account ORDER BY label") fun accounts(): Flow<List<FinanceAccount>>
    @Query("SELECT * FROM finance_account WHERE provider = :provider") suspend fun accountsFor(provider: String): List<FinanceAccount>
    @Query("SELECT DISTINCT provider FROM finance_candidate WHERE state = 'REVIEW' AND accountId IS NULL AND provider != 'MANUAL' AND provider NOT IN (SELECT provider FROM finance_account) ORDER BY provider")
    fun providersWithoutAccount(): Flow<List<String>>
    /** A parser correction applies only to a payment the owner has not decided yet. */
    @Query("UPDATE finance_candidate SET kind = :kind WHERE id = :id AND state = 'REVIEW'") suspend fun correctReviewKind(id: String, kind: String)
    @Query("UPDATE finance_candidate SET fee = :fee WHERE id = :id AND state = 'REVIEW'") suspend fun correctReviewFee(id: String, fee: Long)
    @Query("SELECT * FROM finance_account ORDER BY label") suspend fun allAccounts(): List<FinanceAccount>
    @Query("SELECT COUNT(*) FROM finance_candidate WHERE state='REVIEW'") suspend fun reviewCount(): Int
    @Query("SELECT * FROM finance_account WHERE id = :id") suspend fun account(id: String): FinanceAccount?
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun candidate(candidate: FinanceCandidate): Long
    @Query("SELECT * FROM finance_candidate WHERE state = 'REVIEW' ORDER BY occurredAt DESC") fun candidates(): Flow<List<FinanceCandidate>>
    @Query("SELECT * FROM finance_candidate WHERE id = :id") suspend fun findCandidate(id: String): FinanceCandidate?
    @Query("SELECT * FROM finance_candidate WHERE state = 'APPROVED' AND sourceId IN (:sources)") suspend fun approvedCandidatesFor(sources: List<String>): List<FinanceCandidate>
    @Query("SELECT EXISTS(SELECT 1 FROM finance_candidate WHERE provider = :provider AND reference = :reference AND kind = :kind)") suspend fun hasReference(provider: String, reference: String, kind: String): Boolean
    @Query("SELECT sourceId FROM finance_candidate WHERE provider = :provider AND reference = :reference AND kind = :kind AND state = 'DUPLICATE'") suspend fun duplicateSources(provider: String, reference: String, kind: String): List<String>
    @Query("UPDATE finance_candidate SET state = 'DUPLICATE_LINKED' WHERE provider = :provider AND reference = :reference AND kind = :kind AND state = 'DUPLICATE'") suspend fun linkDuplicates(provider: String, reference: String, kind: String)
    @Query("UPDATE finance_candidate SET state = :state WHERE id = :id") suspend fun candidateState(id: String, state: String)
    /**
     * Same payment already seen on a different channel (source kind or app, e.g. SMS vs SMS-app notification vs wallet
     * push) within the window. Two payments never merge when their references differ, and a channel already
     * seen for an original cannot match it again (a second SMS is a second payment, not a copy of the first notification). A copy that is itself a duplicate resolves to its original, which is returned.
     */
    @Query("SELECT o.* FROM finance_candidate c JOIN source_event e ON e.id = c.sourceId JOIN finance_candidate o ON o.id = COALESCE(c.duplicateOf, c.id) WHERE c.provider = :provider AND c.kind = :kind AND c.amount = :amount AND c.occurredAt BETWEEN :from AND :to AND (e.source != :source OR e.packageName != :packageName) AND (c.state IN ('REVIEW', 'APPROVED') OR (c.state IN ('DUPLICATE', 'DUPLICATE_LINKED') AND c.duplicateOf IS NOT NULL)) AND (:reference IS NULL OR c.reference IS NULL OR c.reference = :reference) AND NOT EXISTS (SELECT 1 FROM finance_candidate x JOIN source_event xe ON xe.id = x.sourceId WHERE (x.id = o.id OR x.duplicateOf = o.id) AND xe.source = :source AND xe.packageName = :packageName) AND o.state IN ('REVIEW', 'APPROVED') ORDER BY ABS(c.occurredAt - :at) LIMIT 1")
    suspend fun crossSourceMatch(provider: String, kind: String, amount: Long, at: Long, from: Long, to: Long, source: String, packageName: String, reference: String?): FinanceCandidate?
    @Query("SELECT o.* FROM finance_candidate c JOIN source_event e ON e.id = c.sourceId JOIN finance_candidate o ON o.id = COALESCE(c.duplicateOf, c.id) WHERE c.provider = :provider AND c.kind = :kind AND c.amount = :amount AND c.merchant = :merchant AND c.occurredAt BETWEEN :from AND :to AND (e.source != :source OR e.packageName != :packageName) AND (c.state IN ('REVIEW', 'APPROVED') OR (c.state IN ('DUPLICATE', 'DUPLICATE_LINKED') AND c.duplicateOf IS NOT NULL)) AND (:reference IS NULL OR c.reference IS NULL OR c.reference = :reference) AND NOT EXISTS (SELECT 1 FROM finance_candidate x JOIN source_event xe ON xe.id = x.sourceId WHERE (x.id = o.id OR x.duplicateOf = o.id) AND xe.source = :source AND xe.packageName = :packageName) AND o.state IN ('REVIEW', 'APPROVED') ORDER BY ABS(c.occurredAt - :at) LIMIT 1")
    suspend fun crossSourceMerchantMatch(provider: String, kind: String, amount: Long, merchant: String, at: Long, from: Long, to: Long, source: String, packageName: String, reference: String?): FinanceCandidate?
    @Query("SELECT * FROM finance_candidate WHERE duplicateOf = :id AND state = 'DUPLICATE'") suspend fun duplicatesOf(id: String): List<FinanceCandidate>
    @Query("UPDATE finance_candidate SET state = :state WHERE duplicateOf = :id AND state = 'DUPLICATE'") suspend fun resolveDuplicatesOf(id: String, state: String)
    @Query("UPDATE finance_candidate SET state = 'DUPLICATE' WHERE duplicateOf = :id AND state = 'REJECTED'") suspend fun restoreDuplicatesOf(id: String)
    @Query("SELECT * FROM ledger_entry ORDER BY occurredAt DESC, createdAt DESC LIMIT 100") fun entries(): Flow<List<LedgerEntry>>
    @Query("SELECT * FROM ledger_entry WHERE dedupeKey = :key") suspend fun byKey(key: String): LedgerEntry?
    @Query("SELECT * FROM ledger_entry WHERE id = :id") suspend fun entry(id: String): LedgerEntry?
    @Query("SELECT * FROM ledger_entry WHERE groupId = :groupId") suspend fun group(groupId: String): List<LedgerEntry>
    @Query("SELECT EXISTS(SELECT 1 FROM ledger_entry WHERE reversesId = :id)") suspend fun reversed(id: String): Boolean
    @Insert suspend fun post(entry: LedgerEntry)
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun evidence(evidence: LedgerEvidence)
    @Query("SELECT COALESCE(SUM(amount), 0) FROM ledger_entry WHERE accountId = :accountId") suspend fun balance(accountId: String): Long
    @Query("SELECT * FROM ledger_entry WHERE occurredAt >= :start AND occurredAt < :end") suspend fun period(start: Long, end: Long): List<LedgerEntry>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun merchant(alias: MerchantAlias)
    @Query("SELECT * FROM merchant_alias WHERE provider = :provider AND number = :number") suspend fun merchant(provider: String, number: String): MerchantAlias?
    @Query("SELECT sourceId FROM ledger_evidence WHERE ledgerId=:id") suspend fun sources(id: String): List<String>
    @Query("SELECT COUNT(*) FROM ledger_entry") suspend fun entryCount(): Int
    @Query("SELECT * FROM merchant_alias ORDER BY name") fun aliases(): Flow<List<MerchantAlias>>
    @Query("SELECT * FROM ledger_entry WHERE occurredAt >= :start AND occurredAt < :end ORDER BY occurredAt DESC") fun periodFlow(start: Long, end: Long): Flow<List<LedgerEntry>>
    /** Entries in the period plus the earlier entries they reverse, so [com.hellfire.ass.reports.posted] still resolves reversals. */
    @Query("SELECT * FROM ledger_entry WHERE (occurredAt >= :from AND occurredAt < :to) OR id IN (SELECT reversesId FROM ledger_entry WHERE reversesId IS NOT NULL AND occurredAt >= :from AND occurredAt < :to) ORDER BY occurredAt") suspend fun entriesWithReversed(from: Long, to: Long): List<LedgerEntry>
    @Query("SELECT * FROM ledger_entry ORDER BY occurredAt") suspend fun allEntries(): List<LedgerEntry>
    @Query("SELECT * FROM ledger_entry WHERE occurredAt >= :from AND occurredAt < :to ORDER BY occurredAt") suspend fun entriesBetween(from: Long, to: Long): List<LedgerEntry>
    @Query("SELECT * FROM finance_candidate WHERE state = 'REVIEW' ORDER BY occurredAt DESC") suspend fun reviewCandidates(): List<FinanceCandidate>
    @Query("SELECT * FROM ledger_evidence") suspend fun allEvidence(): List<LedgerEvidence>
    @Query("SELECT DISTINCT sourceId FROM ledger_evidence WHERE sourceId IN (:ids)") suspend fun evidenced(ids: List<String>): List<String>
    @Query("SELECT * FROM finance_candidate WHERE sourceId = :sourceId") suspend fun candidatesFor(sourceId: String): List<FinanceCandidate>
    @Query("SELECT * FROM ledger_entry WHERE id IN (SELECT ledgerId FROM ledger_evidence WHERE sourceId = :sourceId)") suspend fun entriesFor(sourceId: String): List<LedgerEntry>
    @Query("SELECT * FROM finance_candidate ORDER BY occurredAt DESC") suspend fun allCandidates(): List<FinanceCandidate>
    @Query("SELECT DISTINCT category FROM ledger_entry") suspend fun categories(): List<String>
    @Query("UPDATE ledger_entry SET category = :category WHERE id = :id") suspend fun setCategory(id: String, category: String): Int
    @Query("SELECT COALESCE(SUM(amount), 0) FROM ledger_entry WHERE accountId = :accountId AND occurredAt <= :at") suspend fun balanceAt(accountId: String, at: Long): Long
    @Query("SELECT COUNT(*) FROM ledger_entry WHERE accountId = :accountId") suspend fun entryCount(accountId: String): Int
    @Query("SELECT * FROM ledger_entry WHERE id = :id") fun observeEntry(id: String): Flow<LedgerEntry?>
}
