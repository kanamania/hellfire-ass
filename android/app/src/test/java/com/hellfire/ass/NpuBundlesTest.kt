package com.hellfire.ass

import com.hellfire.ass.performance.NpuBundles
import com.hellfire.ass.performance.NpuBundles.Fit
import org.junit.Assert.*
import org.junit.Test

class NpuBundlesTest {
    @Test fun `the table gives the Hexagon version of each known chip`() {
        assertEquals(81, NpuBundles.hexagon("SM8845"))
        assertEquals(81, NpuBundles.hexagon(" sm8845p "))
        assertEquals(81, NpuBundles.hexagon("SM8850"))
        assertEquals(79, NpuBundles.hexagon("SM8750"))
        assertEquals(75, NpuBundles.hexagon("SM8650"))
        assertEquals(73, NpuBundles.hexagon("SM8550"))
        assertNull(NpuBundles.hexagon("SM8975"))
        assertNull(NpuBundles.hexagon("Tensor G5"))
        assertNull(NpuBundles.hexagon(null))
    }

    @Test fun `the OnePlus 15R chip gets its own sm8845 bundle as an exact match`() {
        assertEquals(NpuBundles.Choice("SM8845", Fit.EXACT), NpuBundles.choose("SM8845"))
        assertEquals(NpuBundles.Choice("SM8845", Fit.EXACT), NpuBundles.choose("SM8845P"))
        assertEquals(Fit.EXACT, NpuBundles.fit("SM8845", "SM8845"))
        assertEquals(Fit.EXACT, NpuBundles.fit("sm8845", " sm8845 "))
        assertEquals(NpuBundles.Choice("SM8850", Fit.EXACT), NpuBundles.choose(" sm8850 "))
    }

    @Test fun `the OnePlus 13s chip gets its own sm8750 bundle as an exact match and no other`() {
        assertEquals(NpuBundles.Choice("SM8750", Fit.EXACT), NpuBundles.choose("SM8750"))
        assertEquals(Fit.EXACT, NpuBundles.fit("sm8750", " SM8750 "))
        assertNull(NpuBundles.fit("SM8850", "SM8750"))
        assertNull(NpuBundles.fit("SM8845", "SM8750"))
        assertFalse(NpuBundles.hasKnownUpstreamFailure("SM8750", "SM8750"))
        assertTrue(NpuBundles.htpLibrariesShipped("SM8750"))
    }

    @Test fun `an SM8850 bundle on an SM8845 phone is only a compatibility attempt with a known upstream failure`() {
        assertEquals(Fit.COMPATIBILITY_ATTEMPT, NpuBundles.fit("SM8850", "SM8845"))
        assertTrue(NpuBundles.hasKnownUpstreamFailure("SM8850", "SM8845"))
        assertFalse(NpuBundles.hasKnownUpstreamFailure("SM8845", "SM8845"))
        assertFalse(NpuBundles.hasKnownUpstreamFailure("SM8850", "SM8850"))
        assertNull(NpuBundles.fit("SM8845", "SM8850"))
        assertNull(NpuBundles.fit("SM8750", "SM8845"))
    }

    @Test fun `an unknown chip newer than SM8850 gets the SM8850 bundle as a compatibility attempt`() {
        assertEquals(NpuBundles.Choice("SM8850", Fit.COMPATIBILITY_ATTEMPT), NpuBundles.choose("SM8975"))
        assertEquals(NpuBundles.Choice("SM8850", Fit.COMPATIBILITY_ATTEMPT), NpuBundles.choose("SM8950"))
        assertEquals(Fit.COMPATIBILITY_ATTEMPT, NpuBundles.fit("SM8850", "SM8975"))
        assertNull(NpuBundles.fit("SM8845", "SM8975"))
        assertNull(NpuBundles.fit("SM8750", "SM8975"))
    }

    @Test fun `chips whose HTP version is not shipped, unknown older chips and other vendors get no bundle`() {
        for (soc in listOf("SM8650", "SM8550", "SM8450", "SM8475", "SM7675", "SM8735", "MT6989", "Tensor G5", "s5e9945", "", "  ", null))
            assertNull(soc, NpuBundles.choose(soc))
        assertNull(NpuBundles.fit("SM8550", "SM8650"))
        assertFalse(NpuBundles.htpLibrariesShipped("SM8650"))
        assertFalse(NpuBundles.htpLibrariesShipped("SM8735"))
        assertTrue(NpuBundles.htpLibrariesShipped("SM8845"))
        assertTrue(NpuBundles.htpLibrariesShipped("SM8850"))
        assertTrue(NpuBundles.htpLibrariesShipped("SM8975"))
        assertTrue(NpuBundles.htpLibrariesShipped("Tensor G5"))
        assertTrue(NpuBundles.htpLibrariesShipped(null))
    }

    @Test fun `chip is read from the bundle file name`() {
        assertEquals("SM8750", NpuBundles.socFromFileName("Gemma3-1B-IT_q4_ekv1280_sm8750.litertlm"))
        assertEquals("SM8550", NpuBundles.socFromFileName("gemma3-270m-it-q8.qualcomm.sm8550.litertlm"))
        assertNull(NpuBundles.socFromFileName("gemma-4-E2B-it.litertlm"))
        assertNull(NpuBundles.socFromFileName("Gemma3-1B-IT_q4_ekv1280_mt6989.litertlm"))
        assertNull(NpuBundles.socFromFileName(null))
    }
}
