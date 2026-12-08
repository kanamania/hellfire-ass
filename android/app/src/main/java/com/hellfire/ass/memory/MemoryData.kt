package com.hellfire.ass.memory

import androidx.room.*
import androidx.sqlite.db.SupportSQLiteDatabase
import com.hellfire.ass.data.SourceEvent
import kotlinx.coroutines.flow.Flow

private const val MEMORY_NOW = "CAST((julianday('now') - 2440587.5) * 86400000 AS INTEGER)"

@Entity(tableName = "memory_item", indices = [Index("sourceId"), Index("supersededBy")], foreignKeys = [ForeignKey(
    entity = SourceEvent::class, parentColumns = ["id"], childColumns = ["sourceId"], onDelete = ForeignKey.RESTRICT)])
data class MemoryItem(@PrimaryKey val id: String, val sourceId: String, val subject: String, val text: String,
    val kind: String, val confidence: Int, val createdAt: Long, val confirmedAt: Long?, val state: String = "ACTIVE",
    @ColumnInfo(defaultValue = "0") val validFrom: Long = createdAt,
    val validUntil: Long? = null, val supersededBy: String? = null)

@Entity(tableName = "memory_revision", indices = [Index("memoryId")], foreignKeys = [ForeignKey(entity = MemoryItem::class, parentColumns = ["id"], childColumns = ["memoryId"], onDelete = ForeignKey.CASCADE)])
data class MemoryRevision(@PrimaryKey val id: String, val memoryId: String, val text: String, val changedAt: Long)

