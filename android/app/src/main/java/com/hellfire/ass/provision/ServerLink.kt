package com.hellfire.ass.provision

import android.content.Context
import com.hellfire.ass.HellFireApp
import com.jcraft.jsch.JSchException
import org.json.JSONObject
import java.net.URI
import javax.net.ssl.HttpsURLConnection

/**
 * The saved server connection. Non-secret settings (host, port, user, repository, folder, pinned host-key fingerprint) are in
 * the "provision" preferences and in the encrypted backup; the private SSH key is only in the encrypted secret store.
 */
object ServerLink {
    private const val KEY = "ssh-key"
    const val PREFS = "provision"

    class Connected(val session: SshSession, /** Public key line to install, set when the first connection used the password. */ val installKey: String?)

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun get(context: Context, key: String, fallback: String = "") = prefs(context).getString(key, fallback).orEmpty()
    fun port(context: Context) = prefs(context).getInt("port", 22)
    fun fingerprint(context: Context, host: String, port: Int): String? =
        get(context, "host_fingerprint").takeIf { it.isNotEmpty() && get(context, "host") == host && port(context) == port }
    fun saveForm(context: Context, repoUrl: String, repoDir: String) = prefs(context).edit().putString("repo_url", repoUrl).putString("repo_dir", repoDir).apply()
    private fun pin(context: Context, host: String, port: Int, user: String, fingerprint: String) =
        prefs(context).edit().putString("host", host).putInt("port", port).putString("user", user).putString("host_fingerprint", fingerprint).apply()
    /** Forget the pinned host key (owner re-installed the server). The next connection asks again. */
    fun forgetHostKey(context: Context) = prefs(context).edit().remove("host_fingerprint").apply()
    fun hasKey(app: HellFireApp) = app.secrets.read(KEY) != null

    /** Key login when the app's key is installed; otherwise the password (first connection only) and the key to install. */
    fun connect(app: HellFireApp, host: String, port: Int, user: String, password: String?, confirm: (String) -> Boolean): Connected {
        val stored = app.secrets.read(KEY)
        if (stored != null) {
            val session = SshSession(host, port, user, fingerprint(app, host, port), confirm)
            try { session.connectWithKey(stored.getString("private")); session.trustedFingerprint?.let { pin(app, host, port, user, it) }; return Connected(session, null) }
            catch (e: JSchException) {
                session.close()
                session.trustedFingerprint?.let { pin(app, host, port, user, it) }
                if (password == null) throw IllegalStateException("The server did not accept the app's key. Enter the server password to install it again.", e)
            }
        }
        requireNotNull(password) { "Enter the server password for the first connection." }
        val pair = stored?.let { SshKeys.Pair(it.getString("private"), it.getString("public")) }
            ?: SshKeys.generate().also { app.secrets.save(KEY, JSONObject().put("private", it.privatePem).put("public", it.publicLine)) }
        val session = SshSession(host, port, user, fingerprint(app, host, port), confirm)
        try { session.connectWithPassword(password) } catch (e: JSchException) { session.close(); throw IllegalStateException("The server refused the login. Check the user name and password.", e) }
        session.trustedFingerprint?.let { pin(app, host, port, user, it) }
        return Connected(session, pair.publicLine)
    }

    /** True when the server accepts [token] at [probeUrl]; used by token rotation. */
    fun accepts(probeUrl: String, token: String): Boolean {
        val uri = URI(probeUrl)
        require(uri.scheme == "https")
        val connection = uri.toURL().openConnection() as HttpsURLConnection
        return try {
            connection.instanceFollowRedirects = false; connection.connectTimeout = 10_000; connection.readTimeout = 15_000
            connection.setRequestProperty("Authorization", "Bearer $token")
            connection.responseCode in 200..299
        } catch (e: java.io.IOException) { false } finally { connection.disconnect() }
    }
}
