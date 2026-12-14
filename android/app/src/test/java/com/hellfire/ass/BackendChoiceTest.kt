package com.hellfire.ass

import android.app.Application
import com.hellfire.ass.performance.BackendBenchmark
import com.hellfire.ass.performance.BackendChoice
import com.hellfire.ass.performance.BackendChoice.NpuBlocker
import com.hellfire.ass.performance.BenchmarkStore
import com.hellfire.ass.performance.formatBenchmark
import com.hellfire.ass.security.BackupPlanner
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BackendChoiceTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Test fun `auto tries NPU then GPU then CPU and drops NPU when it is not usable`() {
        assertEquals(listOf("NPU", "GPU", "CPU"), BackendChoice.attempts("AUTO", npuUsable = true))
        assertEquals(listOf("GPU", "CPU"), BackendChoice.attempts("AUTO", npuUsable = false))
    }

    @Test fun `auto skips backends that already failed on this model but never CPU`() {
        assertEquals(listOf("CPU"), BackendChoice.attempts("AUTO", true, setOf("NPU", "GPU", "CPU")))
        assertEquals(listOf("NPU", "CPU"), BackendChoice.attempts("AUTO", true, setOf("GPU")))
    }

    @Test fun `an explicit choice falls back to CPU and an unusable NPU choice runs on CPU`() {
        assertEquals(listOf("GPU", "CPU"), BackendChoice.attempts("GPU", false))
        assertEquals(listOf("CPU"), BackendChoice.attempts("CPU", true))
        assertEquals(listOf("CPU"), BackendChoice.attempts("NPU", false))
        assertEquals(listOf("NPU", "CPU"), BackendChoice.attempts("NPU", true))
    }

    @Test fun `choice defaults to auto, persists, and is in the backup allowlist`() {
        assertEquals("AUTO", BackendChoice.choice(app))
        BackendChoice.setChoice(app, "GPU")
        assertEquals("GPU", BackendChoice.choice(app))
        assertThrows(IllegalArgumentException::class.java) { BackendChoice.setChoice(app, "TPU") }
        assertTrue(BackupPlanner.settings.any { it.first == "performance" && "backend_choice" in it.second })
    }

    @Test fun `recorded failures are per model file and cleared when the owner chooses again`() {
        BackendChoice.recordFailure(app, "GPU", "10:1", IllegalStateException("secret prompt text"))
        assertEquals(setOf("GPU"), BackendChoice.failedFor(app, "10:1"))
        assertTrue(BackendChoice.failedFor(app, "20:2").isEmpty())
        assertFalse(BackendChoice.lastFallback(app).contains("secret"))
        assertTrue(BackendChoice.lastFallback(app).contains("IllegalStateException"))
        BackendChoice.clearFailures(app)
        assertTrue(BackendChoice.failedFor(app, "10:1").isEmpty())
        assertEquals("", BackendChoice.lastFallback(app))
    }

    @Test fun `NPU is blocked without dispatch library, QNN runtime, bundle or matching SoC`() {
        assertEquals(NpuBlocker.NO_DISPATCH_LIBRARY, BackendChoice.npuBlocker(false, true, "SM8850", "SM8850"))
        assertEquals(NpuBlocker.NO_QNN_RUNTIME, BackendChoice.npuBlocker(true, false, "SM8850", "SM8850"))
        assertEquals(NpuBlocker.NOT_NPU_BUNDLE, BackendChoice.npuBlocker(true, true, null, "SM8850"))
        assertEquals(NpuBlocker.SOC_MISMATCH, BackendChoice.npuBlocker(true, true, "SM8750", "SM8850"))
        assertEquals(NpuBlocker.SOC_MISMATCH, BackendChoice.npuBlocker(true, true, "SM8850", null))
        assertEquals(NpuBlocker.SOC_MISMATCH, BackendChoice.npuBlocker(true, true, "SM8850", "Tensor G5"))
        assertNull(BackendChoice.npuBlocker(true, true, "sm8850", " SM8850 "))
    }

    @Test fun `chips whose HTP libraries are no longer shipped are blocked with their own reason`() {
        for (soc in listOf("SM8650", "SM8550", "SM8450")) assertEquals(soc, NpuBlocker.NO_HTP_FOR_CHIP, BackendChoice.npuBlocker(true, true, soc, soc))
        assertEquals(NpuBlocker.NO_HTP_FOR_CHIP, BackendChoice.npuBlocker(true, true, null, "SM8650"))
    }

    @Test fun `a newer Snapdragon phone may attempt the newest previous flagship bundle only`() {
        assertNull(BackendChoice.npuBlocker(true, true, "SM8850", "SM8975"))
        assertEquals(NpuBlocker.SOC_MISMATCH, BackendChoice.npuBlocker(true, true, "SM8750", "SM8975"))
    }

    @Test fun `the OnePlus 13s (SM8750) uses an sm8750 bundle and nothing else`() {
        assertNull(BackendChoice.npuBlocker(true, true, "SM8750", "SM8750"))
        assertNull(BackendChoice.npuBlocker(true, true, "sm8750", " sm8750 "))
        assertEquals(NpuBlocker.SOC_MISMATCH, BackendChoice.npuBlocker(true, true, "SM8850", "SM8750"))
        assertEquals(NpuBlocker.SOC_MISMATCH, BackendChoice.npuBlocker(true, true, "SM8845", "SM8750"))
        assertEquals(NpuBlocker.NOT_NPU_BUNDLE, BackendChoice.npuBlocker(true, true, null, "SM8750"))
    }

    @Test fun `an SM8845 phone uses an sm8845 bundle, may attempt an sm8850 bundle and nothing else`() {
        assertNull(BackendChoice.npuBlocker(true, true, "SM8845", "SM8845"))
        assertNull(BackendChoice.npuBlocker(true, true, "SM8850", "SM8845"))
        assertEquals(NpuBlocker.SOC_MISMATCH, BackendChoice.npuBlocker(true, true, "SM8750", "SM8845"))
        assertEquals(NpuBlocker.SOC_MISMATCH, BackendChoice.npuBlocker(true, true, "SM8845", "SM8850"))
        assertEquals(NpuBlocker.NOT_NPU_BUNDLE, BackendChoice.npuBlocker(true, true, null, "SM8845"))
    }

    @Test fun `an NPU load that ended the process counts as an NPU failure for that file only`() {
        BackendChoice.markNpuLoading(app, "5:1")
        BackendChoice.settleInterruptedNpuLoad(app, "5:1")
        assertEquals(setOf("NPU"), BackendChoice.failedFor(app, "5:1"))
        assertEquals(listOf("GPU", "CPU"), BackendChoice.attempts("AUTO", true, BackendChoice.failedFor(app, "5:1")))
        assertEquals(listOf("CPU"), BackendChoice.attempts("NPU", true, BackendChoice.failedFor(app, "5:1")))
        assertTrue(BackendChoice.lastFallback(app).contains("NPU"))
        BackendChoice.markNpuLoading(app, "6:2")
        BackendChoice.settleInterruptedNpuLoad(app, "7:3")
        assertTrue(BackendChoice.failedFor(app, "7:3").isEmpty())
        BackendChoice.clearFailures(app)
    }

    @Test fun `the installed bundle chip is remembered and cleared`() {
        assertNull(BackendChoice.installedBundleSoc(app))
        BackendChoice.setInstalledBundleSoc(app, "SM8850")
        assertEquals("SM8850", BackendChoice.installedBundleSoc(app))
        BackendChoice.setInstalledBundleSoc(app, null)
        assertNull(BackendChoice.installedBundleSoc(app))
    }

    @Test fun `this build reports NPU as blocked in the test environment`() {
        assertEquals(NpuBlocker.NO_DISPATCH_LIBRARY, BackendChoice.blocker(app))
    }

    @Test fun `benchmark results are formatted without inventing numbers and survive storage`() {
        val ok = BackendBenchmark("GPU", true, 1200, 300, 12.34, 456789, -2)
        assertEquals("GPU: load 1200 ms · first token 300 ms · decode 12.3 tok/s · PSS after run 456789 KiB · battery -2%", formatBenchmark(ok))
        assertTrue(formatBenchmark(BackendBenchmark("CPU", true, 900)).contains("decode n/a"))
        assertEquals("NPU: skipped: no library", formatBenchmark(BackendBenchmark("NPU", false, note = "skipped: no library")))
        assertEquals(null to emptyList<BackendBenchmark>(), BenchmarkStore.load(app))
        val rows = listOf(ok, BackendBenchmark("CPU", true, 900), BackendBenchmark("NPU", false, note = "skipped"))
        BenchmarkStore.save(app, "SM8750", rows)
        assertEquals("SM8750" to rows, BenchmarkStore.load(app))
    }
}
