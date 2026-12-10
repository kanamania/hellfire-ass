package com.hellfire.ass

import android.app.Application
import com.hellfire.ass.communications.Accounts
import com.hellfire.ass.provision.*
import com.hellfire.ass.security.PayloadCipher
import com.hellfire.ass.security.SecretStore
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import javax.crypto.KeyGenerator

private const val KEYS = """web/.env DATABASE_URL required local database
web/.env SYNC_TOKEN required token
web/.env SESSION_SECRET required session
web/.env OWNER_PASSWORD_HASH required hash
server/.env DEVICE_TOKEN required device token
server/.env STORE_KEY_BASE64 required store key
server/.env GUARD_PAYLOAD_KEY_BASE64 optional guard key
server/.env META_APP_SECRET optional leave unset
server/.env.relay-whatsapp DEVICE_TOKEN optional own token
server/.env.relay-whatsapp STORE_KEY_BASE64 optional own key
server/.env.relay-telegram DEVICE_TOKEN optional own token
server/.env.relay-telegram STORE_KEY_BASE64 optional own key
server/.env.worker-whatsapp STORE_KEY_BASE64 required worker key
server/.env.worker-telegram STORE_KEY_BASE64 required worker key
server/.env.worker-telegram TELEGRAM_API_ID required id
server/.env.worker-telegram TELEGRAM_API_HASH required hash"""

private class FakeSsh(var commitKnown: Boolean = true, val files: MutableMap<String, String> = mutableMapOf()) : Ssh {
    val commands = mutableListOf<String>()
    val stdins = mutableListOf<String?>()
    val written = mutableMapOf<String, String>()
    var scriptFails = false
    var provisionCount = 0
    override fun exec(command: String, stdin: ByteArray?, onLine: (String) -> Unit): Int {
        commands += command; stdins += stdin?.toString(Charsets.UTF_8)
        fun out(vararg lines: String) = lines.forEach(onLine)
        when {
            command.startsWith("printf %s \"\$HOME\"") -> out("/home/owner")
            "git cat-file" in command -> return if (commitKnown) 0 else 1
            "git rev-parse HEAD" in command -> out("0123456789abcdef0123456789abcdef01234567")
            "--print-env-keys" in command -> KEYS.lines().forEach(onLine)
            command.startsWith("cat '") && "2>/dev/null" in command -> files[command.substringAfter("cat '").substringBefore("'")]?.lines()?.dropLastWhile { it.isEmpty() }?.forEach(onLine)
            "cat > '" in command -> {
                val path = Regex("mv -f '[^']*' '([^']*)'").find(command)!!.groupValues[1]
                written[path] = stdin!!.toString(Charsets.UTF_8); files[path] = written.getValue(path)
            }
            "provision-remote.sh --repo-dir" in command -> {
                provisionCount++
                if (scriptFails) { out("HF-STEP packages ok installed", "HF-STEP node fail no network"); return 1 }
                Remote.steps.forEach { out("HF-STEP $it ok done") }
            }
        }
        return 0
    }
    override fun close() {}
}

private fun request(password: String? = "a long web password", inputs: EnvInputs = EnvInputs()) = ProvisionRequest(
    host = "203.0.113.5", user = "owner", domain = "hf.example.com", email = "me@example.com", inputs = inputs, ownerPassword = password)
