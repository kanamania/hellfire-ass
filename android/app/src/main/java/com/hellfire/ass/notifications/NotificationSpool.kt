package com.hellfire.ass.notifications

import com.hellfire.ass.events.NotificationSnapshot
import com.hellfire.ass.security.PayloadCipher
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * One app-private file per accepted notification, so a process kill does not drop it before Room.
 * Files are encrypted with the device key: they hold the snapshot before OTP redaction.
 */
class NotificationSpool(private val root: File, private val cipher: () -> PayloadCipher, private val cap: Int = CAP) {
    data class Saved(val file: File, val snapshot: NotificationSnapshot)

    init {
        root.mkdirs()
        root.listFiles { file -> file.isFile && file.name.endsWith(".tmp") }?.forEach { it.delete() }
    }

    fun offer(snapshot: NotificationSnapshot): File? = synchronized(this) {
        if (files().size >= cap) return null
        val id = UUID.randomUUID().toString()
        val dest = File(root, "$id.json")
        val tmp = File(root, "$id.tmp")
        val sealed = cipher().encrypt(encode(snapshot).toByteArray(Charsets.UTF_8))
        tmp.writeBytes(sealed)
        if (!tmp.renameTo(dest)) {
            dest.writeBytes(sealed)
            tmp.delete()
        }
        dest
    }

    fun pending(): List<Saved> = synchronized(this) {
        files().mapNotNull { file ->
            runCatching { Saved(file, decode(String(cipher().decrypt(file.readBytes()), Charsets.UTF_8))) }.getOrElse {
                file.delete()
                null
            }
        }
    }

    private fun files() = root.listFiles { file -> file.isFile && file.name.endsWith(".json") }?.toList().orEmpty()

    companion object {
        const val CAP = 200

        fun encode(snapshot: NotificationSnapshot): String = JSONObject().apply {
            put("key", snapshot.key)
            put("packageName", snapshot.packageName)
            put("postedAt", snapshot.postedAt)
            put("receivedAt", snapshot.receivedAt)
            put("kind", snapshot.kind)
            put("source", snapshot.source)
            put("fields", JSONObject().apply {
                snapshot.fields.forEach { (name, values) -> put(name, JSONArray(values)) }
            })
            put("ongoing", snapshot.ongoing)
            put("removedReason", snapshot.removedReason ?: JSONObject.NULL)
            put("rank", snapshot.rank ?: JSONObject.NULL)
            put("importance", snapshot.importance ?: JSONObject.NULL)
            put("groupConversation", snapshot.groupConversation)
            put("remoteInputCount", snapshot.remoteInputCount)
            put("provenance", JSONObject(snapshot.provenance))
        }.toString()

        fun decode(text: String): NotificationSnapshot {
            val json = JSONObject(text)
            val fieldsJson = json.optJSONObject("fields") ?: JSONObject()
            val fields = buildMap {
                val keys = fieldsJson.keys()
                while (keys.hasNext()) {
                    val name = keys.next()
                    val array = fieldsJson.optJSONArray(name) ?: continue
                    put(name, List(array.length()) { array.getString(it) })
                }
            }
            val provenanceJson = json.optJSONObject("provenance") ?: JSONObject()
            val provenance = buildMap {
                val keys = provenanceJson.keys()
                while (keys.hasNext()) {
                    val name = keys.next()
                    put(name, provenanceJson.optString(name))
                }
            }
            return NotificationSnapshot(
                key = json.getString("key"),
                packageName = json.getString("packageName"),
                postedAt = json.getLong("postedAt"),
                receivedAt = json.getLong("receivedAt"),
                kind = json.optString("kind", "POSTED"),
                source = json.optString("source", "android_notification"),
                fields = fields,
                ongoing = json.optBoolean("ongoing"),
                removedReason = optionalInt(json, "removedReason"),
                rank = optionalInt(json, "rank"),
                importance = optionalInt(json, "importance"),
                groupConversation = json.optBoolean("groupConversation"),
                remoteInputCount = json.optInt("remoteInputCount"),
                provenance = provenance,
            )
        }

        private fun optionalInt(json: JSONObject, name: String): Int? =
            if (!json.has(name) || json.isNull(name)) null else json.getInt(name)
    }
}
