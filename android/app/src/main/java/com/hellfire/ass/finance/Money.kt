package com.hellfire.ass.finance

import java.math.BigDecimal
import java.util.Locale

object Money {
    fun tzs(text: String): Long {
        val value = text.trim().replace(Regex("(?i)^(TZS|TSH|TShs)[ .]*"), "").trim()
        require(Regex("(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:\\.0{1,2})?").matches(value)) { "Use whole TZS, for example 15000 or 15,000.00" }
        return BigDecimal(value.replace(",", "")).longValueExact().also { require(it > 0) }
    }
    /**
     * Provider messages may state cents ("TZS 12,345.50"). The ledger keeps whole shillings, so cents round half-up
     * (owner decision 2026-11-27); the original text stays in the evidence. Owner-typed amounts still use [tzs].
     */
    fun tzsRounded(text: String): Long {
        var value = text.trim().replace(Regex("(?i)^(TZS|TSH|TShs)[ .]*"), "").trim()
        // "5.000,00": dot thousands with comma decimals.
        if (EUROPEAN.matches(value)) value = value.replace(".", "").replace(',', '.')
        require(Regex("(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:\\.[0-9]{1,2})?").matches(value)) { "Not an amount" }
        return BigDecimal(value.replace(",", "")).setScale(0, java.math.RoundingMode.HALF_UP).longValueExact().also { require(it > 0) }
    }
    private val EUROPEAN = Regex("[0-9]{1,3}(?:\\.[0-9]{3})+,[0-9]{1,2}")
    fun display(amount: Long): String = "TZS " + String.format(Locale.ENGLISH, "%,d", amount)
    fun delta(kind: String, amount: Long): Long {
        require(amount > 0)
        return when (kind) {
            "INCOME", "REFUND" -> amount
            "EXPENSE", "FEE" -> Math.negateExact(amount)
            else -> error("Choose an explicit supported transaction type")
        }
    }
}

object FinanceChecks {
    fun balanceGap(stated: Long?, ledger: Long): Long? = stated?.let { if (it != ledger) it - ledger else null }
}

data class ParsedFinance(val provider: String, val reference: String?, val kind: String,
    val amount: Long, val fee: Long, val merchant: String?, val evidence: String)

