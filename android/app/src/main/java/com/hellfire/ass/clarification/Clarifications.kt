package com.hellfire.ass.clarification

import androidx.room.withTransaction
import com.hellfire.ass.HellFireApp
import com.hellfire.ass.communications.ActionAudit
import com.hellfire.ass.data.SourceEvent
import com.hellfire.ass.events.NotificationNormalizer
import com.hellfire.ass.finance.FinanceCandidate
import com.hellfire.ass.finance.Money
import com.hellfire.ass.finance.ReviewChoices
import com.hellfire.ass.tasks.AssistantTask
import com.hellfire.ass.tasks.TaskTime
import com.hellfire.ass.ui.EventText
import java.util.UUID

object Clarifications {
    fun enabled(app: HellFireApp) = app.getSharedPreferences("capture", 0).getBoolean("clarify_after_capture", true)
    fun delayMinutes(app: HellFireApp) = ClarificationPolicy.delayMinutes(app.getSharedPreferences("capture", 0).getInt("clarify_delay_minutes", 2))

    suspend fun collect(app: HellFireApp, event: SourceEvent, label: String, now: Long = System.currentTimeMillis()) {
        if (!event.contentAvailable || event.securitySensitive || event.kind == "REMOVED" ||
            (event.source !in ClarificationPolicy.communicationSources && event.source != "android_notification")) return
        val fields = EventText.fields(app, event)
        val category = fields["category"]?.firstOrNull()
        if (event.source == "android_notification" && category !in setOf("msg", "email", "social") && label != "FINANCE_CANDIDATE") return
        val text = EventText.raw(app, event)
        if (text.isBlank()) return
        val db = app.database
        val payments = db.finances().candidatesFor(event.id)
        for (payment in payments.filter { it.state == "REVIEW" }) {
            val key = ReviewChoices.key(app, payment)
            val saved = app.skills.payment(key, payment.id, event.id, applied = false)?.second
                ?: ReviewChoices.read(app, key)
            val alias = payment.merchant?.let { db.finances().merchant(payment.provider, it) }
            val account = payment.accountId ?: saved?.first?.takeIf { db.finances().account(it) != null }
            val categoryChoice = payment.category ?: saved?.second ?: alias?.category
            db.finances().suggestReview(payment.id, account, categoryChoice)
            if (ClarificationPolicy.missingPayment(account, categoryChoice) || (payment.merchant != null && alias == null))
                add(app, event, "PAYMENT", payment.id, now)
        }
        val tasks = db.tasks().fromSource(event.id)
        tasks.filter { it.state == "REVIEW" }.forEach {
            if (duplicateTask(app, event, it, now)) db.tasks().close(it.id, "DUPLICATE", now)
            else add(app, event, "TASK", it.id, now)
        }
        ClarificationPolicy.missing(label, text, payments.isNotEmpty(), tasks.isNotEmpty())?.let {
            add(app, event, it, event.id, now)
        }
    }

    private suspend fun add(app: HellFireApp, source: SourceEvent, kind: String, target: String, now: Long) {
        val id = NotificationNormalizer.sha256("clarify:$kind:$target")
        app.database.clarifications().insert(CaptureQuestion(id, source.id, kind, target,
            createdAt = now, updatedAt = now, notBefore = now + delayMinutes(app) * 60_000L))
    }

