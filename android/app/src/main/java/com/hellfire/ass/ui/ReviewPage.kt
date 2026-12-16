package com.hellfire.ass.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hellfire.ass.Diagnostics
import com.hellfire.ass.HellFireApp
import com.hellfire.ass.R
import com.hellfire.ass.clarification.Clarifications
import com.hellfire.ass.finance.FinanceAccount
import com.hellfire.ass.finance.FinanceCandidate
import com.hellfire.ass.finance.FinanceNotice
import com.hellfire.ass.finance.FinanceParser
import com.hellfire.ass.finance.providerName
import com.hellfire.ass.finance.MerchantAlias
import com.hellfire.ass.finance.ReviewGroups
import com.hellfire.ass.finance.ReviewGroups.Bulk
import com.hellfire.ass.tasks.TaskScheduler
import com.hellfire.ass.ui.components.*
import com.hellfire.ass.ui.money.*
import com.hellfire.ass.ui.tasks.*
import com.hellfire.ass.ui.theme.Hf
import com.hellfire.ass.ui.theme.HfIcons
import kotlinx.coroutines.*

/** One queue. Payments come in groups; each is posted only from its approval sheet or an explicit bulk preview. */
@Composable
fun ReviewPage() {
    val app = LocalEnv.current.app
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    val skillCount by remember { app.database.skills().pendingCount() }.collectAsStateWithLifecycle(0)
    val payments by remember { app.database.finances().candidates() }.collectAsStateWithLifecycle(emptyList())
    val tasks by remember { app.database.tasks().tasks() }.collectAsStateWithLifecycle(emptyList())
    val drafts by remember { app.database.communications().drafts() }.collectAsStateWithLifecycle(emptyList())
    val accounts by remember { app.database.finances().accounts() }.collectAsStateWithLifecycle(emptyList())
    val aliases by remember { app.database.finances().aliases() }.collectAsStateWithLifecycle(emptyList())
    val missingProviders by remember { app.database.finances().providersWithoutAccount() }.collectAsStateWithLifecycle(emptyList())
    val nightly by remember { app.database.tasks().reviews() }.collectAsStateWithLifecycle(emptyList())
    // Every state, so a confirmation can be matched against a debit alert that was already posted.
    var all by remember { mutableStateOf<List<FinanceCandidate>>(emptyList()) }
    LaunchedEffect(payments) { all = withContext(Dispatchers.IO) { app.database.finances().allCandidates() } }
    val groups = remember(payments) { ReviewGroups.of(payments) }
    val proposed = tasks.filter { it.state == "REVIEW" }
    val pendingDrafts = drafts.filter { it.state == "DRAFT" }
    var message by remember { mutableStateOf<String?>(null) }
    var bulkKey by rememberSaveable { mutableStateOf<String?>(null) }
    var task by rememberSaveable(saver = TaskDraftStateSaver) { mutableStateOf<TaskDraft?>(null) }
    PushedPage(stringResource(R.string.ui_review)) {
        if (payments.isNotEmpty()) Text(stringResource(R.string.oh_groups_title, payments.size, groups.size), style = Hf.type.cardTitle, color = Hf.colors.onSurface)
        message?.let { Banner(it, modifier = Modifier.clickableRow { message = null }.semantics { liveRegion = LiveRegionMode.Polite }) }
        if (missingProviders.isNotEmpty() && payments.isNotEmpty()) ListCard {
            ListRow(stringResource(R.string.accounts_found_title), subtitle = stringResource(R.string.accounts_found_detail), icon = HfIcons.Bank, tone = Tone.Warning,
                chevron = true, onClick = { nav.push(Screen.Accounts) })
        }
        groups.forEach { g ->
            ReviewGroupCard(g, g.items.count { ReviewGroups.heldForDebit(it, all) }, aliases,
                onOpen = { id -> nav.push(Screen.PaymentReview, g.key + (id?.let { "|$it" } ?: "")) }, onBulk = { bulkKey = g.key })
        }
        CaptureClarificationSection(skipPayments = true)
        SupervisedPlanSection()
        proposed.minByOrNull { it.dueAt }?.let { next ->
            SectionCard(stringResource(R.string.ui_next_task)) {
                Text(next.title, color = Hf.colors.onSurface)
                Note(stringResource(R.string.ui_suggested, Fmt.full(next.dueAt)) + if (proposed.size > 1) " · " + stringResource(R.string.oh_review_waiting, proposed.size) else "")
                PrimaryButton(stringResource(R.string.ui_review_task), { task = TaskDraft.of(next) }, Modifier.fillMaxWidth())
                QuietButton(stringResource(R.string.ui_not_a_task), { scope.launch { withContext(Dispatchers.IO) { TaskScheduler.action(app, next.id, "REJECTED"); app.skills.feedbackFor(app, "IGNORE_TASK", next.sourceId, "You rejected this task in Daily review. Review this rule before using it.") } } })
            }
        }
        if (pendingDrafts.isNotEmpty() || skillCount > 0) ListCard {
            pendingDrafts.minByOrNull { it.createdAt }?.let { next ->
                ListRow(stringResource(R.string.ui_next_reply), subtitle = stringResource(R.string.ui_to, next.recipient) + " · " + stringResource(R.string.oh_review_waiting, pendingDrafts.size),
                    icon = HfIcons.Chat, tone = Tone.Success, chevron = true, onClick = { nav.tab(MainTab.Inbox, "draft:${next.id}") })
            }
            if (skillCount > 0) ListRow(stringResource(R.string.ui_review_ai_skills), subtitle = stringResource(R.string.oh_review_waiting, skillCount),
                icon = HfIcons.Spark, chevron = true, onClick = { nav.push(Screen.Skills) })
        }
        if (nightly.isNotEmpty()) SectionCard(stringResource(R.string.ui_cash_check_in)) {
            Note(stringResource(R.string.ui_anything_you_spent_in_cash_and_have, nightly.size))
            PrimaryButton(stringResource(R.string.ui_add_cash), { nav.tab(MainTab.Money, "cash") })
            SecondaryButton(stringResource(R.string.ui_i_have_finished_these_cash_check_ins), {
                scope.launch {
                    withContext(Dispatchers.IO) { nightly.forEach { app.database.tasks().completeReview(it.day, System.currentTimeMillis()) } }
                    message = "Cash check-ins completed. Payments waiting for confirmation remain in the queue."
                }
            })
        }
        if (payments.isEmpty() && proposed.isEmpty() && pendingDrafts.isEmpty() && skillCount == 0)
            SectionCard(stringResource(R.string.ui_youre_caught_up)) { Note(stringResource(R.string.ui_there_are_no_payments_task_proposals_or)) }
    }
    task?.let { t -> TaskEditSheet(t) { message = it; task = null } }
    groups.firstOrNull { it.key == bulkKey }?.let { g ->
        key(g.key) { BulkPreviewSheet(g, all, accounts, aliases) { msg -> bulkKey = null; if (msg != null) message = msg } }
    }
}

