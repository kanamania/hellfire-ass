package com.hellfire.ass.insights

import android.content.Context
import com.hellfire.ass.HellFireApp
import com.hellfire.ass.assistant.FinanceQuestion
import com.hellfire.ass.assistant.QueryDates
import androidx.room.withTransaction
import com.hellfire.ass.contacts.ContactChoice
import com.hellfire.ass.contacts.ContactLinks
import com.hellfire.ass.data.EventDatabase
import com.hellfire.ass.communications.ActionAudit
import com.hellfire.ass.finance.FinanceAccount
import com.hellfire.ass.finance.GoalProgress
import com.hellfire.ass.finance.SavingsGoals
import com.hellfire.ass.finance.LedgerEntry
import com.hellfire.ass.finance.Money
import com.hellfire.ass.tasks.AssistantTask
import com.hellfire.ass.tasks.TaskTime
import com.hellfire.ass.ui.Fmt
import com.hellfire.ass.ui.UiLanguage
import java.time.Instant
import java.time.YearMonth

/** What the money insights read: confirmed ledger entries, accounts with balances, bills, debts. Nothing here writes. */
data class MoneyData(val entries: List<LedgerEntry>, val accounts: List<FinanceAccount>, val balances: Map<String, Long>,
    val tasks: List<AssistantTask>, val debts: List<DebtBalance>, val dismissed: Set<String> = emptySet(), val goals: List<GoalProgress> = emptyList())

data class FeeLine(val provider: String, val kind: String, val count: Int, val total: Long)
data class FeeReport(val total: Long, val count: Int, val lines: List<FeeLine>)
data class SpendFlag(val entryId: String, val double: Boolean, val label: String, val amount: Long, val baseline: Long, val at: Long)
data class Envelope(val days: Int, val payday: Long, val balance: Long, val bills: Long, val unpricedBills: Int, val perDay: Long, val remainder: Long,
    val shortfall: Long, val accounts: List<String>)
data class RouteOption(val provider: String, val medianFee: Long, val samples: Int)
data class RouteAdvice(val kind: String, val from: Long, val to: Long?, val options: List<RouteOption>)
data class BillCycle(val kind: String, val count: Int, val amount: Long, val intervalDays: Long, val lastAt: Long, val nextAt: Long)
data class GroupContribution(val name: String, val monthly: Long?, val nextAt: Long?, val contributed: Long)

object MoneyInsights {
    private const val DAY = 86_400_000L
    private const val PREFS = "money-flags"
    private val generic = setOf("expense", "income", "transfer", "refund", "fee", "payment", "other", "")

    // ---------- Ask routing ----------

    enum class Ask { FEES, CHEAPER, UNUSUAL, ENVELOPE, LUKU, GROUPS, NEW_GROUP, GOALS }

    private val cheaper = Regex("\\b(cheaper|cheapest|cheap way|nafuu|rahisi zaidi|gharama ndogo)\\b")
    private val unusual = Regex("\\b(unusual|suspicious|double[- ]charg\\w*|charged twice|duplicate charges?|(?:isiyo|yasiyo|zisizo) (?:ya|za) kawaida|mara mbili)\\b")
    private val envelope = Regex("\\b(safe (?:daily )?spend\\w*|daily (?:spend|spending|budget)|until (?:pay ?day|salary)|before (?:pay ?day|salary)|pay ?day|hadi mshahara|kabla ya mshahara|naweza kutumia|kiasi gani kwa siku)\\b")
    private val luku = Regex("\\b(luku|umeme|electricity|tanesco)\\b")
    private val lukuWhen = Regex("\\b(run out|runs out|last|lini|itaisha|kuisha|ukiisha|when|next top-?up)\\b")
    private val groups = Regex("\\b(vicoba|kibati|mchango|michango|upatu|kikundi|vikundi|sacco|group contributions?)\\b")
    private val goals = Regex("\\b(goals?|savings? (?:goals?|target)|malengo|lengo|akiba)\\b")
    private val feeWords = Regex("\\b(fees?|ada|makato|tozo|charges)\\b")
    private val notFees = Regex("\\bschool fees?\\b|\\bada ya shule\\b")

