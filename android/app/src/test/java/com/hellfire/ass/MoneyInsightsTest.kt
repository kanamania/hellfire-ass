package com.hellfire.ass

import com.hellfire.ass.assistant.FinanceQuestion
import com.hellfire.ass.finance.FinanceAccount
import com.hellfire.ass.finance.FinanceParser
import com.hellfire.ass.finance.LedgerEntry
import com.hellfire.ass.insights.*
import com.hellfire.ass.insights.MoneyInsights.Ask
import com.hellfire.ass.tasks.AssistantTask
import com.hellfire.ass.tasks.TaskTime
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.LocalDate

class MoneyInsightsTest {
    private val day = 86_400_000L
    private val mpesa = FinanceAccount("a1", "M-Pesa", "MPESA")
    private val selcom = FinanceAccount("a2", "Selcom", "SELCOM")
    private val accounts = listOf(mpesa, selcom)
    private fun at(y: Int, m: Int, d: Int, h: Int = 9, min: Int = 0) = LocalDate.of(y, m, d).atTime(h, min).atZone(TaskTime.zone).toInstant().toEpochMilli()
    private val now = at(2026, 12, 8, 12)
    private var n = 0
    private fun entry(kind: String, amount: Long, time: Long, description: String = "Shop", category: String = "Food", account: String = "a1", group: String? = null, reverses: String? = null) =
        LedgerEntry("e${n++}", account, "k$n", kind, amount, category, description, time, time, group ?: "g$n", reverses)
    /** A payment and its FEE entry, as FinanceRepository.approve posts them. */
    private fun withFee(amount: Long, fee: Long, time: Long, account: String = "a1", kind: String = "EXPENSE"): List<LedgerEntry> {
        val main = entry(kind, -amount, time, "Send", "Family", account)
        return listOf(main, entry("FEE", -fee, time, "Send", "Fees", account, group = main.id))
    }
    private fun data(entries: List<LedgerEntry>, tasks: List<AssistantTask> = emptyList(), debts: List<DebtBalance> = emptyList(), balances: Map<String, Long> = mapOf("a1" to 0L)) =
        MoneyData(entries, accounts, balances, tasks, debts)
    private fun bill(title: String, due: Long, amount: Long?, person: String? = null, monthly: Boolean = true) = AssistantTask("t${n++}", "s", title, due, party = "OWNER", evidence = "",
        state = "ACTIVE", createdAt = 0, updatedAt = 0, amount = amount, kind = "BILL", repeatMonthly = monthly, personKey = person)

    @Test fun `fee report groups by provider and payment kind and ignores reversed fees`() {
        val may = at(2026, 12, 2)
        val reversedFee = withFee(10_000, 300, may)
        val entries = withFee(50_000, 1_000, may) + withFee(20_000, 500, may) + withFee(30_000, 800, may, "a2") + reversedFee +
            entry("ADJUSTMENT", 300, may, reverses = reversedFee[1].id, group = "r") + withFee(5_000, 100, at(2026, 11, 20))
        val r = MoneyInsights.feeReport(entries, accounts, at(2026, 12, 1), at(2027, 1, 1))
        assertEquals(2_300L, r.total)
        assertEquals(3, r.count)
        assertEquals(listOf(FeeLine("MPESA", "EXPENSE", 2, 1_500), FeeLine("SELCOM", "EXPENSE", 1, 800)), r.lines)
        assertTrue(MoneyInsights.feeText(r, "this month", false).contains("TZS 2,300"))
        assertEquals(0, MoneyInsights.feeReport(emptyList(), accounts, 0, now).count)
    }

    @Test fun `a fee-less payment is not a fee and a main entry without fee entry stays out`() {
        val r = MoneyInsights.feeReport(listOf(entry("EXPENSE", -5_000, at(2026, 12, 2))), accounts, 0, now)
        assertEquals(0L, r.total)
    }

