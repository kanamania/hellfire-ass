package com.hellfire.ass

import com.hellfire.ass.assistant.AskRouting
import com.hellfire.ass.assistant.BrainDump
import com.hellfire.ass.assistant.OwnerCommand
import com.hellfire.ass.insights.*
import com.hellfire.ass.tasks.AssistantTask
import com.hellfire.ass.tasks.TaskTime
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class EverydayLoopTest {
    private val hour = 3_600_000L
    private val day = 24 * hour
    private fun at(y: Int, m: Int, d: Int, h: Int = 9, min: Int = 0) = LocalDate.of(y, m, d).atTime(h, min).atZone(TaskTime.zone).toInstant().toEpochMilli()
    // Tuesday 8 December 2026, 15:00 EAT
    private val now = at(2026, 12, 8, 15)
    private var n = 0
    private fun task(title: String, due: Long, party: String = "OWNER", state: String = "ACTIVE", direction: String = "NONE", source: String = "s${n++}",
        completed: Long? = null, kind: String = "TASK", condition: String? = null) =
        AssistantTask("t${n++}", source, title, due, party = party, evidence = "", state = state, createdAt = 0, updatedAt = 0, completedAt = completed,
            direction = direction, kind = kind, condition = condition)
    private fun message(handle: String, incoming: Boolean, time: Long, text: String = "ok", source: String = "m${n++}", thread: String? = null, name: String = handle) =
        Interaction(handle, name, "WhatsApp", incoming, time, text, source, thread = thread)

    // ---------- 1. Catch-up ----------

    @Test fun `since reads clock times and names in English and Swahili`() {
        assertEquals(at(2026, 12, 8, 14), Catchup.since("what did i miss since 2pm", now))
        assertEquals(at(2026, 12, 8, 14, 30), Catchup.since("what did i miss since 14:30", now))
        assertEquals(at(2026, 12, 8, 6), Catchup.since("what happened since this morning", now))
        assertEquals(at(2026, 12, 7, 0), Catchup.since("what did i miss since yesterday", now))
        assertEquals(at(2026, 12, 8, 6), Catchup.since("nilikosa nini tangu asubuhi", now))
        assertEquals(at(2026, 12, 8, 14), Catchup.since("nilikosa nini tangu saa nane mchana", now))
        assertEquals(at(2026, 12, 7, 18), Catchup.since("what did i miss since 6pm", now)) // 18:00 today is still ahead, so yesterday
        assertNull(Catchup.since("what did i miss", now))
        assertNull(Catchup.since("what did i miss since 2 weeks", now))
    }

    @Test fun `catch-up only lists what happened inside the window and says when nothing did`() {
        val since = at(2026, 12, 8, 12)
        val reply = WaitingItem("n:asha", "Asha", "WhatsApp", at(2026, 12, 8, 13), "Can you call?", "s1", null)
        val due = task("Call the bank", at(2026, 12, 8, 14))
        val digest = Catchup.build(CatchupInputs(since, now, listOf(reply), 12_000, 50_000, 2, emptyList(), listOf(due), emptyList()))
        assertEquals(listOf("Replies owed", "Money", "Came due"), digest.sections.map { it.title })
        assertTrue(digest.headline, digest.headline.startsWith("4 things since"))
        assertTrue(digest.text().contains("Reply to Asha"))
        assertTrue(digest.text().contains("2 payments to confirm"))
        val quiet = Catchup.build(CatchupInputs(since, now, emptyList(), 0, 0, 0, emptyList(), emptyList(), emptyList()))
        assertTrue(quiet.sections.isEmpty()); assertTrue(quiet.headline.startsWith("Nothing new since"))
        assertTrue(Catchup.build(CatchupInputs(since, now, emptyList(), 0, 0, 0, emptyList(), emptyList(), emptyList()), sw = true).headline.startsWith("Hakuna jipya tangu"))
    }

    @Test fun `ask routing sends catch-up weekly review and brain dump phrases`() {
        for (q in listOf("what did i miss", "what did i miss since 2pm", "catch me up", "nilikosa nini", "nimepitwa na nini", "nilikosa nini tangu asubuhi")) {
            assertTrue(q, AskRouting.catchup(q)); assertTrue(q, AskRouting.skipNews(q))
        }
        assertFalse(AskRouting.catchup("what did i spend since monday"))
        assertFalse(AskRouting.catchup("morning brief"))
        for (q in listOf("weekly review", "review my week", "mapitio ya wiki")) assertTrue(q, AskRouting.weekly(q))
        assertFalse(AskRouting.weekly("spending this week"))
        assertEquals("pay Juma tomorrow", BrainDump.text("Brain dump: pay Juma tomorrow"))
        assertEquals("nunua tiles kesho", BrainDump.text("mawazo: nunua tiles kesho"))
        assertNull(BrainDump.text("dump the trash tomorrow"))
    }

    // ---------- 2. Weekly review ----------

    @Test fun `weekly review counts done and slipped tasks and offers one batch reschedule`() {
        val sunday = at(2026, 12, 13, 19)
        val slipped = listOf(task("Send quote", at(2026, 12, 10)), task("Call Dr Mushi", at(2026, 12, 9)))
        val tasks = slipped + listOf(task("Pay rent", at(2026, 12, 11), kind = "BILL"), task("Wait for Asha", at(2026, 12, 9), party = "OTHER"),
            task("Done one", at(2026, 12, 9), state = "DONE", completed = at(2026, 12, 11)), task("Old done", at(2026, 11, 1), state = "DONE", completed = at(2026, 11, 2)),
            task("When I arrive", at(2026, 12, 9), condition = "ARRIVE:kariakoo"))
        assertEquals(setOf("Send quote", "Call Dr Mushi"), WeeklyReview.slipped(tasks, sunday).map { it.title }.toSet())
        val batch = WeeklyReview.proposals(WeeklyReview.slipped(tasks, sunday), sunday)
        assertEquals(2, batch.size)
        val monday = at(2026, 12, 14, 9)
        assertEquals(monday, WeeklyReview.nextWeekStart(sunday))
        assertTrue(batch.all { it is OwnerCommand.TaskAction && it.action == "RESCHEDULE" && it.dueAt == monday && it.taskId != null })
        val bill = task("Internet", sunday + 2 * day, kind = "BILL").copy(amount = 60_000)
        val digest = WeeklyReview.build(WeeklyInputs(sunday, tasks, 400_000, 900_000, emptyList(), emptyList(), listOf(bill),
            WaitingOn(listOf(WaitingItem("n:asha", "Asha", "SMS", sunday - 5 * day, "?", "s", null)), emptyList()), emptyList(), emptyList()))
        assertEquals(listOf("Tasks this week", "Money", "Bills next week", "People"), digest.sections.map { it.title })
        assertTrue(digest.text(), digest.text().contains("Completed: 1"))
        assertTrue(digest.text().contains("Slipped: 2"))
        assertEquals("Weekly review: 2 slipped · 1 done · 1 bill next week", digest.text().lineSequence().first())
        assertEquals(2, digest.slipped.size)
    }

    @Test fun `weekly batch is capped and swahili digest is localised`() {
        val many = (1..30).map { task("Task $it", now - it * hour) }
        assertEquals(WeeklyReview.BATCH_LIMIT, WeeklyReview.proposals(many, now).size)
        val sw = WeeklyReview.build(WeeklyInputs(now, emptyList(), 0, 0, emptyList(), emptyList(), emptyList(), WaitingOn(emptyList(), emptyList()), emptyList(), emptyList()), sw = true)
        assertEquals("Mapitio ya wiki: Wiki tulivu", sw.text().lineSequence().first())
    }

    @Test fun `weekly schedule is the owner's day and hour and never repeats the same day`() {
        val sundayEvening = at(2026, 12, 13, 19, 5)
        assertEquals(sundayEvening, WeeklySchedule.next(7, 19, null, sundayEvening)) // slot just arrived: due now
        assertEquals(at(2026, 12, 20, 19), WeeklySchedule.next(7, 19, "2026-12-13", sundayEvening))
        assertEquals(at(2026, 12, 13, 19), WeeklySchedule.next(7, 19, null, now))
        assertEquals(at(2026, 12, 14, 8), WeeklySchedule.next(1, 8, null, at(2026, 12, 13, 23)))
        assertEquals(at(2026, 12, 20, 19), WeeklySchedule.next(7, 19, null, at(2026, 12, 13, 23, 30))) // missed by hours: next week
        assertEquals(8, WeeklySchedule.hour(3)); assertEquals(21, WeeklySchedule.hour(23)) // quiet hours are never chosen
    }

    // ---------- 3. VIP and focus rules ----------

    @Test fun `quiet hours hold everything except VIP and large amounts and the cap still applies`() {
        assertFalse(Interruptions.allowed(0, 3, quiet = true))
        assertTrue(Interruptions.allowed(0, 3, quiet = true, vip = true))
        assertFalse(Interruptions.allowed(3, 3, quiet = true, vip = true))
        assertTrue(Interruptions.allowed(0, 3, quiet = false))
        assertTrue(VipRules.breaksThrough(true, null, 0))
        assertTrue(VipRules.breaksThrough(false, 250_000, 200_000))
        assertFalse(VipRules.breaksThrough(false, 150_000, 200_000))
        assertFalse(VipRules.breaksThrough(false, 5_000_000, 0)) // amount rule off
    }

    @Test fun `VIP picks only new messages from VIP people and payments over the amount`() {
        val aliases = mapOf("tel:712345678" to "Mama", "tel:755000111" to "Salesman")
        val ids = mapOf("tel:712345678" to "n:mama", "tel:755000111" to "n:salesman")
        val rules = mapOf("n:mama" to PersonRule(vip = true))
        val since = now - 2 * hour
        val interactions = listOf(message("tel:712345678", true, now - hour, name = "Mama"), message("tel:712345678", false, now - hour / 2),
            message("tel:755000111", true, now - hour), message("tel:712345678", true, since - hour))
        val payments = listOf("Selcom" to (300_000L to now - hour), "Shop" to (20_000L to now - hour), "Old" to (900_000L to since - hour))
        val alerts = VipRules.pick(interactions, payments, aliases, ids, rules, 200_000, since, now)
        assertEquals(2, alerts.size)
        assertTrue(alerts.any { it.text == "Message from Mama" }); assertTrue(alerts.any { it.text.startsWith("Large payment: Selcom") })
        assertTrue(VipRules.pick(interactions, payments, aliases, ids, emptyMap(), 0, since, now).isEmpty())
    }

    @Test fun `people rules round trip and drop empty rules`() {
        val rules = mapOf("n:mama" to PersonRule(true, 14), "tel:7123" to PersonRule(false, 0), "n:juma" to PersonRule(false, 30))
        val parsed = PeopleRules.parse(PeopleRules.write(rules))
        assertEquals(mapOf("n:mama" to PersonRule(true, 14), "n:juma" to PersonRule(false, 30)), parsed)
        assertTrue(PeopleRules.parse("garbage\nx\ty").isEmpty())
    }

    // ---------- 4. Cadence and birthdays ----------

    @Test fun `cadence nudges say no message in N weeks and never exceed two a week`() {
        val rules = mapOf("n:mama" to PersonRule(false, 14), "n:juma" to PersonRule(false, 7), "n:asha" to PersonRule(false, 7), "n:fresh" to PersonRule(false, 30))
        fun person(key: String, name: String, last: Long) = Person(key, name, true, emptyMap(), last, 1, 1, setOf("SMS"))
        val people = listOf(person("n:mama", "Mama", now - 5 * 7 * day), person("n:juma", "Juma", now - 3 * 7 * day),
            person("n:asha", "Asha", now - 10 * day), person("n:fresh", "Fresh", now - 2 * day))
        val due = Cadence.overdue(rules, people, emptyMap(), now)
        assertEquals(listOf("Mama", "Juma", "Asha"), due.map { it.name }) // Fresh is within 30 days
        assertEquals("No message with Mama in 5 weeks (calls aren't tracked)", Cadence.text(due[0], false))
        assertEquals("Hakuna ujumbe na Mama kwa wiki 5 (simu hazihesabiwi)", Cadence.text(due[0], true))
        assertEquals(2, Cadence.pick(due, emptySet()).size)
        assertEquals(listOf("Asha", "Mama"), Cadence.pick(due, setOf("n:asha")).map { it.name }) // already nudged stays, then fills
        assertEquals(2, Cadence.pick(due, setOf("n:asha", "n:mama", "n:juma")).size)
    }

    @Test fun `birthdays parse contact dates and show today and tomorrow only`() {
        assertEquals(5 to 12, Cadence.parseBirthday("1990-05-12"))
        assertEquals(5 to 12, Cadence.parseBirthday("--05-12"))
        assertNull(Cadence.parseBirthday("12 May")); assertNull(Cadence.parseBirthday("--13-40"))
        val list = listOf(Cadence.Birthday("Asha", 12, 8), Cadence.Birthday("Juma", 12, 9), Cadence.Birthday("Zawadi", 12, 20))
        val shown = Cadence.upcoming(list, LocalDate.of(2026, 12, 8))
        assertEquals(listOf("Asha" to 0, "Juma" to 1), shown.map { it.first.name to it.second })
        assertEquals("Asha's birthday is today", Cadence.birthdayText(list[0], 0, false))
        assertEquals("Kesho ni siku ya kuzaliwa ya Juma", Cadence.birthdayText(list[1], 1, true))
    }

    // ---------- 5. Suggested times ----------

    @Test fun `suggested hours need enough samples and a clear favourite`() {
        val review = (1..10).map { at(2026, 11, it, 22) } + listOf(at(2026, 11, 12, 20))
        assertEquals(22, SuggestedTimes.busiestHour(review, 18..23))
        assertEquals(22, SuggestedTimes.review(review, 21))
        assertNull(SuggestedTimes.review(review, 22)) // already there
        assertNull(SuggestedTimes.review(review.take(5), 21)) // too few
        val spread = (0..11).map { at(2026, 11, 1 + it, 18 + it % 6) }
        assertNull(SuggestedTimes.busiestHour(spread, 18..23)) // no favourite
        val morning = (1..9).map { at(2026, 11, it, 9, 30) }
        assertEquals(8, SuggestedTimes.brief(morning, 7)) // the hour before the usual first completion
        assertNull(SuggestedTimes.brief(morning, 8))
    }

    // ---------- 6. Brain dump ----------

    @Test fun `brain dump splits clauses and reads tasks cash notes and expiries`() {
        val text = "pay Juma 50000 tomorrow, nimelipa bodaboda 3000 na chakula elfu saba. note that the plot is 20x40; passport expires 3 March 2027, buy tiles"
        val result = BrainDump.parse(text, now)
        val reminders = result.items.filterIsInstance<OwnerCommand.Remind>()
        val cash = result.items.filterIsInstance<OwnerCommand.Cash>().single()
        assertEquals(listOf("bodaboda" to 3000L, "chakula" to 7000L), cash.items)
        assertEquals("EXPENSE", cash.kind)
        assertTrue(reminders.any { it.title.startsWith("pay Juma") && it.dueAt == at(2026, 12, 9) })
        assertTrue(reminders.any { it.title.startsWith("Renew Passport") && it.dueAt > now })
        assertEquals("the plot is 20x40", result.items.filterIsInstance<OwnerCommand.Remember>().single().text)
        assertEquals(listOf("buy tiles"), result.needsDetail) // no time: never guessed
        assertEquals(5, result.items.size + result.needsDetail.size)
    }

    @Test fun `brain dump keeps abbreviations and one cash command together and never guesses a time`() {
        assertEquals(listOf("call Dr. Mushi tomorrow", "buy cement"), BrainDump.clauses("call Dr. Mushi tomorrow. buy cement"))
        val one = BrainDump.parse("log cash soda 1000 na maji 500", now)
        assertEquals(1, one.items.size)
        assertEquals(2, (one.items.single() as OwnerCommand.Cash).items.size)
        val past = BrainDump.parse("pay Juma yesterday", now)
        assertTrue(past.items.isEmpty()); assertEquals(1, past.needsDetail.size)
        val income = BrainDump.parse("received 50000 from Juma", now)
        assertEquals("INCOME", (income.items.single() as OwnerCommand.Cash).kind)
        assertTrue(BrainDump.parse("email a@b.co about hi: hello", now).items.isEmpty()) // drafts stay one-at-a-time in Ask
    }

    // ---------- 7. Promised-to-me ----------

    private val aliases = mapOf("tel:712345678" to "Juma")
    private val ids = mapOf("tel:712345678" to "n:juma")
    private fun promise(due: Long, source: String = "src") = task("Send the quote", due, party = "OTHER", direction = "OWED_TO_ME", source = source)

    @Test fun `a passed promise with no later message from that person is overdue`() {
        val promised = promise(at(2026, 12, 5, 9))
        val said = message("tel:712345678", true, at(2026, 12, 3), "I'll send the quote Friday", source = "src", name = "Juma")
        val found = Promises.overdue(listOf(promised), listOf(said), aliases, ids, now)
        assertEquals(1, found.size); assertEquals("Juma", found.single().name)
        assertEquals("Juma promised: Send the quote (due 5 Dec)", WeeklyReview.promiseText(found.single(), false))
        // within the grace period, not yet
        assertTrue(Promises.overdue(listOf(promised), listOf(said), aliases, ids, at(2026, 12, 5, 12)).isEmpty())
        // far past the window: stop nagging
        assertTrue(Promises.overdue(listOf(promised), listOf(said), aliases, ids, at(2026, 12, 30)).isEmpty())
    }

    @Test fun `a later message from them or a dismissal quiets it and an unbound or owner task is ignored`() {
        val promised = promise(at(2026, 12, 5, 9))
        val said = message("tel:712345678", true, at(2026, 12, 3), source = "src")
        val later = message("tel:712345678", true, at(2026, 12, 5, 14), "Sent it")
        assertTrue(Promises.overdue(listOf(promised), listOf(said, later), aliases, ids, now).isEmpty())
        val other = message("tel:755000111", true, at(2026, 12, 6), "hello")
        assertEquals(1, Promises.overdue(listOf(promised), listOf(said, other), aliases, ids, now).size) // someone else's message is unrelated
        assertTrue(Promises.overdue(listOf(promised), listOf(said), aliases, ids, now, mapOf("promise:${promised.id}" to promised.dueAt)).isEmpty())
        assertTrue(Promises.overdue(listOf(promised), emptyList(), aliases, ids, now).isEmpty()) // cannot be bound to a message
        assertTrue(Promises.overdue(listOf(task("Mine", at(2026, 12, 5))), listOf(said), aliases, ids, now).isEmpty())
    }

    @Test fun `email promises are bound to their thread`() {
        val promised = promise(at(2026, 12, 5, 9))
        val said = message("mail:juma@x.co", true, at(2026, 12, 3), source = "src", thread = "acc:t1")
        val sameHandle = mapOf("mail:juma@x.co" to "Juma")
        val otherThread = message("mail:juma@x.co", true, at(2026, 12, 6), "different topic", thread = "acc:t2")
        assertEquals(1, Promises.overdue(listOf(promised), listOf(said, otherThread), sameHandle, emptyMap(), now).size)
        val sameThread = message("mail:juma@x.co", true, at(2026, 12, 6), "attached", thread = "acc:t1")
        assertTrue(Promises.overdue(listOf(promised), listOf(said, sameThread), sameHandle, emptyMap(), now).isEmpty())
    }
}
