package com.hellfire.ass.memory

import android.net.Uri
import android.os.PowerManager
import android.content.Context
import androidx.room.*
import androidx.work.*
import androidx.sqlite.db.SupportSQLiteDatabase
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.text.textembedder.TextEmbedder
import com.hellfire.ass.HellFireApp
import com.hellfire.ass.ai.HeavyModelGate
import com.hellfire.ass.performance.DeviceProbe
import com.hellfire.ass.performance.ExecutionScheduler
import com.hellfire.ass.performance.ModelSlots
import com.hellfire.ass.performance.OperatingProfile
import com.hellfire.ass.performance.PerfLog
import com.hellfire.ass.performance.QueryTrace
import com.hellfire.ass.performance.WorkPriority
import com.hellfire.ass.performance.rolesToEvict
import com.hellfire.ass.performance.timedStage
import com.hellfire.ass.data.SourceEvent
import com.hellfire.ass.assistant.EvidencePassages
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.security.MessageDigest
import java.util.PriorityQueue
import java.util.concurrent.TimeUnit
import com.hellfire.ass.BuildConfig
import com.hellfire.ass.Diagnostics
import java.io.FileNotFoundException

/** Rebuildable cache of L2-normalized source embeddings; excluded from backups. An empty vector marks a source with no indexable text. */
@Entity(tableName = "semantic_vector", indices = [Index("model")], foreignKeys = [ForeignKey(
    entity = SourceEvent::class, parentColumns = ["id"], childColumns = ["sourceId"], onDelete = ForeignKey.CASCADE)])
class SemanticVector(@PrimaryKey val sourceId: String, val model: String, val vector: ByteArray, val createdAt: Long)

/** Rebuildable passage cache. Offsets refer to [SemanticIndex.sourceText]. */
@Entity(tableName = "semantic_passage", primaryKeys = ["sourceId", "start"], indices = [Index("model")], foreignKeys = [ForeignKey(
    entity = SourceEvent::class, parentColumns = ["id"], childColumns = ["sourceId"], onDelete = ForeignKey.CASCADE)])
data class SemanticPassage(val sourceId: String, val start: Int, val end: Int, val model: String, val vector: ByteArray)

object SemanticPassageSchema {
    fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS semantic_passage (sourceId TEXT NOT NULL, start INTEGER NOT NULL, end INTEGER NOT NULL, model TEXT NOT NULL, vector BLOB NOT NULL, PRIMARY KEY(sourceId, start), FOREIGN KEY(sourceId) REFERENCES source_event(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_semantic_passage_model ON semantic_passage(model)")
    }
}

@Dao
interface SemanticDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun put(values: List<SemanticVector>)
    @Query("SELECT e.* FROM source_event e WHERE e.contentAvailable = 1 AND e.securitySensitive = 0 AND e.source != 'owner_skill_use' AND NOT EXISTS (SELECT 1 FROM semantic_vector v WHERE v.sourceId = e.id AND v.model = :model) ORDER BY e.receivedAt DESC LIMIT :limit")
    suspend fun pending(model: String, limit: Int): List<SourceEvent>
    @Query("SELECT COUNT(*) FROM source_event e WHERE e.contentAvailable = 1 AND e.securitySensitive = 0 AND e.source != 'owner_skill_use' AND NOT EXISTS (SELECT 1 FROM semantic_vector v WHERE v.sourceId = e.id AND v.model = :model)")
    suspend fun pendingCount(model: String): Int
    @Query("SELECT COUNT(*) FROM semantic_vector WHERE model = :model AND length(vector) > 0") suspend fun indexedCount(model: String): Int
    @Query("SELECT * FROM semantic_vector WHERE model = :model AND length(vector) > 0 AND sourceId > :after ORDER BY sourceId LIMIT :limit")
    suspend fun page(model: String, after: String, limit: Int): List<SemanticVector>
    @Query("DELETE FROM semantic_vector WHERE model != :model") suspend fun dropOtherModels(model: String)
    @Query("DELETE FROM semantic_vector") suspend fun clear()
    @Query("DELETE FROM semantic_vector WHERE sourceId IN (:ids)") suspend fun forgetVectors(ids: List<String>)
    @Query("DELETE FROM semantic_passage WHERE sourceId IN (:ids)") suspend fun forgetPassages(ids: List<String>)
    @Transaction suspend fun forget(ids: List<String>) { forgetVectors(ids); forgetPassages(ids) }
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun passages(values: List<SemanticPassage>)
    @Query("DELETE FROM semantic_passage WHERE sourceId = :id") suspend fun clearPassages(id: String)
    @Query("DELETE FROM semantic_passage WHERE model != :model") suspend fun dropOtherPassages(model: String)
    @Query("DELETE FROM semantic_passage") suspend fun clearPassages()
    @Query("SELECT * FROM semantic_passage WHERE model = :model AND (sourceId > :afterId OR (sourceId = :afterId AND start > :afterStart)) ORDER BY sourceId, start LIMIT :limit")
    suspend fun passagePage(model: String, afterId: String, afterStart: Int, limit: Int): List<SemanticPassage>
    @Transaction suspend fun indexed(source: SemanticVector, passages: List<SemanticPassage>) {
        clearPassages(source.sourceId)
        this.passages(passages)
        put(listOf(source))
    }
}

