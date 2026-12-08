package com.hellfire.ass.insights

import com.hellfire.ass.HellFireApp
import com.hellfire.ass.assistant.OwnerCommand
import com.hellfire.ass.finance.Money
import com.hellfire.ass.tasks.AssistantTask
import com.hellfire.ass.tasks.SwahiliTime
import com.hellfire.ass.tasks.TaskTime
import com.hellfire.ass.ui.Fmt
import com.hellfire.ass.ui.UiLanguage
import java.time.Instant
import java.time.LocalTime
import kotlinx.coroutines.flow.first

/** A short report made of brief sections: the catch-up and the weekly review. [slipped] feeds the one-tap reschedule. */
data class Digest(val title: String, val headline: String, val sections: List<BriefSection>, val slipped: List<AssistantTask> = emptyList()) {
    fun text(): String = "$title: $headline\n" + sections.joinToString("\n") { s ->
        "${s.title}:\n" + s.lines.joinToString("\n") { "- " + it.text + (it.detail?.let { d -> " ($d)" } ?: "") }
    }
}

data class CatchupInputs(val since: Long, val now: Long, val replies: List<WaitingItem>, val spent: Long, val received: Long, val toConfirm: Int,
    val flags: List<SpendFlag>, val due: List<AssistantTask>, val gaps: List<CaptureGap>)

/** "What did I miss?": what changed since the owner last looked, or since a time they name. */
object Catchup {
    private val ask = Regex("\\b(what did i miss|what have i missed|what i missed|catch me up|catch-?up|what(?:'s| is| has) happened since|what(?:'s| is) new since|" +
        "nilikosa nini|nimekosa nini|nimepitwa na nini|nimepitwa na nini|yaliyotokea tangu|kimetokea nini tangu|kuna nini kipya tangu)\\b")
    fun asks(lower: String) = ask.containsMatchIn(lower)

    private val clock = Regex("\\bsince\\s+(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm)?\\b")

    /** The start time named in "since 2pm", "since 14:00", "since this morning", "tangu asubuhi", "tangu saa nane mchana"; null if none. */
    fun since(lower: String, now: Long): Long? {
        val today = Instant.ofEpochMilli(now).atZone(TaskTime.zone).toLocalDate()
        fun at(time: LocalTime): Long = today.atTime(time).atZone(TaskTime.zone).toInstant().toEpochMilli().let { if (it > now) it - 86_400_000L else it }
        clock.find(lower)?.let { m ->
            if (m.groupValues[2].isEmpty() && m.groupValues[3].isEmpty()) return null
            var hour = m.groupValues[1].toInt()
            if (m.groupValues[3] == "pm" && hour < 12) hour += 12
            if (m.groupValues[3] == "am" && hour == 12) hour = 0
            val minute = m.groupValues[2].ifEmpty { "0" }.toInt()
            if (hour > 23 || minute > 59) return null
            return at(LocalTime.of(hour, minute))
        }
        if (Regex("\\b(since|tangu)\\s+(yesterday|jana)\\b").containsMatchIn(lower)) return today.minusDays(1).atStartOfDay(TaskTime.zone).toInstant().toEpochMilli()
        if (Regex("\\b(since|tangu)\\s+(this\\s+)?(morning|asubuhi)\\b").containsMatchIn(lower)) return at(LocalTime.of(6, 0))
        if (Regex("\\b(since|tangu)\\s+(this\\s+)?(afternoon|noon|lunch|mchana)\\b").containsMatchIn(lower)) return at(LocalTime.of(12, 0))
        if (Regex("\\b(since|tangu)\\s+(this\\s+)?(evening|jioni)\\b").containsMatchIn(lower)) return at(LocalTime.of(17, 0))
        if (lower.contains("tangu")) SwahiliTime.find(lower.substringAfter("tangu"))?.let { return at(it) }
        return null
    }

    fun build(i: CatchupInputs, sw: Boolean = false): Digest {
        val sections = mutableListOf<BriefSection>()
        fun section(title: String, lines: List<BriefLine>) { if (lines.isNotEmpty()) sections += BriefSection(title, lines) }
        section(if (sw) "Majibu unayodaiwa" else "Replies owed", i.replies.sortedByDescending { it.at }.take(6).map {
            BriefLine(if (sw) "Jibu ${it.name}" else "Reply to ${it.name}", "${it.channel} · ${Fmt.age(it.at, i.now)}", "hellfire://waiting", warn = i.now - it.at > 86_400_000L)
        })
        val money = buildList {
            if (i.spent > 0 || i.received > 0) add(BriefLine(if (sw) "Umetumia ${Money.display(i.spent)} · umepokea ${Money.display(i.received)}" else "Spent ${Money.display(i.spent)} · received ${Money.display(i.received)}", link = "hellfire://money"))
            if (i.toConfirm > 0) add(BriefLine(if (sw) "Malipo ${i.toConfirm} yanasubiri uthibitisho" else if (i.toConfirm == 1) "1 payment to confirm" else "${i.toConfirm} payments to confirm", link = "hellfire://money/review"))
            i.flags.take(3).forEach { add(BriefLine(MoneyInsights.flagText(it, sw), link = "hellfire://money", warn = true)) }
        }
        section(if (sw) "Pesa" else "Money", money)
        section(if (sw) "Yaliyoiva" else "Came due", i.due.sortedBy { it.dueAt }.take(8).map {
            BriefLine(Fmt.dayTime(it.dueAt) + " · " + it.title.take(90), if (it.dueAt < i.now) (if (sw) "imechelewa" else "overdue") else null, "hellfire://task/${it.id}", warn = it.dueAt < i.now)
        })
        section(if (sw) "Ukusanyaji" else "Capture", i.gaps.map { BriefLine(it.message, link = "hellfire://settings/permissions", warn = true) })
        val count = i.replies.size + i.toConfirm + i.flags.size + i.due.size + i.gaps.size
        val since = Fmt.dayTime(i.since)
        val headline = when {
            count == 0 -> if (sw) "Hakuna jipya tangu $since." else "Nothing new since $since."
            sw -> "Mambo $count tangu $since"
            else -> "$count thing${if (count == 1) "" else "s"} since $since"
        }
        return Digest(if (sw) "Ulichokosa" else "What you missed", headline, sections)
    }

    /** Reads everything from this phone; call off the main thread. [since] defaults to the last time the owner left the app. */
    suspend fun load(app: HellFireApp, since: Long? = null, now: Long = System.currentTimeMillis()): Digest {
        val from = (since ?: AppPresence.awaySince ?: AppPresence.lastSeen(app, now)).coerceIn(now - 14 * 86_400_000L, now)
        val sw = UiLanguage.code == "sw"
        val waiting = Waiting.compute(loadInteractions(app, now - Waiting.WINDOW), loadAliases(app), now, WaitingPrefs.dismissed(app), loadIdentities(app))
        val totals = app.finances.summary(from, now + 1)
        val money = runCatching { MoneyInsights.load(app) }.getOrNull()
        val flags = money?.let { d -> MoneyInsights.flags(d.entries, now, d.dismissed).filter { it.at >= from } }.orEmpty()
        val toConfirm = app.database.finances().candidates().first().count { it.occurredAt >= from }
        return build(CatchupInputs(from, now, waiting.iOwe.filter { it.at >= from }, totals.expenses, totals.income, toConfirm, flags,
            app.database.tasks().period(from, now), CaptureGaps.check(app, now)), sw)
    }
}