    private val startVerb = Regex("\\b(anzisha|anzishe|unda|fungua|ongeza|new|create|add|start|open)\\b")
    /** "anzisha kikundi", "new vicoba group": the owner wants the create-group form, not a list of groups. */
    fun wantsNewGroup(lower: String) = startVerb.containsMatchIn(lower) && groups.containsMatchIn(lower) && lower.none(Char::isDigit)

    /** Which money-insight question this is, or null. Spending questions that merely mention fees keep their normal route. */
    fun route(lower: String): Ask? = when {
        unusual.containsMatchIn(lower) -> Ask.UNUSUAL
        cheaper.containsMatchIn(lower) -> Ask.CHEAPER
        envelope.containsMatchIn(lower) -> Ask.ENVELOPE
        luku.containsMatchIn(lower) && lukuWhen.containsMatchIn(lower) && !FinanceQuestion.isQuestion(lower) -> Ask.LUKU
        wantsNewGroup(lower) -> Ask.NEW_GROUP
        groups.containsMatchIn(lower) && !FinanceQuestion.isQuestion(lower) -> Ask.GROUPS
        goals.containsMatchIn(lower) && !FinanceQuestion.isQuestion(lower) -> Ask.GOALS
        feeWords.containsMatchIn(lower) && !notFees.containsMatchIn(lower) && !FinanceQuestion.isQuestion(lower) -> Ask.FEES
        else -> null
    }

    // ---------- Fees by provider and kind ----------

    private fun payee(e: LedgerEntry) = e.description.lineSequence().first().trim().replace(Regex("\\s+"), " ").lowercase()

    private fun live(entries: List<LedgerEntry>): List<LedgerEntry> {
        val reversed = entries.mapNotNull { it.reversesId }.toSet()
        return entries.filter { it.reversesId == null && it.id !in reversed }
    }

    private fun providerOf(e: LedgerEntry, accounts: Map<String, FinanceAccount>) =
        accounts[e.accountId]?.let { if (it.provider == "MANUAL") it.label else it.provider } ?: "?"

    /** Fee entries posted by approval ([FinanceRepository.approve]) with the kind of the payment they belong to. */
    private fun fees(entries: List<LedgerEntry>, accounts: List<FinanceAccount>): List<Triple<String, String, LedgerEntry>> {
        val byId = entries.associateBy { it.id }
        val acc = accounts.associateBy { it.id }
        return live(entries).filter { it.kind == "FEE" }.map { Triple(providerOf(it, acc), byId[it.groupId]?.kind ?: "OTHER", it) }
    }

    fun feeReport(entries: List<LedgerEntry>, accounts: List<FinanceAccount>, start: Long, end: Long): FeeReport {
        val lines = fees(entries, accounts).filter { it.third.occurredAt in start until end }
            .groupBy { it.first to it.second }.map { (key, list) ->
                FeeLine(key.first, key.second, list.size, list.fold(0L) { s, t -> Math.subtractExact(s, t.third.amount) })
            }.sortedWith(compareByDescending<FeeLine> { it.total }.thenBy { it.provider })
        return FeeReport(lines.fold(0L) { s, l -> Math.addExact(s, l.total) }, lines.sumOf { it.count }, lines)
    }

    private fun kindLabel(kind: String, sw: Boolean) = when (kind) {
        "EXPENSE" -> if (sw) "kutuma/kulipa" else "sending/paying"
        "INCOME" -> if (sw) "kupokea" else "receiving"
        "OWN_TRANSFER" -> if (sw) "uhamisho" else "transfers"
        else -> if (sw) "nyingine" else "other"
    }

    fun feeText(r: FeeReport, period: String, sw: Boolean): String =
        if (r.count == 0) (if (sw) "Hakuna ada zilizothibitishwa $period." else "No confirmed fees $period.")
        else (if (sw) "Ada ulizolipa $period: ${Money.display(r.total)} (mara ${r.count})." else "Fees you paid $period: ${Money.display(r.total)} (${r.count} times).") +
            r.lines.joinToString("") { "\n${it.provider} · ${kindLabel(it.kind, sw)}: ${Money.display(it.total)} (${it.count})" }

    // ---------- Unusual spend and double charge ----------

