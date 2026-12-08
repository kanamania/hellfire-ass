package com.hellfire.ass.insights

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import com.hellfire.ass.HellFireApp
import com.hellfire.ass.MainActivity
import com.hellfire.ass.R
import com.hellfire.ass.assistant.OwnerCommand
import com.hellfire.ass.finance.Money
import com.hellfire.ass.tasks.AssistantTask
import com.hellfire.ass.tasks.TaskTime
import com.hellfire.ass.ui.Fmt
import com.hellfire.ass.ui.UiLanguage
import java.time.DayOfWeek
import java.time.Instant
import java.time.temporal.TemporalAdjusters

data class WeeklyInputs(val now: Long, val tasks: List<AssistantTask>, val spent: Long, val received: Long, val budgets: List<BudgetStatus>,
    val debts: List<DebtBalance>, val bills: List<AssistantTask>, val waiting: WaitingOn, val quiet: List<Cadence.Quiet>, val promises: List<OverduePromise>)

/** The Sunday-evening look back and forward. Read-only; the one action it offers is a reviewable batch reschedule. */
object WeeklyReview {
    private const val DAY = 86_400_000L
    const val BATCH_LIMIT = 20

    /** Tasks the owner meant to do and did not: active, past due, with no condition and not a bill. */
    fun slipped(tasks: List<AssistantTask>, now: Long): List<AssistantTask> =
        tasks.filter { it.state == "ACTIVE" && it.party == "OWNER" && it.kind == "TASK" && it.condition == null && it.dueAt < now }.sortedBy { it.dueAt }

    /** Monday 09:00 EAT after [now]: the first slot of next week. */
    fun nextWeekStart(now: Long): Long = Instant.ofEpochMilli(now).atZone(TaskTime.zone).toLocalDate().plusDays(1)
        .with(TemporalAdjusters.nextOrSame(DayOfWeek.MONDAY)).atTime(9, 0).atZone(TaskTime.zone).toInstant().toEpochMilli()

    /** One reschedule per slipped task, to be confirmed together. Each is the ordinary task command, so the usual checks apply. */
    fun proposals(slipped: List<AssistantTask>, now: Long): List<OwnerCommand> = slipped.take(BATCH_LIMIT).map {
        OwnerCommand.TaskAction("Weekly review: move to next week", it.title, "RESCHEDULE", nextWeekStart(now), it.id, it.title, proposedAt = now)
    }