    /** Coalesce only a corroborated identity and exact body/timing on different capture channels. */
    private suspend fun duplicateTask(app: HellFireApp, source: SourceEvent, task: AssistantTask, now: Long): Boolean {
        suspend fun identity(event: SourceEvent): String? {
            val payload = org.json.JSONObject(app.cipher.decrypt(event.encryptedPayload).toString(Charsets.UTF_8))
            if (payload.optBoolean("is_group_conversation")) return null
            val raw = EventText.fields(app, event)["sender_hint"]?.firstOrNull() ?: return null
            val key = com.hellfire.ass.insights.Handles.key(raw) ?: return null
            val aliases = app.database.people().all()
            if (com.hellfire.ass.insights.Handles.person(key))
                return aliases.firstOrNull { it.handle == key }?.personKey ?: key
            return aliases.filter { it.name.equals(raw.trim(), true) }.mapNotNull { it.personKey }.distinct().singleOrNull()
        }
        val person = identity(source) ?: return false
        fun body(event: SourceEvent) = EventText.body(EventText.fields(app, event)).trim().replace(Regex("\\s+"), " ")
        val text = body(source).takeIf { it.isNotEmpty() } ?: return false
        for (q in app.database.clarifications().open()) {
            if (q.kind != "TASK" || q.sourceId == source.id) continue
            val other = app.database.events().find(q.sourceId) ?: continue
            if (source.source == other.source && source.packageName == other.packageName) continue
            if (kotlin.math.abs(source.occurredAt - other.occurredAt) > 90_000 || identity(other) != person || body(other) != text) continue
            val existing = app.database.tasks().task(q.targetId) ?: continue
            if (existing.dueAt != task.dueAt || existing.party != task.party) continue
            app.database.communications().audit(ActionAudit(UUID.randomUUID().toString(), task.id, "CAPTURE_DUPLICATE_LINKED", q.targetId, now))
            return true
        }
        return false
    }

    /** Another review screen may have resolved the decision before notification delivery. */
    suspend fun reconcile(app: HellFireApp, now: Long = System.currentTimeMillis()) {
        val db = app.database
        for (q in db.clarifications().open()) {
            val source = db.events().find(q.sourceId)
            val resolved = source == null || !source.contentAvailable || source.securitySensitive || when (q.kind) {
                "PAYMENT" -> db.finances().findCandidate(q.targetId).let { payment ->
                    payment == null || payment.state != "REVIEW" || (!ClarificationPolicy.missingPayment(payment.accountId, payment.category) &&
                        (payment.merchant == null || db.finances().merchant(payment.provider, payment.merchant) != null))
                }
                "TASK" -> db.tasks().task(q.targetId).let { it == null || it.state != "REVIEW" }
                else -> false
            }
            if (resolved) db.clarifications().close(q.id, "RESOLVED", null, now)
        }
        ClarificationWork.refresh(app)
    }

    suspend fun defer(app: HellFireApp, id: String, minutes: Int = 30) {
        require(minutes in 1..1440)
        val now = System.currentTimeMillis()
        app.database.clarifications().defer(id, now + minutes * 60_000L, now)
        ClarificationWork.refresh(app)
        ClarificationWork.schedule(app, replace = true)
    }

    suspend fun dismiss(app: HellFireApp, id: String) = app.database.withTransaction {
        val q = requireNotNull(app.database.clarifications().find(id))
        if (q.state != "OPEN") return@withTransaction
        if (q.kind == "PAYMENT" && app.database.finances().findCandidate(q.targetId)?.state == "REVIEW") app.finances.reject(q.targetId)
        if (q.kind == "TASK" && app.database.tasks().task(q.targetId)?.state == "REVIEW")
            app.database.tasks().close(q.targetId, "REJECTED", System.currentTimeMillis())
        app.database.clarifications().close(id, "DISMISSED", null, System.currentTimeMillis())
        audit(app, q, "OWNER_CLARIFICATION_DISMISS")
    }.also { ClarificationWork.refresh(app) }