@Dao
interface MemoryDao {
    @Query("UPDATE memory_revision SET text = '' WHERE memoryId IN (SELECT id FROM memory_item WHERE sourceId = :sourceId)") suspend fun clearRevisionText(sourceId: String)
    @Query("UPDATE memory_item SET text = '' WHERE sourceId = :sourceId") suspend fun clearText(sourceId: String)
    @Insert suspend fun insert(value: MemoryItem)
    @Insert suspend fun revision(value: MemoryRevision)
    @Query("SELECT * FROM memory_revision WHERE memoryId=:id ORDER BY changedAt DESC") fun revisions(id: String): Flow<List<MemoryRevision>>
    @Query("SELECT * FROM memory_item WHERE state='ACTIVE' AND supersededBy IS NULL AND validFrom <= $MEMORY_NOW AND (validUntil IS NULL OR $MEMORY_NOW < validUntil) AND (:query='' OR instr(lower(subject),lower(:query))>0 OR instr(lower(text),lower(:query))>0) AND (:kind='' OR kind=:kind) ORDER BY validFrom DESC, id LIMIT :limit")
    fun browse(query: String, kind: String, limit: Int): Flow<List<MemoryItem>>
    @Transaction suspend fun revise(id: String, subject: String, text: String, now: Long, correctionSourceId: String): MemoryItem {
        val old = requireNotNull(item(id))
        require(old.state == "ACTIVE" && old.supersededBy == null && now >= old.validFrom && (old.validUntil == null || now < old.validUntil)) { "This memory changed; open its current version before correcting it." }
        require(correctionSourceId != old.sourceId && correctionSourceId.isNotBlank()) { "A correction needs its own source record." }
        require(subject.isNotBlank() && subject.length <= 200 && text.isNotBlank() && text.length <= 4000)
        val corrected = MemoryItem(java.util.UUID.randomUUID().toString(), correctionSourceId, subject, text,
            "OWNER_CORRECTION", 100, now, now, validFrom = now)
        revision(MemoryRevision(java.util.UUID.randomUUID().toString(), id, old.text, now))
        require(supersede(id, corrected.id, now) == 1) { "This memory changed; open its current version." }
        insert(corrected)
        return corrected
    }
    @Query("SELECT * FROM memory_item WHERE state='ACTIVE' AND supersededBy IS NULL AND validFrom <= $MEMORY_NOW AND (validUntil IS NULL OR $MEMORY_NOW < validUntil) ORDER BY validFrom DESC") fun items(): Flow<List<MemoryItem>>
    @Query("SELECT COUNT(*) FROM memory_item WHERE state='ACTIVE' AND supersededBy IS NULL AND validFrom <= $MEMORY_NOW AND (validUntil IS NULL OR $MEMORY_NOW < validUntil)") fun count(): Flow<Int>
    suspend fun search(query: String): List<MemoryItem> = searchAt(query, System.currentTimeMillis())
    @Query("SELECT * FROM memory_item WHERE state IN ('ACTIVE','SUPERSEDED') AND validFrom <= :at AND (validUntil IS NULL OR :at < validUntil) AND (instr(lower(subject),lower(:query))>0 OR instr(lower(text),lower(:query))>0) ORDER BY confirmedAt DESC, validFrom DESC LIMIT 50")
    suspend fun searchAt(query: String, at: Long): List<MemoryItem>
    @Query("SELECT * FROM memory_item WHERE state IN ('ACTIVE','SUPERSEDED') AND :start < :end AND validFrom < :end AND (validUntil IS NULL OR :start < validUntil) AND (instr(lower(subject),lower(:query))>0 OR instr(lower(text),lower(:query))>0) ORDER BY validFrom DESC LIMIT 50")
    suspend fun searchBetween(query: String, start: Long, end: Long): List<MemoryItem>
    @Query("SELECT * FROM memory_item WHERE id=:id") suspend fun item(id: String): MemoryItem?
    @Query("UPDATE memory_item SET state='SUPERSEDED', validUntil=:now, supersededBy=:next WHERE id=:id AND state='ACTIVE' AND supersededBy IS NULL")
    suspend fun supersede(id: String, next: String, now: Long): Int
    @Query("WITH RECURSIVE lineage(id) AS (SELECT :id UNION SELECT m.id FROM memory_item m JOIN lineage l ON m.supersededBy=l.id) SELECT * FROM memory_item WHERE id IN (SELECT id FROM lineage) ORDER BY validFrom DESC")
    fun versions(id: String): Flow<List<MemoryItem>>
    @Query("WITH RECURSIVE lineage(id) AS (SELECT :id UNION SELECT m.id FROM memory_item m JOIN lineage l ON m.supersededBy=l.id) SELECT id FROM memory_item WHERE id IN (SELECT id FROM lineage)")
    suspend fun versionIds(id: String): List<String>
    @Query("DELETE FROM memory_item WHERE id IN (:ids)") suspend fun deleteVersions(ids: List<String>)
    /** Forgetting any version removes its correction chain, not the original capture records. */
    @Transaction suspend fun forget(id: String) {
        var head = item(id) ?: return
        val seen = mutableSetOf(head.id)
        while (head.supersededBy != null) {
            val next = item(head.supersededBy!!) ?: break
            require(seen.add(next.id) && seen.size <= 1000) { "Invalid memory history; inspect its source records." }
            head = next
        }
        versionIds(head.id).chunked(500).forEach { deleteVersions(it) }
    }
}

object MemoryTemporalSchema {
    fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE memory_item ADD COLUMN validFrom INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE memory_item ADD COLUMN validUntil INTEGER")
        db.execSQL("ALTER TABLE memory_item ADD COLUMN supersededBy TEXT")
        // Older corrections overwrote their row; their current wording is only established at confirmation time.
        db.execSQL("UPDATE memory_item SET validFrom=CASE WHEN kind='OWNER_CORRECTION' THEN COALESCE(confirmedAt,createdAt) ELSE createdAt END")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_memory_item_supersededBy ON memory_item(supersededBy)")
    }
}
object MemorySchema {
    fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS memory_item (id TEXT NOT NULL, sourceId TEXT NOT NULL, subject TEXT NOT NULL, text TEXT NOT NULL, kind TEXT NOT NULL, confidence INTEGER NOT NULL, createdAt INTEGER NOT NULL, confirmedAt INTEGER, state TEXT NOT NULL, PRIMARY KEY(id), FOREIGN KEY(sourceId) REFERENCES source_event(id) ON UPDATE NO ACTION ON DELETE RESTRICT)")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_memory_item_sourceId ON memory_item(sourceId)")
    }
}
