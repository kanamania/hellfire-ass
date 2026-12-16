package com.hellfire.ass.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.AtomicFile
import com.hellfire.ass.HellFireApp
import com.hellfire.ass.finance.FinanceNotice
import com.hellfire.ass.finance.FinanceParser
import com.hellfire.ass.ui.EventText
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** Writes aggregate counts to an app-private file for an authorized debug session. */
class AnalysisReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!running.compareAndSet(false, true)) return
        val pending = goAsync()
        val app = context.applicationContext as HellFireApp
        thread {
            try {
                val snapshot = runCatching { analyse(app) }.getOrElse {
                    JSONObject().put("error", it.javaClass.simpleName)
                }
                val file = AtomicFile(File(app.noBackupFilesDir, "analysis.json"))
                val stream = file.startWrite()
                try {
                    stream.write(snapshot.toString(1).toByteArray())
                    file.finishWrite(stream)
                } catch (caught: Exception) {
                    file.failWrite(stream)
                    throw caught
                }
            } catch (caught: Exception) {
                android.util.Log.w("HellFireAnalysis", "Could not write analysis: ${caught.javaClass.simpleName}")
            } finally {
                running.set(false)
                pending.finish()
            }
        }
    }

    private fun analyse(app: HellFireApp): JSONObject {
        val db = app.database
        val sql = db.openHelper.readableDatabase
        val questions = JSONObject()
        sql.query("SELECT kind, state, COUNT(*) FROM capture_question GROUP BY kind, state").use { rows ->
            while (rows.moveToNext()) questions.put(rows.getString(0) + ":" + rows.getString(1), rows.getInt(2))
        }
        val candidates = JSONObject()
        sql.query("""
            SELECT provider, kind, state, accountId IS NULL, category IS NULL, COUNT(*)
            FROM finance_candidate GROUP BY 1, 2, 3, 4, 5
        """.trimIndent()).use { rows ->
            while (rows.moveToNext()) {
                val account = if (rows.getInt(3) == 1) "noAccount" else "account"
                val category = if (rows.getInt(4) == 1) "noCategory" else "category"
                val key = listOf(rows.getString(0), rows.getString(1), rows.getString(2), account, category).joinToString(":")
                candidates.put(key, rows.getInt(5))
            }
        }
        val details = JSONObject()
        sql.query("""
            SELECT e.packageName, e.encryptedPayload FROM capture_question q JOIN source_event e ON e.id = q.sourceId
            WHERE q.kind = 'PAYMENT_DETAILS' AND q.state = 'OPEN' AND e.contentAvailable = 1 AND e.securitySensitive = 0
        """.trimIndent()).use { rows ->
            while (rows.moveToNext()) {
                val fields = runCatching {
                    JSONObject(app.cipher.decrypt(rows.getBlob(1)).toString(Charsets.UTF_8)).getJSONObject("fields")
                }.getOrNull() ?: continue
                val values = fields.keys().asSequence().associateWith { key ->
                    fields.optJSONArray(key)?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
                }
                val text = EventText.raw(values).replace("\"", "")
                val sender = values["sender_hint"].orEmpty().joinToString(" ") + " " + rows.getString(0)
                val provider = FinanceParser.provider(sender, text) ?: "UNKNOWN"
                val notice = FinanceNotice.of(text) ?: "UNCLEAR"
                val outcome = FinanceParser.parse(sender, text)?.kind
                    ?: if (FinanceParser.hasPaymentDirection(text)) "POSSIBLE_PAYMENT" else "NO_DIRECTION"
                val key = "$provider:$notice:$outcome"
                details.put(key, details.optInt(key) + 1)
            }
        }
        val tables = JSONObject()
        for (table in listOf("finance_account", "ledger_entry", "merchant_alias", "assistant_task")) {
            sql.query("SELECT COUNT(*) FROM $table").use { if (it.moveToFirst()) tables.put(table, it.getInt(0)) }
        }
        return JSONObject().put("questions", questions).put("candidates", candidates)
            .put("openPaymentDetails", details).put("tables", tables)
    }

    companion object {
        private val running = AtomicBoolean()
    }
}