    private fun history(count: Int, amount: Long, category: String = "Food", description: String = "Shop") =
        (1..count).map { entry("EXPENSE", -amount, now - (it * 5L + 3) * day, description, category) }

    @Test fun `more than three times the median of enough history is flagged`() {
        val big = entry("EXPENSE", -40_001, now - day, "Mama Ntilie", "Food")
        val list = history(5, 10_000) + big
        val flags = MoneyInsights.flags(list, now)
        assertEquals(1, flags.size)
        assertFalse(flags.single().double)
        assertEquals(10_000L, flags.single().baseline)
        assertEquals(big.id, flags.single().entryId)
    }
    @Test fun `exactly three times, thin history, old history and dismissed entries are not flagged`() {
        assertTrue(MoneyInsights.flags(history(5, 10_000) + entry("EXPENSE", -30_000, now - day, "X", "Food"), now).isEmpty())
        assertTrue(MoneyInsights.flags(history(4, 10_000) + entry("EXPENSE", -90_000, now - day, "X", "Food"), now).isEmpty())
        val old = (1..6).map { entry("EXPENSE", -10_000, now - (100L + it) * day, "Shop", "Food") }
        assertTrue(MoneyInsights.flags(old + entry("EXPENSE", -90_000, now - day, "X", "Food"), now).isEmpty())
        val big = entry("EXPENSE", -90_000, now - day, "X", "Food")
        assertEquals(1, MoneyInsights.flags(history(5, 10_000) + big, now).size)
        assertTrue(MoneyInsights.flags(history(5, 10_000) + big, now, setOf(big.id)).isEmpty())
        // payments older than a week are history, not news
        assertTrue(MoneyInsights.flags(history(5, 10_000) + entry("EXPENSE", -90_000, now - 9 * day, "X", "Food"), now).isEmpty())
    }
    @Test fun `payee history of four wins over a different category median`() {
        val list = history(6, 100_000, "Food", "Other place") + history(4, 5_000, "Food", "Kiosk") + entry("EXPENSE", -20_000, now - day, "Kiosk", "Food")
        assertEquals(1, MoneyInsights.flags(list, now).size)
    }
    @Test fun `same amount and payee within ten minutes is a double charge, eleven minutes is not`() {
        val t = now - 3_600_000L
        val a = entry("EXPENSE", -7_500, t, "Netflix", "Other")
        val b = entry("EXPENSE", -7_500, t + 9 * 60_000L, "Netflix", "Other")
        val flags = MoneyInsights.flags(listOf(a, b), now)
        assertEquals(1, flags.size)
        assertTrue(flags.single().double)
        assertEquals(b.id, flags.single().entryId)
        assertTrue(MoneyInsights.flags(listOf(a, entry("EXPENSE", -7_500, t + 11 * 60_000L, "Netflix", "Other")), now).isEmpty())
        assertTrue(MoneyInsights.flags(listOf(a, entry("EXPENSE", -7_600, t + 60_000L, "Netflix", "Other")), now).isEmpty())
    }

    private fun salaryEntries() = listOf(at(2026, 9, 25), at(2026, 10, 25), at(2026, 11, 25)).map { entry("INCOME", 900_000, it, "Salary DTB", "Income") }

