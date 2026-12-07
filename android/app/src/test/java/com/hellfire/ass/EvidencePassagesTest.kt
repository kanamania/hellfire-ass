package com.hellfire.ass

import com.hellfire.ass.assistant.EvidencePassage
import com.hellfire.ass.assistant.EvidencePassages
import org.junit.Assert.*
import org.junit.Test

class EvidencePassagesTest {
    @Test fun `passages cover late evidence and retain exact source offsets`() {
        val text = "Routine introduction. ".repeat(300) + "Asha will bring the invoice on Friday."
        val windows = EvidencePassages.windows(text)
        assertEquals(0, windows.first().first)
        assertEquals(text.lastIndex, windows.last().last)
        windows.zipWithNext().forEach { (a, b) -> assertTrue(b.first <= a.last) }
        assertTrue(windows.all { it.last - it.first + 1 <= EvidencePassages.SIZE })
        val best = EvidencePassages.best("source-late", text, listOf("invoice", "friday"))!!
        assertTrue(best.start > 450)
        assertTrue(best.text.contains("invoice"))
        assertEquals(text.substring(best.start, best.end), best.text)
    }
    @Test fun `packing admits complete records and their citation ids only`() {
        val short = EvidencePassage("source-short", "A short source.", 0, 15)
        val long = EvidencePassage("source-long", "x".repeat(900), 0, 900)
        val packed = EvidencePassages.pack(listOf(short, long), 150)
        assertEquals(listOf("source-short"), packed.map { it.sourceId })
        assertEquals(short.text, packed.single().text)
        assertTrue(EvidencePassages.pack(listOf(long), 5).isEmpty())
    }
    @Test fun `fusion rewards agreement without comparing incompatible score scales`() {
        fun p(id: String) = EvidencePassage(id, id, 0, id.length)
        assertEquals("shared", EvidencePassages.rank(listOf(p("lexical"), p("shared")), listOf(p("semantic"), p("shared"))).first().sourceId)
        assertEquals(1, EvidencePassages.rank(listOf(p("shared")), listOf(p("shared"))).size)
    }
}
