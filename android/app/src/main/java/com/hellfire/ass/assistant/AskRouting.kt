package com.hellfire.ass.assistant

import com.hellfire.ass.calendar.CalendarAgendaLogic

/** Intent decisions that sit between the fixed routers, kept free of Android types so they can be tested directly. */
object AskRouting {
    /** English news words always mean news; the Swahili "habari"/"taarifa" also mean "report" or "information". */
    private val explicitNews = Regex("\\b(news|headlines?|stories|story|breaking)\\b")
    private val tasks = Regex("\\b(tasks?|commitments?|ahadi|majukumu|reminders?|to-?dos?|kazi (?:za|zangu|zilizobaki))\\b")
    private val agenda = Regex("\\b(what do i have|what have i got|what's on|what is on|nina nini|nina kazi gani|nifanye nini)\\b")
    private val brief = Regex("\\b(brief|muhtasari)\\b")

    /** "nipe taarifa ya matumizi wiki hii" is a spending question, not news. */
    fun skipNews(lower: String): Boolean = !explicitNews.containsMatchIn(lower) &&
        (FinanceQuestion.isQuestion(lower) || catchup(lower) || weekly(lower) || com.hellfire.ass.insights.MoneyInsights.route(lower) != null || tasks(lower) || CalendarAgendaLogic.question.containsMatchIn(lower))
    private val balanceWord = Regex("\\b(balances?|salio|masalio)\\b")
    private val balanceVerb = Regex("^(please )?balance (my|the|our|your|out)\\b")
    private val notMoney = Regex("\\b(tasks?|schedule|calendar|meeting|time|work|life|diet|ratiba|kazi|mkutano|muda|maisha|ahadi)\\b")
    /** Only a noun-use money question ("what is my balance", "salio la M-Pesa"), not "balance my schedule" or "balance of the task". */
    fun balance(lower: String): Boolean = balanceWord.containsMatchIn(lower) && !balanceVerb.containsMatchIn(lower) && !notMoney.containsMatchIn(lower)
    private val weekly = Regex("\\b(weekly review|week in review|review (?:of )?(?:my|the) week|mapitio ya wiki|mapitio ya wiki hii)\\b")
    fun weekly(lower: String): Boolean = weekly.containsMatchIn(lower)
    fun catchup(lower: String): Boolean = com.hellfire.ass.insights.Catchup.asks(lower)
    fun brief(lower: String): Boolean = brief.containsMatchIn(lower) && !FinanceQuestion.isQuestion(lower)
    fun tasks(lower: String): Boolean = tasks.containsMatchIn(lower) || agenda.containsMatchIn(lower)
    /** Only agreements the owner was part of: "we"/"I" in English, tu-/ni- verbs or yetu/yangu in Swahili. Other parties' deals stay with News. */
    private val agreementPhrase = Regex("(?i)\\b(?:what did (?:we|i)\\b.{0,60}?\\bagree|what did\\b.{0,60}?\\s(?:and|&)\\s+(?:i|me)\\s+agree" +
        "|what did\\b.{0,60}?\\bagree\\b.{0,40}?\\b(?:with|to)\\s+(?:me|us)|what (?:have )?(?:we|i) agreed|(?:tu|ni)(?:li|me)kubaliana|makubaliano\\s+(?:yetu|yangu))\\b")
    private val agreementWords = Regex("(?i)\\b(?:agree|agreed|\\w*kubaliana|makubaliano(?:\\s+(?:yetu|yangu))?)\\b")
    fun agreement(lower: String): Boolean = agreementPhrase.containsMatchIn(lower)
    fun agreementRemainder(query: String): String =
        agreementWords.replace(query, " ").replace(Regex("\\s+"), " ").trim().trimEnd('?', '.', '!')
    fun agreementText(found: Boolean, searchText: String): String =
        if (found) "Saved passages that may be the agreement. This is not a conclusion.\n$searchText" else "No saved message states that agreement."
    /** Task lists for a generic "what do I have" also show that window's appointments. */
    fun withAgenda(lower: String): Boolean = agenda.containsMatchIn(lower) || CalendarAgendaLogic.question.containsMatchIn(lower)
    /** A short "na ..."/"and ..." follow-up continues a money question only if it names no other subject. */
    fun financeFollowUp(lower: String): Boolean = FinanceQuestion.followUp(lower) && !tasks(lower) &&
        !CalendarAgendaLogic.question.containsMatchIn(lower) && !explicitNews.containsMatchIn(lower) && !brief.containsMatchIn(lower)

    const val CONTEXT_MILLIS = 10 * 60_000L
}