    @Test fun `envelope divides what is left after bills by the days to payday`() {
        val income = Recurring.detect(salaryEntries(), now, "INCOME")
        val bills = listOf(bill("LUKU", at(2026, 12, 12), 50_000), bill("Rent", at(2026, 12, 20), 200_000), bill("Next month", at(2027, 1, 5), 99_000), bill("No amount", at(2026, 12, 15), null))
        val e = MoneyInsights.envelope(now, data(emptyList(), bills, balances = mapOf("a1" to 400_000L, "a2" to 150_000L)), income)!!
        assertEquals(17, e.days)
        assertEquals(250_000L, e.bills)
        assertEquals(1, e.unpricedBills)
        assertEquals(300_000L / 17, e.perDay)
        assertEquals(300_000L % 17, e.remainder)
        assertEquals(0L, e.shortfall)
        assertEquals(listOf("M-Pesa", "Selcom"), e.accounts)
        assertTrue(MoneyInsights.envelopeText(e, false).contains("TZS 17,647"))
    }
    @Test fun `envelope reports a shortfall instead of a negative daily amount`() {
        val income = Recurring.detect(salaryEntries(), now, "INCOME")
        val e = MoneyInsights.envelope(now, data(emptyList(), listOf(bill("Rent", at(2026, 12, 20), 200_000)), balances = mapOf("a1" to 50_000L)), income)!!
        assertEquals(0L, e.perDay)
        assertEquals(150_000L, e.shortfall)
        assertTrue(MoneyInsights.envelopeText(e, false).contains("short by TZS 150,000"))
        val negative = MoneyInsights.envelope(now, data(emptyList(), balances = mapOf("a1" to -10_000L)), income)!!
        assertEquals(10_000L, negative.shortfall)
    }
    @Test fun `no salary or a salary already due gives no envelope`() {
        assertNull(MoneyInsights.envelope(now, data(emptyList()), emptyList()))
        assertNull(MoneyInsights.envelope(at(2026, 12, 26), data(emptyList()), Recurring.detect(salaryEntries(), at(2026, 12, 26), "INCOME")))
        assertTrue(MoneyInsights.envelopeText(null, true).contains("mshahara"))
    }
    @Test fun `payday tomorrow still counts as one day`() {
        val income = Recurring.detect(salaryEntries(), at(2026, 12, 24, 12), "INCOME")
        val e = MoneyInsights.envelope(at(2026, 12, 24, 12), data(emptyList(), balances = mapOf("a1" to 7_000L)), income)!!
        assertEquals(1, e.days)
        assertEquals(7_000L, e.perDay)
    }

    @Test fun `route advice needs three of your own fees per provider and two providers`() {
        val mp = (1..3).flatMap { withFee(60_000, 1_000, at(2026, 11, it + 1)) }
        val sc = (1..3).flatMap { withFee(70_000, 500, at(2026, 11, it + 1), "a2") }
        val advice = MoneyInsights.routeAdvice(mp + sc, accounts)
        assertEquals(1, advice.size)
        assertEquals(50_000L, advice.single().from)
        assertEquals(199_999L, advice.single().to)
        assertEquals(listOf("SELCOM" to 500L, "MPESA" to 1_000L), advice.single().options.map { it.provider to it.medianFee })
        // two Selcom samples are not enough
        assertTrue(MoneyInsights.routeAdvice(mp + sc.take(4), accounts).isEmpty())
        // different bands do not mix
        assertTrue(MoneyInsights.routeAdvice(mp + (1..3).flatMap { withFee(300_000, 500, at(2026, 11, it + 1), "a2") }, accounts).isEmpty())
        assertTrue(MoneyInsights.routeText(emptyList(), false).contains("Not enough"))
        assertTrue(MoneyInsights.routeText(advice, false).contains("SELCOM TZS 500 (3x)"))
    }

