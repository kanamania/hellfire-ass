package com.hellfire.ass

import com.hellfire.ass.memory.EmbeddingGemma
import com.hellfire.ass.memory.GemmaTokenizer
import com.hellfire.ass.memory.RetrievalEvaluation
import com.hellfire.ass.memory.VectorMath
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File

class EmbeddingGemmaTest {
    @Test fun `prompts follow the model card task formats`() {
        assertEquals("task: search result | query: mkutano", EmbeddingGemma.prompt("mkutano", document = false))
        assertEquals("title: none | text: mkutano", EmbeddingGemma.prompt("mkutano", document = true))
    }

    @Test fun `matryoshka truncation keeps the leading dimensions and renormalises`() {
        val full = FloatArray(EmbeddingGemma.FULL_DIMS) { if (it < 2) 3f else 1f }
        val cut = EmbeddingGemma.truncate(full)
        assertEquals(EmbeddingGemma.DIMS, cut.size)
        assertEquals(1f, VectorMath.dot(cut, cut), 1e-5f)
        assertTrue(cut[0] > cut[5])
        assertEquals(0, EmbeddingGemma.truncate(FloatArray(EmbeddingGemma.FULL_DIMS)).size)
    }

    @Test fun `a model that returns too few dimensions is rejected`() {
        assertThrows(IllegalArgumentException::class.java) { EmbeddingGemma.truncate(FloatArray(128)) }
    }

    /** Synthetic vocabulary: "a", "b", "ab" (best score), "abc", plus byte fallback for 0xC3 0xA9. */
    private fun tokenizer(): GemmaTokenizer {
        fun message(piece: String, score: Float, type: Int): ByteArray {
            val body = ByteArrayOutputStream()
            val text = piece.toByteArray()
            body.write(0x0a); body.write(text.size); body.write(text)
            body.write(0x15); body.write(java.nio.ByteBuffer.allocate(4).order(java.nio.ByteOrder.LITTLE_ENDIAN).putFloat(score).array())
            body.write(0x18); body.write(type)
            return ByteArrayOutputStream().also { it.write(0x0a); it.write(body.size()); it.write(body.toByteArray()) }.toByteArray()
        }
        val out = ByteArrayOutputStream()
        listOf(Triple("<pad>", 0f, 3), Triple("<eos>", 0f, 3), Triple("<bos>", 0f, 3), Triple("<unk>", 0f, 2)).forEach { out.write(message(it.first, it.second, it.third)) }
        listOf("a" to -1f, "b" to -1f, "c" to -1f, "\u2581" to -1f, "ab" to -0.5f, "bc" to -0.7f, "abc" to -0.2f).forEach { out.write(message(it.first, it.second, 1)) }
        out.write(message("<0xC3>", 0f, 6)); out.write(message("<0xA9>", 0f, 6))
        (0 until 1000).forEach { out.write(message("filler$it", -9f, 1)) }
        return GemmaTokenizer.parse(out.toByteArray())
    }

    @Test fun `bpe merges the best scoring pair first, maps spaces and falls back to bytes`() {
        val t = tokenizer()
        val c = 6; val space = 7; val ab = 8; val abc = 10
        assertArrayEquals(intArrayOf(2, abc, 1), t.encode("abc", 10))
        assertArrayEquals(intArrayOf(2, ab, space, ab, 1), t.encode("ab ab", 10))
        assertArrayEquals(intArrayOf(2, ab, 1), t.encode("ab", 10))
        assertArrayEquals(intArrayOf(2, 11, 12, 1), t.encode("\u00e9", 10))
        assertArrayEquals(intArrayOf(2, c, 1), t.encode("c", 10))
    }

    @Test fun `encoding is capped and always ends with EOS`() {
        val ids = tokenizer().encode("abc ".repeat(100), 16)
        assertEquals(16, ids.size)
        assertEquals(GemmaTokenizer.BOS, ids.first())
        assertEquals(GemmaTokenizer.EOS, ids.last())
    }

