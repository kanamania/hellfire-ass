package com.hellfire.ass.provision

import com.hellfire.ass.HellFireApp
import com.hellfire.ass.communications.Accounts
import com.hellfire.ass.guard.GuardConfig
import com.hellfire.ass.guard.GuardRelay
import com.hellfire.ass.security.SecretStore
import com.hellfire.ass.sync.ServerDomain
import com.hellfire.ass.sync.WebSync
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

/** Points the phone at the server it just set up: domain, web sync, relay accounts and the guard relay. No manual token copying. */
object Pairing {
    /** The account for [transport], updated in place (id, label and everything else kept), or a new one. */
    fun gateway(existing: List<JSONObject>, transport: String, url: String, token: String, label: String): JSONObject {
        val same = existing.filter { Accounts.transport(it) == transport }
        val match = same.firstOrNull { it.optString("url") == url } ?: same.firstOrNull()
        return if (match != null) JSONObject(match.toString()).put("url", url).put("token", token)
        else JSONObject().put("id", Accounts.gatewayId(transport, url)).put("label", label).put("url", url).put("token", token).put("transport", transport)
    }

    fun gateways(secrets: SecretStore, input: PairInput) {
        listOf(Triple("web", input.whatsapp, "WhatsApp"), Triple("telegram", input.telegram, "Telegram")).forEach { (transport, on, label) ->
            val token = EnvFiles.relayToken(input.env, transport)
            val url = ServerDomain.relay(input.domain, transport)
            if (on && token != null && url != null)
                Accounts.save(secrets, Accounts.GATEWAY, gateway(Accounts.gateways(secrets), transport, url, token, label))
        }
    }

    /** Token (and URL) of the saved web sync config replaced in place; null when none exists yet. */
    fun webConfig(existing: JSONObject?, url: String, token: String): JSONObject? = existing?.let { JSONObject(it.toString()).put("url", url).put("token", token) }

    suspend fun apply(app: HellFireApp, input: PairInput) {
        val domain = ServerDomain.apply(app, input.domain)
        gateways(app.secrets, input)
        input.env[EnvFiles.WEB]?.get("SYNC_TOKEN")?.let { token ->
            val url = ServerDomain.web(domain)
            val updated = WebSync.mutex.withLock { webConfig(app.secrets.read(WebSync.CONFIG), url, token)?.also { app.secrets.save(WebSync.CONFIG, it) } }
            if (updated == null) WebSync.enable(app, url, token)
        }
        val guardKey = input.env[EnvFiles.SERVER]?.get("GUARD_PAYLOAD_KEY_BASE64")
        val guardToken = EnvFiles.relayToken(input.env, "web") ?: EnvFiles.relayToken(input.env, "telegram")
        val guard = app.database.guard()
        if (guardKey != null && guardToken != null && guard.state()?.armed != true && guard.state()?.pendingDisarm != true) {
            GuardRelay.validate(ServerDomain.guard(domain), guardToken, guardKey).fill(0)
            app.secrets.save(GuardRelay.SECRETS, JSONObject().put("token", guardToken).put("key", guardKey))
            val now = System.currentTimeMillis()
            guard.config(GuardConfig(relayUrl = ServerDomain.guard(domain), createdAt = guard.config()?.createdAt ?: now, updatedAt = now))
        }
    }

    /** After a successful rotation: the phone account holding [old] gets [new]; the guard relay token follows when it matched. */
    suspend fun rotated(app: HellFireApp, transport: String?, old: String?, new: String) {
        if (transport == null) {
            WebSync.mutex.withLock { app.secrets.read(WebSync.CONFIG)?.let { app.secrets.save(WebSync.CONFIG, it.put("token", new)) } }
            return
        }
        Accounts.gateways(app.secrets).filter { Accounts.transport(it) == transport }.forEach { Accounts.save(app.secrets, Accounts.GATEWAY, it.put("token", new)) }
        app.secrets.read(GuardRelay.SECRETS)?.takeIf { transport == "web" && old != null && it.optString("token") == old }
            ?.let { app.secrets.save(GuardRelay.SECRETS, it.put("token", new)) }
    }
}