/** Conservative candidate recognizers. Real provider-format accuracy needs a reviewed corpus. */
object FinanceParser {
    private val providers = linkedMapOf(
        "MPESA" to listOf("m-pesa", "mpesa"), "AIRTEL" to listOf("airtel money", "airtelmoney", "airtel"),
        "MIXX" to listOf("mixx by yas", "mixx", "tigo pesa", "tigopesa"), "HALOPESA" to listOf("halopesa", "halo pesa"),
        "AZAMPESA" to listOf("azampesa", "azam pesa"), "SELCOM" to listOf("selcom pesa", "selcom"),
        "CRDB" to listOf("crdb bank", "crdb"), "NMB" to listOf("nmb bank", "nmb"), "NBC" to listOf("nbc bank", "nbc"),
        "DTB" to listOf("diamond trust bank", "diamond trust", "dtb bank", "dtb"),
    )
    /** Longest alias first, so "azampesa" is never read as "mpesa". */
    private val aliases = providers.flatMap { (code, names) -> names.map { it to code } }.sortedByDescending { it.first.length }
    private fun named(text: String): String? =
        aliases.firstOrNull { (alias, _) -> Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(alias) + "(?![\\p{L}\\p{N}])").containsMatchIn(text) }?.second
    // "TZS 5,000" or "5,000 TZS" / "5000/=".
    // Thousands groups are exact, so the comma in "TZS 300, tozo" is punctuation, not part of the number.
    private const val NUMBER = "(?:[0-9]{1,3}(?:\\.[0-9]{3})+,[0-9]{1,2}|[0-9]{1,3}(?:,[0-9]{3})+|[0-9]{1,3}(?: [0-9]{3})+|[0-9]+)(?:\\.[0-9]{1,2})?(?![0-9])"
    // "1.5M" / "2.3K" shorthand counts only next to a currency word.
    private const val SHORT = "[0-9]+(?:\\.[0-9]{1,2})?[KkMm](?![\\p{L}\\p{N}-])"
    private val amount = Regex("(?i)\\b(?:TZS|TShs?|Tsh)\\.?\\s*($SHORT|$NUMBER)|(?<![\\p{L}\\p{N}])($SHORT|$NUMBER)\\s*(?:TZS|TShs?|Tsh|/=)")
    /** Whole shillings of a matched amount: "5,000", "5 000", "5.000,00", "1.5M", "2.3K". */
    private fun shillings(raw: String): Long {
        val unit = when (raw.last().uppercaseChar()) { 'K' -> 1_000L; 'M' -> 1_000_000L; else -> 0L }
        if (unit == 0L) return Money.tzsRounded(raw.replace(' ', ','))
        return BigDecimal(raw.dropLast(1)).multiply(BigDecimal(unit)).setScale(0, java.math.RoundingMode.HALF_UP).longValueExact().also { require(it > 0) }
    }
    // Plain "Ref"/"Kumbukumbu" words may be followed by "number"/"namba"; the other keywords also precede ordinary words ("Transaction charges"), so their id needs a digit.
    private val reference = Regex("(?i)\\b(?:(?:ref(?:erence)?|kumbukumbu|muamala)(?:\\s+(?:number|namba|nambari|no|na|id))?[ :#.-]+(?!(?:number|namba|nambari|no|na|id)\\b)" +
        "|(?:tid|txn|trans(?:action)?|receipt|risiti|control|ctrl|namba\\s+ya\\s+malipo)(?:\\s+(?:number|namba|nambari|no|na|id))?[ :#.-]+(?=[A-Z0-9-]*[0-9]))([A-Z0-9-]{5,40})\\b")
    // M-Pesa style "QK12ABC3D4 Confirmed." where the transaction ID leads the message without a keyword.
    private val leadingId = Regex("^\\s*([A-Z0-9]{8,12})\\.?\\s+(?i:confirmed|imethibitishwa|imekamilika)")
    private fun reference(text: String): String? = reference.find(text)?.groupValues?.get(1)
        ?: leadingId.find(text)?.groupValues?.get(1)?.takeIf { id -> id.any(Char::isLetter) && id.any(Char::isDigit) }
    /** Removes transaction ids so a web copy of a message does not carry them. Amounts and Lipa numbers stay. */
    fun redactReference(text: String): String {
        // Only ids with a digit: the keyword pattern also matches plain words ("Muamala umekamilika").
        val hide = { match: MatchResult -> match.groupValues[1].let { id -> if (id.any(Char::isDigit)) match.value.replace(id, "[reference]") else match.value } }
        return leadingId.replace(reference.replace(text, hide), hide)
    }
    private val merchant = Regex("(?i)\\b(?:lipa\\s+namba|merchant(?:\\s+id)?)[ :#-]*([0-9]{3,12})\\b")
    /**
     * Provider for a message. A known provider sender ID (the SMS address, e.g. "M-PESA", "AzamPesa") decides first;
     * the message text only decides when the sender names no provider, e.g. a notification or an email.
     */
    /** Provider whose own sender ID sent this message, ignoring the message text. */
    fun senderProvider(sender: String): String? = named(sender.lowercase(Locale.ROOT))
    fun provider(sender: String, text: String): String? =
        named(sender.lowercase(Locale.ROOT)) ?: named(text.lowercase(Locale.ROOT))
    private val balanceRegex = Regex("(?i)\\b(?:salio(?:\\s+[\\p{L}-]+){0,4}?|new\\s+balance(?:\\s+is)?|available\\s+balance(?:\\s+is)?|balance(?:\\s+is)?|bal)[\\s:.]*(?:TZS|TShs?|Tsh)\\s*([0-9][0-9,]*(?:\\.[0-9]{1,2})?)")
    /** Balance stated in a provider message, in whole TZS, or null. Display only. */
    fun balance(sender: String, text: String): Pair<String, Long>? {
        val provider = provider(sender, text) ?: return null
        val value = balanceRegex.find(text)?.groupValues?.get(1) ?: return null
        val amount = runCatching { java.math.BigDecimal(value.replace(",", "")).setScale(0, java.math.RoundingMode.HALF_UP).longValueExact() }.getOrNull() ?: return null
        return if (amount >= 0) provider to amount else null
    }
    private val airtime = Regex("(?i)\\b(airtime|bundles?|vifurushi|kifurushi|vocha|muda wa maongezi|recharge|mnos)\\b")
    private val cashOut = Regex("(?i)\\b(withdraw(?:al|n|ed)?|cash[- ]?out|kutoa pesa|umetoa|umetolewa)\\b")
    private val loan = Regex("(?i)\\b(mkopo|loan|deni|songesha)\\b")
    private val utilities = Regex("(?i)\\b(luku|umeme|tanesco|dawasa|maji)\\b")
    private val serviceFee = Regex("(?i)\\b(umekatwa|ussd|service (?:fee|charge))\\b")
    private val interest = Regex("(?i)\\b(gawio|interest|riba ya akiba)\\b")
    /** A starting category from the wording; the owner still confirms it. */
    fun categoryHint(kind: String, text: String): String? = when (kind) {
        "EXPENSE" -> when {
            loan.containsMatchIn(text) -> "Loans"
            airtime.containsMatchIn(text) -> "Airtime"
            utilities.containsMatchIn(text) -> "Utilities"
            cashOut.containsMatchIn(text) -> "Cash-out"
            serviceFee.containsMatchIn(text) -> "Fees"
            else -> null
        }
        "INCOME" -> when {
            loan.containsMatchIn(text) -> "Loans"
            interest.containsMatchIn(text) -> "Interest"
            else -> null
        }
        else -> null
    }
    fun parse(sender: String, text: String): ParsedFinance? {
        val provider = provider(sender, text) ?: return null
        if (FinanceNotice.notAPayment(text)) return null
        if (Regex("(?i)\\b(failed|unsuccessful|declined|imeshindwa|umeshindwa|haijafanikiwa|haikufanikiwa|haijakamilika|haujakamilika|inasubiri|pending)\\b").containsMatchIn(text)) return null
        val kind = kind(provider, text) ?: return null
        // A balance figure is never the payment amount.
        val balances = balanceRegex.findAll(text).map { it.range }.toList()
        val amounts = amount.findAll(text).filter { hit -> balances.none { hit.range.first in it } }.toList()
        val firstAmount = amounts.firstOrNull()?.range?.first ?: return null
        // Another currency before the amount ("paid USD 12.50"): the TZS figure is not the payment.
        if (foreignCurrency.containsMatchIn(text.substring(0, firstAmount))) return null
        // Plain "ada" is a fee only after the main amount: "Umelipa ada TZS 500,000 kwa SHULE" is a school-fee payment.
        val fees = feeRegex.findAll(text).filter { m -> !m.groupValues[1].equals("ada", ignoreCase = true) || m.range.first > firstAmount }.toList()
        val main = amounts.firstOrNull { hit -> fees.none { hit.range.first in it.range } } ?: return null
        return runCatching {
            val total = shillings(main.groups[1]?.value ?: main.groups[2]!!.value)
            val fee = fees.fold(0L) { sum, m ->
                // A zero fee ("fee TZS 0.00") fails the positive-amount check and adds nothing.
                Math.addExact(sum, runCatching { shillings(m.groupValues[2]) }.getOrDefault(0L))
            }
            ParsedFinance(provider, reference(text)?.uppercase(Locale.ROOT), kind,
                total, fee, merchant.find(text)?.groupValues?.get(1), text)
        }.getOrNull()
    }

    private val foreignCurrency = Regex("(?i)\\b(?:USD|EUR|GBP|KES|UGX|RWF|ZAR|CNY|AED)\\b|\\$")
    private val feeRegex = Regex("(?i)\\b((?:total\\s+)?transaction\\s+(?:cost|fee|charge)s?|fees?|charges?|makato|gharama(?:\\s+za\\s+muamala)?|tozo|levy|ada\\s+ya\\s+muamala|ada\\s+jumla|ada)" +
        "[\\s:,.-]*?(?:(?:ni|of|is)\\s+)?(?:TZS|TShs?|Tsh)?\\.?\\s*($NUMBER)")
    // Names are written in capitals or capitalized words: "sent to JOHN DOE", "kwa Juma", "kutoka SONGESHA".
    private const val NAME = "(\\p{Lu}[\\p{L}\\p{N}&'-]*(?:[ \\t]+\\p{Lu}[\\p{L}\\p{N}&'-]*){0,5})"
    private val partyAfter = Regex("(?<![\\p{L}\\p{N}])(?i:to|from|kwa|kwenda|kutoka(?:\\s+kwa)?)\\s+$NAME")
    private val partyBefore = Regex("(?<![\\p{L}\\p{N}])$NAME\\s+(?i:has\\s+received|sent\\s+you|amekutumia|amekuwekea)\\b")
    private val partyStop = setOf("on", "tarehe", "kwenye", "ref", "saa", "salio", "makato", "ada", "new", "balance", "account", "akaunti",
        "namba", "tsh", "tshs", "tzs", "total", "fee", "fees", "via", "at", "kama", "for", "your", "yako", "you", "kutumia", "using", "muamala")

    /** The other side of a payment as the message names it, or null. Display only; never changes a posted amount. */
    fun counterparty(text: String): String? {
        return (partyAfter.findAll(text) + partyBefore.findAll(text)).firstNotNullOfOrNull { m ->
            m.groupValues[1].split(Regex("[ \\t]+")).takeWhile { it.lowercase(Locale.ROOT) !in partyStop }
                .joinToString(" ").trim('-', '\'').takeIf { name -> name.length >= 2 && name.count(Char::isLetter) >= 2 }
        }
    }

    /** Loan wording ("mkopo", "loan", "Songesha"): the other side is a lender. */
    fun isLoan(text: String) = loan.containsMatchIn(text)

    fun sentToRecipient(text: String) =leadingId.containsMatchIn(text) && recipientReceived.containsMatchIn(text)
    private val recipientReceived = Regex("(?i)\\bconfirmed\\.\\s+[^.]{1,80}?\\bhas received\\s+(?:TZS|TShs?)\\.?\\s*[0-9]")
    private val refund = Regex("(?i)\\b(reversal|reversed|imebatilishwa|refund|returned|umerejeshewa)\\b")
    private val ownPhrase = Regex("(?i)\\bown\\s+account\\s+transfer\\b")
    private val swahiliOwn = Regex("(?i)\\bkutoka\\s+akaunti\\s+yako\\b.{0,80}?\\bkwenda\\s+akaunti\\s+yako\\b")
    private val englishOwn = Regex("(?i)\\b(?:transferred|transfer)\\b.{0,120}?\\bfrom\\s+(?:your|ur)\\s+(a/c|[\\p{L}\\p{N}-]+).{0,80}?\\bto\\s+(?:your|ur)\\s+(a/c|[\\p{L}\\p{N}-]+)")
    private val ownAccountWords = setOf("account", "wallet", "akaunti")
    private val incoming = Regex("(?i)\\b(received|umepokea|imeingia|umeweka|deposited|amekutumia|amekuwekea|sent\\s+you|paid\\s+you|imelipwa\\s+na|umewekewa|umetumiwa|deposit(?:ed)?)\\b|\\bCr\\b(?=[\\s:]*(?:TZS|TShs?|Tsh|[0-9]))|\\bcredited\\b(?!\\s+to\\s+(?!your|ur|you|account|a/c|akaunti))|\\btransferred\\s+(?:\\S+\\s+){0,4}?to\\s+(?:your|ur|you)\\b")
    private val outgoing = Regex("(?i)\\b(paid(?!\\s+you\\b)|debited|sent(?!\\s+you\\b)|umelipa|umetuma|imelipwa(?!\\s+na\\b)|umetoa|umetolewa|imetumwa(?!\\s+kwako\\b)|imetolewa|umefanikiwa\\s+kurejesha|umerejesha|umekatwa|withdrawn|withdrew|withdrawal|umenunua|bought|purchased)\\b|\\bDr\\b(?=[\\s:]*(?:TZS|TShs?|Tsh|[0-9]))|\\bcredited\\s+to\\s+(?!your|ur|you|account|a/c|akaunti)" +
        // "transferred" / "payment of ... successful" only when the text also names the owner as sender or a payee.
        "|\\byou(?:'ve|\\s+have)?\\s+transferred\\b|\\btransferred\\b(?=.{0,100}?\\bfrom\\s+(?:your|ur)\\s+(?:account|a/c|wallet)\\b)" +
        "|\\btransferred\\s+(?:\\S+\\s+){0,4}?to\\s+(?!your\\b|ur\\b|you\\b|account\\b|a/c\\b)\\p{L}" +
        "|\\bpayment\\s+of\\b(?=.{0,160}\\bsuccessful(?:ly)?\\b)(?!.{0,100}?\\b(?:received|credited|umepokea|from\\s+(?!your\\b|ur\\b)\\p{L}))(?=.{0,100}?(?:\\bto\\s+(?!your\\b|ur\\b|you\\b|account\\b|a/c\\b)\\p{L}|\\bfrom\\s+(?:your|ur)\\s+(?:account|a/c|wallet)\\b|\\bby\\s+you\\b))")

    /**
     * Direction from the owner's side. The earliest direction verb wins, so "debited TZS 50,000 and credited to JOHN"
     * is an expense. A reversed incoming payment ("the TZS 5,000 you received ... has been reversed") is money leaving.
     * OWN_TRANSFER only when both sides are the owner's accounts, or the text says "own account transfer".
     */
    private val otherPaymentWording = Regex("(?i)\\b(?:deducted|deduction|imetumwa kwako|malipo (?:yame|ya)\\p{L}*)\\b")
    fun hasPaymentDirection(text: String) = kind("", text) != null || otherPaymentWording.containsMatchIn(text)

    private fun kind(provider: String, text: String): String? {
        val inAt = incoming.find(text)?.range?.first
        val outAt = outgoing.find(text)?.range?.first
        if (refund.containsMatchIn(text)) return if (inAt != null && (outAt == null || inAt < outAt)) "EXPENSE" else "REFUND"
        if (ownTransfer(text)) return "OWN_TRANSFER"
        // M-Pesa tells the sender "QK12ABC3D4 Confirmed. JOHN DOE has received Tsh 5,000": money out, not in.
        if (provider == "MPESA" && sentToRecipient(text)) return "EXPENSE"
        return when {
            inAt == null && outAt == null -> null
            outAt == null -> "INCOME"
            inAt == null -> "EXPENSE"
            else -> if (outAt < inAt) "EXPENSE" else "INCOME"
        }
    }

    /**
     * Own-account movement: "transferred from your M-Pesa to your CRDB", "kutoka akaunti yako kwenda akaunti yako",
     * or "own account transfer". A named payee ("to JOHN", "kwa Juma") is not this.
     */
    private fun ownTransfer(text: String): Boolean {
        if (ownPhrase.containsMatchIn(text) || swahiliOwn.containsMatchIn(text)) return true
        val sides = englishOwn.find(text) ?: return false
        return ownAccount(sides.groupValues[1]) && ownAccount(sides.groupValues[2])
    }

    private fun ownAccount(token: String): Boolean {
        val word = token.lowercase(Locale.ROOT)
        return word == "a/c" || word in ownAccountWords || named(word) != null
    }
}

