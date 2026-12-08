package com.hellfire.ass.memory

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtSession
import com.hellfire.ass.ai.onnxEnvironment
import java.io.File
import java.nio.ByteBuffer
import java.nio.LongBuffer
import java.util.PriorityQueue

/**
 * EmbeddingGemma 300M (4-bit ONNX, onnx-community export) run through the ONNX Runtime the app already ships.
 * Vectors are truncated to the first [DIMS] Matryoshka dimensions and re-normalised: 256 dims keep roughly 1.5 MTEB
 * points less than 768 (59.68 vs 61.15 per the model card) at a third of the storage and dot-product cost.
 */
object EmbeddingGemma {
    const val DIMS = 256
    const val FULL_DIMS = 768
    const val MAX_TOKENS = 512
    const val GRAPH = "model_q4.onnx"
    const val DATA = "model_q4.onnx_data"
    const val TOKENIZER = "tokenizer.model"
    const val REPO = "onnx-community/embeddinggemma-300m-ONNX"
    /** Repository commit all three files are pinned to (the weights are not gated at this repository). */
    const val REVISION = "5090578d9565bb06545b4552f76e6bc2c93e4a66"
    const val DATA_SHA256 = "599962c3143b040de2dd05e5975be3e9091dd067cacc6a8f7186e3203bab9e02"
    const val DATA_SIZE = 196_725_760L
    const val GRAPH_SHA256 = "ad1dfee81a70f7944b9b9d1cc6e48075b832881cf33fab2f2b248be78f3f0043"
    const val GRAPH_SIZE = 519_322L
    const val TOKENIZER_SHA256 = "1299c11d7cf632ef3b4e11937501358ada021bbdf7c47638d13c0ee982f2e79c"
    const val TOKENIZER_SIZE = 4_689_074L
    const val QUERY_PREFIX = "task: search result | query: "
    const val DOCUMENT_PREFIX = "title: none | text: "
    /** Bump when the prompts, dims or truncation change so stored vectors are rebuilt. */
    const val VERSION = "d$DIMS-v1"

    fun prompt(text: String, document: Boolean) = (if (document) DOCUMENT_PREFIX else QUERY_PREFIX) + text

    /** First [dims] dimensions, re-normalised; an empty result marks a degenerate vector. */
    fun truncate(full: FloatArray, dims: Int = DIMS): FloatArray {
        require(full.size >= dims) { "The embedding model returned ${full.size} dimensions; expected at least $dims" }
        return VectorMath.normalize(full.copyOf(dims))
    }

    fun ready(dir: File) = listOf(GRAPH, DATA, TOKENIZER).all { File(dir, it).isFile }
}

/** SentencePiece BPE tokenizer for the Gemma vocabulary, read from `tokenizer.model`. Output matches the reference tokenizer plus BOS/EOS. */
class GemmaTokenizer(private val pieces: List<String>, private val scores: FloatArray, private val types: IntArray) {
    private val ids = HashMap<String, Int>().also { map -> pieces.indices.forEach { if (types[it] == NORMAL || types[it] == USER_DEFINED) map.putIfAbsent(pieces[it], it) } }
    private val userDefined = pieces.indices.filter { types[it] == USER_DEFINED && pieces[it].isNotEmpty() }.map { pieces[it] }.toSet()
    private val userStarts = userDefined.map { it[0] }.toSet()
    private val userMax = userDefined.maxOfOrNull { it.length } ?: 0
    private val bytes = IntArray(256) { -1 }.also { table -> pieces.indices.forEach { i ->
        if (types[i] == BYTE && pieces[i].length == 6 && pieces[i].startsWith("<0x")) table[pieces[i].substring(3, 5).toInt(16)] = i } }

    /** BOS + token ids + EOS, with at most [maxTokens] ids in total. */
    fun encode(text: String, maxTokens: Int): IntArray {
        require(maxTokens >= 3)
        val out = ArrayList<Int>()
        out += BOS
        for (piece in split(text.replace(' ', '▁')).flatMap { if (it in userDefined) listOf(it) else bpe(it) }) {
            ids[piece]?.let { out += it } ?: piece.toByteArray(Charsets.UTF_8).forEach { out += bytes[it.toInt() and 0xff].takeIf { id -> id >= 0 } ?: UNKNOWN }
            if (out.size >= maxTokens - 1) break
        }
        while (out.size > maxTokens - 1) out.removeAt(out.size - 1)
        out += EOS
        return out.toIntArray()
    }

    /** User-defined symbols (such as "<b>" or runs of newlines) are matched whole, longest first, before BPE runs on the text between them. */
    private fun split(text: String): List<String> {
        if (userDefined.isEmpty()) return listOf(text)
        val parts = ArrayList<String>(); var plain = 0; var i = 0
        while (i < text.length) {
            val hit = if (text[i] in userStarts) (minOf(userMax, text.length - i) downTo 1).map { text.substring(i, i + it) }.firstOrNull { it in userDefined } else null
            if (hit == null) { i++; continue }
            if (i > plain) parts += text.substring(plain, i)
            parts += hit; i += hit.length; plain = i
        }
        if (plain < text.length) parts += text.substring(plain)
        return parts
    }

