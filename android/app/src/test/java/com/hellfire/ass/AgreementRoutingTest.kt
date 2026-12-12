package com.hellfire.ass

import com.hellfire.ass.assistant.AskRouting
import org.junit.Assert.*
import org.junit.Test

class AgreementRoutingTest {
    @Test fun `agreementPhrasesMatch`() {
        for (q in listOf(
            "what did we agree",
            "what did i agree",
            "what did we agree with asha in september about invoice",
            "what did asha and i agree about the invoice in september",
            "tulikubaliana",
            "tumekubaliana",
            "makubaliano",
            "tulikubaliana nini na asha septemba",
        )) assertTrue(q, AskRouting.agreement(q))
    }

    @Test fun `ordinaryQuestionsAreNotAgreements`() {
        assertFalse(AskRouting.agreement("tasks tomorrow"))
        assertFalse(AskRouting.agreement("spending this month"))
        assertFalse(AskRouting.agreement("what do i have today"))
        assertFalse(AskRouting.agreement("remind me to pay rent"))
    }

    @Test fun `remainderKeepsPersonAndMonth`() {
        val rest = AskRouting.agreementRemainder("what did we agree with Asha in September about invoice")
        assertTrue(rest, rest.contains("Asha"))
        assertTrue(rest, rest.contains("September"))
        assertFalse(rest, rest.contains("agree"))
        val sw = AskRouting.agreementRemainder("tulikubaliana na Asha septemba kuhusu invoice")
        assertTrue(sw, sw.contains("Asha"))
        assertTrue(sw, sw.contains("septemba"))
    }

    @Test fun `agreementTextPrefixesOrAbstains`() {
        assertEquals(
            "Saved passages that may be the agreement. This is not a conclusion.\npassage",
            AskRouting.agreementText(true, "passage"))
        assertEquals(
            "No saved message states that agreement.",
            AskRouting.agreementText(false, "No matching saved evidence found within these filters."))
    }
}
