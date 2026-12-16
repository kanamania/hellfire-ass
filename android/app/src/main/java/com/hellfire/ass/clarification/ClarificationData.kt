package com.hellfire.ass.clarification

import androidx.room.*
import androidx.sqlite.db.SupportSQLiteDatabase
import com.hellfire.ass.data.SourceEvent
import kotlinx.coroutines.flow.Flow

/** A missing decision, not permission to post money, schedule a task or send a message. */
@Entity(tableName = "capture_question",
    indices = [Index("sourceId"), Index(value = ["kind", "targetId"], unique = true), Index(value = ["state", "notBefore"])],
    foreignKeys = [ForeignKey(entity = SourceEvent::class, parentColumns = ["id"],
        childColumns = ["sourceId"], onDelete = ForeignKey.CASCADE)])
data class CaptureQuestion(
    @PrimaryKey val id: String, val sourceId: String, val kind: String, val targetId: String,
    val state: String = "OPEN", val createdAt: Long, val updatedAt: Long, val notBefore: Long,
    val notifiedAt: Long? = null, val resolvedAt: Long? = null, val answer: String? = null,
)

@Dao
interface ClarificationDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insert(question: CaptureQuestion): Long
    @Query("SELECT * FROM capture_question WHERE id=:id") suspend fun find(id: String): CaptureQuestion?
    @Query("SELECT * FROM capture_question WHERE sourceId=:sourceId AND state='OPEN'")
    suspend fun forSource(sourceId: String): List<CaptureQuestion>
    @Query("SELECT * FROM capture_question WHERE state='OPEN' ORDER BY createdAt LIMIT :limit")
    fun observe(limit: Int = 100): Flow<List<CaptureQuestion>>
    @Query("SELECT * FROM capture_question WHERE state='OPEN' ORDER BY createdAt LIMIT :limit")
    suspend fun open(limit: Int = 500): List<CaptureQuestion>
    @Query("SELECT id FROM capture_question WHERE state='OPEN' ORDER BY CASE WHEN kind='PAYMENT' THEN 0 ELSE 1 END, createdAt, id")
    suspend fun openIdsForReconciliation(): List<String>
    @Query("SELECT * FROM capture_question WHERE state='OPEN' AND notBefore<=:now AND notifiedAt IS NULL ORDER BY createdAt LIMIT 100")
    suspend fun due(now: Long): List<CaptureQuestion>
    @Query("SELECT MIN(notBefore) FROM capture_question WHERE state='OPEN' AND notifiedAt IS NULL")
    suspend fun next(): Long?
    @Query("UPDATE capture_question SET state=:state, answer=:answer, updatedAt=:now, resolvedAt=:now WHERE id=:id AND state='OPEN'")
    suspend fun close(id: String, state: String, answer: String?, now: Long): Int
    @Query("UPDATE capture_question SET notBefore=:until, notifiedAt=NULL, updatedAt=:now WHERE id=:id AND state='OPEN'")
    suspend fun defer(id: String, until: Long, now: Long)
    @Query("UPDATE capture_question SET notifiedAt=:now, updatedAt=:now WHERE id IN (:ids) AND state='OPEN' AND notBefore<=:now")
    suspend fun notified(ids: List<String>, now: Long)
    @Query("SELECT COUNT(*) FROM capture_question WHERE state='OPEN'") fun count(): Flow<Int>
    /** Open questions other than payment ones, which are already counted as payments waiting for review. */
    @Query("SELECT COUNT(*) FROM capture_question WHERE state='OPEN' AND kind != 'PAYMENT'") fun countOther(): Flow<Int>
}

object ClarificationSchema {
    fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS capture_question (id TEXT NOT NULL, sourceId TEXT NOT NULL, kind TEXT NOT NULL, targetId TEXT NOT NULL, state TEXT NOT NULL, createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL, notBefore INTEGER NOT NULL, notifiedAt INTEGER, resolvedAt INTEGER, answer TEXT, PRIMARY KEY(id), FOREIGN KEY(sourceId) REFERENCES source_event(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_capture_question_sourceId ON capture_question(sourceId)")
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_capture_question_kind_targetId ON capture_question(kind,targetId)")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_capture_question_state_notBefore ON capture_question(state,notBefore)")
    }
}