    /** Repeatedly merges the adjacent pair whose joined piece scores highest (leftmost on ties). */
    private fun bpe(text: String): List<String> {
        val symbols = ArrayList<String>()
        var i = 0
        while (i < text.length) { val n = Character.charCount(text.codePointAt(i)); symbols += text.substring(i, i + n); i += n }
        if (symbols.size < 2) return symbols
        val prev = IntArray(symbols.size) { it - 1 }
        val next = IntArray(symbols.size) { if (it + 1 < symbols.size) it + 1 else -1 }
        val live = BooleanArray(symbols.size) { true }
        class Merge(val left: Int, val right: Int, val joined: String, val score: Float)
        val queue = PriorityQueue<Merge>(compareByDescending<Merge> { it.score }.thenBy { it.left })
        fun offer(left: Int) {
            val right = if (left >= 0) next[left] else -1
            if (right < 0) return
            val joined = symbols[left] + symbols[right]
            ids[joined]?.let { queue += Merge(left, right, joined, scores[it]) }
        }
        for (k in 0 until symbols.size - 1) offer(k)
        while (true) {
            val best = queue.poll() ?: break
            if (!live[best.left] || !live[best.right] || symbols[best.left] + symbols[best.right] != best.joined) continue
            symbols[best.left] = best.joined
            live[best.right] = false
            next[best.left] = next[best.right]
            if (next[best.right] >= 0) prev[next[best.right]] = best.left
            offer(prev[best.left]); offer(best.left)
        }
        return symbols.filterIndexed { index, _ -> live[index] }
    }

    companion object {
        const val UNKNOWN = 3
        const val BOS = 2
        const val EOS = 1
        private const val NORMAL = 1
        private const val USER_DEFINED = 4
        private const val BYTE = 6

        fun load(file: File): GemmaTokenizer = parse(file.readBytes())

        /** Minimal protobuf read of ModelProto.pieces (field 1): piece string, score float, type varint. */
        fun parse(data: ByteArray): GemmaTokenizer {
            val buffer = ByteBuffer.wrap(data).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            fun varint(): Long { var shift = 0; var value = 0L; while (true) { val b = buffer.get().toInt(); value = value or ((b and 0x7f).toLong() shl shift); if (b and 0x80 == 0) return value; shift += 7 } }
            val pieces = ArrayList<String>(); val scores = ArrayList<Float>(); val types = ArrayList<Int>()
            while (buffer.hasRemaining()) {
                val tag = varint()
                when ((tag and 7).toInt()) {
                    0 -> varint()
                    1 -> buffer.position(buffer.position() + 8)
                    5 -> buffer.position(buffer.position() + 4)
                    2 -> {
                        val length = varint().toInt()
                        if (tag shr 3 != 1L) { buffer.position(buffer.position() + length); continue }
                        val end = buffer.position() + length
                        var piece = ""; var score = 0f; var type = NORMAL
                        while (buffer.position() < end) {
                            val inner = varint()
                            when ((inner and 7).toInt()) {
                                0 -> { val v = varint().toInt(); if (inner shr 3 == 3L) type = v }
                                5 -> { val v = buffer.getFloat(); if (inner shr 3 == 2L) score = v }
                                2 -> { val n = varint().toInt(); val s = ByteArray(n); buffer.get(s); if (inner shr 3 == 1L) piece = String(s, Charsets.UTF_8) }
                                1 -> buffer.position(buffer.position() + 8)
                                else -> error("Unsupported tokenizer.model field")
                            }
                        }
                        pieces += piece; scores += score; types += type
                    }
                    else -> error("Unsupported tokenizer.model field")
                }
            }
            require(pieces.size > 1000) { "tokenizer.model is not a SentencePiece vocabulary" }
            return GemmaTokenizer(pieces, scores.toFloatArray(), types.toIntArray())
        }
    }
}

/** One loaded ONNX session plus tokenizer; callers serialise access through the heavy-model gate. */
class GemmaEmbedder private constructor(private val session: OrtSession, private val tokenizer: GemmaTokenizer) : AutoCloseable {
    fun embed(text: String, document: Boolean): FloatArray {
        val tokens = tokenizer.encode(EmbeddingGemma.prompt(text.take(2000), document), EmbeddingGemma.MAX_TOKENS)
        val shape = longArrayOf(1, tokens.size.toLong())
        val input = OnnxTensor.createTensor(onnxEnvironment, LongBuffer.wrap(LongArray(tokens.size) { tokens[it].toLong() }), shape)
        val mask = OnnxTensor.createTensor(onnxEnvironment, LongBuffer.wrap(LongArray(tokens.size) { 1L }), shape)
        return input.use { mask.use {
            session.run(mapOf("input_ids" to input, "attention_mask" to mask)).use { result ->
                val sentence = (result.get("sentence_embedding").get().value as Array<*>).first() as FloatArray
                EmbeddingGemma.truncate(sentence)
            }
        } }
    }

    override fun close() = session.close()

    companion object {
        fun open(dir: File): GemmaEmbedder {
            val tokenizer = GemmaTokenizer.load(File(dir, EmbeddingGemma.TOKENIZER))
            val options = OrtSession.SessionOptions().apply { setIntraOpNumThreads(2) }
            return GemmaEmbedder(onnxEnvironment.createSession(File(dir, EmbeddingGemma.GRAPH).path, options), tokenizer)
        }
    }
}
