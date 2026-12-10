package com.hellfire.ass.provision

import java.security.SecureRandom
import java.util.Base64

/** One line of `provision-remote.sh --print-env-keys`: `<file> <KEY> <required|optional> <description>`. */
data class EnvKey(val file: String, val key: String, val required: Boolean, val description: String)

class EnvInputs(
    val whatsapp: Boolean = true, val telegram: Boolean = false,
    val telegramApiId: String = "", val telegramApiHash: String = "",
    val ownerHash: String? = null, val regenerate: Boolean = false,
)

object EnvFiles {
    const val WEB = "web/.env"
    const val SERVER = "server/.env"
    const val DATABASE_URL = "postgresql:///hellfire?host=/run/postgresql"

    fun parseKeys(lines: List<String>): List<EnvKey> = lines.mapNotNull { line ->
        val p = line.trim().split(' ', limit = 4)
        if (p.size < 3 || p[2] !in setOf("required", "optional") || !Remote.validEnvFile(p[0]) || !Regex("[A-Z][A-Z0-9_]*").matches(p[1])) null
        else EnvKey(p[0], p[1], p[2] == "required", p.getOrElse(3) { "" })
    }

    fun parseEnv(text: String): Map<String, String> = text.lines().mapNotNull { raw ->
        val line = raw.trim()
        if (line.isEmpty() || line.startsWith("#") || '=' !in line) null else line.substringBefore('=').trim() to line.substringAfter('=')
    }.toMap()

    fun render(values: Map<String, String>): String = values.entries.joinToString("") { "${it.key}=${it.value}\n" }

    fun token(random: (Int) -> ByteArray = ::secure): String = Base64.getUrlEncoder().withoutPadding().encodeToString(random(36))
    fun key32(random: (Int) -> ByteArray = ::secure): String = Base64.getEncoder().encodeToString(random(32))
    private fun secure(n: Int) = ByteArray(n).also { SecureRandom().nextBytes(it) }

    private fun platform(file: String) = when { "whatsapp" in file -> "whatsapp"; "telegram" in file -> "telegram"; else -> null }
    private fun wanted(file: String, inputs: EnvInputs) = when (platform(file)) {
        "whatsapp" -> inputs.whatsapp
        "telegram" -> inputs.telegram && inputs.telegramApiId.isNotBlank() && inputs.telegramApiHash.isNotBlank()
        else -> true
    }
    /** The relay file a worker file pairs with (workers share the relay's store key). */
    private fun relayFor(workerFile: String, all: Set<String>): String =
        workerFile.replace("worker", "relay").takeIf { it in all } ?: SERVER

    /**
     * The full contents of every env file to write. Existing values win unless [EnvInputs.regenerate]; values the
     * app does not know are kept as they are. Required keys the app cannot generate throw.
     */
    fun plan(keys: List<EnvKey>, existing: Map<String, Map<String, String>>, inputs: EnvInputs, random: (Int) -> ByteArray = ::secure): Map<String, Map<String, String>> {
        val files = keys.map { it.file }.filter { wanted(it, inputs) }.distinct()
        val result = LinkedHashMap<String, LinkedHashMap<String, String>>()
        // Relay and web files first so worker files can copy the relay's store key.
        for (file in files.sortedBy { if ("worker" in it) 1 else 0 }) {
            val values = LinkedHashMap(existing[file].orEmpty())
            for (k in keys.filter { it.file == file }) {
                val forced = when {
                    k.key == "STORE_KEY_BASE64" && "worker" in file -> result[relayFor(file, files.toSet())]?.get("STORE_KEY_BASE64")
                    k.key == "OWNER_PASSWORD_HASH" -> inputs.ownerHash
                    else -> null
                }
                if (forced != null) { values[k.key] = forced; continue }
                if (!inputs.regenerate && !values[k.key].isNullOrEmpty()) continue
                val value = when (k.key) {
                    "DEVICE_TOKEN", "SYNC_TOKEN", "SESSION_SECRET" -> token(random)
                    "STORE_KEY_BASE64" -> key32(random)
                    "GUARD_PAYLOAD_KEY_BASE64" -> key32(random)
                    "TELEGRAM_API_ID" -> inputs.telegramApiId.trim().takeIf { it.isNotEmpty() }
                    "TELEGRAM_API_HASH" -> inputs.telegramApiHash.trim().takeIf { it.isNotEmpty() }
                    "OWNER_PASSWORD_HASH" -> inputs.ownerHash
                    "DATABASE_URL" -> DATABASE_URL
                    else -> null
                }
                if (value != null) values[k.key] = value
                else if (k.required && values[k.key].isNullOrEmpty() && k.key != "OWNER_PASSWORD_HASH") throw IllegalStateException("The server needs ${k.key} (${k.description}) and the app cannot create it.")
            }
            result[file] = values
        }
        return result
    }

    /** The bearer token the phone uses for a relay: its own override file, else the shared `server/.env`. */
    fun relayToken(env: Map<String, Map<String, String>>, transport: String): String? =
        env["server/.env.relay-" + if (transport == "web") "whatsapp" else transport]?.get("DEVICE_TOKEN") ?: env[SERVER]?.get("DEVICE_TOKEN")
}
