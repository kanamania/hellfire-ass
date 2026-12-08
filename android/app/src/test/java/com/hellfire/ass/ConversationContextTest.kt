package com.hellfire.ass

import com.hellfire.ass.assistant.ConversationContext
import org.junit.Assert.*
import org.junit.Test

class ConversationContextTest {
    @Test fun followups_keep_a_bounded_topic_in_both_languages() {
        assertTrue(ConversationContext.isFollowUp("Was that before our meeting?"))
        assertTrue(ConversationContext.isFollowUp("Hiyo ilikuwa kabla ya kikao?"))
        assertTrue(ConversationContext.wantsDraft("Draft a follow-up referring to it"))
        assertFalse(ConversationContext.isFollowUp("How much did I spend on fuel?"))
        assertTrue(ConversationContext.anchored("Was that before our meeting?", "Asha invoice September").contains("Asha invoice September"))
        assertTrue(ConversationContext.anchored("a".repeat(3000), "b".repeat(3000)).length < 1200)
    }
    @Test fun old_or_clock_reversed_context_expires() {
        assertTrue(ConversationContext.expired(100, 99))
        assertFalse(ConversationContext.expired(100, 100 + ConversationContext.LIFETIME))
        assertTrue(ConversationContext.expired(100, 101 + ConversationContext.LIFETIME))
    }
}