    /** Saves missing fields for review; never posts a ledger entry or activates an alarm. */
    suspend fun answer(app: HellFireApp, id: String, type: String, accountId: String?, category: String?,
        amount: String, title: String, due: String, party: String, remember: Boolean, note: String = "",
        merchantName: String = "", paymentKind: String = "EXPENSE"): String = app.database.withTransaction {
        val db = app.database
        val q = requireNotNull(db.clarifications().find(id))
        require(q.state == "OPEN") { "This question was already resolved." }
        val source = requireNotNull(db.events().find(q.sourceId))
        require(source.contentAvailable && !source.securitySensitive) { "The source is no longer available." }
        val safe = NotificationNormalizer.normalize(com.hellfire.ass.events.NotificationSnapshot("clarification", "owner", 0, 0,
            fields = mapOf("text" to listOf(title, note, merchantName))), "hellfire")!!
        require(!safe.securitySensitive && !safe.contentRedacted) { "Remove authentication content from your answer." }
        when (type) {
            "PAYMENT" -> {
                val chosenAccount = requireNotNull(accountId) { "Choose an account first." }
                requireNotNull(db.finances().account(chosenAccount)) { "Choose an existing account." }
                require(!category.isNullOrBlank() && category.length <= 60) { "Choose a category." }
                val existing = if (q.kind == "PAYMENT") requireNotNull(db.finances().findCandidate(q.targetId)) else null
                require(existing == null || existing.state == "REVIEW") { "This payment was already reviewed." }
                require(existing != null || paymentKind in setOf("EXPENSE", "INCOME", "OWN_TRANSFER", "REFUND")) { "Choose what the amount means." }
                val payment = existing ?: FinanceCandidate(NotificationNormalizer.sha256("clarified-payment:" + q.sourceId), q.sourceId,
                    provider = "MANUAL", reference = null, kind = paymentKind, amount = Money.tzs(amount), fee = 0,
                    merchant = null, evidence = EventText.raw(app, source).take(4000), occurredAt = source.occurredAt)
                if (existing == null) db.finances().candidate(payment)
                db.finances().suggestReview(payment.id, accountId, category)
                payment.merchant?.let { number ->
                    val alias = db.finances().merchant(payment.provider, number)
                    if (alias == null) {
                        require(merchantName.isNotBlank() && merchantName.length <= 200) { "Name this merchant, or choose Later until you know." }
                        db.finances().merchant(com.hellfire.ass.finance.MerchantAlias(payment.provider, number, merchantName.trim(), category, System.currentTimeMillis()))
                    }
                }
                if (remember && existing != null) {
                    val key = ReviewChoices.key(app, payment)
                    val old = app.skills.payment(key, payment.id, source.id, applied = false)?.second ?: ReviewChoices.read(app, key)
                    require(old == null || old == (accountId to category)) { "A different saved mapping exists. Change it in Skills after reviewing the conflict." }
                    ReviewChoices.save(app, key, chosenAccount, category)
                }
            }
            "TASK" -> {
                require(title.isNotBlank() && title.length <= 300)
                require(party in setOf("OWNER", "OTHER")) { "Choose who is responsible." }
                val at = TaskTime.parse(due)
                require(at > System.currentTimeMillis()) { "Choose a future time." }
                if (q.kind == "TASK") {
                    require(db.tasks().suggest(q.targetId, title.trim(), at, party, System.currentTimeMillis()) == 1) { "This task was already reviewed." }
                } else db.tasks().insert(AssistantTask(NotificationNormalizer.sha256("clarified-task:" + q.sourceId), q.sourceId,
                    title.trim(), at, party = party, evidence = EventText.raw(app, source).take(4000),
                    createdAt = System.currentTimeMillis(), updatedAt = System.currentTimeMillis()))
            }
            "MESSAGE" -> require(note.length <= 1000)
            else -> throw IllegalArgumentException("Choose Payment, Task or Message.")
        }
        val now = System.currentTimeMillis()
        val answer = org.json.JSONObject().put("type", type).put("account", accountId).put("category", category)
            .put("amount", amount).put("paymentKind", paymentKind).put("merchantName", merchantName)
            .put("title", title).put("due", due).put("party", party).put("note", note.trim())
        db.clarifications().close(q.id, "RESOLVED", answer.toString(), now)
        if (note.isNotBlank()) {
            val sourceId = app.events.store(com.hellfire.ass.events.NotificationSnapshot("clarification:" + q.id, "owner.clarification", now, now,
                source = "owner_clarification", fields = mapOf("text" to listOf(note.trim())),
                provenance = mapOf("source_event_id" to q.sourceId, "question_id" to q.id)), app.packageName)!!.id
            db.memory().insert(com.hellfire.ass.memory.MemoryItem(NotificationNormalizer.sha256("clarification-memory:" + q.id),
                sourceId, "Clarification · " + type, note.trim(), "OWNER_NOTE", 100, now, now))
        }
        audit(app, q, "OWNER_CLARIFICATION_ANSWER")
        "Details saved. Payments still need posting approval; tasks still need activation in Review."
    }.also { ClarificationWork.refresh(app) }

    private suspend fun audit(app: HellFireApp, q: CaptureQuestion, action: String) {
        app.database.communications().audit(ActionAudit(UUID.randomUUID().toString(), q.id, action, "REVIEW_ONLY", System.currentTimeMillis()))
    }
}