    @Test fun `LUKU estimate uses your top-up amounts and intervals`() {
        val luku = listOf(at(2026, 10, 1) to 20_000L, at(2026, 10, 11) to 20_000L, at(2026, 10, 21) to 20_000L, at(2026, 11, 30) to 40_000L)
            .map { entry("EXPENSE", -it.second, it.first, "LUKU token", "Utilities") }
        val c = MoneyInsights.cycles(luku, now).single()
        assertEquals("LUKU", c.kind)
        assertEquals(10L, c.intervalDays)
        assertEquals(20_000L, c.amount)
        // last top-up was double the usual, so it lasts about twice the usual gap
        assertEquals(at(2026, 11, 30) + 20 * day, c.nextAt)
        assertTrue(MoneyInsights.cycleText(c, false).contains("estimate"))
        assertTrue(MoneyInsights.cycleText(c, true).contains("makadirio"))
    }
    @Test fun `bill cycles need three payments and a plausible rhythm, and other kinds use the usual gap`() {
        assertTrue(MoneyInsights.cycles(listOf(at(2026, 10, 1), at(2026, 10, 11)).map { entry("EXPENSE", -20_000, it, "LUKU", "Utilities") }, now).isEmpty())
        // two top-ups on one day make no interval
        assertTrue(MoneyInsights.cycles(listOf(at(2026, 10, 1), at(2026, 10, 1, 10), at(2026, 10, 1, 11)).map { entry("EXPENSE", -20_000, it, "LUKU", "Utilities") }, now).isEmpty())
        val school = listOf(at(2026, 1, 10), at(2026, 5, 10), at(2026, 9, 10)).map { entry("EXPENSE", -500_000, it, "School fees Term", "Family") }
        val c = MoneyInsights.cycles(school, now).single()
        assertEquals("SCHOOL", c.kind)
        assertEquals(at(2026, 9, 10) + 123 * day, c.nextAt)
        assertEquals(MoneyInsights.BillKind.WATER, MoneyInsights.billKind("DAWASA Dar water"))
        assertEquals(MoneyInsights.BillKind.TAX, MoneyInsights.billKind("TRA control number payment"))
        assertEquals(MoneyInsights.BillKind.TV_NET, MoneyInsights.billKind("DStv Compact"))
        assertNull(MoneyInsights.billKind("Rent kodi"))
    }

    @Test fun `a group is a person with a monthly bill and a running balance`() {
        val debts = listOf(DebtBalance("VICOBA Umoja", 120_000, 0, null, "p1"), DebtBalance("Juma", 5_000, 0, null, "p2"))
        val tasks = listOf(bill("Kibati monthly", at(2026, 12, 28), 30_000, "p1"), bill("Mchango harusi", at(2026, 12, 30), 20_000))
        val g = MoneyInsights.groups(tasks, debts)
        assertEquals(listOf("Mchango harusi", "VICOBA Umoja"), g.map { it.name })
        assertEquals(GroupContribution("VICOBA Umoja", 30_000, at(2026, 12, 28), 120_000), g.last())
        assertEquals(0L, g.first().contributed)
        assertTrue(MoneyInsights.groupText(g, false).contains("contributed TZS 120,000"))
        assertTrue(MoneyInsights.groupText(emptyList(), true).contains("kikundi"))
    }

