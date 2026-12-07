package com.hellfire.ass

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.hellfire.ass.assistant.OwnerCommand
import com.hellfire.ass.ui.ask.ChatItem
import com.hellfire.ass.ui.ask.ProposalCard
import com.hellfire.ass.ui.theme.HellFireTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Synthetic UI contracts; running these and manual TalkBack checks is separate from authoring them. */
class AssistantInteractionRenderingTest {
    @get:Rule val compose = createComposeRule()
    private val draft get() = OwnerCommand.Draft("email synthetic@example.invalid: Invoice", "EMAIL_IMAP",
        "synthetic@example.invalid", "Invoice", "Synthetic draft for review, never sent.")

    @Test fun largeTextProposalKeepsEveryApprovalControlReachable() {
        var confirmed = 0
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) {
                HellFireTheme(dark = false) {
                    Column(Modifier.fillMaxSize().requiredWidth(320.dp).verticalScroll(rememberScrollState())) {
                        ProposalCard(ChatItem.Proposal(draft), { confirmed++ }, {}, {})
                    }
                }
            }
        }
        for (label in listOf("Confirm", "Edit", "Discard")) {
            val button = compose.onNodeWithText(label).performScrollTo().assertHasClickAction()
            assertTrue(button.getUnclippedBoundsInRoot().height >= 48.dp)
        }
        compose.onNodeWithText("Confirm").performScrollTo().performClick()
        assertEquals(1, confirmed)
    }

    @Test fun savedDraftSaysNotSentAndCannotBeConfirmedAgain() {
        compose.setContent {
            HellFireTheme(dark = false) {
                ProposalCard(ChatItem.Proposal(draft, "DONE"), { error("Must not confirm a completed proposal") }, {}, {})
            }
        }
        compose.onNodeWithText("Draft saved · not sent").assertExists()
        compose.onNodeWithText("Confirm").assertDoesNotExist()
    }

    @Test fun schedulingPendingIsDistinctFromFailureAndOffersNoDuplicateApproval() {
        compose.setContent {
            HellFireTheme(dark = false) {
                ProposalCard(ChatItem.Proposal(OwnerCommand.Remind("remind me tomorrow", "Synthetic reminder",
                    System.currentTimeMillis() + 86_400_000L), "APPLIED_PENDING"), { error("Must not reapply a committed mutation") }, {}, {})
            }
        }
        compose.onNodeWithText("Your approved change was saved.", substring = true).assertExists()
        compose.onNodeWithText("Confirm").assertDoesNotExist()
        compose.onNodeWithText("Discard").assertDoesNotExist()
    }
}