    /** Spending of the last [recentDays] days that is over 3x its 90-day median (needs history) or repeats an equal payment within 10 minutes. */
    fun flags(entries: List<LedgerEntry>, now: Long, dismissed: Set<String> = emptySet(), recentDays: Int = 7): List<SpendFlag> {
        val spend = live(entries).filter { it.kind == "EXPENSE" && it.occurredAt <= now }
        val result = mutableListOf<SpendFlag>()
        for (e in spend.filter { it.occurredAt > now - recentDays * DAY && it.id !in dismissed }) {
            val amount = Math.absExact(e.amount)
            val who = payee(e)
            val twin = who !in generic && spend.any { o -> o.id != e.id && o.groupId != e.groupId && Math.absExact(o.amount) == amount && payee(o) == who &&
                Math.abs(o.occurredAt - e.occurredAt) <= 10 * 60_000L && (o.occurredAt < e.occurredAt || (o.occurredAt == e.occurredAt && o.id < e.id)) }
            if (twin) { result += SpendFlag(e.id, true, e.description.lineSequence().first().trim().take(60), amount, amount, e.occurredAt); continue }
            val before = spend.filter { it.id != e.id && it.occurredAt < e.occurredAt && it.occurredAt >= e.occurredAt - 90 * DAY }
            val byPayee = if (who in generic) emptyList() else before.filter { payee(it) == who }
            val history = if (byPayee.size >= MIN_PAYEE) byPayee else if (e.category !in generic) before.filter { it.category == e.category } else emptyList()
            if (history.size < (if (byPayee.size >= MIN_PAYEE) MIN_PAYEE else MIN_CATEGORY)) continue
            val median = history.map { Math.absExact(it.amount) }.sorted().let { it[it.size / 2] }
            if (median > 0 && amount > Math.multiplyExact(median, 3L))
                result += SpendFlag(e.id, false, e.description.lineSequence().first().trim().take(60), amount, median, e.occurredAt)
        }
        return result.sortedByDescending { it.at }
    }
    private const val MIN_PAYEE = 4
    private const val MIN_CATEGORY = 5

    fun flagText(f: SpendFlag, sw: Boolean) = if (f.double) (if (sw) "${f.label}: ${Money.display(f.amount)} imelipwa mara mbili ndani ya dakika 10. Angalia kama ni sahihi." else "${f.label}: ${Money.display(f.amount)} charged twice within 10 minutes. Worth checking.")
        else if (sw) "${f.label}: ${Money.display(f.amount)} ni zaidi ya mara 3 ya kawaida yako (${Money.display(f.baseline)})." else "${f.label}: ${Money.display(f.amount)} is over 3 times your usual (${Money.display(f.baseline)})."

    fun dismissed(context: Context): Set<String> = context.getSharedPreferences(PREFS, 0).getStringSet("dismissed", emptySet())!!.toSet()
    fun dismiss(context: Context, entryId: String) {
        context.getSharedPreferences(PREFS, 0).edit().putStringSet("dismissed", dismissed(context) + entryId).apply()
    }

    // ---------- Salary-day envelope ----------

    /**
     * (balance of every account − bills due before payday) / days to payday, in whole shillings with the remainder kept.
     * Payday is the next date of the largest monthly income found by [Recurring.detect]; null without one, or when it is already due.
     */
    fun envelope(now: Long, data: MoneyData, income: List<RecurringPayment>): Envelope? {
        val salary = income.filter { it.amount > 0 }.maxByOrNull { it.amount }?.takeIf { it.nextAt > now } ?: return null
        val days = ((salary.nextAt - now + DAY - 1) / DAY).toInt().coerceAtLeast(1)
        val due = data.tasks.filter { it.kind == "BILL" && it.state == "ACTIVE" && it.dueAt < salary.nextAt }
        val bills = due.fold(0L) { s, t -> Math.addExact(s, t.amount ?: 0) }
        val balance = data.balances.values.fold(0L) { s, b -> Math.addExact(s, b) }
        val free = Math.subtractExact(balance, bills)
        return Envelope(days, salary.nextAt, balance, bills, due.count { it.amount == null },
            if (free > 0) free / days else 0, if (free > 0) free % days else 0, if (free < 0) Math.negateExact(free) else 0,
            data.accounts.filter { it.id in data.balances }.map { it.label })
    }

