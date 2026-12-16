package com.hellfire.ass.clarification

import com.hellfire.ass.finance.FinanceNotice

/** Ordinary conversation and broadcast noise do not need owner decisions. */
object ClarificationPolicy {
    private val promise = Regex("(?i)\\b(i will|i'll|we will|promise|nitak\\p{L}*|nital\\p{L}*|tutak\\p{L}*|utak\\p{L}*|atan\\p{L}*)\\b")
    private val relevant = Regex("(?i)\\b(invoice|quotation|quote|meeting|deadline|appointment|pay|payment|due|ankara|kikao|malipo|lipa)\\b")
    val communicationSources = setOf("android_sms", "email_imap", "whatsapp_web", "whatsapp_business", "telegram")
    fun missing(label: String, text: String, hasPayment: Boolean, hasTask: Boolean): String? = when {
        label in setOf("PROMOTION_CANDIDATE", "SYSTEM", "SECURITY_REDACTED", "CONTENT_UNAVAILABLE", "REMOVAL_RECORD") -> null
        label == "FINANCE_CANDIDATE" && !hasPayment -> if (FinanceNotice.skipsQuestion(text)) null else "PAYMENT_DETAILS"
        !hasTask && promise.containsMatchIn(text) && relevant.containsMatchIn(text) -> "TASK_DETAILS"
        label == "UNCLASSIFIED" && !hasPayment && !hasTask && relevant.containsMatchIn(text) -> "PURPOSE"
        else -> null
    }
    fun delayMinutes(value: Int) = value.coerceIn(1, 15)
    fun paymentAction(text: String) = Regex("(?i)\\b(paid|payment|received|debited|credited|sent|withdrawn|bought|purchased|reversed|refund|fees?|charges?|deducted|umelipa|umepokea|umetuma|umetoa|umenunua|muamala|makato|tozo)\\b")
        .containsMatchIn(text)
    fun missingPayment(account: String?, category: String?) = account.isNullOrBlank() || category.isNullOrBlank()
}