object SemanticSchema {
    fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS semantic_vector (sourceId TEXT NOT NULL, model TEXT NOT NULL, vector BLOB NOT NULL, createdAt INTEGER NOT NULL, PRIMARY KEY(sourceId), FOREIGN KEY(sourceId) REFERENCES source_event(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_semantic_vector_model ON semantic_vector(model)")
    }
}

object VectorMath {
    fun normalize(values: FloatArray): FloatArray {
        val norm = kotlin.math.sqrt(values.fold(0.0) { sum, v -> sum + v.toDouble() * v.toDouble() })
        return if (norm == 0.0 || !norm.isFinite()) FloatArray(0) else FloatArray(values.size) { (values[it] / norm).toFloat() }
    }
    fun encode(values: FloatArray): ByteArray = ByteBuffer.allocate(values.size * 4).order(ByteOrder.LITTLE_ENDIAN).apply { values.forEach(::putFloat) }.array()
    fun decode(bytes: ByteArray): FloatArray {
        require(bytes.size % 4 == 0)
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray(bytes.size / 4) { buffer.getFloat() }
    }
    fun dot(a: FloatArray, b: FloatArray): Float { require(a.size == b.size); var sum = 0f; for (i in a.indices) sum += a[i] * b[i]; return sum }
    /** Highest-scoring [k] ids, best first. */
    fun top(k: Int, scored: Sequence<Pair<String, Float>>): List<Pair<String, Float>> {
        val heap = PriorityQueue<Pair<String, Float>>(k + 1, compareBy { it.second })
        for (item in scored) { heap.offer(item); if (heap.size > k) heap.poll() }
        return heap.sortedByDescending { it.second }
    }
}

/** One loaded embedding runtime: MediaPipe (Universal Sentence Encoder, no prompts) or EmbeddingGemma (query/document prompts). */
class EmbeddingBackend(val embed: (String, Boolean) -> FloatArray, private val release: () -> Unit) : AutoCloseable {
    override fun close() = release()
}

/**
 * On-device meaning search over saved sources. EmbeddingGemma (multilingual) is used when installed; otherwise an
 * owner-imported MediaPipe text-embedder model (English Universal Sentence Encoder). Vectors carry the model id, so a
 * switch rebuilds the index and vectors of different models/dimensions are never compared.
 */
class SemanticIndex(private val app: HellFireApp) {
    private val mutex = Mutex()
    private val dao get() = app.database.semantic()
    private var cachedId: Triple<Long, Long, String>? = null
    private var embedder: EmbeddingBackend? = null
    private var embedderKey = ""
    private var mapped: java.nio.ByteBuffer? = null

    suspend fun releaseCached() = HeavyModelGate.mutex.withLock { closeCached() }

    /** Caller must already hold [HeavyModelGate]. */
    fun closeCached() {
        runCatching { embedder?.close() }
        embedder = null
        embedderKey = ""
        mapped = null
        ModelSlots.drop("EMBEDDING")
    }
    val modelFile get() = File(app.filesDir, "models/text_embedder.tflite")
    val gemmaDir get() = File(app.filesDir, "models/embeddinggemma")
    val gemmaReady get() = EmbeddingGemma.ready(gemmaDir)
    val supported get() = !BuildConfig.EMULATOR_BUILD
    val configured get() = supported && (gemmaReady || modelFile.isFile)
    /** EmbeddingGemma wins when installed; the MediaPipe file stays as the fallback. */
    private val activeSource get() = if (gemmaReady) gemmaDir else modelFile
    private val gemmaId get() = "embeddinggemma-300m-q4-${EmbeddingGemma.DATA_SHA256.take(12)}-${EmbeddingGemma.VERSION}"

