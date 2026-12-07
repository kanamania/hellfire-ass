package com.hellfire.ass

import com.hellfire.ass.communications.CommunicationMessage
import com.hellfire.ass.insights.DebtBalance
import com.hellfire.ass.insights.Interaction
import com.hellfire.ass.tasks.AssistantTask
import com.hellfire.ass.tasks.TaskConditions
import org.junit.Assert.*
import org.junit.Test

class SpecificTaskConditionsTest {
    private val handle = "mail:asha@example.invalid"
    private val aliases = mapOf(handle to "Asha")
    private val people = mapOf(handle to "person-asha")
    private fun request(id: String, at: Long = 100) = CommunicationMessage(id, "EMAIL_IMAP", "account-one", "<$id@example.invalid>",
        "source-$id", "<$id@example.invalid>", "owner@example.invalid", "asha@example.invalid", "Invoice", "Please confirm the invoice?", at, "OUTGOING")
    private fun owed(id: String) = AssistantTask(id, "s-$id", "Asha invoice repayment", 1000, party = "OTHER", evidence = "Promise", state = "ACTIVE",
        createdAt = 100, updatedAt = 100, direction = "OWED_TO_ME", amount = 50_000, personKey = "person-asha")

    @Test fun `only a reply to the exact linked email can resolve a reminder`() {
        val message = request("invoice")
        val condition = TaskConditions.bind("NO_REPLY:asha", listOf(message), emptyList(), aliases, people, 200)
        assertTrue(condition.startsWith("NO_REPLY_ID:"))
        val reply = Interaction(handle, "asha@example.invalid", "Email", true, 300, "Here is the invoice", "reply",
            thread = "account-one:${message.externalId}")
        assertTrue(TaskConditions.met(condition, emptyList(), listOf(reply), aliases, 200))
        for (unrelated in listOf(reply.copy(thread = "account-one:<another@example.invalid>"), reply.copy(thread = "account-two:${message.externalId}"),
            reply.copy(handle = "mail:other@example.invalid"), reply.copy(at = 199), reply.copy(incoming = false), reply.copy(channel = "SMS", thread = null)))
            assertFalse(unrelated.toString(), TaskConditions.met(condition, emptyList(), listOf(unrelated), aliases, 200))
    }

    @Test fun `ambiguous people or requests stay unlinked and keep reminding`() {
        val raw = "NO_REPLY:asha"
        assertEquals(raw, TaskConditions.bind(raw, listOf(request("one"), request("two")), emptyList(), aliases, people, 200))
        assertEquals(raw, TaskConditions.bind(raw, listOf(request("one")), emptyList(), aliases + ("mail:other@example.invalid" to "Asha"),
            people + ("mail:other@example.invalid" to "another-person"), 200))
        assertEquals(raw, TaskConditions.bind(raw, listOf(request("one").copy(channel = "WHATSAPP_WEB")), emptyList(), aliases, people, 200))
        assertTrue(TaskConditions.describe(raw).contains("rather than assume"))
    }

    @Test fun `an already answered email is not selected as an outstanding condition`() {
        val outgoing = request("one")
        val answered = outgoing.copy(id = "reply", externalId = "<reply@example.invalid>", sender = outgoing.recipient,
            recipient = outgoing.sender, direction = "INCOMING", occurredAt = 150)
        assertEquals("NO_REPLY:asha", TaskConditions.bind("NO_REPLY:asha", listOf(outgoing, answered), emptyList(), aliases, people, 200))
    }

    @Test fun `only completing the linked money commitment resolves a debt condition`() {
        val task = owed("loan-a")
        val condition = TaskConditions.bind("DEBT_UNPAID:asha", emptyList(), listOf(task), aliases, people, 200)
        assertEquals(task.id, TaskConditions.paymentTaskId(condition))
        val settled = task.copy(state = "DONE", completedAt = 300)
        assertTrue(TaskConditions.met(condition, emptyList(), emptyList(), aliases, 200, listOf(settled)))
        assertFalse(TaskConditions.met(condition, listOf(DebtBalance("Asha", 0, 300, null)), emptyList(), aliases, 200, listOf(task)))
        assertFalse(TaskConditions.met(condition, emptyList(), emptyList(), aliases, 200, listOf(settled.copy(id = "loan-b"))))
        assertFalse(TaskConditions.met(condition, emptyList(), emptyList(), aliases, 200, listOf(settled.copy(completedAt = 199))))
        assertEquals("DEBT_UNPAID:asha", TaskConditions.bind("DEBT_UNPAID:asha", emptyList(), listOf(task, owed("loan-b")), aliases, people, 200))
        assertFalse(TaskConditions.met("DEBT_TASK:malformed", emptyList(), emptyList(), aliases, 200, listOf(settled)))
    }
}
