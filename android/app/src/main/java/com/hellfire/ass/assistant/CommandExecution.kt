package com.hellfire.ass.assistant

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.sqlite.db.SupportSQLiteDatabase
import com.hellfire.ass.events.NotificationNormalizer
import org.json.JSONArray
import org.json.JSONObject

/** The approved mutation and its result commit together; pending recovery only reconciles Android scheduling. */
@Entity(tableName = "owner_command_execution", indices = [Index(value = ["schedulePending", "approvedAt"])])
data class CommandExecution(
    @PrimaryKey val id: String,
    val fingerprint: String,
    val proposedAt: Long,
    val state: String = "PROPOSED",
    val approvedAt: Long? = null,
    val appliedAt: Long? = null,
    val result: String? = null,
    val schedulePending: Boolean = false,
    val taskId: String? = null,
)

@Dao
interface CommandExecutionDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insert(value: CommandExecution): Long
    @Query("SELECT * FROM owner_command_execution WHERE id = :id") suspend fun find(id: String): CommandExecution?
    @Query("UPDATE owner_command_execution SET state = 'APPLIED', approvedAt = :now, appliedAt = :now, result = :result, schedulePending = :schedule, taskId = :taskId WHERE id = :id AND state = 'PROPOSED'")
    suspend fun applied(id: String, now: Long, result: String, schedule: Boolean, taskId: String?): Int
    @Query("UPDATE owner_command_execution SET schedulePending = 0 WHERE id = :id AND state = 'APPLIED'")
    suspend fun scheduled(id: String)
    @Query("SELECT * FROM owner_command_execution WHERE state = 'APPLIED' AND schedulePending = 1 ORDER BY approvedAt LIMIT 100")
    suspend fun pendingSchedules(): List<CommandExecution>
    @Query("UPDATE owner_command_execution SET state = 'DISCARDED' WHERE id = :id AND state = 'PROPOSED'")
    suspend fun discard(id: String)
}

object CommandExecutionSchema {
    fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS owner_command_execution (id TEXT NOT NULL, fingerprint TEXT NOT NULL, proposedAt INTEGER NOT NULL, state TEXT NOT NULL, approvedAt INTEGER, appliedAt INTEGER, result TEXT, schedulePending INTEGER NOT NULL, taskId TEXT, PRIMARY KEY(id))")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_owner_command_execution_schedulePending_approvedAt ON owner_command_execution(schedulePending, approvedAt)")
    }
}

object CommandIdentity {
    const val APPROVAL_WINDOW = 10 * 60_000L

    fun fresh(proposedAt: Long, now: Long): Boolean = proposedAt >= 0 && proposedAt <= now && now - proposedAt <= APPROVAL_WINDOW

    /** Hash resolved values, including the exact template snapshot; text never becomes executable during recovery. */
    fun fingerprint(command: OwnerCommand): String {
        val values = when (command) {
            is OwnerCommand.Remind -> listOf("REMIND", command.utterance, command.title, command.dueAt, command.condition)
            is OwnerCommand.Remember -> listOf("REMEMBER", command.utterance, command.subject, command.text)
            is OwnerCommand.TaskAction -> listOf("TASK", command.utterance, command.query, command.action, command.dueAt, command.taskId, command.title)
            is OwnerCommand.Draft -> listOf("DRAFT", command.utterance, command.channel, command.recipient, command.subject, command.body, command.accountId, command.replyToMessageId)
            is OwnerCommand.Cash -> listOf("CASH", command.utterance, command.occurredAt, command.kind,
                JSONArray(command.items.map { JSONArray(listOf(it.first, it.second)) }).toString())
            is OwnerCommand.UseTemplate -> listOf("TEMPLATE", command.utterance, command.query, command.templateId, command.name, command.templateSnapshot,
                JSONArray(command.lines).toString())
        }
        return NotificationNormalizer.sha256(JSONArray(values.map { it ?: JSONObject.NULL }).toString())
    }
}
