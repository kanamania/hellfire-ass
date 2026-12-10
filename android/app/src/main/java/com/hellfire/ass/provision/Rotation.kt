package com.hellfire.ass.provision

/** S6: replace one bearer token on the server and the phone, with a rollback when the server does not accept the new one. */
class Rotator(
    private val ssh: Ssh, private val sudoPassword: String,
    private val accepts: (probeUrl: String, token: String) -> Boolean,
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
    private val random: (Int) -> ByteArray = { n -> ByteArray(n).also { java.security.SecureRandom().nextBytes(it) } },
) {
    class Target(val file: String, val key: String, val unit: String)
    enum class Outcome { ROTATED, ROLLED_BACK, ROLLBACK_FAILED }

    companion object {
        val WHATSAPP = Target("server/.env.relay-whatsapp", "DEVICE_TOKEN", "hellfire-relay")
        val TELEGRAM = Target("server/.env.relay-telegram", "DEVICE_TOKEN", "hellfire-relay-telegram")
        val WEB = Target("web/.env", "SYNC_TOKEN", "hellfire-web-api")
        fun relay(transport: String) = if (transport == "telegram") TELEGRAM else WHATSAPP
        private const val TRIES = 5
    }

    private fun read(path: String): String? {
        val lines = mutableListOf<String>()
        ssh.exec(Remote.readFile(path)) { lines += it }
        return lines.joinToString("\n").takeIf { it.isNotBlank() }?.plus("\n")
    }
    private fun write(path: String, text: String) = check(ssh.exec(Remote.writeFile(path), text.toByteArray()) == 0) { "Could not write ${path.substringAfterLast('/')}" }
    private fun restart(unit: String) = ssh.exec(Remote.restart(unit), (sudoPassword + "\n").toByteArray()) == 0

    /** [apply] stores the new token on the phone; it runs only after the server accepted it. */
    fun rotate(target: Target, repoDir: String, probeUrl: String, apply: (String) -> Unit): Outcome {
        val path = "$repoDir/${target.file}"
        val before = read(path)
        val token = EnvFiles.token(random)
        val values = LinkedHashMap(before?.let(EnvFiles::parseEnv).orEmpty()).apply { put(target.key, token) }
        write(path, EnvFiles.render(values))
        val ok = try {
            restart(target.unit) && (1..TRIES).any { attempt -> if (attempt > 1) sleep(2_000); accepts(probeUrl, token) }
        } catch (e: java.io.IOException) { false }
        if (ok) { apply(token); return Outcome.ROTATED }
        return try {
            if (before != null) write(path, before) else ssh.exec(Remote.removeFile(path))
            if (restart(target.unit)) Outcome.ROLLED_BACK else Outcome.ROLLBACK_FAILED
        } catch (e: Exception) { Outcome.ROLLBACK_FAILED }
    }
}