/** Swahili amounts as spoken: "elfu tano", "elfu kumi na tano", "laki mbili", "elfu mbili mia tano", "milioni moja". */
object SwahiliAmount {
    private val units = mapOf("moja" to 1L, "mbili" to 2L, "tatu" to 3L, "nne" to 4L, "tano" to 5L, "sita" to 6L, "saba" to 7L, "nane" to 8L, "tisa" to 9L)
    private val tens = mapOf("kumi" to 10L, "ishirini" to 20L, "thelathini" to 30L, "arobaini" to 40L, "hamsini" to 50L, "sitini" to 60L,
        "sabini" to 70L, "themanini" to 80L, "tisini" to 90L)
    private val multipliers = mapOf("mia" to 100L, "elfu" to 1_000L, "laki" to 100_000L, "milioni" to 1_000_000L)
    fun isWord(token: String) = token in units || token in tens || token in multipliers

    /**
     * Each multiplier is followed by a number below 100; the groups add up. A unit after a ten joins it under the same
     * multiplier, so "elfu kumi na tano" is 15,000, as people say it. [tokens] are lower-case words without "na".
     */
    fun parse(tokens: List<String>): Long? {
        var total = 0L
        var index = 0
        if (tokens.isEmpty()) return null
        while (index < tokens.size) {
            val multiplier = multipliers[tokens[index++]] ?: return null
            var count = 0L
            tens[tokens.getOrNull(index)]?.let { count += it; index++ }
            units[tokens.getOrNull(index)]?.let { count += it; index++ }
            if (count == 0L) return null
            total = Math.addExact(total, Math.multiplyExact(multiplier, count))
            // What follows a group and is not a multiplier is its remainder below 100: "mia tano hamsini" is 550, "elfu moja tano" is 1,005.
            if (index < tokens.size && tokens[index] !in multipliers) {
                var rest = 0L
                tens[tokens.getOrNull(index)]?.let { rest += it; index++ }
                units[tokens.getOrNull(index)]?.let { rest += it; index++ }
                if (rest == 0L) return null
                total = Math.addExact(total, rest)
            }
        }
        return total
    }
}

