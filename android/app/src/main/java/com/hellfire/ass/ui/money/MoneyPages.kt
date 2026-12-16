package com.hellfire.ass.ui.money

import androidx.compose.ui.res.stringResource
import com.hellfire.ass.R

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.zIndex
import kotlin.math.roundToInt
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.room.withTransaction
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hellfire.ass.data.SourceEvent
import com.hellfire.ass.finance.FinanceAccount
import com.hellfire.ass.finance.FinanceCandidate
import com.hellfire.ass.finance.LedgerEntry
import com.hellfire.ass.finance.SavingsGoal
import com.hellfire.ass.ui.*
import com.hellfire.ass.ui.components.*
import com.hellfire.ass.ui.theme.Hf
import com.hellfire.ass.ui.theme.HfIcons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.hellfire.ass.Diagnostics
import com.hellfire.ass.HellFireApp
import com.hellfire.ass.assistant.AssistantEngine
import com.hellfire.ass.clarification.Clarifications
import com.hellfire.ass.contacts.ContactChoice
import com.hellfire.ass.contacts.ContactLinks
import com.hellfire.ass.events.NotificationNormalizer
import com.hellfire.ass.events.NotificationSnapshot
import com.hellfire.ass.finance.ProviderBalance
import com.hellfire.ass.finance.AccountStatements
import com.hellfire.ass.finance.providerName
import com.hellfire.ass.tasks.TaskTime
import com.hellfire.ass.ui.insights.DebtPrefill
import com.hellfire.ass.ui.insights.DebtSheet

/** Captures the owner's own statement as source evidence (like a cash entry) and returns its record ID. */
suspend fun ownerStatement(app: HellFireApp, text: String, at: Long): String {
    val raw = NotificationSnapshot(java.util.UUID.randomUUID().toString(), "owner.balance", at, System.currentTimeMillis(),
        source = "owner_entry", fields = mapOf("text" to listOf(text)))
    val safe = NotificationNormalizer.normalize(raw, app.packageName)!!
    app.events.capture(raw, app.packageName)
    return safe.id
}

/**
 * Set an account's balance. The owner's figure (or the provider's SMS balance, as a suggestion) becomes one confirmed
 * BALANCE ledger entry for the difference, after an explicit confirmation.
 */
@Composable
fun BalanceSheet(account: FinanceAccount, initialAmount: String = "", initialAt: String? = null, onDone: (String?) -> Unit) {
    val app = LocalEnv.current.app
    val scope = rememberCoroutineScope()
    var amount by remember { mutableStateOf(initialAmount) }
    var at by remember { mutableStateOf(initialAt ?: TaskTime.display(System.currentTimeMillis())) }
    var current by remember { mutableStateOf<Long?>(null) }
    var sms by remember { mutableStateOf<ProviderBalance?>(null) }
    var useSms by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(account.id) { withContext(Dispatchers.IO) {
        current = app.database.finances().balance(account.id)
        sms = if (account.provider == "CASH") null else app.database.widgetData().balance(account.provider)
    } }
    HfBottomSheet({ onDone(null) }) {
        Text(stringResource(R.string.ui_set_balance), style = Hf.type.cardTitle.copy(fontSize = 18.sp), color = Hf.colors.onSurface)
        Text(stringResource(R.string.ui_now_in_your_ledger, account.label, current?.let { "TZS " + Fmt.amount(it) } ?: "…"), style = Hf.type.rowSubtitle, color = Hf.colors.muted)
        sms?.let { b ->
            OptionCard("Use the balance from SMS", "TZS ${Fmt.amount(b.amount)} · message from ${Fmt.dayTime(b.observedAt)}", useSms, {
                useSms = true; amount = b.amount.toString(); at = TaskTime.display(b.observedAt)
            })
        }
        HfTextField(amount, { amount = it.filter { c -> c.isDigit() || c == '-' }; useSms = false }, stringResource(R.string.ui_balance_tzs_whole_shillings), number = true)
        DateTimeField(at, { at = it; useSms = false }, stringResource(R.string.ui_as_of_east_africa_time))
        Note(stringResource(R.string.ui_hellfire_adds_one_confirmed_balance))
        error?.let { Banner(it, Tone.Danger, null) }
        PrimaryButton(stringResource(R.string.ui_review_balance), { confirm = true }, Modifier.fillMaxWidth(), enabled = amount.toLongOrNull() != null, height = 52.dp)
    }
    if (confirm) ConfirmDialog("Set ${account.label} to TZS ${amount.toLongOrNull()?.let(Fmt::amount) ?: amount}?",
        "As of $at East Africa Time. " + if (useSms) "Evidence: the saved SMS." else "Evidence: your statement, saved on this phone.", "Confirm balance",
        onConfirm = {
            confirm = false
            scope.launch {
                try {
                    val target = amount.toLong(); val time = TaskTime.parse(at)
                    val delta = withContext(Dispatchers.IO) {
                        val source = sms?.takeIf { useSms && it.amount == target }?.sourceId
                            ?: ownerStatement(app, "Owner stated the ${account.label} balance as TZS ${Fmt.amount(target)} at $at EAT", time)
                        app.finances.setBalance(account.id, target, time, source)
                    }
                    onDone(if (delta == 0L) "${account.label} already shows that balance. Nothing added." else "${account.label} balance set. Adjustment ${Fmt.signed(delta)} recorded.")
                } catch (caught: Exception) { Diagnostics.warn(caught); error = "Balance not saved. Use whole shillings and yyyy-MM-dd HH:mm." }
            }
        }, onDismiss = { confirm = false })
}

