package com.hellfire.ass.finance

import androidx.room.*
import androidx.sqlite.db.SupportSQLiteDatabase
import com.hellfire.ass.ui.Fmt
import java.util.UUID

/** A savings target. Goals never post money; progress is read from the ledger entries the owner tags to it. Archived goals are kept. */
@Entity(tableName = "savings_goal", indices = [Index("accountId")],
    foreignKeys = [ForeignKey(entity = FinanceAccount::class, parentColumns = ["id"], childColumns = ["accountId"], onDelete = ForeignKey.RESTRICT)])
data class SavingsGoal(@PrimaryKey val id: String = UUID.randomUUID().toString(), val name: String, val target: Long,
    /** Start of the target day (East Africa Time), inclusive. */
    val targetDate: Long? = null, val accountId: String? = null, val createdAt: Long = System.currentTimeMillis(), val archivedAt: Long? = null)

/** One ledger entry counted towards one goal (an entry counts for at most one goal). Ledger entries are never deleted, so neither is the tag. */
@Entity(tableName = "goal_entry", indices = [Index("goalId")], foreignKeys = [
    ForeignKey(entity = LedgerEntry::class, parentColumns = ["id"], childColumns = ["ledgerId"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = SavingsGoal::class, parentColumns = ["id"], childColumns = ["goalId"], onDelete = ForeignKey.RESTRICT),
])
data class GoalEntry(@PrimaryKey val ledgerId: String, val goalId: String, val taggedAt: Long)

data class GoalProgress(val goal: SavingsGoal, val saved: Long)

@Dao
interface GoalDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun save(goal: SavingsGoal)
    @Query("SELECT * FROM savings_goal WHERE id = :id") suspend fun find(id: String): SavingsGoal?
    @Query("SELECT * FROM savings_goal WHERE archivedAt IS NULL ORDER BY createdAt") suspend fun active(): List<SavingsGoal>
    @Query("SELECT * FROM savings_goal WHERE archivedAt IS NOT NULL ORDER BY archivedAt DESC") suspend fun archived(): List<SavingsGoal>
    @Query("UPDATE savings_goal SET archivedAt = :at WHERE id = :id") suspend fun archive(id: String, at: Long?)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun tag(tag: GoalEntry)
    @Query("DELETE FROM goal_entry WHERE ledgerId = :ledgerId") suspend fun untag(ledgerId: String)
    @Query("SELECT goalId FROM goal_entry WHERE ledgerId = :ledgerId") suspend fun goalOf(ledgerId: String): String?
    /** Sum of the tagged amounts, counted as savings in either direction; an entry that has been reversed no longer counts. */
    @Query("SELECT COALESCE(SUM(ABS(l.amount)), 0) FROM goal_entry g JOIN ledger_entry l ON l.id = g.ledgerId WHERE g.goalId = :goalId AND NOT EXISTS (SELECT 1 FROM ledger_entry r WHERE r.reversesId = l.id)")
    suspend fun saved(goalId: String): Long
}

object SavingsGoals {
    private const val DAY = 86_400_000L
    enum class Status { DONE, NO_DATE, PAST, BEHIND, ON_TRACK }
    data class Need(val perMonth: Long, val perWeek: Long, val days: Int)

    fun percent(saved: Long, target: Long): Int = if (target <= 0) 0 else (Math.multiplyExact(saved.coerceAtLeast(0), 100L) / target).coerceAtMost(100).toInt()
    fun left(saved: Long, target: Long): Long = (target - saved).coerceAtLeast(0)

    /** Whole days from [now] to the end of the target day, at least 1; null without a date or once that day has passed. */
    fun daysLeft(targetDate: Long?, now: Long): Int? {
        val end = (targetDate ?: return null) + DAY
        return if (now >= end) null else ((end - now + DAY - 1) / DAY).toInt()
    }

    /** What to put aside per month (30 days) and per week (7 days) to reach the target on time, rounded up and never more than what is left. */
    fun need(left: Long, targetDate: Long?, now: Long): Need? {
        val days = daysLeft(targetDate, now) ?: return null
        if (left <= 0) return null
        fun per(period: Long) = minOf(left, (Math.multiplyExact(left, period) + days - 1) / days)
        return Need(per(30), per(7), days)
    }