private fun groupTitle(provider: String, kind: String) = (if (provider == "MANUAL") "Cash" else providerName(provider)) + " · " + Fmt.kind(kind)

private fun signedAmount(c: FinanceCandidate) = if (c.kind == "INCOME" || c.kind == "REFUND") "+" + Fmt.amount(c.amount) else Fmt.outflow(c.amount)

@Composable
private fun ReviewGroupCard(g: ReviewGroups.Group, held: Int, aliases: List<MerchantAlias>, onOpen: (String?) -> Unit, onBulk: () -> Unit) {
    ListCard(title = groupTitle(g.provider, g.kind), count = g.items.size) {
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            val filled = g.items.mapNotNull { it.category }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.map { categoryLabel(it.key) }
            Text(if (filled.isEmpty()) stringResource(R.string.oh_group_empty) else stringResource(R.string.oh_group_filled, filled.take(3).joinToString(", ")),
                style = Hf.type.rowSubtitle, color = Hf.colors.muted)
            if (held > 0) Text(stringResource(R.string.oh_group_held, held), style = Hf.type.rowSubtitle, color = Hf.colors.warning)
        }
        g.items.take(2).forEach { c ->
            ListRow(candidateTitle(c, aliases.firstOrNull { it.provider == c.provider && it.number == c.merchant }),
                subtitle = Fmt.dayTime(c.occurredAt) + (c.category?.let { " · " + categoryLabel(it) } ?: ""),
                trailing = { Text(signedAmount(c), style = Hf.type.rowTitle, color = if (c.kind == "INCOME") Hf.colors.success else Hf.colors.onSurface, maxLines = 1) },
                chevron = true, onClick = { onOpen(c.id) })
        }
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PrimaryButton(stringResource(R.string.oh_one_by_one), { onOpen(null) }, Modifier.weight(1f), height = 48.dp)
            if (g.items.size > 1) SecondaryButton(stringResource(R.string.oh_change_all), onBulk, Modifier.weight(1f).heightIn(min = 48.dp))
        }
    }
}

