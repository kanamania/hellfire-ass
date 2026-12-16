package com.hellfire.ass

import com.hellfire.ass.clarification.ClarificationPolicy
import com.hellfire.ass.finance.FinanceNotice
import com.hellfire.ass.finance.FinanceParser
import org.junit.Assert.*
import org.junit.Test

/** Synthetic messages in the shapes of the owner's Tanzanian provider SMS; names and numbers are invented. */
class FinanceNoticeTest {
    @Test fun notices_are_recognised_by_kind() {
        val cases = mapOf(
            "Umefikia 80% ya matumizi ya MB za kifurushi cha JFU, umebaki na 200 MB." to "USAGE",
            "Umetumia 12.50 TZS kwa sek 30. Get more Minutes & MBs." to "USAGE",
            "Ndugu mteja, kifurushi chako cha Internet SUPA kimekwisha muda wake." to "USAGE",
            "Sasa unaweza kukopa TZS. 5,000.00 kutoka SONGESHA." to "LOAN",
            "Weka 1,000/= au zaidi, kisha cheza KASINO upate bonasi 50%." to "OFFER",
            "Wekeza na M-WEKEZA upate faida hadi 12% kwa mwaka." to "OFFER",
            "Habari, Vodacom ina furaha kukukumbusha kuwa kununua vifurushi kwa M-Pesa ni rahisi. Tsh 1,000" to "OFFER",
            "Transaction of TSH 20,000.00 on card ending 1234 at SHOP declined due to Insufficient funds" to "FAILED",
            "Dear Customer, your TIPS Transaction request could not be completed, we can't process it now." to "FAILED",
            "Dear Asha, your Instant Payment transfer request for TZS 50,000.00 has been received successfully and is being processed." to "PENDING",
            "Dear Asha, TIPS transaction of TZS 30000.00 from 1XXXXX2345 to 255700000000 has been successfully processed Ref 12345678 Diamond Trust Bank" to "CONFIRMATION",
            "Dear Customer your TANQR transaction is successfully processed on 2026-12-01 10:00:00 Ref: 12345678 Diamond Trust Bank" to "CONFIRMATION",
            "Ndugu ASHA: Salio Muda wa Maongezi: Akaunti Kuu Tsh 0.00." to "BALANCE",
            "Account No. 12XXXX3456, Current Balance:TZS 1000.00.Available Balance:TZS 1000.00" to "BALANCE",
            "MUHIMU! Usimpe mtu yeyote Namba yako SIRI ya Airtel Money." to "SECURITY",
        )
        for ((text, kind) in cases) assertEquals(text, kind, FinanceNotice.of(text))
    }

    @Test fun payments_and_unclear_payments_are_not_notices() {
        assertNull(FinanceNotice.of("Umelipa 5,000 TSh kwa Mixx TNQR.SHOP. Makato TSh 50. Salio 10,000.00 TSh. TID: MP123456.A1"))
        assertNull(FinanceNotice.of("Payment was deducted. Available balance TZS 20000"))
        assertNull(FinanceNotice.of("ALERT: Your account no. 1XXXXX2345 has been debited with TZS 30000 for TIPS OUTGOING on 01/12/2026."))
    }

    @Test fun notices_ask_no_payment_question_but_unclear_payments_still_do() {
        assertNull(ClarificationPolicy.missing("FINANCE_CANDIDATE", "Umefikia 80% ya matumizi ya MB za kifurushi cha JFU Tsh 1,000", false, false))
        assertNull(ClarificationPolicy.missing("FINANCE_CANDIDATE", "Ndugu ASHA: Salio Muda wa Maongezi: Akaunti Kuu Tsh 0.00.", false, false))
        assertEquals("PAYMENT_DETAILS", ClarificationPolicy.missing("FINANCE_CANDIDATE", "Payment was deducted. Available balance TZS 20000", false, false))
    }

    @Test fun pending_requests_confirmations_and_adverts_are_not_payments() {
        assertNull(FinanceParser.parse("DTB", "Dear Asha, your Instant Payment transfer request for TZS 50,000.00 from 12XXXX3456 to 255700000000, has been received successfully and is being processed."))
        assertNull(FinanceParser.parse("DTBTANZANIA", "Dear Customer, you can now deposit up to TZS 10,000,000 per transaction at DTB wakala network."))
        assertNotNull(FinanceParser.parse("DTB", "ALERT: Your account no. 1XXXXX2345 has been debited with TZS 30000 for TIPS OUTGOING on 01/12/2026.Thank you. Diamond Trust Bank"))
    }

