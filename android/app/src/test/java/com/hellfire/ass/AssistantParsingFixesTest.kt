package com.hellfire.ass

import com.hellfire.ass.assistant.AssistantCommands
import com.hellfire.ass.assistant.OwnerCommand
import com.hellfire.ass.assistant.QueryDates
import com.hellfire.ass.assistant.SpokenAnswer
import com.hellfire.ass.tasks.SwahiliTime
import com.hellfire.ass.tasks.TaskExtractor
import com.hellfire.ass.tasks.TaskTime
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class AssistantParsingFixesTest {
    private val friday10 = Instant.parse("2026-11-13T07:00:00Z") // Friday 10:00 EAT
    private fun due(text: String) = TaskExtractor.extract(text, friday10.toEpochMilli(), outgoing = true, requireCommitment = false)?.let { TaskTime.display(it.dueAt) }

    @Test fun `Swahili hours map to the right clock time for every period`() {
        val table = listOf(
            "saa moja asubuhi" to 7, "saa nne asubuhi" to 10, "saa kumi na moja asubuhi" to 5,
            "saa sita mchana" to 12, "saa saba mchana" to 13, "saa tisa mchana" to 15,
            "saa kumi alasiri" to 16, "saa kumi na moja alasiri" to 17, "saa moja alasiri" to 19,
            "saa moja jioni" to 19, "saa mbili jioni" to 20, "saa tano jioni" to 23, "saa kumi jioni" to 16, "saa kumi na mbili jioni" to 18,
            "saa moja usiku" to 19, "saa tatu usiku" to 21, "saa sita usiku" to 0, "saa nane usiku" to 2,
            "saa kumi alfajiri" to 4, "saa kumi na moja alfajiri" to 5, "saa kumi na mbili alfajiri" to 6,
            "saa moja" to 7, "saa tatu" to 9)
        for ((text, hour) in table) assertEquals(text, hour, SwahiliTime.find(text)?.hour)
        assertEquals("2026-11-14 19:00", due("nikumbushe kesho saa moja jioni"))
    }

    @Test fun `Leo is a name inside a sentence and today as a lower-case word`() {
        assertEquals("2026-11-13 14:00", due("nikumbushe leo saa nane mchana"))
        assertEquals("2026-11-14 10:00", due("nimpigie Leo kesho saa nne asubuhi"))
        assertEquals("2026-11-16 09:00", due("nimpigie Leo jumatatu")) // Leo is not today
        val command = AssistantCommands.parse("nikumbushe nimpigie Leo kesho saa nne", friday10) as OwnerCommand.Remind
        assertEquals("nimpigie Leo", command.title)
        val today = AssistantCommands.parse("nikumbushe nimpigie Asha leo saa nne", friday10) as OwnerCommand.Remind
        assertEquals("nimpigie Asha", today.title)
    }

    @Test fun `security words are rejected at proposal time with a clear message`() {
        for (text in listOf("remind me to reset my password tomorrow", "nikumbushe kubadilisha nenosiri kesho", "remember Asha: wifi password is blue",
            "log cash OTP agent 3000")) {
            val error = runCatching { AssistantCommands.parse(text, friday10) }.exceptionOrNull()
            assertTrue(text, error is IllegalArgumentException && error.message!!.contains("passwords"))
        }
        assertTrue(AssistantCommands.parse("remind me to call Asha tomorrow", friday10) is OwnerCommand.Remind)
    }

    @Test fun `relative days weeks months and next year`() {
        assertEquals("2026-11-16 09:00", due("remind me in 3 days"))
        assertEquals("2026-11-20 15:00", due("remind me in a week at 3pm"))
        assertEquals("2026-11-16 09:00", due("nikumbushe baada ya siku tatu"))
        assertEquals("2026-11-16 09:00", due("remind me next week"))
        assertEquals("2026-12-05 09:00", due("remind me on December 5"))
        assertEquals("2026-12-05 17:00", due("remind me on 5 December at 17:00"))
        assertEquals("2026-12-05 09:00", due("nikumbushe tarehe 5 desemba"))
        assertEquals("2027-03-01 09:00", due("remind me on 1st of March")) // already past this year: next one
        assertEquals("2027-01-10 09:00", due("remind me on January 10 next year"))
        assertEquals("2028-01-10 09:00", due("remind me on 10 januari 2028"))
        assertNull(due("remind me on 31 February"))
        val title = (AssistantCommands.parse("remind me to pay rent on December 5 at 5pm", friday10) as OwnerCommand.Remind).title
        assertEquals("pay rent", title)
        assertEquals("pay rent", (AssistantCommands.parse("remind me to pay rent in 3 days", friday10) as OwnerCommand.Remind).title)
    }

    @Test fun `ask range knows next year and rejects impossible dates`() {
        val now = Instant.parse("2026-11-13T07:00:00Z")
        assertEquals("2027-01-01 00:00", TaskTime.display(QueryDates.range("tasks next year", now).first))
        assertEquals("2028-01-01 00:00", TaskTime.display(QueryDates.range("tasks next year", now).second))
        assertEquals("2026-01-01 00:00", TaskTime.display(QueryDates.range("spending this year", now).first))
        assertTrue(runCatching { QueryDates.range("tasks 2026-13-45", now) }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test fun `only greetings time and help are answered on a locked device`() {
        for (query in listOf("hello", "Habari", "what time is it?", "saa ngapi", "help")) assertTrue(query, SpokenAnswer.publicWhileLocked(query))
        for (query in listOf("balances", "tasks tomorrow", "search Asha", "remind me to call Asha")) assertFalse(query, SpokenAnswer.publicWhileLocked(query))
    }

    @Test fun `a yes followed by a correction is a new instruction`() {
        assertNull(SpokenAnswer.confirmation("yes, but make it 6pm"))
        assertNull(SpokenAnswer.confirmation("no, remind me at 5"))
        assertEquals(true, SpokenAnswer.confirmation("Yes."))
    }
}