/** Shows which payments a group change touches and what it does; nothing changes until the confirm button. */
@Composable
private fun BulkPreviewSheet(g: ReviewGroups.Group, all: List<FinanceCandidate>, accounts: List<FinanceAccount>, aliases: List<MerchantAlias>, onDone: (String?) -> Unit) {
    val app = LocalEnv.current.app
    val scope = rememberCoroutineScope()
    var action by rememberSaveable { mutableStateOf(Bulk.FILL) }
    var account by rememberSaveable { mutableStateOf(g.items.mapNotNull { it.accountId }.distinct().singleOrNull() ?: accounts.singleOrNull { it.provider == g.provider }?.id) }
    var category by rememberSaveable { mutableStateOf(g.category) }
    var busy by remember { mutableStateOf(false) }
    val affected = ReviewGroups.affected(action, g.items, all)
    val held = g.items.count { ReviewGroups.heldForDebit(it, all) }
    val ready = affected.isNotEmpty() && !busy && (action != Bulk.FILL || account != null || category != null)
    val doneLabel = stringResource(R.string.oh_bulk_done, affected.size)
    HfBottomSheet({ if (!busy) onDone(null) }) {
        Text(stringResource(R.string.oh_bulk_title), Modifier.semantics { heading() }, style = Hf.type.cardTitle, color = Hf.colors.onSurface)
        Text(groupTitle(g.provider, g.kind), style = Hf.type.rowSubtitle, color = Hf.colors.muted)
        ChipPicker(Bulk.entries.map { it.name }, action.name, { stringResource(when (it) {
            "FILL" -> R.string.oh_bulk_fill; "POST" -> R.string.oh_bulk_post; else -> R.string.oh_bulk_reject }) }) { action = Bulk.valueOf(it) }
        Note(stringResource(when (action) { Bulk.FILL -> R.string.oh_bulk_fill_change; Bulk.POST -> R.string.oh_bulk_post_change; Bulk.NOT_PAYMENT -> R.string.oh_bulk_reject_change }),
            color = Hf.colors.onSurface)
        if (action == Bulk.FILL) {
            ChoiceField(stringResource(R.string.ui_account), accounts.firstOrNull { it.id == account }, accounts, { it.label }, { account = it.id })
            GroupLabel(stringResource(R.string.ui_category))
            ChipPicker(Categories, category, { categoryLabel(it) }) { category = it }
        }
        if (held > 0) Banner(stringResource(R.string.oh_bulk_held, held), Tone.Warning, HfIcons.Info)
        GroupLabel(stringResource(R.string.oh_bulk_affected, affected.size, g.items.size))
        if (affected.isEmpty()) Note(stringResource(R.string.oh_bulk_none))
        else ListCard {
            val notPayment = stringResource(R.string.ui_not_a_payment)
            affected.take(30).forEachIndexed { i, c ->
                if (i > 0) ListDivider(16.dp)
                val after = when (action) {
                    Bulk.FILL -> listOfNotNull(accounts.firstOrNull { it.id == (account ?: c.accountId) }?.label, (category ?: c.category)?.let { categoryLabel(it) }).joinToString(" · ")
                    Bulk.POST -> listOfNotNull(accounts.firstOrNull { it.id == c.accountId }?.label, c.category?.let { categoryLabel(it) }).joinToString(" · ")
                    Bulk.NOT_PAYMENT -> notPayment
                }
                ListRow(signedAmount(c) + " · " + Fmt.dayTime(c.occurredAt), subtitle = "→ $after", minHeight = 48.dp)
            }
            if (affected.size > 30) Note(stringResource(R.string.oh_bulk_more, affected.size - 30), Modifier.padding(16.dp))
        }
        PrimaryButton(stringResource(when (action) { Bulk.FILL -> R.string.oh_bulk_confirm_fill; Bulk.POST -> R.string.oh_bulk_confirm_post; Bulk.NOT_PAYMENT -> R.string.oh_bulk_confirm_reject }, affected.size), {
            busy = true
            val items = affected; val chosen = action; val chosenAccount = account; val chosenCategory = category
            scope.launch {
                var changed = 0
                val failed = runCatching {
                    withContext(Dispatchers.IO) {
                        for (c in items) {
                            when (chosen) {
                                Bulk.FILL -> app.database.finances().suggestReview(c.id, chosenAccount, chosenCategory)
                                Bulk.POST -> app.finances.approve(c.id, c.accountId!!, c.kind, c.category!!,
                                    aliases.firstOrNull { it.provider == c.provider && it.number == c.merchant }?.name
                                        ?: FinanceParser.counterparty(c.evidence) ?: Fmt.kind(c.kind))
                                Bulk.NOT_PAYMENT -> app.finances.reject(c.id)
                            }
                            changed++
                        }
                    }
                }.onFailure { if (it is CancellationException) throw it; Diagnostics.warn(it) }.isFailure
                // Closes the questions these payments answered; the app scope keeps it running if the page closes.
                app.captureScope.launch { runCatching { Clarifications.reconcile(app) }.onFailure { Diagnostics.warn(it) } }
                busy = false
                onDone(if (failed) UiLanguage.context(app).getString(R.string.oh_bulk_failed, changed) else doneLabel)
            }
        }, Modifier.fillMaxWidth(), enabled = ready, height = 52.dp)
        QuietButton(stringResource(R.string.ui_cancel), { onDone(null) }, Modifier.fillMaxWidth(), enabled = !busy)
    }
}