    fun envelopeText(e: Envelope?, sw: Boolean): String = when {
        e == null -> if (sw) "Sijaona mshahara wa kila mwezi uliorudiwa miezi mitatu, au unastahili sasa, kwa hiyo siwezi kukadiria kiasi cha kila siku."
            else "I have not seen a monthly salary three months in a row, or it is due now, so I cannot work out a daily amount."
        e.shortfall > 0 -> if (sw) "Hadi mshahara (${Fmt.day(e.payday)}, siku ${e.days}): salio ${Money.display(e.balance)} halitoshi kwa bili ${Money.display(e.bills)}; upungufu ${Money.display(e.shortfall)}. ${coverage(e, true)}"
            else "Until payday (${Fmt.day(e.payday)}, ${e.days} days): balance ${Money.display(e.balance)} does not cover bills ${Money.display(e.bills)}; short by ${Money.display(e.shortfall)}. ${coverage(e, false)}"
        else -> if (sw) "Unaweza kutumia karibu ${Money.display(e.perDay)} kwa siku hadi mshahara (${Fmt.day(e.payday)}, siku ${e.days}): (${Money.display(e.balance)} − bili ${Money.display(e.bills)}) ÷ ${e.days}, salio ${Money.display(e.remainder)}. ${coverage(e, true)}"
            else "About ${Money.display(e.perDay)} a day is safe until payday (${Fmt.day(e.payday)}, ${e.days} days): (${Money.display(e.balance)} − bills ${Money.display(e.bills)}) ÷ ${e.days}, ${Money.display(e.remainder)} left over. ${coverage(e, false)}"
    }
    private fun coverage(e: Envelope, sw: Boolean) = (if (sw) "Akaunti: " else "Accounts: ") + e.accounts.joinToString().ifEmpty { "-" } +
        (if (e.unpricedBills > 0) (if (sw) "; bili ${e.unpricedBills} hazina kiasi na hazijahesabiwa" else "; ${e.unpricedBills} bill(s) without an amount are not counted") else "") +
        (if (sw) ". Haijumuishi pesa taslimu ambazo hazijaandikwa." else ". Excludes unlogged cash.")

    // ---------- Cheaper route from the owner's own fees ----------

    private val bands = listOf(0L to 9_999L, 10_000L to 49_999L, 50_000L to 199_999L, 200_000L to 999_999L, 1_000_000L to null)
    private fun band(amount: Long) = bands.first { amount >= it.first && (it.second == null || amount <= it.second!!) }

    /** Providers whose own observed fees can be compared for the same kind of payment and amount band; each needs [minSamples] fees. */
    fun routeAdvice(entries: List<LedgerEntry>, accounts: List<FinanceAccount>, minSamples: Int = 3): List<RouteAdvice> {
        val byId = entries.associateBy { it.id }
        return fees(entries, accounts).mapNotNull { (provider, kind, fee) -> byId[fee.groupId]?.takeIf { provider != "?" }?.let { main ->
            Triple(kind, band(Math.absExact(main.amount)), provider to Math.negateExact(fee.amount))
        } }.groupBy { it.first to it.second }.mapNotNull { (key, list) ->
            val options = list.groupBy { it.third.first }.filter { it.value.size >= minSamples }.map { (provider, rows) ->
                RouteOption(provider, rows.map { it.third.second }.sorted().let { it[it.size / 2] }, rows.size)
            }.sortedWith(compareBy<RouteOption> { it.medianFee }.thenBy { it.provider })
            if (options.size >= 2) RouteAdvice(key.first, key.second.first, key.second.second, options) else null
        }.sortedWith(compareBy({ it.kind }, { it.from }))
    }

    fun routeText(advice: List<RouteAdvice>, sw: Boolean): String = if (advice.isEmpty())
        (if (sw) "Bado sina ada za kutosha kulinganisha njia (zinahitajika angalau ada 3 kwa kila mtoa huduma kwa kiasi kinacholingana)." else "Not enough of your own fees yet to compare routes (at least 3 fees per provider for a similar amount).")
    else (if (sw) "Kutoka kwenye ada ulizolipa mwenyewe (si bei rasmi, huenda zimebadilika):" else "From the fees you actually paid (not official tariffs, which may have changed):") + advice.joinToString("") { a ->
        val range = Money.display(a.from) + if (a.to == null) "+" else "–" + Money.display(a.to)
        "\n${kindLabel(a.kind, sw)} $range: " + a.options.joinToString(" · ") { "${it.provider} ${Money.display(it.medianFee)} (${it.samples}x)" }
    }

    // ---------- Bill-cycle packs (LUKU, water, school fees, tax, TV/internet) ----------