private val commit = "0123456789abcdef0123456789abcdef01234567"
private val counter = java.util.concurrent.atomic.AtomicInteger()
private fun random(n: Int) = ByteArray(n) { (counter.incrementAndGet() * 7).toByte() }

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ProvisionTest {
    private fun flow(ssh: FakeSsh, sudo: String = "sudo-secret-pw", key: String? = "ecdsa-sha2-nistp256 AAAA hellfire-ass", pair: (PairInput) -> Unit = {}, states: MutableList<ProvisionState> = mutableListOf(), c: String = commit) =
        ProvisionFlow(ssh, c, "-----BEGIN PUBLIC KEY-----\nabc\n-----END PUBLIC KEY-----\n", sudo, key, { states += it }, pair, ::random) to states

    @Test fun `quoting and validation stop injection`() {
        assertEquals("'a'\\''b'", Remote.q("a'b"))
        assertEquals("'x; rm -rf /'", Remote.q("x; rm -rf /"))
        listOf("hf.example.com; reboot", "a.com\$(id)", "a b.com").forEach { assertNull(it, com.hellfire.ass.sync.ServerDomain.parse(it)) }
        assertFalse(Remote.validDir("/home/a; rm -rf /")); assertFalse(Remote.validDir("/home/../etc")); assertFalse(Remote.validDir("~/x"))
        assertFalse(Remote.validRepo("https://github.com/a/b.git' --upload-pack=x")); assertFalse(Remote.validRepo("git@github.com:a/b.git"))
        assertFalse(Remote.validUser("root; id")); assertFalse(Remote.validEmail("a b@c.com"))
        assertThrows(IllegalArgumentException::class.java) { Remote.check(request().copy(domain = "a.com; id")) }
        assertThrows(IllegalArgumentException::class.java) { Remote.check(request().copy(repoDir = "/srv/a b")) }
        val cmd = Remote.provision("/home/o/hf", "hf.example.com", "me@example.com", "owner", true, true, listOf("units", "nginx"), true)
        assertEquals("cd '/home/o/hf' && sudo -S -p '' bash tools/provision-remote.sh --repo-dir '/home/o/hf' --domain 'hf.example.com' --email 'me@example.com' --run-as 'owner' --install-packages --skip-cert --only 'units,nginx' --dry-run", cmd)
    }

    @Test fun `secrets travel on stdin and never in a command line`() {
        val ssh = FakeSsh(); val (f, states) = flow(ssh)
        assertTrue(f.run(request()))
        val secrets = ssh.written.values.flatMap { EnvFiles.parseEnv(it).values } + listOf("sudo-secret-pw", "a long web password")
        assertTrue(secrets.size > 10)
        ssh.commands.forEach { c -> secrets.filter { it.length >= 8 }.forEach { assertFalse("$c leaks $it", it in c) } }
        assertTrue(ssh.commands.filter { "sudo -S" in it }.all { ssh.stdins[ssh.commands.indexOf(it)] == "sudo-secret-pw\n" })
        assertTrue(ssh.commands.filter { "cat > " in it }.all { "umask 077" in it && "chmod 600" in it })
        assertFalse(states.last().log.joinToString("\n").let { log -> secrets.filter { it.length >= 8 }.any { it in log } })
    }

    @Test fun `flow writes env files then the pem then runs the script and pairs`() {
        val ssh = FakeSsh(); var paired: PairInput? = null; val (f, states) = flow(ssh, pair = { paired = it })
        assertTrue(f.run(request()))
        val order = ssh.commands.indices.filter { "cat > " in ssh.commands[it] || "provision-remote.sh --repo-dir" in ssh.commands[it] }
        assertTrue(order.last().let { "provision-remote.sh" in ssh.commands[it] })
        assertTrue("/home/owner/hellfire-ass/server/device-public.pem" in ssh.written)
        assertTrue(ssh.written.getValue("/home/owner/hellfire-ass/web/.env").lines().any { it.startsWith("OWNER_PASSWORD_HASH=scrypt:") })
        assertNotNull(paired); assertTrue(paired!!.whatsapp)
        val last = states.last()
        assertTrue(last.finished && last.error == null)
        assertTrue(Remote.steps.all { s -> last.steps.first { it.name == s }.status == StepStatus.OK })
        assertTrue(ssh.commands.any { "git checkout --quiet --force --detach '$commit'" in it })
        assertTrue(last.warnings.isEmpty())
        assertTrue(ssh.commands.first { "authorized_keys" in it }.let { ssh.stdins[ssh.commands.indexOf(it)] == "ecdsa-sha2-nistp256 AAAA hellfire-ass" })
    }

    @Test fun `missing commit falls back to the default branch with a warning`() {
        val ssh = FakeSsh(commitKnown = false); val (f, states) = flow(ssh)
        assertTrue(f.run(request()))
        assertTrue(ssh.commands.any { "origin/HEAD" in it })
        assertTrue(states.last().warnings.single().contains("default branch"))
        val (f2, states2) = flow(FakeSsh(), c = "")
        assertTrue(f2.run(request()))
        assertTrue(states2.last().warnings.single().contains("no commit"))
    }

    @Test fun `script failure shows the failed step and stops`() {
        val ssh = FakeSsh().apply { scriptFails = true }; var paired = false; val (f, states) = flow(ssh, pair = { paired = true })
        assertFalse(f.run(request()))
        assertFalse(paired)
        val last = states.last()
        assertEquals(StepStatus.FAILED, last.steps.first { it.name == "node" }.status)
        assertTrue(last.error!!.contains("node: no network"))
    }

    @Test fun `hf step lines update the checklist and other lines are ignored`() {
        var s = ProvisionState()
        s = s.applyHfStep("HF-STEP packages ok 12 installed").applyHfStep("HF-STEP node skip already there").applyHfStep("HF-STEP cert fail rate limited")
            .applyHfStep("HF-STEP bogus ok x").applyHfStep("hello").applyHfStep("HF-STEP health maybe x")
        assertEquals(StepState("packages", StepStatus.OK, "12 installed"), s.steps.first { it.name == "packages" })
        assertEquals(StepStatus.SKIPPED, s.steps.first { it.name == "node" }.status)
        assertEquals("rate limited", s.steps.first { it.name == "cert" }.message)
        assertEquals(StepStatus.PENDING, s.steps.first { it.name == "health" }.status)
    }

    @Test fun `host key trust on first use pins and refuses a change`() {
        val fp = HostKeys.fingerprint("key-one".toByteArray()); val other = HostKeys.fingerprint("key-two".toByteArray())
        assertTrue(fp.startsWith("SHA256:") && !fp.endsWith("="))
        assertTrue(HostKeys.verify(null, fp) { it == fp })
        assertFalse(HostKeys.verify(null, fp) { false })
        assertTrue(HostKeys.verify(fp, fp) { error("must not ask when pinned") })
        val e = assertThrows(HostKeyMismatch::class.java) { HostKeys.verify(fp, other) { error("must not ask on mismatch") } }
        assertTrue(e.message!!.contains(fp) && e.message!!.contains(other))
    }

    @Test fun `generated ssh key is Ed25519 in OpenSSH form and signs and verifies through jsch`() {
        val pair = SshKeys.generate()
        assertTrue(pair.publicLine.startsWith("ssh-ed25519 AAAA"))
        assertTrue(pair.privatePem.contains("BEGIN OPENSSH PRIVATE KEY"))
        assertFalse(pair.publicLine.contains("\n"))
        val kp = com.jcraft.jsch.KeyPair.load(com.jcraft.jsch.JSch(), pair.privatePem.toByteArray(), null)
        assertEquals(com.jcraft.jsch.KeyPair.ED25519, kp.keyType)
        com.jcraft.jsch.JSch().addIdentity("hellfire", pair.privatePem.toByteArray(), null, null)
        val data = "hello".toByteArray()
        val sig = kp.getSignature(data)
        val pub = kp.publicKeyBlob.let { it.copyOfRange(it.size - 32, it.size) }
        fun signedBy(message: ByteArray): Boolean {
            val v = com.jcraft.jsch.bc.SignatureEd25519()
            v.init(); v.setPubKey(pub); v.update(message)
            return v.verify(sig)
        }
        assertTrue(signedBy(data))
        assertFalse(signedBy("other".toByteArray()))
        kp.dispose()
    }

    @Test fun `an ECDSA key from an earlier version still loads and signs`() {
        val ec = com.jcraft.jsch.KeyPair.genKeyPair(com.jcraft.jsch.JSch(), com.jcraft.jsch.KeyPair.ECDSA, 256)
        val pem = java.io.ByteArrayOutputStream().also { ec.writePrivateKey(it) }.toByteArray()
        val loaded = com.jcraft.jsch.KeyPair.load(com.jcraft.jsch.JSch(), pem, null)
        assertEquals(com.jcraft.jsch.KeyPair.ECDSA, loaded.keyType)
        assertTrue(loaded.getSignature("x".toByteArray()).isNotEmpty())
        assertTrue(PUBKEY_ALGORITHMS.split(",").contains("ecdsa-sha2-nistp256"))
    }

    @Test fun `host key algorithms prefer Ed25519 and keep ECDSA and RSA-SHA2`() {
        val list = HOST_KEY_ALGORITHMS.split(",")
        assertEquals("ssh-ed25519", list.first())
        assertTrue(list.containsAll(listOf("ecdsa-sha2-nistp256", "ecdsa-sha2-nistp384", "ecdsa-sha2-nistp521", "rsa-sha2-512", "rsa-sha2-256")))
        assertFalse(list.contains("ssh-rsa"))
        assertEquals("ssh-ed25519", PUBKEY_ALGORITHMS.split(",").first())
    }

    @Test fun `scrypt matches the RFC and node vectors`() {
        val rfc = PasswordHash.scrypt("pleaseletmein".toByteArray(), "SodiumChloride".toByteArray(), 16384, 8, 64)
        assertEquals("7023bdcb3afd7348461c06cd81fd38ebfda8fbba904f8e3ea9b543f6545da1f2d5432955613f0fcf62d49705242a9af9e61e85dc0d651e40dfcf017b45575887", rfc.joinToString("") { "%02x".format(it) })
        val salt = "0123456789abcdef".toByteArray()
        assertEquals("scrypt:${java.util.Base64.getEncoder().encodeToString(salt)}:xxaWgqTSKTdh7WrfWLps/DMbPoovZsowrLVRbAkJkjA=", PasswordHash.hash("correct horse battery", salt))
        assertThrows(IllegalArgumentException::class.java) { PasswordHash.hash("short") }
    }

    @Test fun `env keys parse and a plan generates sized secrets`() {
        val keys = EnvFiles.parseKeys(KEYS.lines() + listOf("garbage", "../x A required no"))
        assertEquals(16, keys.size)
        val plan = EnvFiles.plan(keys, emptyMap(), EnvInputs(whatsapp = true, telegram = false, ownerHash = "scrypt:a:b"), ::random)
        assertEquals(setOf("web/.env", "server/.env", "server/.env.relay-whatsapp", "server/.env.worker-whatsapp"), plan.keys)
        val web = plan.getValue("web/.env")
        assertTrue(web.getValue("SYNC_TOKEN").length >= 32 && web.getValue("SESSION_SECRET").length >= 32)
        assertEquals(EnvFiles.DATABASE_URL, web["DATABASE_URL"]); assertEquals("scrypt:a:b", web["OWNER_PASSWORD_HASH"])
        assertEquals(32, java.util.Base64.getDecoder().decode(plan.getValue("server/.env").getValue("STORE_KEY_BASE64")).size)
        assertNull(plan.getValue("server/.env")["META_APP_SECRET"])
        assertEquals(plan.getValue("server/.env.relay-whatsapp")["STORE_KEY_BASE64"], plan.getValue("server/.env.worker-whatsapp")["STORE_KEY_BASE64"])
        assertNotEquals(plan.getValue("server/.env")["DEVICE_TOKEN"], plan.getValue("server/.env.relay-whatsapp")["DEVICE_TOKEN"])
        assertEquals(plan.getValue("server/.env.relay-whatsapp")["DEVICE_TOKEN"], EnvFiles.relayToken(plan, "web"))
    }

    @Test fun `telegram needs its switch and credentials and reruns keep existing values`() {
        val keys = EnvFiles.parseKeys(KEYS.lines())
        val tg = EnvFiles.plan(keys, emptyMap(), EnvInputs(whatsapp = false, telegram = true, telegramApiId = "12345", telegramApiHash = "hashvalue"), ::random)
        assertTrue("server/.env.worker-telegram" in tg && "server/.env.worker-whatsapp" !in tg)
        assertEquals("12345", tg.getValue("server/.env.worker-telegram")["TELEGRAM_API_ID"])
        assertEquals(tg.getValue("server/.env.relay-telegram")["STORE_KEY_BASE64"], tg.getValue("server/.env.worker-telegram")["STORE_KEY_BASE64"])
        assertFalse("server/.env.worker-telegram" in EnvFiles.plan(keys, emptyMap(), EnvInputs(telegram = true), ::random))
        val first = EnvFiles.plan(keys, emptyMap(), EnvInputs(ownerHash = "scrypt:a:b"), ::random)
        val again = EnvFiles.plan(keys, first, EnvInputs(), ::random)
        assertEquals(first, again)
        val fresh = EnvFiles.plan(keys, first, EnvInputs(regenerate = true, ownerHash = "scrypt:a:b"), ::random)
        assertNotEquals(first.getValue("web/.env")["SYNC_TOKEN"], fresh.getValue("web/.env")["SYNC_TOKEN"])
        assertEquals(fresh.getValue("server/.env.relay-whatsapp")["STORE_KEY_BASE64"], fresh.getValue("server/.env.worker-whatsapp")["STORE_KEY_BASE64"])
        assertEquals("keep", EnvFiles.plan(keys, mapOf("web/.env" to mapOf("SYNC_TOKEN" to "keep", "OTHER" to "x")), EnvInputs(), ::random).getValue("web/.env").let { it["SYNC_TOKEN"] })
    }

    @Test fun `rerun keeps secrets and password hash on the server`() {
        val ssh = FakeSsh(); val (f, _) = flow(ssh)
        assertTrue(f.run(request()))
        val first = ssh.written.toMap(); ssh.written.clear()
        val (f2, _) = flow(ssh)
        assertTrue(f2.run(request(password = null)))
        assertEquals(setOf("/home/owner/hellfire-ass/server/device-public.pem"), ssh.written.keys)
        assertEquals(first.getValue("/home/owner/hellfire-ass/web/.env"), ssh.files.getValue("/home/owner/hellfire-ass/web/.env"))
    }

    @Test fun `first set-up without a web password is refused and short passwords too`() {
        val (f, states) = flow(FakeSsh())
        assertFalse(f.run(request(password = null))); assertTrue(states.last().error!!.contains("web password"))
        assertFalse(flow(FakeSsh()).first.run(request(password = "short")))
    }

    @Test fun `redactor hides known secrets and secret assignments`() {
        val r = Redactor(); r.hide("hunter2hunter2")
        assertEquals("x *** y", r.apply("x hunter2hunter2 y"))
        assertEquals("SYNC_TOKEN=*** ok", r.apply("SYNC_TOKEN=abcdef ok"))
        assertEquals("plain line", r.apply("plain line"))
    }

    private fun store(): SecretStore {
        val cipher = PayloadCipher(KeyGenerator.getInstance("AES").apply { init(256) }.generateKey())
        return SecretStore(RuntimeEnvironment.getApplication()) { cipher }.also { it.remove(Accounts.GATEWAY) }
    }

    @Test fun `pairing updates relay accounts in place and keeps ids and labels`() {
        val s = store()
        try {
            val oldUrl = "https://old.example.com/whatsapp"
            val web = JSONObject().put("id", "kept-id").put("label", "My WhatsApp").put("url", oldUrl).put("token", "o".repeat(32)).put("transport", "web")
            val meta = JSONObject().put("id", "meta-id").put("url", "https://meta.example.org").put("token", "m".repeat(32)).put("transport", "meta")
            Accounts.save(s, Accounts.GATEWAY, web); Accounts.save(s, Accounts.GATEWAY, meta)
            val env = mapOf("server/.env" to mapOf("DEVICE_TOKEN" to "shared".repeat(8)), "server/.env.relay-whatsapp" to mapOf("DEVICE_TOKEN" to "w".repeat(40)),
                "server/.env.relay-telegram" to mapOf("DEVICE_TOKEN" to "t".repeat(40)))
            Pairing.gateways(s, PairInput("new.example.com", env, whatsapp = true, telegram = true))
            val after = Accounts.gateways(s)
            assertEquals(3, after.size)
            assertEquals("kept-id", after[0].getString("id")); assertEquals("My WhatsApp", after[0].getString("label"))
            assertEquals("https://new.example.com/whatsapp", after[0].getString("url")); assertEquals("w".repeat(40), after[0].getString("token"))
            assertEquals("m".repeat(32), after[1].getString("token")); assertEquals("https://meta.example.org", after[1].getString("url"))
            assertEquals("telegram", after[2].getString("transport")); assertEquals("t".repeat(40), after[2].getString("token"))
            Pairing.gateways(s, PairInput("new.example.com", env, whatsapp = true, telegram = true))
            assertEquals(3, Accounts.gateways(s).size)
            val cfg = Pairing.webConfig(JSONObject().put("url", "https://x").put("token", "old").put("generation", "g"), "https://new.example.com", "new")!!
            assertEquals("g", cfg.getString("generation")); assertEquals("new", cfg.getString("token"))
            assertNull(Pairing.webConfig(null, "u", "t"))
        } finally { s.remove(Accounts.GATEWAY) }
    }

    @Test fun `token rotation verifies then updates the phone`() {
        val old = "OLDTOKEN" + "x".repeat(30)
        val ssh = FakeSsh(files = mutableMapOf("/h/hf/server/.env.relay-whatsapp" to "DEVICE_TOKEN=$old\nSTORE_KEY_BASE64=keepme\n"))
        var applied: String? = null; var probed: Pair<String, String>? = null
        val result = Rotator(ssh, "sudo-pw", { url, token -> probed = url to token; true }, {}, ::random).rotate(Rotator.WHATSAPP, "/h/hf", "https://d/whatsapp/device/events") { applied = it }
        assertEquals(Rotator.Outcome.ROTATED, result)
        val written = EnvFiles.parseEnv(ssh.written.getValue("/h/hf/server/.env.relay-whatsapp"))
        assertEquals(applied, written["DEVICE_TOKEN"]); assertNotEquals(old, applied); assertEquals("keepme", written["STORE_KEY_BASE64"])
        assertEquals("https://d/whatsapp/device/events" to applied, probed)
        val restart = ssh.commands.indexOfFirst { "systemctl restart 'hellfire-relay'" in it }
        assertTrue(restart >= 0); assertEquals("sudo-pw\n", ssh.stdins[restart])
        assertTrue(ssh.commands.none { applied!! in it || "sudo-pw" in it })
    }

    @Test fun `token rotation rolls back when the server rejects the new token`() {
        val old = "DEVICE_TOKEN=OLDTOKEN" + "x".repeat(30) + "\n"
        val ssh = FakeSsh(files = mutableMapOf("/h/hf/web/.env" to old)); var applied = false; var tries = 0
        val result = Rotator(ssh, "pw", { _, _ -> tries++; false }, {}, ::random).rotate(Rotator.WEB, "/h/hf", "https://d/api/sync/state") { applied = true }
        assertEquals(Rotator.Outcome.ROLLED_BACK, result)
        assertFalse(applied); assertEquals(5, tries)
        assertEquals(old, ssh.files["/h/hf/web/.env"])
        assertEquals(2, ssh.commands.count { "systemctl restart 'hellfire-web-api'" in it })
        // A file that did not exist is removed again.
        val fresh = FakeSsh()
        assertEquals(Rotator.Outcome.ROLLED_BACK, Rotator(fresh, "pw", { _, _ -> false }, {}, ::random).rotate(Rotator.TELEGRAM, "/h/hf", "https://d/telegram/device/events") {})
        assertTrue(fresh.commands.any { it.startsWith("rm -f '/h/hf/server/.env.relay-telegram'") })
    }
}