/** English amounts as spoken or typed in words: "three thousand five hundred", "twenty-five thousand", "one million two hundred thousand". */
object EnglishAmount {
    private val small = listOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve", "thirteen",
        "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen").withIndex().associate { it.value to it.index.toLong() }
    private val tens = listOf("twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety").withIndex().associate { it.value to (it.index + 2) * 10L }

    /** [tokens] are lower-case words; "and" and hyphens are allowed inside. Null unless every token is part of one number. */
    fun parse(tokens: List<String>): Long? {
        val words = tokens.flatMap { it.split('-') }.filter { it != "and" }
        if (words.isEmpty()) return null
        var total = 0L
        var current = 0L
        for (word in words) when {
            word in small && word != "zero" -> current += small.getValue(word)
            word in tens -> current += tens.getValue(word)
            word == "hundred" -> current = Math.multiplyExact(if (current == 0L) 1 else current, 100L)
            word == "thousand" || word == "million" -> {
                total = Math.addExact(total, Math.multiplyExact(if (current == 0L) 1 else current, if (word == "thousand") 1_000L else 1_000_000L))
                current = 0
            }
            else -> return null
        }
        return Math.addExact(total, current).takeIf { it > 0 }
    }
}

object CashParser {
    private val digits = Regex("(?i)(?:^|\\s)(?:TZS\\s*)?([0-9][0-9,]*(?:\\.00)?)$")
    private val missing = "Each cash item needs a description and a whole-shilling amount"