    enum class BillKind(val en: String, val sw: String, val words: Regex) {
        LUKU("LUKU electricity", "Umeme (LUKU)", Regex("\\b(luku|tanesco|umeme|electricity)\\b")),
        WATER("Water (DAWASA)", "Maji (DAWASA)", Regex("\\b(dawasa|duwasa|water bill|bili ya maji)\\b")),
        SCHOOL("School fees", "Ada ya shule", Regex("\\b(school fees?|ada ya shule|karo)\\b")),
        TAX("Tax (TRA)", "Kodi (TRA)", Regex("\\b(tra|gepg|income tax|vat)\\b")),
        TV_NET("TV and internet", "TV na intaneti", Regex("\\b(dstv|azam ?tv|startimes|zuku|internet|wifi|wi-fi)\\b"));
        fun label(sw: Boolean) = if (sw) this.sw else en
    }

    fun billKind(text: String): BillKind? = text.lowercase().let { t -> BillKind.values().firstOrNull { it.words.containsMatchIn(t) } }

    /**
     * Payment rhythm per bill kind from your own confirmed payments: at least 3 payments, median gap 5 to 400 days.
     * LUKU: the last top-up lasts about (last amount ÷ usual amount) × usual gap. Everything here is an estimate.
     */
    fun cycles(entries: List<LedgerEntry>, now: Long): List<BillCycle> = live(entries).filter { it.kind == "EXPENSE" && it.occurredAt <= now }
        .mapNotNull { e -> billKind(e.description + " " + e.category)?.let { it to e } }.groupBy({ it.first }, { it.second })
        .mapNotNull { (kind, list) ->
            val recent = list.sortedBy { it.occurredAt }.takeLast(7)
            if (recent.size < 3) return@mapNotNull null
            val gaps = recent.zipWithNext { a, b -> (b.occurredAt - a.occurredAt) / DAY }.filter { it >= 2 }.sorted()
            if (gaps.size < 2) return@mapNotNull null
            val interval = gaps[gaps.size / 2]
            if (interval !in 5..400) return@mapNotNull null
            val amounts = recent.map { Math.absExact(it.amount) }.sorted()
            val usual = amounts[amounts.size / 2]
            val last = recent.last()
            val lasts = if (kind == BillKind.LUKU && usual > 0) (Math.absExact(last.amount) * interval / usual).coerceAtLeast(1) else interval
            BillCycle(kind.name, recent.size, usual, interval, last.occurredAt, last.occurredAt + lasts * DAY)
        }.sortedBy { it.nextAt }

    fun cycleText(c: BillCycle, sw: Boolean): String {
        val kind = BillKind.valueOf(c.kind)
        return if (kind == BillKind.LUKU) (if (sw) "Unit za umeme zinaweza kuisha karibu ${Fmt.day(c.nextAt)} (makadirio kutoka manunuzi yako ${c.count} ya mwisho, kawaida ${Money.display(c.amount)} kila siku ${c.intervalDays})."
            else "LUKU units likely run out around ${Fmt.day(c.nextAt)} (estimate from your last ${c.count} top-ups, usually ${Money.display(c.amount)} every ${c.intervalDays} days).")
        else if (sw) "${kind.sw}: malipo yajayo karibu ${Fmt.day(c.nextAt)} (makadirio: kawaida ${Money.display(c.amount)} kila siku ${c.intervalDays})."
        else "${kind.en}: next payment around ${Fmt.day(c.nextAt)} (estimate: usually ${Money.display(c.amount)} every ${c.intervalDays} days)."
    }

    // ---------- Group contributions (VICOBA, kibati, mchango) ----------

    private val groupWords = Regex("\\b(vicoba|kibati|mchango|michango|upatu|kikundi|sacco)\\b", RegexOption.IGNORE_CASE)

