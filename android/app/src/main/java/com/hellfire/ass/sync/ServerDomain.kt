package com.hellfire.ass.sync

import android.content.Context
import com.hellfire.ass.HellFireApp
import com.hellfire.ass.communications.Accounts
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

/** The one server domain the owner types; web sync, the guard relay and the WhatsApp/Telegram relays are derived from it. */
object ServerDomain {
    private const val KEY = "server_domain"
    private val label = Regex("[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?")

    fun get(context: Context): String = context.getSharedPreferences("ui", 0).getString(KEY, "").orEmpty()

    /** A bare lowercase hostname (no scheme, path or port) with at least one dot, or null. */
    fun parse(raw: String): String? {
        val host = raw.trim().lowercase().trimEnd('.')
        val labels = host.split('.')
        return host.takeIf { it.length <= 253 && labels.size >= 2 && labels.all(label::matches) && labels.last().any(Char::isLetter) }
    }

    fun web(domain: String) = "https://$domain"
    fun guard(domain: String) = "https://$domain"
    /** Relay URL for a capture transport; the Business API gateway is not on the shared domain. */
    fun relay(domain: String, transport: String): String? = when (transport) {
        "web" -> "https://$domain/whatsapp"
        "telegram" -> "https://$domain/telegram"
        else -> null
    }

    /** Same accounts with the capture relays pointed at [domain]; ids, tokens and everything else are untouched. */
    fun retarget(accounts: List<JSONObject>, domain: String): List<JSONObject> = accounts.mapNotNull { account ->
        relay(domain, Accounts.transport(account))?.takeIf { it != account.optString("url") }?.let { JSONObject(account.toString()).put("url", it) }
    }

    /** Saves the domain and moves existing web sync, guard relay and relay accounts onto it in place. */
    suspend fun apply(app: HellFireApp, raw: String): String {
        val domain = requireNotNull(parse(raw)) { "Enter only the host name, for example hellfire.example.com" }
        app.getSharedPreferences("ui", 0).edit().putString(KEY, domain).apply()
        WebSync.mutex.withLock {
            app.secrets.read(WebSync.CONFIG)?.let { app.secrets.save(WebSync.CONFIG, it.put("url", web(domain))) }
        }
        retarget(Accounts.gateways(app.secrets), domain).forEach { Accounts.save(app.secrets, Accounts.GATEWAY, it) }
        val guard = app.database.guard()
        guard.config()?.takeIf { guard.state()?.pendingDisarm != true && it.relayUrl != guard(domain) }
            ?.let { guard.config(it.copy(relayUrl = guard(domain), updatedAt = System.currentTimeMillis())) }
        return domain
    }
}
