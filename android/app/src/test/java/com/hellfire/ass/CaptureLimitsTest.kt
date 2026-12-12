package com.hellfire.ass

import com.hellfire.ass.events.NotificationSnapshot
import com.hellfire.ass.notifications.NotificationSpool
import com.hellfire.ass.security.PayloadCipher
import com.hellfire.ass.sync.WebProjectionPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CaptureLimitsTest {
    @Test fun `spool cap refuses the 201st item`() {
        val dir = tempDir()
        try {
            val spool = NotificationSpool(dir, { cipher })
            repeat(NotificationSpool.CAP) { index -> assertTrue(spool.offer(sample(index)) != null) }
            assertNull(spool.offer(sample(NotificationSpool.CAP)))
            assertEquals(NotificationSpool.CAP, dir.listFiles { file -> file.isFile && file.name.endsWith(".json") }!!.size)
        } finally { dir.deleteRecursively() }
    }

    @Test fun `a written spool file round-trips a snapshot`() {
        val dir = tempDir()
        try {
            val snapshot = sample(7).copy(
                kind = "REMOVED",
                fields = mapOf("title" to listOf("Synthetic"), "text_lines" to listOf("one", "two")),
                ongoing = true,
                removedReason = 8,
                rank = 2,
                importance = 3,
                groupConversation = true,
                remoteInputCount = 1,
                provenance = mapOf("origin" to "test"),
            )
            assertTrue(NotificationSpool(dir, { cipher }).offer(snapshot) != null)
            assertEquals(snapshot, NotificationSpool(dir, { cipher }).pending().single().snapshot)
        } finally { dir.deleteRecursively() }
    }

    @Test fun `a spool file does not hold the notification text in plaintext`() {
        val dir = tempDir()
        try {
            val file = NotificationSpool(dir, { cipher }).offer(sample(1).copy(fields = mapOf("text" to listOf("Synthetic code 482913"))))!!
            val raw = String(file.readBytes(), Charsets.ISO_8859_1)
            assertFalse(raw.contains("482913"))
            assertFalse(raw.contains("example.app"))
        } finally { dir.deleteRecursively() }
    }

    @Test fun `transcript mirror label warns that plaintext reaches the server`() {
        val label = WebProjectionPolicy.labels.getValue("transcript").lowercase()
        assertTrue(label.contains("plaintext"))
    }

    private val cipher = PayloadCipher(KeyGenerator.getInstance("AES").apply { init(256) }.generateKey())

    private fun tempDir() = File(System.getProperty("java.io.tmpdir"), "hellfire-capture-limits-" + System.nanoTime()).apply { mkdirs() }

    private fun sample(index: Int) = NotificationSnapshot(
        key = "key-$index", packageName = "example.app", postedAt = index.toLong(), receivedAt = index.toLong() + 1,
    )
}