    fun build(i: WeeklyInputs, sw: Boolean = false): Digest {
        val sections = mutableListOf<BriefSection>()
        fun section(title: String, lines: List<BriefLine>) { if (lines.isNotEmpty()) sections += BriefSection(title, lines) }
        val weekAgo = i.now - 7 * DAY
        val done = i.tasks.filter { it.completedAt != null && it.completedAt in weekAgo..i.now }
        val slipped = slipped(i.tasks, i.now)
        section(if (sw) "Kazi za wiki" else "Tasks this week", listOfNotNull(
            BriefLine(if (sw) "Zilizokamilika: ${done.size}" else "Completed: ${done.size}", link = "hellfire://tasks"),
            slipped.takeIf { it.isNotEmpty() }?.let { BriefLine(if (sw) "Zilizochelewa: ${it.size}" else "Slipped: ${it.size}", it.take(3).joinToString { t -> t.title.take(40) }, "hellfire://tasks", warn = true) }))
        val budgetLines = i.budgets.filter { it.pace == com.hellfire.ass.widgets.Pace.Over || it.pace == com.hellfire.ass.widgets.Pace.Ahead }.take(4).map {
            BriefLine("${it.category}: ${Money.display(it.spent)} / ${Money.display(it.budget)}", if (it.pace == com.hellfire.ass.widgets.Pace.Over) (if (sw) "juu ya bajeti" else "over budget") else (if (sw) "haraka kuliko mwezi" else "faster than the month"), "hellfire://money", warn = true)
        }
        section(if (sw) "Pesa" else "Money", listOf(BriefLine(if (sw) "Wiki hii: umetumia ${Money.display(i.spent)} · umepokea ${Money.display(i.received)}" else "This week: spent ${Money.display(i.spent)} · received ${Money.display(i.received)}", link = "hellfire://money")) + budgetLines)
        val owed = i.debts.filter { it.balance > 0 && i.now - it.lastAt > 30 * DAY }
        section(if (sw) "Madeni ya zamani" else "Aged debts", owed.take(4).map {
            BriefLine("${it.person}: ${Money.display(it.balance)}", if (sw) "siku ${(i.now - it.lastAt) / DAY} bila mabadiliko" else "${(i.now - it.lastAt) / DAY} days without change", "hellfire://debts", warn = true)
        })
        val nextWeek = i.bills.filter { it.dueAt in i.now..(i.now + 7 * DAY) }
        section(if (sw) "Bili wiki ijayo" else "Bills next week", nextWeek.take(6).map {
            BriefLine(it.title.take(90), listOfNotNull(it.amount?.let(Money::display), Fmt.day(it.dueAt)).joinToString(" · "), "hellfire://task/${it.id}")
        })
        val expiries = i.tasks.filter { it.state == "ACTIVE" && " expires " in it.title && it.dueAt < i.now + 30 * DAY }
        section(if (sw) "Kuisha muda" else "Expiries", expiries.take(4).map { BriefLine(it.title.take(90), Fmt.day(it.dueAt), "hellfire://task/${it.id}") })
        section(if (sw) "Watu na majibu" else "People", i.waiting.iOwe.filter { i.now - it.at > 3 * DAY }.take(4).map {
            BriefLine(if (sw) "Jibu ${it.name}" else "Reply to ${it.name}", "${it.channel} · ${Fmt.age(it.at, i.now)}", "hellfire://waiting", warn = true)
        } + i.quiet.take(Cadence.WEEKLY_CAP).map { BriefLine(Cadence.text(it, sw), link = "hellfire://people") } +
            i.promises.take(3).map { BriefLine(promiseText(it, sw), link = "hellfire://waiting", warn = true) })
        val headline = listOfNotNull(
            slipped.size.takeIf { it > 0 }?.let { if (sw) "$it zimechelewa" else "$it slipped" },
            done.size.takeIf { it > 0 }?.let { if (sw) "$it zimekamilika" else "$it done" },
            nextWeek.size.takeIf { it > 0 }?.let { if (sw) "bili $it wiki ijayo" else "$it bill${if (it == 1) "" else "s"} next week" }).joinToString(" · ")
            .ifEmpty { if (sw) "Wiki tulivu" else "A quiet week" }
        return Digest(if (sw) "Mapitio ya wiki" else "Weekly review", headline, sections, slipped)
    }

    fun promiseText(p: OverduePromise, sw: Boolean) = if (sw) "${p.name} aliahidi: ${p.task.title.take(60)} (ilikuwa ${Fmt.day(p.task.dueAt)})" else "${p.name} promised: ${p.task.title.take(60)} (due ${Fmt.day(p.task.dueAt)})"

    /** Reads everything from this phone; call off the main thread. */
    suspend fun load(app: HellFireApp, now: Long = System.currentTimeMillis()): Digest {
        val dao = app.database.finances()
        val tasks = app.database.tasks().all()
        val interactions = loadInteractions(app, now - 30 * DAY)
        val aliases = loadAliases(app); val identities = loadIdentities(app)
        val waiting = Waiting.compute(interactions.filter { it.at > now - Waiting.WINDOW }, aliases, now, WaitingPrefs.dismissed(app), identities)
        val totals = app.finances.summary(now - 7 * DAY, now + 1)
        val balance = dao.allAccounts().fold(0L) { sum, a -> Math.addExact(sum, dao.balance(a.id)) }
        val open = tasks.filter { it.state == "ACTIVE" || it.state == "REVIEW" }
        val people = People.build(interactions, aliases, identities)
        val day = Instant.ofEpochMilli(now).atZone(TaskTime.zone).toLocalDate()
        return build(WeeklyInputs(now, tasks, totals.expenses, totals.income, Briefs.budgets(app, day), Debts.balances(app.database.debts().all()),
            Recurring.forecast(open, balance, now, 8).due, waiting,
            Cadence.overdue(PeopleRules.all(app), people, aliases.entries.associate { People.personKey(it.key, aliases, identities) to it.value }, now),
            Promises.overdue(tasks, interactions, aliases, identities, now, WaitingPrefs.dismissed(app))), UiLanguage.code == "sw")
    }

