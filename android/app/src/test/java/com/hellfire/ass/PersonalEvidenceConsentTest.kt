package com.hellfire.ass

import com.hellfire.ass.ai.*
import com.hellfire.ass.data.SourceEvent
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class PersonalEvidenceConsentTest {
    private val at = 1_794_787_200_000L
    private val first = ModelRef(ProviderId.OPENAI, "synthetic-a")
    private val second = ModelRef(ProviderId.CLAUDE, "synthetic-b")
    private val calls = mutableListOf<Pair<ProviderId, String>>()
    private fun event() = SourceEvent("synthetic-source", "email_imap", "mail-1", "fixture", at, at, "INCOMING", "hash-1",
        byteArrayOf(), true, false, false)
    private fun preview(destination: ModelRef = first) = PersonalEvidencePreview.build("What did we agree?", listOf(
        PersonalEvidencePreview.source(event(), "We agreed to meet Tuesday. Email synthetic@example.invalid, phone +255 712 000 000.")), destination)
    private class Store(var value: AiState) : AiStore {
        override fun read() = value
        override fun update(transform: (AiState) -> AiState): AiState = transform(value).also { value = it }
    }
    private fun state() = AiState(cloudEnabled = true, monthlyCap = 10_000_000,
        providers = listOf(first, second).associate { it.provider to ProviderConfig(true, "synthetic-key", it.model,
            prices = mapOf(it.model to ModelPrice(1_000_000, 1_000_000))) },
        routes = mapOf(AiTask.CHAT to listOf(first, second, OfflineProvider.ref)))
    private fun router(store: Store, fail: Boolean = false, clockAt: Long = at): AiRouter {
        val providers = listOf(first, second).map { ref -> object : AiProvider {
            override val id = ref.provider
            override suspend fun discover(apiKey: String) = listOf(ModelInfo(ref.model))
            override fun capabilities(model: String) = setOf(Capability.TEXT)
            override suspend fun generate(apiKey: String, request: GenerationRequest): Generation {
                calls += id to request.text
                if (fail) throw AiException(AiError.NETWORK)
                return Generation("Synthetic explanation [synthetic-source]", request.model, TokenUsage(10, 10))
            }
        } } + OfflineProvider()
        return AiRouter(store, providers, Clock.fixed(Instant.ofEpochMilli(clockAt), ZoneOffset.UTC))
    }

    @Test fun `protected and unavailable sources cannot enter a preview`() {
        assertThrows(IllegalArgumentException::class.java) { PersonalEvidencePreview.source(event().copy(securitySensitive = true), "private") }
        assertThrows(IllegalArgumentException::class.java) { PersonalEvidencePreview.source(event().copy(contentAvailable = false), "private") }
        assertThrows(IllegalArgumentException::class.java) { PersonalEvidencePreview.source(event(), "Your OTP is 123456") }
    }

    @Test fun `request sends exactly the redacted preview once to its named model`() = runBlocking {
        val shown = preview()
        assertFalse(shown.prompt.contains("synthetic@"))
        assertFalse(shown.prompt.contains("712"))
        val approval = shown.approve(shown.sourceIds, shown.categories, at)
        val ai = router(Store(state()))
        ai.generatePersonal(shown, approval) { listOf(event()) }
        assertEquals(listOf(first.provider to shown.prompt), calls)
        assertEquals(AiError.PRIVACY, (runCatching { ai.generatePersonal(shown, approval) { listOf(event()) } }.exceptionOrNull() as AiException).error)
        assertEquals(1, calls.size)
    }

    @Test fun `approval does not cover a changed destination category or source selection`() = runBlocking {
        val shown = preview()
        assertThrows(IllegalArgumentException::class.java) { shown.approve(emptySet(), shown.categories, at) }
        assertThrows(IllegalArgumentException::class.java) { shown.approve(shown.sourceIds, setOf(EvidenceCategory.FINANCE), at) }
        val approval = shown.approve(shown.sourceIds, shown.categories, at)
        val error = runCatching { router(Store(state())).generatePersonal(preview(second), approval) { listOf(event()) } }.exceptionOrNull() as AiException
        assertEquals(AiError.PRIVACY, error.error)
        assertTrue(calls.isEmpty())
    }

    @Test fun `revoked changed or deleted source fails revalidation`() {
        val shown = preview()
        shown.verifySources(listOf(event()))
        assertThrows(IllegalArgumentException::class.java) { shown.verifySources(emptyList()) }
        assertThrows(IllegalArgumentException::class.java) { shown.verifySources(listOf(event().copy(payloadHash = "changed"))) }
        assertThrows(IllegalArgumentException::class.java) { shown.verifySources(listOf(event().copy(securitySensitive = true))) }
    }

    @Test fun `sources are reloaded at the router gate before any provider request`() = runBlocking {
        val shown = preview()
        val failure = runCatching {
            router(Store(state())).generatePersonal(shown, shown.approve(shown.sourceIds, shown.categories, at)) {
                listOf(event().copy(contentAvailable = false))
            }
        }.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException)
        assertTrue(calls.isEmpty())
    }

    @Test fun `expired consent disabled cloud and missing budget never contact providers`() = runBlocking {
        val shown = preview()
        val expired = runCatching {
            router(Store(state()), clockAt = at + 5 * 60_000 + 1).generatePersonal(shown, shown.approve(shown.sourceIds, shown.categories, at)) { listOf(event()) }
        }.exceptionOrNull() as AiException
        assertEquals(AiError.PRIVACY, expired.error)
        val off = runCatching {
            router(Store(state().copy(cloudEnabled = false))).generatePersonal(shown, shown.approve(shown.sourceIds, shown.categories, at)) { listOf(event()) }
        }.exceptionOrNull() as AiException
        assertEquals(AiError.PRIVACY, off.error)
        val budget = runCatching {
            router(Store(state().copy(monthlyCap = 0))).generatePersonal(shown, shown.approve(shown.sourceIds, shown.categories, at)) { listOf(event()) }
        }.exceptionOrNull() as AiException
        assertEquals(AiError.BUDGET, budget.error)
        assertTrue(calls.isEmpty())
    }

    @Test fun `provider failure cannot fall back to a different cloud destination`() = runBlocking {
        val shown = preview()
        val error = runCatching { router(Store(state()), fail = true).generatePersonal(shown, shown.approve(shown.sourceIds, shown.categories, at)) { listOf(event()) } }.exceptionOrNull() as AiException
        assertEquals(AiError.NETWORK, error.error)
        assertEquals(listOf(first.provider), calls.map { it.first })
    }
}