@Composable
fun AccountsPage(focusAdd: Boolean = false) {
    val app = LocalEnv.current.app
    val nav = LocalNav.current
    val dao = app.database.finances()
    val scope = rememberCoroutineScope()
    val accounts by remember { dao.accounts() }.collectAsStateWithLifecycle(emptyList())
    val entries by remember { dao.entries() }.collectAsStateWithLifecycle(emptyList())
    var balances by remember { mutableStateOf<Map<String, Long>>(emptyMap()) }
    LaunchedEffect(accounts, entries) { balances = withContext(Dispatchers.IO) { accounts.associate { it.id to dao.balance(it.id) } } }
    var label by remember { mutableStateOf("") }
    var opening by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    var setting by remember { mutableStateOf<FinanceAccount?>(null) }
    var confirmAdd by remember { mutableStateOf(false) }
    val unmatched by remember { dao.providersWithoutAccount() }.collectAsStateWithLifecycle(emptyList())
    val review by remember { dao.candidates() }.collectAsStateWithLifecycle(emptyList())
    var overview by remember { mutableStateOf<AccountStatements.Overview?>(null) }
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { runCatching { AccountStatements.setUp(app) }.onFailure { Diagnostics.warn(it) } } }
    LaunchedEffect(accounts, entries, review) { overview = withContext(Dispatchers.IO) { runCatching { AccountStatements.load(app.database) }.onFailure { Diagnostics.warn(it) }.getOrNull() } }
    @Composable fun StatementsCard(statements: List<AccountStatements.Statement>) {
        SectionCard(stringResource(R.string.statement_title)) {
            Note(stringResource(R.string.statement_detail))
            statements.forEach { st ->
                val all = st.all
                val lines = listOfNotNull(
                    stringResource(R.string.statement_in_out_fees, Fmt.amount(all.moneyIn), Fmt.outflow(all.moneyOut), Fmt.outflow(all.fees)),
                    st.adjustments.takeIf { it != 0L }?.let { stringResource(R.string.statement_adjustments, Fmt.signed(it)) },
                    st.waiting.count.takeIf { it > 0 }?.let { stringResource(R.string.statement_waiting, it) },
                    st.stated?.let { stringResource(R.string.statement_sms_balance, Fmt.amount(it.amount), Fmt.day(it.observedAt)) })
                Row(Modifier.fillMaxWidth().clickableRow { nav.push(Screen.ReportStatement, st.account.id) }.padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(st.account.label, style = Hf.type.rowTitle, color = Hf.colors.onSurface)
                        lines.forEach { Text(it, style = Hf.type.rowSubtitle, color = Hf.colors.muted) }
                    }
                    Column(horizontalAlignment = androidx.compose.ui.Alignment.End) {
                        Text(Fmt.amount(st.total), style = Hf.type.rowTitle.copy(fontFeatureSettings = "tnum"), color = Hf.colors.onSurface)
                        Text(stringResource(R.string.statement_total), style = Hf.type.label, color = Hf.colors.muted)
                    }
                }
            }
            if (statements.any { it.waiting.count > 0 })
                SecondaryButton(stringResource(R.string.statement_review_post), { nav.push(Screen.Review) }, Modifier.fillMaxWidth())
        }
    }
    val scroll = rememberScrollState()
    var viewportTop by remember { mutableFloatStateOf(0f) }
    @Composable fun PartiesCard(parties: List<AccountStatements.Party>) {
        var query by rememberSaveable { mutableStateOf("") }
        val matches = remember(parties, query) { query.trim().let { q -> if (q.isEmpty()) parties else parties.filter { it.name.contains(q, ignoreCase = true) } } }
        var shown by remember(query) { mutableIntStateOf(30) }
        val visible = matches.take(shown)
        val countFocus = remember { FocusRequester() }
        val allShown = matches.size > 30 && shown >= matches.size
        LaunchedEffect(allShown) { if (allShown) countFocus.requestFocus() }
        // Where the search field would sit in the scrolled content; while the list scrolls past, the field is held at the top.
        var listTop by remember { mutableFloatStateOf(0f) }
        var listHeight by remember { mutableIntStateOf(0) }
        var fieldHeight by remember { mutableIntStateOf(0) }
        SectionCard(stringResource(R.string.parties_title)) {
            Note(stringResource(R.string.parties_detail))
            Column(Modifier.onGloballyPositioned { listTop = it.positionInRoot().y - viewportTop + scroll.value; listHeight = it.size.height },
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.zIndex(1f)
                    .offset { IntOffset(0, (scroll.value - listTop).roundToInt().coerceIn(0, (listHeight - fieldHeight).coerceAtLeast(0))) }
                    .onSizeChanged { fieldHeight = it.height }.background(Hf.colors.surface).padding(vertical = 4.dp)) {
                    HfTextField(query, { query = it }, stringResource(R.string.parties_search))
                }
                if (matches.isEmpty()) Note(stringResource(R.string.parties_no_match, query.trim()))
                if (matches.size > 30) Text(stringResource(R.string.parties_showing, visible.size, matches.size),
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite }.then(if (allShown) Modifier.focusRequester(countFocus).focusable() else Modifier),
                    style = Hf.type.rowSubtitle, color = Hf.colors.muted)
                val lender = stringResource(R.string.parties_lender)
                visible.forEach { p ->
                    val t = p.totals
                    ListRow(if (p.lender) "${p.name} · $lender" else p.name, minHeight = 56.dp,
                        subtitle = stringResource(R.string.statement_in_out_fees, Fmt.amount(t.moneyIn), Fmt.outflow(t.moneyOut), Fmt.outflow(t.fees)),
                        tone = Tone.Neutral, tileText = p.name.take(1),
                        trailing = { Text(Fmt.signed(p.net), style = Hf.type.rowTitle.copy(fontFeatureSettings = "tnum"), color = Hf.colors.onSurface) })
                }
                if (matches.size > shown) SecondaryButton(stringResource(R.string.parties_more, matches.size - shown),
                    { shown = (shown + 30).coerceAtMost(matches.size) }, Modifier.fillMaxWidth())
            }
        }
    }
    @Composable fun FoundProvidersCard() {
        SectionCard(stringResource(R.string.accounts_found_title)) {
            Note(stringResource(R.string.accounts_found_detail))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                unmatched.forEach { provider ->
                    val name = providerName(provider)
                    val added = stringResource(R.string.accounts_provider_added, name)
                    val failed = stringResource(R.string.accounts_provider_add_failed)
                    SecondaryButton(stringResource(R.string.accounts_add_provider, name), { scope.launch {
                        try {
                            app.database.withTransaction {
                                if (dao.accountsFor(provider).isEmpty())
                                    dao.addAccount(FinanceAccount(label = name, provider = provider))
                            }
                            message = added
                            app.captureScope.launch {
                                try { Clarifications.reconcile(app) }
                                catch (cancelled: CancellationException) { throw cancelled }
                                catch (caught: Exception) { Diagnostics.warn(caught) }
                            }
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (caught: Exception) { Diagnostics.warn(caught); message = failed }
                    } })
                }
            }
        }
    }
    @Composable fun AddAccountCard() {
        SectionCard("Add an account") {
            HfTextField(label, { label = it }, stringResource(R.string.ui_account_name_e_g_m_pesa_or_crdb_current))
            HfTextField(opening, { opening = it.filter { c -> c.isDigit() } }, stringResource(R.string.ui_current_balance_tzs_optional), number = true,
                supporting = stringResource(R.string.ui_leave_empty_to_start_at_zero_you_can))
            PrimaryButton(stringResource(R.string.ui_add_account), { if (opening.isBlank()) scope.launch {
                message = try { withContext(Dispatchers.IO) { dao.addAccount(FinanceAccount(label = label.trim())) }; label = ""; "Account added." }
                    catch (caught: Exception) { Diagnostics.warn(caught); "Account could not be saved." }
            } else confirmAdd = true }, Modifier.fillMaxWidth(), enabled = label.isNotBlank())
        }
    }
    Box(Modifier.fillMaxSize().onGloballyPositioned { viewportTop = it.positionInRoot().y }) { PushedPage(stringResource(R.string.ui_accounts), breadcrumb = "Money", scroll = scroll) {
        message?.let { Banner(it) }
        val formFirst = focusAdd || accounts.isEmpty()
        if (unmatched.isNotEmpty()) FoundProvidersCard()
        overview?.statements?.filter { it.all.count > 0 || it.adjustments != 0L || it.stated != null }?.takeIf { it.isNotEmpty() }?.let { StatementsCard(it) }
        overview?.parties?.takeIf { it.isNotEmpty() }?.let { PartiesCard(it) }
        if (formFirst) AddAccountCard()
        val prefs = remember { app.getSharedPreferences("capture", 0) }
        var autoPost by remember { mutableStateOf(prefs.getBoolean("auto_post", false)) }
        var autoCap by remember { mutableStateOf(prefs.getLong("auto_post_cap", 50_000L).toString()) }
        SectionCard("Automatic posting") {
            SwitchRow(stringResource(R.string.ui_post_trusted_payments_without_asking), autoPost, { on -> autoPost = on; prefs.edit().putBoolean("auto_post", on).apply() },
                subtitle = "Only SMS from the provider's own sender ID (for example SELCOM or DTB), with a reference, no duplicate, " +
                    "under the limit, and a payee whose account and category you told HellFire to remember. Everything else waits in To confirm.")
            if (autoPost) HfTextField(autoCap, { value -> autoCap = value.filter(Char::isDigit).take(9)
                autoCap.toLongOrNull()?.takeIf { it > 0 }?.let { prefs.edit().putLong("auto_post_cap", it).apply() } },
                stringResource(R.string.ui_limit_per_payment_tzs), number = true, supporting = stringResource(R.string.ui_larger_payments_always_wait_for_you))
        }
        if (accounts.isNotEmpty()) ListCard {
            accounts.forEachIndexed { i, a ->
                if (i > 0) ListDivider()
                ListRow(a.label, subtitle = a.currency, icon = if (a.provider == "CASH") HfIcons.Money else HfIcons.Bank,
                    tone = Tone.Neutral, chevron = true, onClick = { nav.push(Screen.ReportStatement, a.id) },
                    trailing = {
                        Column(horizontalAlignment = androidx.compose.ui.Alignment.End) {
                            Text(Fmt.amount(balances[a.id] ?: 0), style = Hf.type.rowTitle.copy(fontFeatureSettings = "tnum"), color = Hf.colors.onSurface)
                            Text(stringResource(R.string.ui_set_balance_2), Modifier.clickableRow { setting = a }.padding(vertical = 6.dp), style = Hf.type.label.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold), color = Hf.colors.primary)
                        }
                    })
            }
        }
        Note(stringResource(R.string.ui_balances_come_from_confirmed_ledger))
        ListCard {
            ListRow(stringResource(R.string.ui_check_account_balance), subtitle = stringResource(R.string.ui_compare_evidence_before_adjusting), chevron = true, onClick = { nav.push(Screen.Reconcile) })
            ListDivider()
            ListRow(stringResource(R.string.ui_monthly_budgets), subtitle = stringResource(R.string.ui_limits_per_category_for_the_budget), icon = HfIcons.Reports, tone = Tone.Primary, chevron = true,
                onClick = { nav.push(Screen.Budgets) })
        }
        if (!formFirst) AddAccountCard()
    } }
    setting?.let { a -> BalanceSheet(a) { msg -> setting = null; if (msg != null) message = msg } }
    if (confirmAdd) ConfirmDialog("Add ${label.trim()} with TZS ${opening.toLongOrNull()?.let(Fmt::amount) ?: opening}?",
        "The starting balance becomes one confirmed opening-balance entry, evidenced by your statement. It never counts as income.", "Add account",
        onConfirm = {
            confirmAdd = false
            scope.launch {
                message = try {
                    withContext(Dispatchers.IO) {
                        val account = FinanceAccount(label = label.trim())
                        dao.addAccount(account)
                        val now = System.currentTimeMillis()
                        app.finances.setBalance(account.id, opening.toLong(), now,
                            ownerStatement(app, "Owner stated the ${account.label} opening balance as TZS ${Fmt.amount(opening.toLong())}", now))
                    }
                    label = ""; opening = ""; "Account added with its starting balance."
                } catch (caught: Exception) { Diagnostics.warn(caught); "Account could not be saved." }
            }
        }, onDismiss = { confirmAdd = false })
}

