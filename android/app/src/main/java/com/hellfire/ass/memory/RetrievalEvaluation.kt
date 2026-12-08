package com.hellfire.ass.memory

import com.hellfire.ass.assistant.EvidencePassages
import com.hellfire.ass.data.SearchText
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject

/** Public synthetic cases only. Results are produced by the installed runtime, never by expected/fake vectors. */
object RetrievalEvaluation {
    data class Document(val id: String, val text: String)
    data class Case(val query: String, val language: String, val expected: Set<String>)
    data class Result(val query: String, val language: String, val expected: Set<String>, val found: List<String>) {
        val recall get() = if (expected.isEmpty()) 1.0 else expected.count { it in found }.toDouble() / expected.size
    }
    data class Report(val model: String, val elapsedMs: Long, val results: List<Result>) {
        fun json(): JSONObject = JSONObject().put("schema_version", 1).put("evidence_class", "model_synthetic")
            .put("set", "public-bilingual-passage-retrieval").put("synthetic", true).put("actual_model_inference", true).put("model", model)
            .put("elapsed_ms", elapsedMs).put("recall_at_10", results.map { it.recall }.average())
            .put("metrics", JSONObject().put("retrieval_recall_at_10", JSONObject()
                .put("matched", results.sumOf { r -> r.expected.count { it in r.found } }).put("expected", results.sumOf { it.expected.size })))
            .put("cases", JSONArray(results.map { r -> JSONObject().put("query", r.query).put("language", r.language)
                .put("expected", JSONArray(r.expected.toList())).put("retrieved", JSONArray(r.found)).put("recall_at_10", r.recall) }))
    }

    val documents = listOf(
        Document("invoice", "Asha ameahidi kutuma ankara ya vifaa kabla ya Ijumaa asubuhi."),
        Document("meeting", "The project review meeting moved from Tuesday to Thursday at 10:00."),
        Document("repair", "Juma atatengeneza pampu ya maji kesho saa tatu asubuhi."),
        Document("travel", "The owner booked a train from Dar es Salaam to Morogoro on Saturday."),
        Document("rent", "Kodi ya nyumba inatakiwa kulipwa tarehe tano kila mwezi."),
        Document("school", "The school calendar begins a new term next Monday."),
        Document("parcel", "The parcel was collected from the courier office."),
        Document("lunch", "Rice and beans were served at lunch."),
        Document("weather", "Heavy rain is forecast near the coast this evening."),
        Document("electricity", "The electricity meter requires a purchased LUKU token."),
        Document("football", "The football match ended in a draw."),
        Document("music", "A new album was added to the music collection."),
        Document("appointment", "A dentist appointment is booked for next month."),
        Document("garden", "The garden needs watering in the morning."),
        Document("water", "Mafundi wamekata maji kwa sababu bomba kuu lilipasuka asubuhi."),
        Document("loan", "Mama alirudisha mkopo wa benki wa shilingi laki tano mwishoni mwa mwezi."),
        Document("doctor", "Daktari alisema nirudi hospitali wiki ijayo kwa vipimo vya damu."),
        Document("late", "Routine document header. ".repeat(150) + "The missing passport was found in the blue suitcase in the storeroom.")
    )
    val cases = listOf(
        Case("Who promised to send the equipment invoice before Friday?", "en→sw", setOf("invoice")),
        Case("Mkutano wa mradi umehamishwa hadi lini?", "sw→en", setOf("meeting")),
        Case("When will Juma fix the water pump?", "en→sw", setOf("repair")),
        Case("Safari ya treni kwenda Morogoro ni siku gani?", "sw→en", setOf("travel")),
        Case("When is the house rent due?", "en→sw", setOf("rent")),
        Case("Where was the missing passport found?", "en", setOf("late")),
        Case("Asha invoice ya vifaa promised by when?", "mixed", setOf("invoice")),
        Case("Nani alitengeneza pampu ya maji?", "sw", setOf("repair")),
        Case("Kwa nini maji yamekatwa asubuhi?", "sw", setOf("water")),
        Case("Mkopo wa benki ulirudishwa lini?", "sw", setOf("loan")),
        Case("When should I go back to the hospital for blood tests?", "en→sw", setOf("doctor"))
    )

    suspend fun run(model: String, corpus: List<Document> = documents, questions: List<Case> = cases,
        embedDocument: (suspend (String) -> FloatArray?)? = null, embed: suspend (String) -> FloatArray?): Report {
        require(model.isNotBlank() && corpus.size in 1..100 && questions.size in 1..100)
        require(corpus.all { it.text.length <= 60_000 } && questions.all { it.expected.isNotEmpty() })
        val started = System.nanoTime()
        val vectors = mutableMapOf<String, List<FloatArray>>()
        for (doc in corpus) {
            currentCoroutineContext().ensureActive()
            vectors[doc.id] = EvidencePassages.windows(doc.text).map { range ->
                requireNotNull((embedDocument ?: embed)(doc.text.substring(range.first, range.last + 1))) { "The installed model did not embed a test passage" }
                    .also { require(it.isNotEmpty() && it.all(Float::isFinite)) }
            }
        }
        val results = questions.map { question ->
            currentCoroutineContext().ensureActive()
            val query = requireNotNull(embed(question.query)) { "The installed model did not embed the test question" }
            require(query.isNotEmpty() && query.all(Float::isFinite))
            val semantic = corpus.map { doc -> doc.id to vectors.getValue(doc.id).maxOf { v ->
                require(v.size == query.size) { "The embedding dimension changed during evaluation" }; VectorMath.dot(query, v)
            } }.sortedByDescending { it.second }.map { (id, _) -> requireNotNull(EvidencePassages.best(id, corpus.first { it.id == id }.text, emptyList())) }
            val terms = SearchText.keywords(question.query)
            val lexical = corpus.map { doc -> doc to terms.count { doc.text.contains(it, true) } }.filter { it.second > 0 }
                .sortedByDescending { it.second }.map { (doc, _) -> requireNotNull(EvidencePassages.best(doc.id, doc.text, terms)) }
            Result(question.query, question.language, question.expected, EvidencePassages.rank(lexical, semantic, 10).map { it.sourceId })
        }
        return Report(model, (System.nanoTime() - started) / 1_000_000, results)
    }
}