    /** "bodaboda 3000 na chakula elfu saba; soda elfu mbili mia tano" → one description and amount per item. */
    fun parse(text: String): List<Pair<String, Long>> {
        // "na" separates items, but also joins the words of one amount ("elfu kumi na tano"): a part made only of number words continues the item before it.
        val parts = mutableListOf<String>()
        for (part in text.split(Regex("(?i)\\s+na\\s+|;|\\n")).map { it.trim().trimEnd('.', ',', '!', '?').trim() }.filter(String::isNotEmpty)) {
            val numeric = part.lowercase().split(Regex("\\s+")).all(SwahiliAmount::isWord)
            if (numeric && parts.isNotEmpty()) parts[parts.lastIndex] = parts.last() + " " + part else parts += part
        }
        return parts.map { part ->
            val plain = part.replace(Regex("(?i)^nimelipa\\s+"), "")
            val match = digits.find(plain)
            val (description, value) = if (match != null) plain.substring(0, match.range.first).trim() to Money.tzs(match.groupValues[1])
            else {
                val tokens = plain.split(Regex("\\s+"))
                // The longest run of number words at the end that reads as an amount; earlier number words belong to the description ("soda mbili elfu tatu").
                fun words(from: Int) = tokens.drop(from).map { it.lowercase() }.let { SwahiliAmount.parse(it) ?: EnglishAmount.parse(it) }
                val start = tokens.indices.firstOrNull { from -> words(from) != null } ?: error(missing)
                tokens.take(start).joinToString(" ") to words(start)!!
            }
            require(description.isNotEmpty() && value > 0) { missing }
            description to value
        }.also { require(it.isNotEmpty() && it.size <= 20) }
    }

    /** Income as spoken: "mshahara 500000", or amount first: "50,000 kutoka kwa Juma" / "50000 from Juma". */
    fun parseIncome(text: String): List<Pair<String, Long>> {
        val amountFirst = Regex("(?i)^(?:TZS\\s*)?([0-9][0-9,]*(?:\\.00)?)\\s+(.+)$").find(text.trim().trimEnd('.', '!', '?'))
        return if (amountFirst != null) listOf(amountFirst.groupValues[2].trim().replaceFirstChar { it.uppercase() } to Money.tzs(amountFirst.groupValues[1])) else parse(text)
    }
}
