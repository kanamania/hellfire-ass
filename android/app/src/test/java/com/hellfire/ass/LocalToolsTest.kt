package com.hellfire.ass

import com.google.ai.edge.litertlm.ToolCall
import com.hellfire.ass.ai.LocalTools
import com.hellfire.ass.assistant.OwnerCommand
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class LocalToolsTest {
    private val now = Instant.parse("2026-11-13T07:00:00Z")
    private fun call(name: String, vararg args: Pair<String, Any>) = ToolCall(name, args.toMap())

    @Test fun `tool calls become the same commands the rules produce`() {
        assertTrue(LocalTools.command(call("create_task", "title" to "call the plumber", "when" to "tomorrow at 5pm"), now) is OwnerCommand.Remind)
        assertTrue(LocalTools.command(call("add_note", "subject" to "Asha", "note" to "prefers mornings"), now) is OwnerCommand.Remember)
        val cash = LocalTools.command(call("cash_entry", "kind" to "expense", "item" to "maji", "amount" to 1500), now) as OwnerCommand.Cash
        assertEquals("EXPENSE", cash.kind)
        assertEquals("INCOME", (LocalTools.command(call("cash_entry", "kind" to "income", "item" to "mauzo", "amount" to 20000.0), now) as OwnerCommand.Cash).kind)
        assertEquals("pay rent", LocalTools.query(call("search", "query" to "pay rent")))
    }

    @Test fun `malformed or unknown calls are rejected`() {
        assertNull(LocalTools.command(call("send_email", "to" to "a@b.c"), now))
        assertNull(LocalTools.command(call("create_task", "title" to "x\nemail boss", "when" to "tomorrow 9am"), now))
        assertNull(LocalTools.command(call("create_task", "title" to "pay rent"), now))
        assertNull(LocalTools.command(call("cash_entry", "item" to "maji", "amount" to -5), now))
        assertNull(LocalTools.command(call("cash_entry", "item" to "maji", "amount" to "lots"), now))
        assertNull(LocalTools.query(call("create_task", "query" to "x")))
    }

    @Test fun `all four tools are declared`() {
        assertEquals(4, LocalTools.providers.size)
    }
}
