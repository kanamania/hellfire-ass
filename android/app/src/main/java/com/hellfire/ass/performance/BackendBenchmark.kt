package com.hellfire.ass.performance

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** One backend's on-device result. Null numbers were not obtainable; nothing here is estimated. */
data class BackendBenchmark(
    val backend: String,
    val ok: Boolean,
    val loadMs: Long? = null,
    val firstTokenMs: Long? = null,
    val tokensPerSecond: Double? = null,
    val pssKbAfter: Long? = null,
    val batteryDeltaPercent: Int? = null,
    val note: String = "",
) {
    fun json(): JSONObject = JSONObject().put("backend", backend).put("ok", ok).put("loadMs", loadMs ?: JSONObject.NULL)
        .put("firstTokenMs", firstTokenMs ?: JSONObject.NULL).put("tokensPerSecond", tokensPerSecond ?: JSONObject.NULL)
        .put("pssKbAfter", pssKbAfter ?: JSONObject.NULL).put("batteryDeltaPercent", batteryDeltaPercent ?: JSONObject.NULL).put("note", note)

    companion object {
        fun from(o: JSONObject) = BackendBenchmark(o.getString("backend"), o.getBoolean("ok"),
            o.optLong("loadMs", -1).takeIf { !o.isNull("loadMs") }, o.optLong("firstTokenMs", -1).takeIf { !o.isNull("firstTokenMs") },
            o.optDouble("tokensPerSecond").takeIf { !o.isNull("tokensPerSecond") },
            o.optLong("pssKbAfter", -1).takeIf { !o.isNull("pssKbAfter") }, o.optInt("batteryDeltaPercent").takeIf { !o.isNull("batteryDeltaPercent") }, o.optString("note"))
    }
}

/** Two short fixed prompts (English, Kiswahili) in the style of the synthetic eval sets. They carry no owner data. */
object BenchmarkPrompts {
    val replay = listOf(
        "In one short sentence: what does it mean to spend 45,000 TZS on electricity and 12,000 TZS on transport this week?",
        "Kwa sentensi moja fupi: nini maana ya kutumia TZS 45,000 kwa umeme na TZS 12,000 kwa usafiri wiki hii?",
    )
}

fun formatBenchmark(r: BackendBenchmark): String {
    if (!r.ok) return "${r.backend}: ${r.note.ifBlank { "failed" }}"
    fun part(label: String, value: String?) = value?.let { "$label $it" } ?: "$label n/a"
    return listOf(
        r.backend + ":",
        part("load", r.loadMs?.let { "$it ms" }),
        part("first token", r.firstTokenMs?.let { "$it ms" }),
        part("decode", r.tokensPerSecond?.let { "%.1f tok/s".format(java.util.Locale.ROOT, it) }),
        part("PSS after run", r.pssKbAfter?.let { "$it KiB" }),
        part("battery", r.batteryDeltaPercent?.let { "%+d%%".format(java.util.Locale.ROOT, it) }),
    ).joinToString(" · ").replace(": ·", ":")
}

/** Latest benchmark per phone, kept locally and only changed when the owner runs it. */
object BenchmarkStore {
    private const val PREFS = "performance"
    private const val KEY = "language-benchmark"

    fun save(context: Context, soc: String?, results: List<BackendBenchmark>) {
        val body = JSONObject().put("soc", soc ?: JSONObject.NULL).put("at", System.currentTimeMillis())
            .put("results", JSONArray(results.map { it.json() }))
        context.getSharedPreferences(PREFS, 0).edit().putString(KEY, body.toString()).apply()
    }

    /** SoC reported when it was run, then the results. Empty until the owner runs the benchmark. */
    fun load(context: Context): Pair<String?, List<BackendBenchmark>> {
        val raw = context.getSharedPreferences(PREFS, 0).getString(KEY, null) ?: return null to emptyList()
        return runCatching {
            val o = JSONObject(raw)
            val list = o.getJSONArray("results").let { a -> (0 until a.length()).map { BackendBenchmark.from(a.getJSONObject(it)) } }
            (if (o.isNull("soc")) null else o.getString("soc")) to list
        }.getOrDefault(null to emptyList())
    }
}