/** The account, category and merchant name chosen for one payment; shared by its details and the dock. */
private class PaymentChoice(account: String?, category: String?) {
    var account by mutableStateOf(account)
    var category by mutableStateOf(category)
    var merchantName by mutableStateOf("")
}

/** One payment of a group, with Later and Save details in thumb reach. Saving details never posts. */
@Composable
fun PaymentReviewPage(arg: String) {
    val app = LocalEnv.current.app
    val nav = LocalNav.current
    val parts = arg.split('|')
    val provider = parts.getOrElse(0) { "" }; val kind = parts.getOrElse(1) { "" }
    val startId = parts.getOrNull(2)
    val payments by remember { app.database.finances().candidates() }.collectAsStateWithLifecycle(null)
    val accounts by remember { app.database.finances().accounts() }.collectAsStateWithLifecycle(emptyList())
    val aliases by remember { app.database.finances().aliases() }.collectAsStateWithLifecycle(emptyList())
    var passed by rememberSaveable { mutableStateOf(listOf<String>()) }
    var posting by rememberSaveable { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val group = payments.orEmpty().filter { it.provider == provider && it.kind == kind }.sortedBy { it.occurredAt }
    val open = group.filter { it.id !in passed }
    val c = open.firstOrNull { it.id == startId } ?: open.firstOrNull()
    val choice = remember(c?.id, accounts.isNotEmpty()) { c?.let { PaymentChoice(it.accountId ?: accounts.singleOrNull { a -> a.provider == it.provider }?.id, it.category) } }
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = ScreenPadding, end = ScreenPadding, top = 12.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            PushedTopBar(groupTitle(provider, kind), onBack = { nav.pop() }, breadcrumb = stringResource(R.string.ui_review))
            message?.let { Banner(it, modifier = Modifier.clickableRow { message = null }.semantics { liveRegion = LiveRegionMode.Polite }) }
            if (c != null && choice != null) PaymentDetails(c, choice, group.indexOf(c) + 1, group.size, accounts, aliases, onPost = { posting = true })
            else if (payments != null) SectionCard(stringResource(R.string.oh_group_done)) { PrimaryButton(stringResource(R.string.ui_review), { nav.pop() }, Modifier.fillMaxWidth()) }
        }
        if (c != null && choice != null) PaymentDock(app, c, choice, aliases, onMessage = { message = it }, onNext = { passed = passed + c.id })
    }
    if (posting && c != null) key(c.id) {
        CandidateReviewSheet(c, accounts, aliases, "") { msg -> posting = false; if (msg != null) message = msg }
    }
}