    @Test fun a_transaction_with_notice_wording_stays_visible() {
        val transfer = "QK12ABC3D4 Confirmed. You sent Tsh 8,000 to TEST SHOP. You can now buy a bundle."
        assertEquals("EXPENSE", FinanceParser.parse("M-PESA", transfer)?.kind)
        val foreignDebit = "Your account was debited USD 12.50. Current balance: TZS 50,000."
        assertNull(FinanceParser.parse("DTB", foreignDebit))
        assertEquals("PAYMENT_DETAILS", ClarificationPolicy.missing("FINANCE_CANDIDATE", foreignDebit, false, false))
        val confirmation = "Dear Customer, your TANQR transaction is successfully processed. Ref 12345678 Diamond Trust Bank"
        assertEquals("PAYMENT_DETAILS", ClarificationPolicy.missing("FINANCE_CANDIDATE", confirmation, false, false))
    }

    @Test fun mpesa_recipient_received_is_money_out() {
        val sent = FinanceParser.parse("M-PESA", "QK12ABC3D4 Confirmed. JOHN DOE has received Tsh 25000 on 2026-12-01 10:00:00.")!!
        assertEquals("EXPENSE", sent.kind)
        assertEquals(25_000L, sent.amount)
        assertTrue(FinanceParser.sentToRecipient("QK12ABC3D4 Confirmed. JOHN DOE has received Tsh 25000 on 2026-12-01"))
        assertEquals("INCOME", FinanceParser.parse("M-PESA", "QK12ABC3D4 Confirmed. You have received Tsh 25000 from JOHN DOE on 2026-12-01.")!!.kind)
    }

    @Test fun swahili_sends_and_repayments_are_money_out() {
        assertEquals("EXPENSE", FinanceParser.parse("M-PESA", "QK12ABC3D4 Imethibitishwa. Tsh10,000.00 imetumwa kwa TIPS-CRDB kwenye akaunti namba 0150000000 tarehe 1/12/26 saa 10:00 AM Ada Jumla Tsh500.00")!!.kind)
        assertEquals("EXPENSE", FinanceParser.parse("M-PESA", "QK12ABC3D4 Imethibitishwa. Tsh700.00 imetolewa kwenye akaunti yako ya M-Pesa tarehe 1/12/26 saa 10:00 AM kama malipo ya huduma.")!!.kind)
        val repaid = FinanceParser.parse("AirtelMoney", "Umefanikiwa kurejesha mkopo, kiasi cha Tsh 2,000.00. Salio jipya Tsh 8,000.00. Muamala: LR123456.A1")!!
        assertEquals("EXPENSE", repaid.kind)
        assertEquals("Loans", FinanceParser.categoryHint(repaid.kind, repaid.evidence))
    }

    @Test fun ussd_banking_charge_is_a_fee() {
        val fee = FinanceParser.parse("Airtel", "Ndugu Mteja, Umekatwa Tsh 100 kupata huduma za nambari ya kibenki(USSD), Salio lako ni 2500.00 TZS.")!!
        assertEquals("EXPENSE", fee.kind)
        assertEquals(100L, fee.amount)
        assertEquals("Fees", FinanceParser.categoryHint(fee.kind, fee.evidence))
    }

    @Test fun category_hints_follow_the_wording() {
        assertEquals("Airtime", FinanceParser.categoryHint("EXPENSE", "Umelipa 5,000 Tsh kwenda YATOSHA BUNDLE. Makato Tsh 0.00."))
        assertEquals("Airtime", FinanceParser.categoryHint("EXPENSE", "Umelipa Tsh10,000.00 kwenda MNOs . Makato Tsh 100.00"))
        assertEquals("Utilities", FinanceParser.categoryHint("EXPENSE", "Tsh5,000.00 imetumwa kwa LUKU kwenye akaunti namba 12345678901"))
        assertEquals("Loans", FinanceParser.categoryHint("INCOME", "Umepokea mkopo wa Tsh 500.00. Salio Tsh 1,500.00."))
        assertEquals("Interest", FinanceParser.categoryHint("INCOME", "Umepokea Tsh 120.00 kutoka AIRTEL MONEY GAWIO LA FAIDA."))
        assertNull(FinanceParser.categoryHint("INCOME", "Received airtime TZS 1,000"))
    }
}
