package com.hellfire.ass

import android.app.Application
import com.hellfire.ass.assistant.AskStats
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AskStatsTest {
    private val context get() = RuntimeEnvironment.getApplication()

    @Test fun `counts and average latency per backend are kept without any text`() {
        AskStats.reset(context)
        repeat(4) { AskStats.count(context, AskStats.ASKS) }
        AskStats.count(context, AskStats.CITED, 3); AskStats.count(context, AskStats.UNCITED)
        AskStats.count(context, AskStats.NOT_USEFUL); AskStats.count(context, AskStats.FALLBACK)
        AskStats.latency(context, "CPU", 1000); AskStats.latency(context, "CPU", 3000); AskStats.latency(context, "openai", 500)
        val s = AskStats.summary(context)
        assertEquals(4, s.asks)
        assertEquals(75, AskStats.percent(s.cited, s.cited + s.uncited))
        assertEquals(25, AskStats.percent(s.notUseful, s.asks))
        assertEquals(mapOf("CPU" to 2000L, "openai" to 500L), s.latencyMs)
        AskStats.reset(context)
        assertNull(AskStats.percent(AskStats.summary(context).cited, 0))
    }
}