    /** On track = saved at least the straight-line share of the target for the time passed since the goal was created. */
    fun status(goal: SavingsGoal, saved: Long, now: Long): Status {
        val date = goal.targetDate
        return when {
            saved >= goal.target -> Status.DONE
            date == null -> Status.NO_DATE
            daysLeft(date, now) == null -> Status.PAST
            else -> {
                val span = (date + DAY - goal.createdAt) / DAY
                val elapsed = ((now - goal.createdAt) / DAY).coerceIn(0, maxOf(span, 0))
                val expected = if (span <= 0) goal.target else Math.multiplyExact(goal.target, elapsed) / span
                if (saved < expected) Status.BEHIND else Status.ON_TRACK
            }
        }
    }

    fun line(p: GoalProgress, now: Long, sw: Boolean): String {
        val g = p.goal
        val status = status(g, p.saved, now)
        val head = "${g.name}: ${percent(p.saved, g.target)}% (${Money.display(p.saved)} ${if (sw) "kati ya" else "of"} ${Money.display(g.target)})"
        if (status == Status.DONE) return head + if (sw) ". Lengo limefikiwa." else ". Goal reached."
        val left = Money.display(left(p.saved, g.target))
        val need = need(left(p.saved, g.target), g.targetDate, now)
        val tail = when (status) {
            Status.NO_DATE -> ""
            Status.PAST -> if (sw) " Tarehe ya lengo (${Fmt.day(g.targetDate!!)}) imepita." else " The target date (${Fmt.day(g.targetDate!!)}) has passed."
            else -> if (sw) " Weka ${Money.display(need!!.perMonth)} kwa mwezi (${Money.display(need.perWeek)} kwa wiki) hadi ${Fmt.day(g.targetDate!!)}; ${if (status == Status.BEHIND) "uko nyuma" else "uko kwenye mstari"}."
                else " Put aside ${Money.display(need!!.perMonth)} a month (${Money.display(need.perWeek)} a week) by ${Fmt.day(g.targetDate!!)}; ${if (status == Status.BEHIND) "behind" else "on track"}."
        }
        return head + (if (sw) ", imebaki $left." else ", $left left.") + tail
    }

    /** Answer for the Ask screen: the goal whose name is in the question, else every goal. */
    fun answer(goals: List<GoalProgress>, lower: String, now: Long, sw: Boolean): String {
        if (goals.isEmpty()) return if (sw) "Bado huna lengo la akiba. Liunde kwenye Pesa > Malengo ya akiba." else "You have no savings goals yet. Create one in Money > Savings goals."
        val named = goals.filter { lower.contains(it.goal.name.lowercase()) }
        return (named.ifEmpty { goals }).joinToString("\n") { line(it, now, sw) }
    }

    /** Brief lines only for goals that are behind or past their date. */
    fun briefLines(goals: List<GoalProgress>, now: Long, sw: Boolean): List<Pair<String, String>> = goals
        .filter { status(it.goal, it.saved, now).let { s -> s == Status.BEHIND || s == Status.PAST } }
        .map { p -> val need = need(left(p.saved, p.goal.target), p.goal.targetDate, now)
            ((if (sw) "Lengo ${p.goal.name}: uko nyuma, ${percent(p.saved, p.goal.target)}%" else "Goal ${p.goal.name}: behind, ${percent(p.saved, p.goal.target)}%") to
                (need?.let { if (sw) "${Money.display(it.perMonth)} kwa mwezi" else "${Money.display(it.perMonth)} a month" } ?: "")) }

    suspend fun load(dao: GoalDao): List<GoalProgress> = dao.active().map { GoalProgress(it, dao.saved(it.id)) }
}

object GoalSchema {
    fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS `savings_goal` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `target` INTEGER NOT NULL, `targetDate` INTEGER, `accountId` TEXT, `createdAt` INTEGER NOT NULL, `archivedAt` INTEGER, PRIMARY KEY(`id`), FOREIGN KEY(`accountId`) REFERENCES `finance_account`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT )")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_savings_goal_accountId` ON `savings_goal` (`accountId`)")
        db.execSQL("CREATE TABLE IF NOT EXISTS `goal_entry` (`ledgerId` TEXT NOT NULL, `goalId` TEXT NOT NULL, `taggedAt` INTEGER NOT NULL, PRIMARY KEY(`ledgerId`), FOREIGN KEY(`ledgerId`) REFERENCES `ledger_entry`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT , FOREIGN KEY(`goalId`) REFERENCES `savings_goal`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT )")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_goal_entry_goalId` ON `goal_entry` (`goalId`)")
    }
}