@Composable
private fun PaymentDetails(c: FinanceCandidate, choice: PaymentChoice, position: Int, total: Int, accounts: List<FinanceAccount>, aliases: List<MerchantAlias>, onPost: () -> Unit) {
    val alias = aliases.firstOrNull { it.provider == c.provider && it.number == c.merchant }
    Text(stringResource(R.string.oh_payment_position, position, total), style = Hf.type.label, color = Hf.colors.muted)
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(signedAmount(c) + " TZS", style = Hf.type.bigFigure, color = if (c.kind == "INCOME" || c.kind == "REFUND") Hf.colors.success else Hf.colors.onSurface, maxLines = 1)
        Text(listOf(candidateTitle(c, alias), Fmt.dayTime(c.occurredAt)).joinToString(" · "), style = Hf.type.rowSubtitle, color = Hf.colors.muted,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
    EvidenceCard(stringResource(R.string.oh_original_sms), c.evidence.take(1500))
    if (FinanceNotice.isConfirmation(c.evidence)) Note(stringResource(R.string.oh_confirmation_note), color = Hf.colors.warning)
    if (accounts.isEmpty()) Banner(stringResource(R.string.ui_add_an_account_in_money_accounts_first), Tone.Warning, null)
    ChoiceField(stringResource(R.string.ui_account), accounts.firstOrNull { it.id == choice.account }, accounts, { it.label }, { choice.account = it.id })
    GroupLabel(stringResource(R.string.ui_category))
    ChipPicker(Categories, choice.category, { categoryLabel(it) }) { choice.category = it }
    if (c.merchant != null && alias == null) HfTextField(choice.merchantName, { choice.merchantName = it }, stringResource(R.string.ui_name_for_lipa_namba, c.merchant))
    SecondaryButton(stringResource(R.string.oh_approve_post), onPost, Modifier.fillMaxWidth().heightIn(min = 48.dp))
}

@Composable
private fun PaymentDock(app: HellFireApp, c: FinanceCandidate, choice: PaymentChoice, aliases: List<MerchantAlias>, onMessage: (String) -> Unit, onNext: () -> Unit) {
    val scope = rememberCoroutineScope()
    var busy by remember(c.id) { mutableStateOf(false) }
    val saved = stringResource(R.string.oh_details_saved)
    val pick = stringResource(R.string.oh_pick_account_category)
    Row(Modifier.fillMaxWidth().padding(horizontal = ScreenPadding, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        SecondaryButton(stringResource(R.string.oh_later), {
            busy = true
            scope.launch {
                runCatching { withContext(Dispatchers.IO) { paymentQuestion(app, c)?.let { Clarifications.defer(app, it) } } }
                    .onFailure { if (it is CancellationException) throw it; Diagnostics.warn(it) }
                busy = false; onNext()
            }
        }, Modifier.weight(1f).heightIn(min = 52.dp), enabled = !busy)
        PrimaryButton(stringResource(R.string.oh_save_details), {
            val account = choice.account; val category = choice.category
            if (account == null || category == null) { onMessage(pick); return@PrimaryButton }
            busy = true
            scope.launch {
                runCatching {
                    withContext(Dispatchers.IO) {
                        val question = paymentQuestion(app, c)
                        if (question != null) Clarifications.answer(app, question, "PAYMENT", account, category, "", "", "", "", false,
                            merchantName = choice.merchantName.trim(), paymentKind = c.kind)
                        else {
                            app.database.finances().suggestReview(c.id, account, category)
                            val known = aliases.any { it.provider == c.provider && it.number == c.merchant }
                            if (c.merchant != null && !known && choice.merchantName.isNotBlank())
                                app.database.finances().merchant(MerchantAlias(c.provider, c.merchant, choice.merchantName.trim().take(200), category, System.currentTimeMillis()))
                        }
                    }
                }.onSuccess { onMessage(saved); onNext() }
                    .onFailure { if (it is CancellationException) throw it; Diagnostics.warn(it); onMessage(it.message ?: pick) }
                busy = false
            }
        }, Modifier.weight(1f), enabled = !busy, height = 52.dp)
    }
}

/** The open clarification capture asked about this payment, if any. */
private suspend fun paymentQuestion(app: HellFireApp, c: FinanceCandidate): String? =
    app.database.clarifications().forSource(c.sourceId).firstOrNull { it.kind == "PAYMENT" && it.targetId == c.id }?.id
