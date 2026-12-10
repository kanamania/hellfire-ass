package com.hellfire.ass.provision

data class ProvisionRequest(
    val host: String, val port: Int = 22, val user: String,
    val repoUrl: String = Remote.DEFAULT_REPO, val repoDir: String = Remote.DEFAULT_DIR,
    val domain: String, val email: String? = null,
    val installPackages: Boolean = true, val getCert: Boolean = true,
    val inputs: EnvInputs = EnvInputs(), val ownerPassword: String? = null, val dryRun: Boolean = false,
)

/** What the phone needs to pair with the finished server. */
class PairInput(val domain: String, val env: Map<String, Map<String, String>>, val whatsapp: Boolean, val telegram: Boolean)

private class StepFailed(message: String) : Exception(message)

/** Runs the whole server setup over an already connected [ssh] and reports progress through [onState]. */
class ProvisionFlow(
    private val ssh: Ssh, private val commit: String, private val devicePublicKey: String,
    private val sudoPassword: String, private val installKey: String?,
    private val onState: (ProvisionState) -> Unit, private val pair: (PairInput) -> Unit,
    private val random: (Int) -> ByteArray = { n -> ByteArray(n).also { java.security.SecureRandom().nextBytes(it) } },
) {
    companion object { val allSteps = listOf("connect", "key", "code", "secrets", "envfiles") + Remote.steps + "pair" }

    private val redactor = Redactor()
    private var state = ProvisionState()
    private fun update(change: (ProvisionState) -> ProvisionState) { state = change(state); onState(state) }
    private fun log(line: String) = update { it.copy(log = (it.log + redactor.apply(line)).takeLast(300)) }
    private fun step(name: String, status: StepStatus, message: String = "") = update { it.step(name, status, message) }

    private class Output(val code: Int, val lines: List<String>)

    private fun run(command: String, stdin: ByteArray? = null, quiet: Boolean = false): Output {
        val lines = mutableListOf<String>()
        val code = ssh.exec(command, stdin) { line ->
            lines += line
            if (!quiet) { log(line); update { it.applyHfStep(line) } }
        }
        return Output(code, lines)
    }

    private fun sudoLine() = (sudoPassword + "\n").toByteArray()

    /** Returns true on success; the failure is in [ProvisionState.error]. */
    fun run(request: ProvisionRequest): Boolean {
        redactor.hide(sudoPassword); redactor.hide(request.ownerPassword); redactor.hide(request.inputs.telegramApiHash)
        var current = "connect"
        try {
            Remote.check(request)
            request.ownerPassword?.let { require(it.length >= 12) { "The web password needs at least 12 characters" } }
            step("connect", StepStatus.OK)

            current = "key"; step(current, StepStatus.RUNNING)
            if (installKey != null) {
                if (run(Remote.installKey(), installKey.toByteArray()).code != 0) throw StepFailed("Could not add the app's key to ~/.ssh/authorized_keys")
                step(current, StepStatus.OK)
            } else step(current, StepStatus.SKIPPED, "already installed")

            current = "code"; step(current, StepStatus.RUNNING)
            val dir = remoteDir(request.repoDir)
            if (run(Remote.cloneOrFetch(request.repoUrl, dir)).code != 0) throw StepFailed("git clone or fetch failed")
            checkout(dir)
            step(current, StepStatus.OK, run(Remote.head(dir), quiet = true).lines.firstOrNull().orEmpty().take(12))

            current = "secrets"; step(current, StepStatus.RUNNING)
            val keyLines = run(Remote.envKeys(dir), quiet = true)
            if (keyLines.code != 0) throw StepFailed("This version of the code has no ${Remote.SCRIPT}; the server cannot be set up from it yet")
            val keys = EnvFiles.parseKeys(keyLines.lines)
            val existing = keys.map { it.file }.distinct().associateWith { EnvFiles.parseEnv(run(Remote.readFile("$dir/$it"), quiet = true).lines.joinToString("\n")) }
            val wantsHash = keys.any { it.key == "OWNER_PASSWORD_HASH" }
            val hasHash = !existing[EnvFiles.WEB]?.get("OWNER_PASSWORD_HASH").isNullOrEmpty()
            if (wantsHash && !hasHash && request.ownerPassword == null) throw StepFailed("Enter a web password (12 or more characters) for the first set-up")
            val inputs = request.inputs.let { EnvInputs(it.whatsapp, it.telegram, it.telegramApiId, it.telegramApiHash, request.ownerPassword?.let(PasswordHash::hash), it.regenerate) }
            val env = EnvFiles.plan(keys, existing, inputs, random)
            env.values.forEach { it.values.forEach(redactor::hide) }
            step(current, StepStatus.OK)

            current = "envfiles"; step(current, StepStatus.RUNNING)
            writeAll(dir, env, existing)
            step(current, StepStatus.OK, "${env.size} files")

            val out = run(Remote.provision(dir, request.domain, request.email?.takeIf { it.isNotBlank() }, request.user,
                request.installPackages, !request.getCert, null, request.dryRun), sudoLine())
            if (out.code != 0) throw StepFailed(state.steps.firstOrNull { it.status == StepStatus.FAILED }?.let { "${it.name}: ${it.message}" } ?: "The server script stopped (exit ${out.code})")

            current = "pair"
            if (!request.dryRun) {
                step(current, StepStatus.RUNNING)
                pair(PairInput(request.domain, env, request.inputs.whatsapp, request.inputs.telegram && "server/.env.worker-telegram" in env))
                step(current, StepStatus.OK)
            } else step(current, StepStatus.SKIPPED, "dry run")
            update { s -> s.copy(steps = s.steps.map { if (it.status == StepStatus.PENDING || it.status == StepStatus.RUNNING) StepState(it.name, StepStatus.SKIPPED) else it }, finished = true) }
            return true
        } catch (e: Exception) {
            if (e is java.util.concurrent.CancellationException) throw e
            val message = redactor.apply(e.message ?: e.javaClass.simpleName)
            update { s -> s.copy(finished = true, error = message,
                steps = s.steps.map { if (it.status == StepStatus.RUNNING || (it.name == current && it.status == StepStatus.PENDING)) StepState(it.name, StepStatus.FAILED, message) else it }) }
            return false
        }
    }

    private fun remoteDir(configured: String) = try { Remote.resolveDir(ssh, configured) } catch (e: IllegalArgumentException) { throw StepFailed(e.message ?: "Bad folder") }

    private fun checkout(dir: String) {
        if (Remote.validCommit(commit) && run(Remote.hasCommit(dir, commit), quiet = true).code == 0) {
            if (run(Remote.checkout(dir, commit)).code != 0) throw StepFailed("git checkout $commit failed")
            return
        }
        update { it.copy(warnings = it.warnings + if (Remote.validCommit(commit)) "The commit this app was built from (${commit.take(12)}) is not on the server's copy of the repository, so the default branch was used. Server and app may differ." else "This build has no commit recorded, so the default branch was used. Server and app may differ.") }
        if (run(Remote.checkoutDefault(dir)).code != 0) throw StepFailed("git checkout of the default branch failed")
    }

    private fun writeAll(dir: String, env: Map<String, Map<String, String>>, existing: Map<String, Map<String, String>>) {
        env.forEach { (file, values) ->
            if (existing[file] == values) return@forEach
            if (run(Remote.writeFile("$dir/$file"), EnvFiles.render(values).toByteArray(), quiet = true).code != 0) throw StepFailed("Could not write $file on the server")
        }
        if (env.keys.any { "relay" in it })
            if (run(Remote.writeFile("$dir/server/device-public.pem"), devicePublicKey.toByteArray(), quiet = true).code != 0) throw StepFailed("Could not write server/device-public.pem")
    }
}
