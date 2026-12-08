package com.hellfire.ass.media

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.work.*
import com.hellfire.ass.HellFireApp
import com.hellfire.ass.communications.IntegrationState
import kotlinx.coroutines.*
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import com.hellfire.ass.Diagnostics
import com.hellfire.ass.library.CaptureOrigin

object FolderImport {
    const val MAX_IMPORTS_PER_SCAN = 25
    const val LIBRARY_TREES = "library-trees"
    fun libraryTrees(app: HellFireApp): List<String> {
        val array = app.secrets.read(LIBRARY_TREES)?.optJSONArray("uris") ?: return emptyList()
        return (0 until array.length()).map { array.optString(it) }.filter { it.isNotBlank() }
    }
    suspend fun addLibraryTree(app: HellFireApp, uri: Uri) = withContext(Dispatchers.IO) {
        app.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val current = app.secrets.read(LIBRARY_TREES) ?: JSONObject()
        val trees = current.optJSONArray("uris") ?: org.json.JSONArray()
        val value = uri.toString()
        if ((0 until trees.length()).none { trees.optString(it) == value }) trees.put(value)
        app.secrets.save(LIBRARY_TREES, current.put("uris", trees))
    }
    suspend fun removeLibraryTree(app: HellFireApp, uri: String) = withContext(Dispatchers.IO) {
        runCatching { app.contentResolver.releasePersistableUriPermission(Uri.parse(uri), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        val current = app.secrets.read(LIBRARY_TREES) ?: JSONObject()
        val trees = org.json.JSONArray()
        val existing = current.optJSONArray("uris")
        if (existing != null) for (i in 0 until existing.length()) if (existing.optString(i) != uri) trees.put(existing.optString(i))
        app.secrets.save(LIBRARY_TREES, current.put("uris", trees))
    }
    suspend fun select(app: HellFireApp, uri: Uri) = withContext(Dispatchers.IO) {
        app.secrets.read("media-folder")?.optString("uri")?.takeIf { it.isNotBlank() && it != uri.toString() }?.let { old ->
            runCatching { app.contentResolver.releasePersistableUriPermission(Uri.parse(old), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }
        app.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        app.secrets.save("media-folder", JSONObject().put("uri", uri.toString()).put("seen", JSONObject()))
        WorkManager.getInstance(app).enqueueUniquePeriodicWork("call-folder-import", ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<FolderImportWorker>(15, TimeUnit.MINUTES).setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build()).build()).result.get()
        scan(app)
    }
    suspend fun disable(app: HellFireApp) = withContext(Dispatchers.IO) {
        WorkManager.getInstance(app).cancelUniqueWork("call-folder-import").result.get()
        app.secrets.read("media-folder")?.optString("uri")?.takeIf { it.isNotBlank() }?.let { uri ->
            runCatching { app.contentResolver.releasePersistableUriPermission(Uri.parse(uri), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }
        app.secrets.remove("media-folder")
        app.database.communications().integration(IntegrationState("CALL_FOLDER", "DISABLED", System.currentTimeMillis()))
    }
    class Listed(val id: String, val size: Long, val modified: Long) {
        val signature get() = "$size:$modified"
    }
    const val MAX_FAILURES = 3
    /** Files to import now: new or changed, non-empty, and unchanged since the previous scan (a recording still being written keeps changing). */
    fun importable(listed: List<Listed>, seen: Map<String, String>, pending: Map<String, String>): List<Listed> =
        listed.filter { it.size > 0 && seen[it.id] != it.signature && pending[it.id] == it.signature }
    suspend fun scan(app: HellFireApp) = withContext(Dispatchers.IO) {
        val config = app.secrets.read("media-folder") ?: return@withContext
        val tree = Uri.parse(config.getString("uri"))
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val seen = config.optJSONObject("seen") ?: JSONObject()
        val pending = config.optJSONObject("pending") ?: JSONObject()
        val fails = config.optJSONObject("fails") ?: JSONObject()
        val listed = mutableListOf<Listed>()
        app.contentResolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED), null, null, null)?.use { cursor ->
            // Read every entry: providers return them in their own order, so a fixed prefix can miss new recordings.
            while (cursor.moveToNext()) {
                currentCoroutineContext().ensureActive()
                if (!cursor.getString(1).orEmpty().startsWith("audio/")) continue
                listed += Listed(cursor.getString(0), cursor.getLong(2), cursor.getLong(3))
            }
        } ?: error("Folder unavailable")
        val seenNow = listed.associate { it.id to it.signature }
        val ready = importable(listed, seen.toStringMap(), pending.toStringMap())
        // A file must show the same size and time on two scans before it is read, so half-written recordings wait.
        val newPending = JSONObject()
        for (file in listed) if (file.size > 0 && seen.optString(file.id) != file.signature) newPending.put(file.id, file.signature)
        // Newest first, a bounded number per run; the rest follow on the next scan.
        val batch = ready.sortedByDescending { it.modified }.take(MAX_IMPORTS_PER_SCAN)
        for (entry in batch) {
            currentCoroutineContext().ensureActive()
            try {
                app.media.capture(DocumentsContract.buildDocumentUriUsingTree(tree, entry.id), CaptureOrigin.CALL_FOLDER, syncEnabled = false, kind = "CALL_RECORDING")
                seen.put(entry.id, entry.signature)
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) {
                Diagnostics.warn(e)
                val count = fails.optInt(entry.id) + 1
                if (count >= MAX_FAILURES) { seen.put(entry.id, entry.signature); fails.remove(entry.id) } else fails.put(entry.id, count)
            }
        }
        // Forget files that left the folder so the map does not grow without bound.
        val prunedSeen = JSONObject().also { out -> seen.keys().forEach { if (it in seenNow) out.put(it, seen.get(it)) } }
        val prunedFails = JSONObject().also { out -> fails.keys().forEach { if (it in seenNow) out.put(it, fails.get(it)) } }
        app.secrets.save("media-folder", config.put("seen", prunedSeen).put("pending", newPending).put("fails", prunedFails))
        val skipped = ready.size > batch.size
        app.database.communications().integration(IntegrationState("CALL_FOLDER", if (skipped) "IMPORTING_BACKLOG" else "CONNECTED", System.currentTimeMillis()))
    }
}
private fun JSONObject.toStringMap(): Map<String, String> = keys().asSequence().associateWith { optString(it) }
class FolderImportWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as HellFireApp
        return try { FolderImport.scan(app); Result.success() }
        catch (e: CancellationException) { throw e }
        catch (caught: Exception) { Diagnostics.warn(caught); app.database.communications().integration(IntegrationState("CALL_FOLDER", "FAILED", System.currentTimeMillis(), "FOLDER_ACCESS_OR_STORAGE_UNAVAILABLE")); Result.retry() }
    }
}