/** One posted transaction (RTxn): confirmed values, the original source as read-only evidence, correction by reversal. */
@Composable
fun TransactionPage(id: String) {
    val app = LocalEnv.current.app
    val nav = LocalNav.current
    val dao = app.database.finances()
    val scope = rememberCoroutineScope()
    val entry by remember(id) { dao.observeEntry(id) }.collectAsStateWithLifecycle(null)
    var account by remember { mutableStateOf<FinanceAccount?>(null) }
    var fee by remember { mutableStateOf(0L) }
    var reversed by remember { mutableStateOf(false) }
    var candidate by remember { mutableStateOf<FinanceCandidate?>(null) }
    var source by remember { mutableStateOf<SourceEvent?>(null) }
    var sourceText by remember { mutableStateOf("") }
    var merchant by remember { mutableStateOf<String?>(null) }
    var confirmReverse by remember { mutableStateOf(false) }
    var pickCategory by remember { mutableStateOf(false) }
    var person by remember(id) { mutableStateOf("") }
    var pickedPerson by remember(id) { mutableStateOf<ContactChoice?>(null) }
    var personLoaded by remember(id) { mutableStateOf(false) }
    var debt by remember { mutableStateOf<DebtPrefill?>(null) }
    var goals by remember { mutableStateOf<List<SavingsGoal>>(emptyList()) }
    var goalId by remember(id) { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(entry) {
        val e = entry ?: return@LaunchedEffect
        withContext(Dispatchers.IO) {
            person = e.personKey?.let { app.database.contacts().find(it)?.displayName }.orEmpty()
            pickedPerson = null
            personLoaded = true
            account = dao.account(e.accountId)
            fee = dao.group(e.groupId).filter { it.kind == "FEE" }.sumOf { -it.amount }
            reversed = dao.reversed(e.id)
            goals = app.database.goals().active()
            goalId = app.database.goals().goalOf(e.id)
            val sources = dao.sources(e.id)
            candidate = sources.firstNotNullOfOrNull { s -> dao.candidatesFor(s).firstOrNull { it.state == "APPROVED" } ?: dao.candidatesFor(s).firstOrNull() }
            source = sources.firstNotNullOfOrNull { app.database.events().find(it) }
            sourceText = source?.let { EventText.raw(app, it) }.orEmpty()
            merchant = candidate?.merchant?.let { m -> dao.merchant(candidate!!.provider, m)?.name?.let { "$it · till $m" } ?: "Lipa namba $m" }
        }
    }
    val e = entry
    PushedPage("Transaction", breadcrumb = e?.let { "Money › ${it.category} › ${Fmt.day(it.occurredAt)}" }) {
        if (e == null) { Note(stringResource(R.string.ui_this_transaction_is_no_longer)); return@PushedPage }
        message?.let { Banner(it) }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("${Fmt.kind(e.kind)} · ${e.category}", style = Hf.type.label, color = Hf.colors.muted)
            Text((if (e.amount < 0) "${Fmt.MINUS} " else "+ ") + "TZS " + Fmt.amount(kotlin.math.abs(e.amount)), style = Hf.type.bigFigure.copy(fontSize = 30.sp),
                color = if (e.amount > 0) Hf.colors.success else Hf.colors.onSurface)
            Text(Fmt.full(e.occurredAt), style = Hf.type.rowSubtitle, color = Hf.colors.muted)
        }
        KvList(listOfNotNull(
            "Account" to (account?.label ?: "—"),
            merchant?.let { "Merchant" to it },
            "Description" to e.description.take(120),
            "Fee" to "TZS " + Fmt.amount(fee),
            candidate?.reference?.let { "Reference" to it },
            "Confirmed by you" to Fmt.dayTime(e.createdAt),
            "Ledger" to when { e.reversesId != null -> "Correction entry"; reversed -> "Reversed"; else -> "1 entry · not reversed" },
        ))
        SectionCard(stringResource(R.string.ui_person)) {
            if (personLoaded) ContactPersonField(person, { person = it; pickedPerson = null }, stringResource(R.string.ui_person_optional), onPick = { pickedPerson = it; person = it.displayName })
            SavedContactStatus(e.personKey)
            PrimaryButton(stringResource(R.string.ui_save_person), {
                scope.launch {
                    message = try {
                        withContext(Dispatchers.IO) { app.database.withTransaction {
                            val links = ContactLinks(app.database)
                            links.ledger(id, if (person.isBlank()) null else links.save(pickedPerson ?: ContactChoice(person, personKey = e.personKey?.takeIf { app.database.contacts().find(it)?.displayName == person })))
                        } }
                        "Person saved. Balances are unchanged."
                    } catch (caught: Exception) { Diagnostics.warn(caught); "Person could not be saved." }
                }
            }, enabled = personLoaded)
            e.personKey?.let { key -> QuietButton(stringResource(R.string.ui_open_person), { nav.push(Screen.Person, key) }) }
        }
        if (e.reversesId == null && e.kind != "FEE" && !reversed && goals.isNotEmpty()) SectionCard(stringResource(R.string.goal_tag_title)) {
            Note(stringResource(R.string.goal_tag_note))
            val names = goals.associate { it.id to it.name }
            ChipPicker(goals.map { it.id }, goalId, { names[it].orEmpty() }) { chosen ->
                scope.launch {
                    message = try { withContext(Dispatchers.IO) { app.finances.tagGoal(id, chosen) }; goalId = chosen; app.getString(R.string.goal_tag_done) }
                    catch (caught: Exception) { Diagnostics.warn(caught); app.getString(R.string.goal_tag_error) }
                }
            }
            if (goalId != null) QuietButton(stringResource(R.string.goal_untag), { scope.launch {
                withContext(Dispatchers.IO) { app.finances.untagGoal(id) }; goalId = null; message = app.getString(R.string.goal_tag_done)
            } })
        }
        source?.let { s ->
            EvidenceCard("Source · ${EventText.sourceLabel(s)} · ${Fmt.dayTime(s.occurredAt)}", sourceText.ifBlank { "No readable text in the source." }.take(1200))
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (e.reversesId == null && e.kind != "FEE") SecondaryButton(stringResource(R.string.ui_change_category), { pickCategory = true })
            source?.let { s -> SecondaryButton(stringResource(R.string.ui_full_source), { nav.push(Screen.Source, s.id) }) }
            if (e.reversesId == null && e.id == e.groupId && e.kind in setOf("EXPENSE", "INCOME")) SecondaryButton(stringResource(R.string.ui_record_as_debt), {
                debt = DebtPrefill(kind = if (e.amount < 0) "LENT" else "REPAID_TO_ME", amount = kotlin.math.abs(e.amount), occurredAt = e.occurredAt, ledgerId = e.id)
            })
        }
        if (e.reversesId == null && e.id == e.groupId && !reversed) QuietButton(stringResource(R.string.ui_correct_with_a_reversal), { confirmReverse = true })
        Note(stringResource(R.string.ui_amount_date_and_account_come_from_the))
    }
    debt?.let { p -> DebtSheet(p) { msg -> debt = null; if (msg != null) message = msg } }
    if (confirmReverse) ConfirmDialog("Correct with a reversal?", "Adds reversal entries for this payment, its fee and any transfer credit. The original entry and its evidence stay.",
        "Add reversal", onConfirm = {
            confirmReverse = false
            scope.launch { message = try { withContext(Dispatchers.IO) { app.finances.reverse(id) } } catch (caught: Exception) { Diagnostics.warn(caught); "Reversal rejected: already corrected or a correction entry." } }
        }, onDismiss = { confirmReverse = false }, destructive = true)
    if (pickCategory && e != null) HfBottomSheet({ pickCategory = false }) {
        Text(stringResource(R.string.ui_change_category), style = Hf.type.cardTitle.copy(fontSize = 18.sp), color = Hf.colors.onSurface)
        Note(stringResource(R.string.ui_only_the_label_changes_the_amount))
        ChipPicker(Categories, e.category, { categoryLabel(it) }) { chosen ->
            pickCategory = false
            scope.launch { message = try { withContext(Dispatchers.IO) { app.finances.recategorize(id, chosen) }; "Category changed to $chosen." } catch (caught: Exception) { Diagnostics.warn(caught); "Category could not be changed." } }
        }
    }
}

