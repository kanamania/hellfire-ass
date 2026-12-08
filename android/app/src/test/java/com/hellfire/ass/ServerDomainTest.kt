package com.hellfire.ass

import android.app.Application
import com.hellfire.ass.communications.Accounts
import com.hellfire.ass.security.PayloadCipher
import com.hellfire.ass.security.SecretStore
import com.hellfire.ass.sync.ServerDomain
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ServerDomainTest {
    @Test fun `only a bare hostname is accepted and normalized`() {
        assertEquals("hellfire.example.com", ServerDomain.parse("  HellFire.Example.com. "))
        listOf("", "localhost", "https://a.example.com", "a.example.com/x", "a.example.com:8443", "a b.example.com", "-a.example.com", "1.2.3.4", "a..com")
            .forEach { assertNull(it, ServerDomain.parse(it)) }
    }

    @Test fun `urls are derived from the domain`() {
        assertEquals("https://d.example.com", ServerDomain.web("d.example.com"))
        assertEquals("https://d.example.com", ServerDomain.guard("d.example.com"))
        assertEquals("https://d.example.com/whatsapp", ServerDomain.relay("d.example.com", "web"))
        assertEquals("https://d.example.com/telegram", ServerDomain.relay("d.example.com", "telegram"))
        assertNull(ServerDomain.relay("d.example.com", "meta"))
    }

    @Test fun `moving the domain updates relay accounts in place and keeps ids and tokens`() {
        val cipher = PayloadCipher(KeyGenerator.getInstance("AES").apply { init(256) }.generateKey())
        val store = SecretStore(RuntimeEnvironment.getApplication()) { cipher }
        store.remove(Accounts.GATEWAY)
        try {
            val oldUrl = "https://old.example.com/whatsapp"
            val web = JSONObject().put("id", Accounts.gatewayId("web", oldUrl)).put("url", oldUrl).put("token", "t".repeat(32)).put("transport", "web")
            val meta = JSONObject().put("id", "meta-id").put("url", "https://meta.example.org").put("token", "m".repeat(32)).put("transport", "meta")
            Accounts.save(store, Accounts.GATEWAY, web); Accounts.save(store, Accounts.GATEWAY, meta)
            ServerDomain.retarget(Accounts.gateways(store), "new.example.com").forEach { Accounts.save(store, Accounts.GATEWAY, it) }
            val after = Accounts.gateways(store)
            assertEquals(2, after.size)
            assertEquals("https://new.example.com/whatsapp", after[0].getString("url"))
            assertEquals(web.getString("id"), after[0].getString("id"))
            assertEquals("t".repeat(32), after[0].getString("token"))
            assertEquals("https://meta.example.org", after[1].getString("url"))
            assertTrue(ServerDomain.retarget(after, "new.example.com").isEmpty())
        } finally { store.remove(Accounts.GATEWAY) }
    }
}