    /** A group is a person (debt notes: "I lent" = contributed) with a monthly bill; no table of its own. */
    fun groups(tasks: List<AssistantTask>, debts: List<DebtBalance>): List<GroupContribution> {
        val bills = tasks.filter { it.kind == "BILL" && it.state == "ACTIVE" && it.repeatMonthly }
        fun billFor(name: String, key: String?) = bills.firstOrNull { (key != null && it.personKey == key) || it.title.contains(name, true) }
        val groupDebts = debts.filter { d -> groupWords.containsMatchIn(d.person) || bills.any { it.personKey != null && it.personKey == d.personKey && groupWords.containsMatchIn(it.title) } }
        val fromDebts = groupDebts.map { d -> billFor(d.person, d.personKey).let { b -> GroupContribution(d.person, b?.amount, b?.dueAt, d.balance) } }
        val names = fromDebts.map { it.name.lowercase() }.toSet()
        val billsOnly = bills.filter { groupWords.containsMatchIn(it.title) && groupDebts.none { d -> (it.personKey != null && it.personKey == d.personKey) || it.title.contains(d.person, true) } && it.title.lowercase() !in names }
            .map { GroupContribution(it.title, it.amount, it.dueAt, 0) }
        return (fromDebts + billsOnly).sortedBy { it.name.lowercase() }
    }

    fun groupText(list: List<GroupContribution>, sw: Boolean): String = if (list.isEmpty())
        (if (sw) "Hakuna kikundi bado. Bonyeza \"Kikundi kipya\" (VICOBA, kibati, mchango), kisha andika michango kwenye Madeni kama \"Nimemkopesha\"." else "No group yet. Tap \"New group\" (VICOBA, kibati, mchango), then record contributions under Debts as \"I lent\".")
    else list.joinToString("\n") { g ->
        val paid = if (g.contributed >= 0) (if (sw) "umechangia ${Money.display(g.contributed)}" else "contributed ${Money.display(g.contributed)}")
            else (if (sw) "unadaiwa ${Money.display(-g.contributed)}" else "you owe ${Money.display(-g.contributed)}")
        "${g.name}: " + listOfNotNull(g.monthly?.let { (if (sw) "kila mwezi " else "monthly ") + Money.display(it) }, g.nextAt?.let { (if (sw) "inayofuata " else "next ") + Fmt.day(it) }, paid).joinToString(" · ")
    }

    /** A new group: [monthly] contribution due on [dueAt] and an optional [opening] amount already contributed. */
    data class NewGroup(val name: String, val monthly: Long, val dueAt: Long, val opening: Long? = null)

    /** The bill title always carries a group word, so the group is recognised even before any contribution is recorded. */
    fun groupTitle(name: String) = name.trim().let { if (groupWords.containsMatchIn(it)) it else "$it (kikundi)" }

    /** Next [day] of the month (1-28) at 09:00 East Africa Time, after [now]. */
    fun firstDue(day: Int, now: Long): Long {
        val today = Instant.ofEpochMilli(now).atZone(TaskTime.zone).toLocalDate()
        var due = today.withDayOfMonth(day.coerceIn(1, 28)).atTime(9, 0).atZone(TaskTime.zone)
        if (due.toInstant().toEpochMilli() <= now) due = due.plusMonths(1)
        return due.toInstant().toEpochMilli()
    }

    /** One confirmation: the person entry, the monthly contribution bill and, if given, the opening contribution as "I lent". */
    suspend fun createGroup(db: EventDatabase, group: NewGroup, sourceId: String, now: Long = System.currentTimeMillis()) = db.withTransaction {
        val name = group.name.trim()
        require(name.isNotEmpty() && name.length <= 200 && group.monthly > 0 && (group.opening ?: 1) > 0)
        val personKey = ContactLinks(db).save(ContactChoice(name))
        val id = java.util.UUID.randomUUID().toString()
        val title = groupTitle(name)
        db.tasks().insert(AssistantTask(id, sourceId, title, group.dueAt, party = "OWNER", evidence = title, state = "ACTIVE", createdAt = now, updatedAt = now,
            nextAlertAt = TaskTime.firstAlert(group.dueAt, now), direction = "I_OWE", amount = group.monthly, kind = "BILL", repeatMonthly = true, personKey = personKey))
        db.communications().audit(ActionAudit(java.util.UUID.randomUUID().toString(), id, "OWNER_GROUP_CREATED", "ACTIVE", now))
        group.opening?.let { db.debts().insert(DebtEntry(java.util.UUID.randomUUID().toString(), name, Debts.signed("LENT", it), "LENT", "Opening balance", now, null, null, now, personKey)) }
    }

    // ---------- Answers, loading ----------