/**
 * Reply through the other app's own notification reply action while that notification is still showing
 * (audit HF-043). Sending needs a confirmation that shows the exact text, and is audited.
 */
@Composable
private fun NotificationReply(eventId: String, keyHash: String, sender: String?) {
    val app = LocalEnv.current.app
    val scope = rememberCoroutineScope()
    val reply = remember(keyHash) { com.hellfire.ass.notifications.LiveReplies.find(keyHash) } ?: return
    var draft by remember { mutableStateOf("") }
    var confirming by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    SectionCard("Reply in ${reply.app}") {
        message?.let { Note(it) }
        HfTextField(draft, { draft = it.take(4000) }, stringResource(R.string.ui_reply_to, sender ?: reply.app))
        PrimaryButton(stringResource(R.string.ui_send_reply), { confirming = true }, Modifier.fillMaxWidth(), enabled = draft.isNotBlank())
        Note(stringResource(R.string.ui_uses_s_own_reply_button_so_it_works, reply.app))
    }
    if (confirming) ConfirmDialog("Send this reply through ${reply.app}?", "To ${sender ?: "this chat"}:\n\n$draft", "Send", onConfirm = {
        confirming = false
        val text = draft
        scope.launch {
            val sent = com.hellfire.ass.notifications.LiveReplies.send(app, keyHash, text)
            withContext(Dispatchers.IO) { app.database.communications().audit(com.hellfire.ass.communications.ActionAudit(java.util.UUID.randomUUID().toString(),
                eventId, "OWNER_NOTIFICATION_REPLY", if (sent) "HANDED_TO_APP" else "NOTIFICATION_GONE", System.currentTimeMillis())) }
            message = if (sent) { draft = ""; "Handed to ${reply.app}. Check there that it was delivered." } else "That notification is gone, so this reply was not sent. Reply in ${reply.app}."
        }
    }, onDismiss = { confirming = false })
}