    @Test fun `ask routing in English and Swahili`() {
        val fees = listOf("fees this month", "how much did i pay in fees", "ada mwezi huu", "makato ya mwezi huu", "tozo za wiki hii")
        for (q in fees) assertEquals(q, Ask.FEES, MoneyInsights.route(q))
        assertNull(MoneyInsights.route("spending on fees this month"))
        assertNull(MoneyInsights.route("school fees reminder"))
        assertNull(MoneyInsights.route("matumizi ya ada mwezi huu"))
        assertEquals(Ask.CHEAPER, MoneyInsights.route("what is the cheaper way to send 50000"))
        assertEquals(Ask.CHEAPER, MoneyInsights.route("njia nafuu ya kutuma pesa"))
        assertEquals(Ask.UNUSUAL, MoneyInsights.route("any unusual payments"))
        assertEquals(Ask.UNUSUAL, MoneyInsights.route("was i charged twice"))
        assertEquals(Ask.UNUSUAL, MoneyInsights.route("malipo yasiyo ya kawaida"))
        assertEquals(Ask.ENVELOPE, MoneyInsights.route("how much can i spend per day until payday"))
        assertEquals(Ask.ENVELOPE, MoneyInsights.route("safe daily spend"))
        assertEquals(Ask.ENVELOPE, MoneyInsights.route("naweza kutumia kiasi gani hadi mshahara"))
        assertEquals(Ask.LUKU, MoneyInsights.route("when will my luku run out"))
        assertEquals(Ask.LUKU, MoneyInsights.route("umeme utaisha lini"))
        assertNull(MoneyInsights.route("spent on umeme last month"))
        assertEquals(Ask.GROUPS, MoneyInsights.route("vicoba contributions"))
        assertEquals(Ask.GROUPS, MoneyInsights.route("michango ya kikundi"))
        assertNull(MoneyInsights.route("spending today"))
        assertNull(MoneyInsights.route("tasks tomorrow"))
        assertTrue(com.hellfire.ass.assistant.AskRouting.skipNews("ada mwezi huu"))
    }
    @Test fun `answers in both languages use the same figures`() {
        val entries = withFee(50_000, 1_000, at(2026, 12, 2))
        val d = data(entries)
        assertTrue(MoneyInsights.answer(Ask.FEES, d, "fees this month", now, false).contains("TZS 1,000"))
        val sw = MoneyInsights.answer(Ask.FEES, d, "ada mwezi huu", now, true)
        assertTrue(sw, sw.contains("Ada ulizolipa") && sw.contains("TZS 1,000"))
        assertTrue(MoneyInsights.answer(Ask.UNUSUAL, d, "unusual", now, false).startsWith("Nothing unusual"))
        assertTrue(MoneyInsights.answer(Ask.LUKU, d, "luku", now, false).contains("Not enough"))
    }
    @Test fun `brief lines are quiet and only appear with something to say`() {
        assertTrue(MoneyInsights.briefLines(data(emptyList()), now, emptyList(), false).isEmpty())
        val lines = MoneyInsights.briefLines(data(withFee(50_000, 1_000, at(2026, 12, 2))), now, emptyList(), false)
        assertEquals("Fees this month: TZS 1,000", lines.single().first)
    }

    @Test fun `airtime bundle and cash-out questions find their categories`() {
        val categories = listOf("Food", "Airtime", "Cash-out")
        val q = FinanceQuestion.parse("airtime spending this month", Instant.ofEpochMilli(now), accounts, categories)
        assertEquals("Airtime", q.category)
        assertEquals("Airtime", FinanceQuestion.parse("matumizi ya vifurushi mwezi huu", Instant.ofEpochMilli(now), accounts, categories).category)
        assertEquals("Cash-out", FinanceQuestion.parse("cash-out spending this month", Instant.ofEpochMilli(now), accounts, categories).category)
        assertEquals("Cash-out", FinanceQuestion.parse("withdrawals this month", Instant.ofEpochMilli(now), accounts, categories).category)
        assertTrue(FinanceQuestion.isQuestion("airtime this month"))
        assertTrue(FinanceQuestion.isQuestion("kutoa pesa mwezi huu"))
    }
    @Test fun `wording suggests airtime and cash-out only for outgoing payments`() {
        assertEquals("Airtime", FinanceParser.categoryHint("EXPENSE", "Umenunua kifurushi cha Tsh 5,000"))
        assertEquals("Airtime", FinanceParser.categoryHint("EXPENSE", "You bought airtime TZS 1,000"))
        assertEquals("Cash-out", FinanceParser.categoryHint("EXPENSE", "Withdrawal of TZS 50,000 from agent"))
        assertNull(FinanceParser.categoryHint("INCOME", "Received airtime TZS 1,000"))
        assertNull(FinanceParser.categoryHint("EXPENSE", "Paid TZS 3,000 to Cafe"))
    }
    @Test fun `GePG control numbers become the reference`() {
        assertEquals("991234567890", FinanceParser.parse("CRDB", "Umelipa TZS 150,000 kwa TRA. Control number 991234567890. Karibu CRDB")?.reference)
        assertEquals("991234567890", FinanceParser.parse("NMB", "Paid TZS 150,000 to TRA, Namba ya malipo 991234567890")?.reference)
        assertNull(FinanceParser.parse("NMB", "Paid TZS 150,000 to TRA. Control the spend")?.reference)
    }
}