    // ---------- Scheduling and notification ----------

    fun enabled(app: HellFireApp) = app.getSharedPreferences("capture", 0).getBoolean("weekly_review", true)
    fun day(app: HellFireApp) = app.getSharedPreferences("capture", 0).getInt("weekly_day", WeeklySchedule.DEFAULT_DAY).coerceIn(1, 7)
    fun hour(app: HellFireApp) = WeeklySchedule.hour(app.getSharedPreferences("capture", 0).getInt("weekly_hour", WeeklySchedule.DEFAULT_HOUR))

    /** Next time the weekly review is due, or null when the owner turned it off. */
    fun nextAt(app: HellFireApp, now: Long): Long? = if (!enabled(app)) null
        else WeeklySchedule.next(day(app), hour(app), app.getSharedPreferences("capture", 0).getString("weekly_shown", null), now)

    /** Posts the review once for the scheduled day. The day is marked first so a failure cannot loop. */
    suspend fun fire(app: HellFireApp, now: Long) {
        if (!enabled(app)) return
        val prefs = app.getSharedPreferences("capture", 0)
        val shown = prefs.getString("weekly_shown", null)
        if (WeeklySchedule.next(day(app), hour(app), shown, now) > now) return
        prefs.edit().putString("weekly_shown", Instant.ofEpochMilli(now).atZone(TaskTime.zone).toLocalDate().toString()).apply()
        val digest = load(app, now)
        val manager = app.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("weekly-review", app.getString(R.string.weekly_channel), NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(app, 78, Intent(app, MainActivity::class.java).setData(Uri.parse("hellfire://brief/week")),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        manager.notify("weekly-review", 78, Notification.Builder(app, "weekly-review").setSmallIcon(R.drawable.ic_hellfire)
            .setContentTitle(app.getString(R.string.weekly_title)).setContentText(digest.headline)
            .setVisibility(Notification.VISIBILITY_PRIVATE).setContentIntent(open).setAutoCancel(true).build())
    }
}

/** A counterpart's explicit promise whose date has passed with nothing from them since. */
data class OverduePromise(val task: AssistantTask, val name: String, val channel: String)

/**
 * "I'll send it Friday" said by someone else (a task with party OTHER and direction OWED_TO_ME). The task is bound to the
 * message it came from: the same person and, for email, the same thread. It is only a suggestion to follow up; nothing closes.
 * A later message from that person (in that thread for email, around the due date for chats) counts as a possible delivery.
 */
object Promises {
    const val GRACE = 12 * 3_600_000L
    const val WINDOW = 14 * 86_400_000L

    fun overdue(tasks: List<AssistantTask>, interactions: List<Interaction>, aliases: Map<String, String>, identities: Map<String, String>,
        now: Long, dismissed: Map<String, Long> = emptyMap()): List<OverduePromise> =
        tasks.filter { it.state == "ACTIVE" && it.party == "OTHER" && it.direction == "OWED_TO_ME" && it.kind == "TASK" && it.condition == null &&
            it.dueAt + GRACE <= now && now - it.dueAt <= WINDOW && (dismissed["promise:${it.id}"] ?: Long.MIN_VALUE) < it.dueAt }.mapNotNull { task ->
            val source = interactions.firstOrNull { it.sourceId == task.sourceId && it.incoming && !it.group } ?: return@mapNotNull null
            val person = People.personKey(source.handle, aliases, identities)
            val replied = interactions.any { m -> m.incoming && m.at > source.at && People.personKey(m.handle, aliases, identities) == person &&
                if (source.thread != null) m.thread == source.thread else m.at >= task.dueAt - 24 * 3_600_000L }
            if (replied) null else OverduePromise(task, aliases[source.handle] ?: Handles.display(source.raw), source.channel)
        }.sortedBy { it.task.dueAt }

    fun dismiss(app: android.content.Context, task: AssistantTask) = WaitingPrefs.dismiss(app, "promise:${task.id}", task.dueAt)
}