/** Read-only view of one captured source record and what was made from it. */
@Composable
fun SourcePage(id: String) {
    val app = LocalEnv.current.app
    val nav = LocalNav.current
    var event by remember { mutableStateOf<SourceEvent?>(null) }
    var text by remember { mutableStateOf("") }
    var raw by remember { mutableStateOf<String?>(null) }
    var sender by remember { mutableStateOf<String?>(null) }
    var linked by remember { mutableStateOf<List<Pair<String, () -> Unit>>>(emptyList()) }
    var replyKey by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(id) {
        withContext(Dispatchers.IO) {
            event = app.database.events().find(id)
            replyKey = event?.takeIf { it.source == "android_notification" && it.kind != "REMOVED" }?.let { ev ->
                runCatching { org.json.JSONObject(app.cipher.decrypt(ev.encryptedPayload).toString(Charsets.UTF_8)).optString("notification_key_hash") }.getOrNull()
            }?.takeIf { com.hellfire.ass.notifications.LiveReplies.find(it) != null }
            event?.let { text = EventText.raw(app, it); sender = EventText.fields(app, it)["sender_hint"]?.firstOrNull()?.takeIf(String::isNotBlank) }
            val ledger = app.database.finances().entriesFor(id)
            val tasks = app.database.tasks().all().filter { it.sourceId == id }
            linked = ledger.filter { it.id == it.groupId }.map { e -> "Money · ${Fmt.signed(e.amount)} ${e.category}" to { nav.push(Screen.Transaction, e.id) } } +
                tasks.map { t -> "Task · ${t.title.take(40)}" to { nav.push(Screen.Task, t.id) } }
        }
    }
    val e = event
    PushedPage(stringResource(R.string.ui_source), breadcrumb = e?.let { EventText.sourceLabel(it) + " · " + Fmt.day(it.occurredAt) }) {
        if (e == null) { Note(stringResource(R.string.ui_this_source_record_is_no_longer)); return@PushedPage }
        EvidenceCard("${EventText.sourceLabel(e)} · ${sender ?: e.packageName} · ${Fmt.dayTime(e.occurredAt)}", text.ifBlank { "No readable text." }.take(4000))
        KvList(listOf("Source" to EventText.sourceLabel(e), "From" to (sender ?: e.packageName), "Received" to Fmt.full(e.receivedAt),
            "Content" to when { e.securitySensitive -> "Redacted (security code)"; !e.contentAvailable -> "Not shared by Android"; e.contentRedacted -> "Partly redacted"; else -> "As delivered" },
            "Linked records" to if (linked.isEmpty()) "None" else linked.size.toString()))
        if (linked.isNotEmpty()) ListCard { linked.forEachIndexed { i, (label, open) -> if (i > 0) ListDivider(16.dp); ListRow(label, chevron = true, onClick = open) } }
        replyKey?.let { key -> NotificationReply(e.id, key, sender) }
        if (!e.securitySensitive && e.contentAvailable) {
            SourceActions(e.id, text)
            com.hellfire.ass.ui.SourcePlanActions(e.id)
        }
        if (raw == null) QuietButton(stringResource(R.string.ui_show_raw_record), { raw = "loading" })
        else {
            LaunchedEffect(Unit) { raw = withContext(Dispatchers.IO) { AssistantEngine(app).source(id) } }
            EvidenceCard("Raw record", raw!!.take(16000))
        }
        var deleting by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()
        QuietButton(stringResource(R.string.ui_delete_this_record), { deleting = true })
        if (deleting) ConfirmDialog("Delete this record?", "It is removed from HellFire and its search. If a payment, task or note was made from it, " +
            "only its text is cleared and that link stays.", "Delete", destructive = true, onConfirm = {
            deleting = false
            scope.launch {
                val whole = withContext(Dispatchers.IO) { com.hellfire.ass.data.Retention.deleteRecord(app, e.id) }
                if (whole) nav.pop() else event = withContext(Dispatchers.IO) { app.database.events().find(e.id) }.also { text = "" }
            }
        }, onDismiss = { deleting = false })
        Note(stringResource(R.string.ui_captured_records_are_read_only))
    }
}
