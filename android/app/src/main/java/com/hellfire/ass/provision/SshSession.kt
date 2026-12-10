package com.hellfire.ass.provision

import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.KeyPair
import com.jcraft.jsch.Session
import com.jcraft.jsch.UserInfo
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.Base64

/** What the provisioning flow needs from a server connection; tests use a fake. */
interface Ssh : AutoCloseable {
    /** Runs [command] with [stdin] (secrets go here, never in the command) and returns its exit status. Output lines go to [onLine]. */
    fun exec(command: String, stdin: ByteArray? = null, onLine: (String) -> Unit = {}): Int
}

class HostKeyMismatch(val pinned: String, val seen: String) : IOException("The server's host key changed. Pinned $pinned but the server offered $seen. Not connecting.")
class HostKeyRejected(val seen: String) : IOException("The host key $seen was not accepted.")

/** Trust on first use: a pinned fingerprint must match; a first-seen one needs the owner's confirmation. */
object HostKeys {
    fun fingerprint(blob: ByteArray) = "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(blob))

    /** Returns true when [seen] is trusted. Throws [HostKeyMismatch] when it differs from [pinned]. */
    fun verify(pinned: String?, seen: String, confirm: (String) -> Boolean): Boolean {
        if (pinned != null) { if (pinned != seen) throw HostKeyMismatch(pinned, seen); return true }
        return confirm(seen)
    }
}

/**
 * jsch's default Ed25519 classes need the JDK 15+ EdDSA API, which Android 10-12 lack. jsch ships alternatives in `com.jcraft.jsch.bc`
 * that call Bouncy Castle's lightweight API directly (no JCA provider is registered); selecting them is a config change.
 */
internal fun useBouncyCastleEd25519() {
    JSch.setConfig("keypairgen.eddsa", "com.jcraft.jsch.bc.KeyPairGenEdDSA")
    JSch.setConfig("ssh-ed25519", "com.jcraft.jsch.bc.SignatureEd25519")
}

internal const val HOST_KEY_ALGORITHMS = "ssh-ed25519,ecdsa-sha2-nistp256,ecdsa-sha2-nistp384,ecdsa-sha2-nistp521,rsa-sha2-512,rsa-sha2-256"
/** New app keys are Ed25519; an ECDSA P-256 key made by an earlier version is still accepted for login. */
internal const val PUBKEY_ALGORITHMS = "ssh-ed25519,ecdsa-sha2-nistp256"

/** The app's own SSH key pair (Ed25519 for new keys). */
object SshKeys {
    class Pair(val privatePem: String, val publicLine: String)
    fun generate(): Pair {
        useBouncyCastleEd25519()
        val kp = KeyPair.genKeyPair(JSch(), KeyPair.ED25519)
        try {
            val priv = ByteArrayOutputStream().also { kp.writeOpenSSHv1PrivateKey(it, null as ByteArray?) }
            val pub = ByteArrayOutputStream().also { kp.writePublicKey(it, "hellfire-ass") }
            return Pair(String(priv.toByteArray(), Charsets.UTF_8), String(pub.toByteArray(), Charsets.UTF_8).trim())
        } finally { kp.dispose() }
    }
}

class SshSession(
    private val host: String, private val port: Int = 22, private val user: String,
    private val pinned: String?, private val confirm: (String) -> Boolean,
    private val connectTimeoutMs: Int = 15_000, private val execTimeoutMs: Long = 20 * 60_000L,
) : Ssh {
    private var session: Session? = null
    /** Set once the host key was accepted; the caller pins it. */
    var trustedFingerprint: String? = null; private set
    private var hostKeyFailure: IOException? = null

    private val repository = object : HostKeyRepository {
        override fun check(host: String, key: ByteArray): Int {
            val seen = HostKeys.fingerprint(key)
            return try {
                if (HostKeys.verify(pinned, seen, confirm)) { trustedFingerprint = seen; HostKeyRepository.OK }
                else { hostKeyFailure = HostKeyRejected(seen); HostKeyRepository.NOT_INCLUDED }
            } catch (e: HostKeyMismatch) { hostKeyFailure = e; HostKeyRepository.CHANGED }
        }
        override fun add(hostkey: HostKey, ui: UserInfo?) {}
        override fun remove(host: String, type: String) {}
        override fun remove(host: String, type: String, key: ByteArray) {}
        override fun getKnownHostsRepositoryID() = "hellfire"
        override fun getHostKey(): Array<HostKey> = emptyArray()
        override fun getHostKey(host: String, type: String): Array<HostKey> = emptyArray()
    }

    fun connectWithPassword(password: String) = open { jsch, s ->
        s.setPassword(password.toByteArray()); s.setConfig("PreferredAuthentications", "password,keyboard-interactive")
    }

    fun connectWithKey(privatePem: String) = open { jsch, s ->
        jsch.addIdentity("hellfire", privatePem.toByteArray(), null, null); s.setConfig("PreferredAuthentications", "publickey")
    }

    private fun open(auth: (JSch, Session) -> Unit) {
        useBouncyCastleEd25519()
        val jsch = JSch()
        val s = jsch.getSession(user, host, port)
        jsch.setHostKeyRepository(repository)
        s.setConfig("StrictHostKeyChecking", "yes")
        // Algorithms every Android 10+ device can verify.
        s.setConfig("server_host_key", HOST_KEY_ALGORITHMS)
        s.setConfig("PubkeyAcceptedAlgorithms", PUBKEY_ALGORITHMS)
        auth(jsch, s)
        try { s.connect(connectTimeoutMs) } catch (e: JSchException) {
            s.disconnect(); hostKeyFailure?.let { throw it }; throw e
        }
        session = s
    }

    override fun exec(command: String, stdin: ByteArray?, onLine: (String) -> Unit): Int {
        val channel = checkNotNull(session) { "Not connected" }.openChannel("exec") as ChannelExec
        channel.setCommand(command)
        channel.setInputStream(ByteArrayInputStream(stdin ?: ByteArray(0)))
        val out = channel.inputStream; val err = channel.extInputStream
        channel.connect(connectTimeoutMs)
        val deadline = System.currentTimeMillis() + execTimeoutMs
        val lines = LineSplitter(onLine)
        try {
            while (true) {
                val moved = drain(out, lines) or drain(err, lines)
                if (channel.isClosed && !moved) break
                if (System.currentTimeMillis() > deadline) throw IOException("The command took too long and was stopped.")
                if (!moved) Thread.sleep(50)
            }
            lines.flush()
            return channel.exitStatus
        } finally { channel.disconnect() }
    }

    private fun drain(input: InputStream, lines: LineSplitter): Boolean {
        val n = input.available()
        if (n <= 0) return false
        lines.add(ByteArray(n).also { input.read(it) })
        return true
    }

    /** Closing from another thread ends a running [exec] (Cancel). */
    override fun close() { session?.disconnect(); session = null }

    private class LineSplitter(private val onLine: (String) -> Unit) {
        private val pending = StringBuilder()
        fun add(bytes: ByteArray) {
            pending.append(String(bytes, Charsets.UTF_8))
            while (true) {
                val i = pending.indexOf("\n"); if (i < 0) break
                onLine(pending.substring(0, i).trimEnd('\r')); pending.delete(0, i + 1)
            }
        }
        fun flush() { if (pending.isNotEmpty()) onLine(pending.toString()); pending.clear() }
    }
}
