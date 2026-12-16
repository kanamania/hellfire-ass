package com.hellfire.ass.finance

/** Recognizes common provider notices in messages the payment parser could not read. */
object FinanceNotice {
    private val rules = listOf(
        "FAILED" to Regex("(?i)\\b(declined|insufficient funds|huna salio la kutosha|salio (?:lako )?halitoshi|haujafanikiwa|haikufanikiwa|kimezidi|can'?t process|receiver not found|ni kubwa kuliko)\\b"),
        "PENDING" to pending,
        "CONFIRMATION" to confirmation,
        "SECURITY" to Regex("(?i)\\b(namba (?:ya|yako) siri|tapeli)\\b"),
        "LOAN" to Regex("(?i)\\b(songesha|kamilisha|jiboost|mgodi|nipige tafu|daka)\\b"),
        "OFFER" to Regex("(?i)\\b(sasa unaweza|you can now|unaweza kukopa|kupata mkopo|to get a loan|bonasi|bonus|punguzo|wekeza|ofa yako|nafasi ya kushinda|droo|habari njema|usipitwe|usikwame|rahisisha|vigezo na masharti|ni rahisi|kukukumbusha|furahia|haijawahi|pata mkopo)\\b|\\bget [0-9.]+ ?gb\\b"),
        "BALANCE" to Regex("(?i)salio muda wa maongezi|current balance\\s*:|main balance\\s*:|kiwango chako cha|kikomo chako cha"),
        "USAGE" to Regex("(?i)umefikia [0-9]+%|umetumia takri|umetumia sek|umetumia [0-9.,]+ tzs kwa sek|zinakaribia kuisha|zimeisha|kimekwisha muda|you have received [0-9.]+ ?(?:gb|mb|minutes)|umenunua kikamilifu|kimewezeshwa|^una (?:dakika|sms|mb)\\b"),
    )

    /** The kind of non-payment notice, or null when the message may describe a payment. */
    fun of(text: String): String? = rules.firstOrNull { it.second.containsMatchIn(text) }?.first

    fun skipsQuestion(text: String): Boolean = when {
        notAPayment(text) -> true
        confirmation.containsMatchIn(text) -> false // The matching debit alert may be missing.
        else -> of(text) != null && !FinanceParser.hasPaymentDirection(text)
    }

    /** A DTB TIPS/TANQR "successfully processed" message: it may repeat a debit alert or be the only record of it. */
    fun isConfirmation(text: String) = confirmation.containsMatchIn(text)

    /** Request acknowledgments and deposit-limit ads can contain both a direction word and an amount. */
    fun notAPayment(text: String) = pending.containsMatchIn(text) || depositOffer.containsMatchIn(text)
}

private val pending = Regex("(?i)\\binstant payment transfer request\\b[^\\n]{0,240}\\b(?:is )?being processed\\b")
private val confirmation = Regex("(?i)\\btips transaction of\\b.{0,160}\\bsuccessfully processed\\b|\\btanqr transaction is successfully processed\\b")
private val depositOffer = Regex("(?i)^(?:dear customer,?\\s+)?you can now deposit up to\\b")
