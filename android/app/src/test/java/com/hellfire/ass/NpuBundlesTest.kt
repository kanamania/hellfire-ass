package com.hellfire.ass

import com.hellfire.ass.performance.NpuBundles
import com.hellfire.ass.performance.NpuBundles.Fit
import org.junit.Assert.*
import org.junit.Test

class NpuBundlesTest {
    @Test fun `exact chip match is preferred`() {
        for (soc in NpuBundles.flagships) assertEquals(NpuBundles.Choice(soc, Fit.EXACT), NpuBundles.choose(soc))
        assertEquals(NpuBundles.Choice("SM8750", Fit.EXACT), NpuBundles.choose(" sm8750 "))
    }

    @Test fun `a newer Snapdragon flagship gets the newest previous bundle as a compatibility attempt`() {
        assertEquals(NpuBundles.Choice("SM8850", Fit.COMPATIBILITY_ATTEMPT), NpuBundles.choose("SM8975"))
        assertEquals(NpuBundles.Choice("SM8850", Fit.COMPATIBILITY_ATTEMPT), NpuBundles.choose("SM8950"))
        assertEquals(Fit.COMPATIBILITY_ATTEMPT, NpuBundles.fit("SM8850", "SM8975"))
        assertNull(NpuBundles.fit("SM8750", "SM8975"))
    }

    @Test fun `older, non-Qualcomm and unknown chips get no bundle`() {
        for (soc in listOf("SM8450", "SM8475", "SM7675", "MT6989", "Tensor G5", "s5e9945", "", "  ", null)) assertNull(soc, NpuBundles.choose(soc))
        assertNull(NpuBundles.fit("SM8550", "SM8650"))
    }

    @Test fun `chip is read from the bundle file name`() {
        assertEquals("SM8750", NpuBundles.socFromFileName("Gemma3-1B-IT_q4_ekv1280_sm8750.litertlm"))
        assertEquals("SM8550", NpuBundles.socFromFileName("gemma3-270m-it-q8.qualcomm.sm8550.litertlm"))
        assertNull(NpuBundles.socFromFileName("gemma-4-E2B-it.litertlm"))
        assertNull(NpuBundles.socFromFileName("Gemma3-1B-IT_q4_ekv1280_mt6989.litertlm"))
        assertNull(NpuBundles.socFromFileName(null))
    }
}
