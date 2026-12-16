package com.hellfire.ass

import android.app.Application
import android.content.Context
import androidx.room.Room
import com.hellfire.ass.data.EventDatabase
import com.hellfire.ass.events.NotificationSnapshot
import com.hellfire.ass.finance.AccountStatements
import com.hellfire.ass.finance.FinanceAccount
import com.hellfire.ass.finance.FinanceCandidate
import com.hellfire.ass.finance.FinanceParser
import com.hellfire.ass.finance.LedgerEntry
import com.hellfire.ass.finance.ProviderBalance
import com.hellfire.ass.security.PayloadCipher
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AccountStatementsTest {
    private lateinit var app: HellFireApp
    private lateinit var db: EventDatabase

    @Before fun setup() {
        val context = RuntimeEnvironment.getApplication()
        db = Room.inMemoryDatabaseBuilder(context, EventDatabase::class.java).build()
        app = HellFireApp()
        ReflectionHelpers.callInstanceMethod<Unit>(app, "attach", ClassParameter.from(Context::class.java, context))
        ReflectionHelpers.setField(app, "database\$delegate", lazyOf(db))
        ReflectionHelpers.setField(app, "cipher\$delegate", lazyOf(PayloadCipher(KeyGenerator.getInstance("AES").apply { init(256) }.generateKey())))
        app.getSharedPreferences("capture", 0).edit().putBoolean("clarify_after_capture", false).commit()
    }
    @After fun close() = db.close()

    private suspend fun sms(key: String, sender: String, text: String): String {
        val at = System.currentTimeMillis()
        val id = app.events.store(NotificationSnapshot(key, "fixture", at, at, source = "android_sms",
            fields = mapOf("text" to listOf(text), "sender_hint" to listOf(sender))), app.packageName)!!.id
        app.finances.collect(id, at, sender, text)
        return id
    }

    @Test fun counterparty_names_come_from_the_message_wording() {
        val cases = mapOf(
            "QK12ABC3D4 Confirmed. Tsh5,000.00 sent to JOHN DOE on 26/11/26. Total transaction cost, Tsh 300.00" to "JOHN DOE",
            "QK12ABC3D4 Confirmed. JOHN DOE has received Tsh 25000 on 2026-12-01" to "JOHN DOE",
            "QK12ABC3D4 Confirmed. You have received Tsh 25000 from JOHN DOE on 2026-12-01." to "JOHN DOE",
            "JOHN DOE sent you TZS 10,000. Ref ABC12345" to "JOHN DOE",
            "Imethibitishwa. Tsh10,000.00 imetumwa kwa LUKU kwenye akaunti namba 12345678901." to "LUKU",
            "Umelipa 5,000 Tsh kwenda YATOSHA BUNDLE. Makato Tsh 0.00." to "YATOSHA BUNDLE",
            "Umelipa ada TZS 500,000 kwa SHULE YA MSINGI. Ref ABC12345" to "SHULE YA MSINGI",
            "Synthetic TZS 50,000 credited to your account from JOHN" to "JOHN",
            "Paid TZS 3,000 to DUKA. Ref ABC12345" to "DUKA",
            "Synthetic umetuma kwa Juma TZS 5,000" to "Juma",
            "Umepokea Tsh 120.00 kutoka AIRTEL MONEY GAWIO LA FAIDA." to "AIRTEL MONEY GAWIO LA FAIDA",
        )
        for ((text, name) in cases) assertEquals(text, name, FinanceParser.counterparty(text))
        assertNull(FinanceParser.counterparty("Dear Asha, TIPS transaction of TZS 30000.00 from 1XXXXX2345 to 255700000000 has been successfully processed Ref 12345678"))
        assertNull(FinanceParser.counterparty("Umepokea mkopo wa Tsh 500.00. Salio Tsh 1,500.00."))
        assertTrue(FinanceParser.isLoan("Umepokea mkopo wa Tsh 500.00. Salio Tsh 1,500.00."))
    }

    @Test fun mpesa_total_fee_wording_is_a_fee() {
        val parsed = FinanceParser.parse("M-PESA", "QK12ABC3D4 Imethibitishwa. Tsh10,000.00 imetumwa kwa TIPS-CRDB kwenye akaunti namba 0150000000 tarehe 1/12/26 saa 10:00 AM Ada Jumla Tsh500.00")!!
        assertEquals(10_000, parsed.amount)
        assertEquals(500, parsed.fee)
    }

    @Test fun pending_mpesa_fee_missed_by_the_old_parser_is_repaired_without_posting() = runBlocking {
        val text = "QK12ABC3D4 Imethibitishwa. Tsh10,000.00 imetumwa kwa TIPS-CRDB kwenye akaunti namba 0150000000 tarehe 1/12/26 saa 10:00 AM Ada Jumla Tsh500.00"
        val source = sms("old-fee", "M-PESA", text)
        val saved = db.finances().candidatesFor(source).single()
        db.finances().correctReviewFee(saved.id, 0)
        db.finances().candidate(FinanceCandidate("mismatch", source, position = 1, provider = "MPESA", reference = "QK12ABC3D4",
            kind = "EXPENSE", amount = 1, fee = 0, merchant = null, evidence = text, occurredAt = 1))
        db.finances().candidate(FinanceCandidate("posted", source, position = 2, provider = "MPESA", reference = "QK12ABC3D4",
            kind = "EXPENSE", amount = 10_000, fee = 0, merchant = null, evidence = text, occurredAt = 2, state = "APPROVED"))
        val school = sms("school", "M-PESA", "Umelipa ada TZS 500,000 kwa SHULE YA MSINGI. Ref ABC12345")
        val schoolSaved = db.finances().candidatesFor(school).single()
        assertEquals(0, schoolSaved.fee)
        assertEquals(1, AccountStatements.repairPendingFees(db))
        assertEquals(500, db.finances().findCandidate(saved.id)!!.fee)
        assertEquals(0, db.finances().findCandidate("mismatch")!!.fee)
        assertEquals(0, db.finances().findCandidate("posted")!!.fee)
        assertEquals(0, db.finances().findCandidate(schoolSaved.id)!!.fee)
        assertEquals(0, AccountStatements.repairPendingFees(db))
        assertEquals(0, db.finances().entryCount())
        assertEquals(1, AccountStatements.setUp(app))
        assertEquals(500, AccountStatements.load(db).statements.single().waiting.fees)
        val repaired = db.finances().findCandidate(saved.id)!!
        app.finances.approve(repaired.id, repaired.accountId!!, repaired.kind, repaired.category ?: "Transfer", "Payee")
        assertEquals(-500, db.finances().allEntries().single { it.kind == "FEE" }.amount)
    }

    private fun entry(id: String, kind: String, amount: Long, account: String = "m", reverses: String? = null) =
        LedgerEntry(id, account, "k:$id", kind, amount, "C", "d", 1, 1, id, reverses)
    private fun candidate(id: String, kind: String, amount: Long, fee: Long = 0, state: String = "REVIEW", account: String? = "m",
        evidence: String = "Synthetic", provider: String = "MPESA") =
        FinanceCandidate(id, "s$id", provider = provider, reference = null, kind = kind, amount = amount, fee = fee, merchant = null,
            evidence = evidence, occurredAt = id.hashCode().toLong(), state = state, accountId = account)

    @Test fun account_statement_separates_in_out_fees_and_opening_balance() {
        val accounts = listOf(FinanceAccount("m", "M-Pesa", "MPESA"))
        val entries = listOf(
            entry("open", "BALANCE", 1_000),
            entry("in", "INCOME", 10_000),
            entry("out", "EXPENSE", -3_000), entry("out:fee", "FEE", -100),
            entry("wrong", "EXPENSE", -2_000), entry("undo", "ADJUSTMENT", 2_000, reverses = "wrong"),
        )
        val candidates = listOf(
            candidate("w1", "INCOME", 5_000), candidate("w2", "EXPENSE", 1_500, fee = 50),
            candidate("dup", "EXPENSE", 9_999, state = "DUPLICATE"),
            candidate("tips", "EXPENSE", 7_000, evidence = "TIPS transaction of TZS 7000 to 255700000000 has been successfully processed"),
        )
        val st = AccountStatements.statements(accounts, entries, candidates, listOf(ProviderBalance("MPESA", 9_000, 5, "x"))).single()
        assertEquals(AccountStatements.Totals(10_000, 3_000, 100, 2), st.posted)
        assertEquals(AccountStatements.Totals(5_000, 1_500, 50, 2), st.waiting)
        assertEquals(1_000, st.adjustments)
        assertEquals(1_000 + 10_000 - 3_000 - 100, st.ledgerBalance)
        assertEquals(st.ledgerBalance + 5_000 - 1_500 - 50, st.total)
        assertEquals(9_000, st.stated!!.amount)
    }

    @Test fun people_and_lenders_total_posted_and_waiting_payments() {
        val parties = AccountStatements.parties(listOf(
            candidate("a", "INCOME", 25_000, evidence = "QK12ABC3D4 Confirmed. You have received Tsh 25000 from JOHN DOE on 2026-12-01."),
            candidate("b", "EXPENSE", 5_000, fee = 300, state = "APPROVED", evidence = "QK12ABC3D4 Confirmed. Tsh5,000.00 sent to John Doe on 26/11/26."),
            candidate("c", "EXPENSE", 1_000, state = "REJECTED", evidence = "Paid TZS 1,000 to JOHN DOE."),
            candidate("d", "INCOME", 500, evidence = "Umepokea mkopo wa Tsh 500.00. Salio Tsh 1,500.00."),
            candidate("e", "EXPENSE", 2_000, evidence = "Umefanikiwa kurejesha mkopo, kiasi cha Tsh 2,000.00."),
        ))
        val john = parties.single { it.name.equals("JOHN DOE", true) }
        assertEquals(AccountStatements.Totals(25_000, 5_000, 300, 2), john.totals)
        assertEquals(20_000, john.net)
        assertFalse(john.lender)
        val loan = parties.single { it.name == "M-Pesa loan" }
        assertTrue(loan.lender)
        assertEquals(-1_500, loan.net)
    }

    @Test fun provider_accounts_are_created_from_provider_messages_and_payments_assigned_without_posting() = runBlocking {
        sms("1", "SELCOM", "Umelipa TZS 15000 kwa DUKA. Ref SLC12345")
        sms("2", "SELCOM", "Umepokea TZS 40,000 kutoka kwa JUMA HAMISI. Ref SLC67890")
        // A person's message that only mentions a bank does not prove the owner banks there.
        sms("3", "+255700000000", "Umetuma TZS 5,000 kwa JUMA kupitia CRDB")
        assertEquals(1, AccountStatements.setUp(app))
        assertEquals(0, AccountStatements.setUp(app))
        val account = db.finances().allAccounts().single()
        assertEquals("Selcom" to "SELCOM", account.label to account.provider)
        val review = db.finances().reviewCandidates()
        assertTrue(review.filter { it.provider == "SELCOM" }.all { it.accountId == account.id })
        assertNull(review.single { it.provider == "CRDB" }.accountId)
        assertEquals(0, db.finances().entryCount())
        val overview = AccountStatements.load(db)
        assertEquals(AccountStatements.Totals(40_000, 15_000, 0, 2), overview.statements.single().waiting)
        assertTrue(overview.parties.any { it.name == "JUMA HAMISI" && it.net == 40_000L })
    }
}