    private fun month(now: Long): Pair<Long, Long> {
        val m = YearMonth.from(Instant.ofEpochMilli(now).atZone(TaskTime.zone))
        return m.atDay(1).atStartOfDay(TaskTime.zone).toInstant().toEpochMilli() to m.plusMonths(1).atDay(1).atStartOfDay(TaskTime.zone).toInstant().toEpochMilli()
    }

    fun answer(ask: Ask, data: MoneyData, lower: String, now: Long, sw: Boolean = UiLanguage.code == "sw"): String = when (ask) {
        Ask.FEES -> {
            val hasPeriod = Regex("\\b(today|yesterday|week|month|year|leo|jana|wiki|mwezi|mwaka|20[0-9]{2}-[0-9]{2}-[0-9]{2})\\b").containsMatchIn(lower)
            val range = if (hasPeriod) QueryDates.range(lower, Instant.ofEpochMilli(now)) else month(now)
            val label = (if (sw) "kati ya " else "between ") + Fmt.day(range.first) + (if (sw) " na " else " and ") + Fmt.day(range.second - 1)
            feeText(feeReport(data.entries, data.accounts, range.first, range.second), label, sw)
        }
        Ask.CHEAPER -> routeText(routeAdvice(data.entries, data.accounts), sw)
        Ask.UNUSUAL -> flags(data.entries, now, data.dismissed).let { list ->
            if (list.isEmpty()) (if (sw) "Hakuna malipo yasiyo ya kawaida katika siku 7 zilizopita." else "Nothing unusual in the last 7 days.") else list.joinToString("\n") { flagText(it, sw) }
        }
        Ask.ENVELOPE -> envelopeText(envelope(now, data, Recurring.detect(data.entries, now, "INCOME")), sw)
        Ask.LUKU -> cycles(data.entries, now).firstOrNull { it.kind == BillKind.LUKU.name }?.let { cycleText(it, sw) }
            ?: (if (sw) "Sina manunuzi ya LUKU ya kutosha kukadiria (yanahitajika angalau 3)." else "Not enough LUKU top-ups yet to estimate (at least 3 are needed).")
        Ask.GROUPS -> groupText(groups(data.tasks, data.debts), sw)
        Ask.NEW_GROUP -> if (sw) "Fungua Pesa › Vikundi › Kikundi kipya ili kukiunda." else "Open Money › Groups › New group to create it."
        Ask.GOALS -> SavingsGoals.answer(data.goals, lower, now, sw)
    }

    suspend fun load(app: HellFireApp): MoneyData {
        val dao = app.database.finances()
        val accounts = dao.allAccounts()
        return MoneyData(dao.allEntries(), accounts, accounts.associate { it.id to dao.balance(it.id) }, app.database.tasks().open(),
            Debts.balances(app.database.debts().all()), dismissed(app), SavingsGoals.load(app.database.goals()))
    }

    /** Quiet one-liners for the brief; nothing here interrupts. */
    fun briefLines(data: MoneyData, now: Long, income: List<RecurringPayment>, sw: Boolean = UiLanguage.code == "sw"): List<Pair<String, String>> = buildList {
        val (start, end) = month(now)
        feeReport(data.entries, data.accounts, start, end).takeIf { it.count > 0 }?.let { r ->
            add((if (sw) "Ada za mwezi huu: ${Money.display(r.total)}" else "Fees this month: ${Money.display(r.total)}") to
                r.lines.take(3).joinToString(" · ") { "${it.provider} ${Money.display(it.total)}" })
        }
        envelope(now, data, income)?.let { e ->
            add((if (e.shortfall > 0) (if (sw) "Hadi mshahara: upungufu ${Money.display(e.shortfall)}" else "Until payday: short by ${Money.display(e.shortfall)}")
                else (if (sw) "Salama kutumia ${Money.display(e.perDay)} kwa siku hadi mshahara" else "Safe to spend ${Money.display(e.perDay)} a day until payday")) to
                (if (sw) "siku ${e.days} · akaunti ${e.accounts.size}" else "${e.days} days · ${e.accounts.size} account(s)"))
        }
        flags(data.entries, now, data.dismissed).take(2).forEach { add((if (sw) "Angalia: " else "Worth a look: ") + flagText(it, sw) to "") }
        cycles(data.entries, now).filter { it.nextAt in now - 3 * DAY..now + 7 * DAY }.forEach { add(cycleText(it, sw) to "") }
        addAll(SavingsGoals.briefLines(data.goals, now, sw))
    }
}