    @Test fun `bilingual evaluation embeds passages as documents and questions as queries and covers swahili pairs`() = runBlocking {
        val seen = mutableListOf<String>()
        fun vec(text: String) = VectorMath.normalize(FloatArray(64).also { v -> text.lowercase().split(Regex("\\W+")).filter { it.length > 2 }.forEach { v[Math.floorMod(it.hashCode(), 64)] += 1f } })
        val report = RetrievalEvaluation.run("fake", embedDocument = { seen += "doc"; vec(it) }) { seen += "query"; vec(it) }
        assertEquals(RetrievalEvaluation.cases.size, report.results.size)
        assertTrue(seen.contains("doc") && seen.contains("query"))
        assertTrue(RetrievalEvaluation.cases.any { it.language == "sw" } && RetrievalEvaluation.cases.any { it.language == "en→sw" })
        assertTrue(RetrievalEvaluation.cases.all { c -> c.expected.all { id -> RetrievalEvaluation.documents.any { it.id == id } } })
        assertTrue(report.results.all { it.recall >= 0.0 })
    }

    private val golden = listOf(
        "task: search result | query: Mkutano wa mradi umehamishwa hadi lini?" to intArrayOf(2,8071,236787,3927,1354,1109,7609,236787,587,82530,3173,6153,520,8184,211783,3700,143074,187466,146551,236881,1),
        "title: none | text: Asha ameahidi kutuma ankara ya vifaa kabla ya Ijumaa asubuhi." to intArrayOf(2,3250,236787,7293,1109,1816,236787,120095,1006,5979,11129,31400,8931,614,51405,4334,112373,9236,23546,2149,4334,214455,8931,236746,618,63718,2202,236761,1),
        "Hello  world\n\nline2 \t tab \u65e5\u672c\u8a9e \ud83d\ude00 na\u00efve" to intArrayOf(2,9259,138,12392,108,1257,236778,236743,255968,6937,33375,238582,163543,120362,1),
        "  leading and trailing  " to intArrayOf(2,138,26016,532,45330,138,1),
        "Juma atatengeneza pampu ya maji kesho saa tatu asubuhi." to intArrayOf(2,236863,8931,657,502,1094,1633,2275,510,57485,4334,2938,236747,15463,1506,89251,91026,618,63718,2202,236761,1),
        "Kodi ya nyumba inatakiwa kulipwa tarehe tano kila mwezi." to intArrayOf(2,236855,19325,4334,11353,49315,528,502,7782,3886,22884,760,3886,59882,499,494,3173,139997,520,977,4281,236761,1),
        "TZS 1,250,000.50 paid via M-Pesa #A1B2C3 <b>bold</b>\n\n\n\nend" to intArrayOf(2,76845,236773,236743,236770,236764,236778,236810,236771,236764,236771,236771,236771,236761,236810,236771,6382,4323,587,236772,236791,19356,997,236776,236770,236799,236778,236780,236800,236743,200,15640,209,110,643,1),
        "ZWNJ\u200b\u00e9\u0301 combining \u2713 \ud83c\uddf9\ud83c\uddff" to intArrayOf(2,149729,54222,237141,236859,238288,26614,71201,236743,244098,246679,1))

    /** Set HELLFIRE_GEMMA_TOKENIZER to a downloaded tokenizer.model to check parity with the reference SentencePiece ids. */
    @Test fun `tokenizer matches reference ids when the real vocabulary is supplied`() {
        val path = System.getenv("HELLFIRE_GEMMA_TOKENIZER")
        assumeTrue("HELLFIRE_GEMMA_TOKENIZER not set", !path.isNullOrBlank())
        val t = GemmaTokenizer.load(File(path!!))
        golden.forEach { (text, expected) -> assertArrayEquals(text, expected, t.encode(text, 512)) }
    }
}
