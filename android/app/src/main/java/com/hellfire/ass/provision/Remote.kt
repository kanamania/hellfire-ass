package com.hellfire.ass.provision

import com.hellfire.ass.sync.ServerDomain

/** Every shell command the app sends. Values are single-quoted; secrets are never part of a command, only of stdin. */
object Remote {
    const val SCRIPT = "tools/provision-remote.sh"
    val steps = listOf("packages", "node", "postgres", "deps", "units", "nginx", "cert", "health")
    const val DEFAULT_REPO = "https://github.com/kanamania/hellfire-ass.git"
    const val DEFAULT_DIR = "~/hellfire-ass"
    private val dir = Regex("/[A-Za-z0-9._/-]{1,200}")
    private val user = Regex("[a-z_][a-z0-9_-]{0,31}")
    private val email = Regex("[A-Za-z0-9._%+-]{1,64}@[A-Za-z0-9.-]{1,200}\\.[A-Za-z]{2,}")
    private val repo = Regex("https://[A-Za-z0-9.-]+(:[0-9]{1,5})?/[A-Za-z0-9._/~-]{1,200}")
    private val envFile = Regex("[A-Za-z0-9._-]+(/[A-Za-z0-9._-]+)*")
    private val sha = Regex("[0-9a-f]{40}")

    fun q(value: String) = "'" + value.replace("'", "'\\''") + "'"

    fun validDir(value: String) = dir.matches(value) && ".." !in value
    fun validUser(value: String) = user.matches(value)
    fun validEmail(value: String) = email.matches(value)
    fun validRepo(value: String) = repo.matches(value)
    fun validEnvFile(value: String) = envFile.matches(value) && ".." !in value
    fun validCommit(value: String) = sha.matches(value)

    fun home() = "printf %s \"\$HOME\""

    /** Appends the line from stdin to authorized_keys once, with the permissions sshd insists on. */
    fun installKey() = "umask 077; mkdir -p ~/.ssh && chmod 700 ~/.ssh && touch ~/.ssh/authorized_keys && chmod 600 ~/.ssh/authorized_keys && " +
        "IFS= read -r k && { grep -qxF -- \"\$k\" ~/.ssh/authorized_keys || printf '%s\\n' \"\$k\" >> ~/.ssh/authorized_keys; }"

    fun cloneOrFetch(url: String, dir: String) =
        "export GIT_TERMINAL_PROMPT=0; if [ -d ${q("$dir/.git")} ]; then cd ${q(dir)} && git remote set-url origin ${q(url)} && git fetch --quiet --tags origin; " +
            "else git clone --quiet ${q(url)} ${q(dir)}; fi"
    /** Exit 0 when the commit exists locally. */
    fun hasCommit(dir: String, commit: String) = "cd ${q(dir)} && git cat-file -e ${q("$commit^{commit}")}"
    fun checkout(dir: String, commit: String) = "cd ${q(dir)} && git checkout --quiet --force --detach ${q(commit)}"
    fun checkoutDefault(dir: String) = "cd ${q(dir)} && git remote set-head origin --auto >/dev/null && git checkout --quiet --force --detach origin/HEAD"
    fun head(dir: String) = "cd ${q(dir)} && git rev-parse HEAD"

    fun readFile(path: String) = "cat ${q(path)} 2>/dev/null; true"
    /** The content arrives on stdin and lands in a mode 600 file by atomic rename. */
    fun writeFile(path: String) = "umask 077; mkdir -p ${q(path.substringBeforeLast('/'))} && cat > ${q("$path.tmp")} && chmod 600 ${q("$path.tmp")} && mv -f ${q("$path.tmp")} ${q(path)}"
    fun removeFile(path: String) = "rm -f ${q(path)}"

    fun envKeys(dir: String) = "cd ${q(dir)} && bash $SCRIPT --print-env-keys"
    /** The password (the sudo password) arrives on stdin. */
    fun provision(dir: String, domain: String, email: String?, runAs: String, installPackages: Boolean, skipCert: Boolean, only: List<String>? = null, dryRun: Boolean = false) =
        "cd ${q(dir)} && sudo -S -p '' bash $SCRIPT --repo-dir ${q(dir)} --domain ${q(domain)}" +
            (email?.let { " --email ${q(it)}" } ?: "") + " --run-as ${q(runAs)}" +
            (if (installPackages) " --install-packages" else "") + (if (skipCert) " --skip-cert" else "") +
            (only?.let { " --only ${q(it.joinToString(","))}" } ?: "") + (if (dryRun) " --dry-run" else "")
    fun restart(unit: String) = "sudo -S -p '' systemctl restart ${q(unit)}"

    /** Expands a leading `~` with the server's home folder. */
    fun resolveDir(ssh: Ssh, configured: String): String {
        if (!configured.startsWith("~")) return configured.also { require(validDir(it)) { "The folder must be an absolute path" } }
        val rest = configured.removePrefix("~")
        require(rest.isEmpty() || rest.startsWith("/")) { "Use ~/folder or a full path" }
        val out = StringBuilder()
        ssh.exec(home()) { out.append(it) }
        return (out.toString().trim() + rest).also { require(validDir(it)) { "Could not find the home folder on the server" } }
    }

    fun check(request: ProvisionRequest) {
        require(ServerDomain.parse(request.domain) != null) { "Enter only the host name, for example hellfire.example.com" }
        require(validDir(request.repoDir.replaceFirst("~", "/h"))) { "The folder must be an absolute path with letters, digits and . _ - /" }
        require(validRepo(request.repoUrl)) { "The repository address must be an https:// URL" }
        require(request.email.isNullOrBlank() || validEmail(request.email)) { "That email address is not valid" }
        require(validUser(request.user)) { "That user name is not valid" }
    }
}