    private fun modelId(source: File = activeSource): String {
        if (source.isDirectory) return gemmaId
        val key = modelFile.length() to modelFile.lastModified()
        cachedId?.let { if (it.first == key.first && it.second == key.second) return it.third }
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(modelFile).use { input -> val buffer = ByteArray(65536); while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) } }
        return digest.digest().joinToString("") { "%02x".format(it) }.also { cachedId = Triple(key.first, key.second, it) }
    }

    private fun indexId() = modelId() + ":passages-v1"

    /** [file] is a MediaPipe .tflite file, or an EmbeddingGemma directory. */
    private suspend inline fun <T> withEmbedder(file: File = activeSource, interactive: Boolean = false, block: (EmbeddingBackend) -> T): T = HeavyModelGate.mutex.withLock gate@{
        check(supported) { "The embedding runtimes are not shipped for x86_64; use an ARM64 device" }
        check(app.getSystemService(PowerManager::class.java).currentThermalStatus < PowerManager.THERMAL_STATUS_SEVERE) { "Device must cool before local inference" }
        val profile = OperatingProfile.of(DeviceProbe.signals(app).copy(foreground = interactive))
        val cacheable = file == activeSource && profile.reuseModels
        val key = DeviceProbe.fileKey(if (file.isDirectory) File(file, EmbeddingGemma.DATA) else file)
        if (cacheable && embedder != null && embedderKey == key) return@gate block(embedder!!)
        closeCached()
        rolesToEvict("EMBEDDING", ModelSlots.snapshot(), profile).forEach { role ->
            when (role) {
                "LANGUAGE" -> app.localModel.closeCached()
                "SPEECH" -> app.speech.closeCached()
                "SPEAKER" -> app.speakers.closeCached()
            }
        }
        var buffer: java.nio.ByteBuffer? = null
        val created = try {
            timedStage("embedding_load") {
                if (file.isDirectory) GemmaEmbedder.open(file).let { gemma -> EmbeddingBackend({ text, document -> gemma.embed(text, document) }, gemma::close) }
                else {
                    val mappedFile = FileInputStream(file).channel.use { it.map(FileChannel.MapMode.READ_ONLY, 0, it.size()) }
                    buffer = mappedFile
                    val options = TextEmbedder.TextEmbedderOptions.builder()
                        .setBaseOptions(BaseOptions.builder().setModelAssetBuffer(mappedFile).build())
                        .setL2Normalize(true).setQuantize(false).build()
                    val use = TextEmbedder.createFromOptions(app, options)
                    EmbeddingBackend({ text, _ -> VectorMath.normalize(use.embed(text.take(2000)).embeddingResult().embeddings().first().floatEmbedding()) }, use::close)
                }
            }
        } catch (e: UnsatisfiedLinkError) { throw IllegalStateException("Semantic search needs an arm64-v8a device", e) }
        if (!cacheable) return@gate created.use(block)
        embedder = created
        embedderKey = key
        mapped = buffer
        ModelSlots.mark("EMBEDDING")
        block(created)
    }
    private fun embed(embedder: EmbeddingBackend, text: String, document: Boolean = false): FloatArray =
        timedStage("embedding_infer") { embedder.embed(text, document) }

    fun sourceText(event: SourceEvent): String {
        val fields = JSONObject(app.cipher.decrypt(event.encryptedPayload).toString(Charsets.UTF_8)).getJSONObject("fields")
        // Stable order and visible text only: do not embed serialized transport envelopes or unrelated metadata.
        return listOf("title", "text", "big_text", "text_lines", "messages", "sub_text").flatMap { key ->
            fields.optJSONArray(key)?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
        }.filter { it.isNotBlank() }.distinct().joinToString("\n")
    }

    suspend fun import(uri: Uri) = withContext(Dispatchers.IO) {
        mutex.withLock {
            modelFile.parentFile!!.mkdirs()
            val temp = File(modelFile.parentFile, "text_embedder.part")
            try {
                (app.contentResolver.openInputStream(uri) ?: throw FileNotFoundException("Android could not open that file")).use { input -> temp.outputStream().use { output ->
                    val buffer = ByteArray(65536); var size = 0L
                    while (true) { currentCoroutineContext().ensureActive(); val n = input.read(buffer); if (n < 0) break
                        size += n; require(size <= 512L * 1024 * 1024) { "Embedding model exceeds 512 MiB" }; output.write(buffer, 0, n) }
                } }
                val works = runCatching { withEmbedder(temp) { embed(it, "HellFire semantic index check").isNotEmpty() } }.getOrDefault(false)
                require(works) { "Select a MediaPipe text-embedder .tflite model (arm64-v8a device required)." }
                java.nio.file.Files.move(temp.toPath(), modelFile.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                cachedId = null
                app.getSharedPreferences("model-catalog", 0).edit().remove("installed-EMBEDDING").apply()
                dao.dropOtherModels(indexId())
                dao.dropOtherPassages(indexId())
            } finally { temp.delete() }
        }
        SemanticIndexWork.schedule(app)
    }

    /** Installs a downloaded EmbeddingGemma folder after a real load check; any other model's vectors are dropped and rebuilt in the background. */
    suspend fun importGemma(parts: File) = withContext(Dispatchers.IO) {
        mutex.withLock {
            require(EmbeddingGemma.ready(parts)) { "EmbeddingGemma files are incomplete; previous embedding model retained." }
            val works = runCatching { withEmbedder(parts) { it.embed("HellFire semantic index check", true).size == EmbeddingGemma.DIMS } }.getOrDefault(false)
            require(works) { "EmbeddingGemma did not load on this device (arm64-v8a, about 200 MB free memory); previous embedding model retained." }
            HeavyModelGate.mutex.withLock { closeCached() }
            gemmaDir.deleteRecursively()
            require(parts.renameTo(gemmaDir)) { "Could not store EmbeddingGemma; previous embedding model retained." }
            app.getSharedPreferences("model-catalog", 0).edit().remove("installed-EMBEDDING").apply()
            dao.dropOtherModels(indexId())
            dao.dropOtherPassages(indexId())
        }
        SemanticIndexWork.schedule(app)
    }

    suspend fun remove() = withContext(Dispatchers.IO) {
        mutex.withLock {
            WorkManager.getInstance(app).cancelUniqueWork(SemanticIndexWork.NAME).result.get()
            HeavyModelGate.mutex.withLock { closeCached() }
            gemmaDir.deleteRecursively(); modelFile.delete(); cachedId = null; dao.clear(); dao.clearPassages()
        }
    }

    suspend fun status(): String = withContext(Dispatchers.IO) {
        if (!configured) "No embedding model imported. Search uses literal matching only."
        else mutex.withLock { val model = indexId(); "${dao.indexedCount(model)} sources indexed by passage, ${dao.pendingCount(model)} pending. Kiswahili/cross-language quality must be measured for the installed model." }
    }

    /** Embeds up to [max] unindexed non-sensitive sources, newest first. Returns the number processed. */
    suspend fun indexPending(max: Int = 500): Int = withContext(Dispatchers.IO) {
        require(max >= 0)
        if (max == 0 || !configured) return@withContext 0
        if (app.getSystemService(PowerManager::class.java).currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE) return@withContext 0
        mutex.withLock {
            val model = indexId()
            dao.dropOtherModels(model)
            dao.dropOtherPassages(model)
            var done = 0
            var batch = dao.pending(model, minOf(32, max))
            if (batch.isEmpty()) return@withLock 0
            withEmbedder { embedder ->
                while (batch.isNotEmpty()) {
                    currentCoroutineContext().ensureActive()
                    if (app.getSystemService(PowerManager::class.java).currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE) break
                    if (ExecutionScheduler.shouldYield(WorkPriority.DEFERRED)) break
                    val now = System.currentTimeMillis()
                    for (event in batch) {
                        currentCoroutineContext().ensureActive()
                        val text = sourceText(event)
                        val passages = EvidencePassages.windows(text).map { range ->
                            currentCoroutineContext().ensureActive()
                            if (ExecutionScheduler.shouldYield(WorkPriority.DEFERRED) ||
                                app.getSystemService(PowerManager::class.java).currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE) return@withEmbedder
                            SemanticPassage(event.id, range.first, range.last + 1, model,
                                VectorMath.encode(embed(embedder, text.substring(range.first, range.last + 1), document = true)))
                        }.filter { it.vector.isNotEmpty() }
                        dao.indexed(SemanticVector(event.id, model, if (passages.isEmpty()) ByteArray(0) else byteArrayOf(1), now), passages)
                        done++
                    }
                    if (done >= max) break
                    batch = dao.pending(model, minOf(32, max - done))
                }
            }
            done
        }
    }

    /** [document] selects EmbeddingGemma's document prompt for text that is stored; queries use the default. */
    suspend fun embedText(text: String, document: Boolean = false): FloatArray? = withContext(Dispatchers.IO) {
        if (!configured || text.isBlank()) return@withContext null
        if (app.getSystemService(PowerManager::class.java).currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE) return@withContext null
        mutex.withLock { withEmbedder { embed(it, text, document) }.takeIf { it.isNotEmpty() } }
    }

    fun embeddingModel(): String? = if (!configured) null else runCatching { modelId() }.getOrNull()

    /** Runs the same public bilingual corpus on every installed model (EmbeddingGemma and the USE fallback), so they can be compared on this phone. */
    suspend fun evaluateRetrieval(): List<RetrievalEvaluation.Report> {
        require(configured) { "Import a supported embedding model first" }
        return listOf(gemmaDir, modelFile).filter { if (it.isDirectory) gemmaReady else it.isFile }.map { source ->
            mutex.withLock {
                withEmbedder(source) { backend ->
                    RetrievalEvaluation.run(modelId(source), embedDocument = { embed(backend, it, true) }) { embed(backend, it, false) }
                }
            }
        }
    }

    data class Hit(val sourceId: String, val score: Float, val start: Int, val end: Int)

    /** Scope is checked before top-k selection, so unrelated high-scoring sources cannot crowd out eligible evidence. */
    suspend fun searchPassages(query: String, limit: Int = 10, minScore: Float = 0.35f,
        accepts: suspend (SourceEvent) -> Boolean = { true }): List<Hit> = withContext(Dispatchers.IO) {
        require(limit in 1..100)
        if (!configured) return@withContext emptyList()
        ExecutionScheduler.noteWaiting(WorkPriority.INTERACTIVE)
        try {
        mutex.withLock {
            val started = android.os.SystemClock.elapsedRealtime()
            val model = indexId()
            val q = withEmbedder(interactive = true) { embed(it, query) }
            if (q.isEmpty()) return@withLock emptyList()
            val best = mutableMapOf<String, Hit>()
            var after = ""; var afterStart = -1
            var lastId = ""; var eligible = false
            while (true) {
                currentCoroutineContext().ensureActive()
                val page = dao.passagePage(model, after, afterStart, 500)
                if (page.isEmpty()) break
                for (v in page) {
                    if (v.sourceId != lastId) {
                        lastId = v.sourceId
                        val event = app.database.events().find(v.sourceId)
                        eligible = event != null && event.contentAvailable && !event.securitySensitive && event.source != "owner_skill_use" && accepts(event)
                    }
                    if (!eligible) continue
                    val values = VectorMath.decode(v.vector)
                    if (values.size != q.size) continue
                    val score = VectorMath.dot(q, values)
                    if (score >= minScore && score.isFinite() && score > (best[v.sourceId]?.score ?: Float.NEGATIVE_INFINITY))
                        best[v.sourceId] = Hit(v.sourceId, score, v.start, v.end)
                    if (best.size > limit * 2) {
                        val keep = best.values.sortedByDescending { it.score }.take(limit)
                        best.clear(); keep.forEach { best[it.sourceId] = it }
                    }
                }
                after = page.last().sourceId; afterStart = page.last().start
            }
            val hits = best.values.sortedWith(compareByDescending<Hit> { it.score }.thenBy { it.sourceId }).take(limit)
            PerfLog.record("semantic_search_ms", android.os.SystemClock.elapsedRealtime() - started)
            QueryTrace.record("semantic_search", android.os.SystemClock.elapsedRealtime() - started, hits.size)
            hits
        }
        } finally { ExecutionScheduler.clearWaiting(WorkPriority.INTERACTIVE) }
    }

    suspend fun search(query: String, limit: Int = 10, minScore: Float = 0.35f): List<Pair<String, Float>> =
        searchPassages(query, limit, minScore).map { it.sourceId to it.score }
}

/** Meaning-search indexing can wait for power; source capture and rules do not. */
object SemanticIndexWork {
    const val NAME = "semantic-index"
    suspend fun schedule(context: Context) = withContext(Dispatchers.IO) {
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<SemanticIndexWorker>(15, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiresCharging(true).setRequiresBatteryNotLow(true).build())
                .build()).result.get()
        Unit
    }
}

class SemanticIndexWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        return try {
            (applicationContext as HellFireApp).semantic.indexPending()
            Result.success()
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (caught: Exception) { Diagnostics.warn(caught); Result.retry() }
    }
}
