package com.hellfire.ass

import com.hellfire.ass.media.FolderImport
import com.hellfire.ass.media.FolderImport.Listed
import androidx.room.Room
import com.hellfire.ass.data.EventDatabase
import com.hellfire.ass.library.*
import com.hellfire.ass.media.MediaItem
import com.hellfire.ass.player.PlaybackLogic
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import android.graphics.Bitmap
import androidx.exifinterface.media.ExifInterface
import com.hellfire.ass.sharing.ImageOrientation

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class MediaUiFixesTest {
    @Test fun folderImportSkipsEmptyAndStillChangingFiles() {
        val empty = Listed("a", 0, 10)
        val growing = Listed("b", 500, 20)
        val stable = Listed("c", 900, 30)
        val done = Listed("d", 100, 5)
        val seen = mapOf("d" to done.signature)
        // first scan: nothing is stable yet
        assertTrue(FolderImport.importable(listOf(empty, growing, stable, done), seen, emptyMap()).isEmpty())
        // second scan: b changed since the first, c did not; empty and done never import
        val pending = mapOf("a" to empty.signature, "b" to "400:15", "c" to stable.signature, "d" to done.signature)
        val ready = FolderImport.importable(listOf(empty, growing, stable, done), seen, pending)
        assertEquals(listOf("c"), ready.map { it.id })
    }

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test fun allEightExifOrientationsMapPixelsCorrectly() {
        val w = 2; val h = 3
        // destination (x, y) of the source pixel (x, y), in a bitmap of the given size
        val cases = mapOf<Int, Triple<Int, Int, (Int, Int) -> Pair<Int, Int>>>(
            ExifInterface.ORIENTATION_NORMAL to Triple(w, h) { x, y -> x to y },
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL to Triple(w, h) { x, y -> w - 1 - x to y },
            ExifInterface.ORIENTATION_ROTATE_180 to Triple(w, h) { x, y -> w - 1 - x to h - 1 - y },
            ExifInterface.ORIENTATION_FLIP_VERTICAL to Triple(w, h) { x, y -> x to h - 1 - y },
            ExifInterface.ORIENTATION_TRANSPOSE to Triple(h, w) { x, y -> y to x },
            ExifInterface.ORIENTATION_ROTATE_90 to Triple(h, w) { x, y -> h - 1 - y to x },
            ExifInterface.ORIENTATION_TRANSVERSE to Triple(h, w) { x, y -> h - 1 - y to w - 1 - x },
            ExifInterface.ORIENTATION_ROTATE_270 to Triple(h, w) { x, y -> y to w - 1 - x },
        )
        for ((orientation, expected) in cases) {
            val source = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            for (y in 0 until h) for (x in 0 until w) source.setPixel(x, y, 0xFF000000.toInt() or (x + 1 shl 8) or (y + 1))
            val out = ImageOrientation.bake(source, orientation)
            assertEquals("width for $orientation", expected.first, out.width)
            assertEquals("height for $orientation", expected.second, out.height)
            for (y in 0 until h) for (x in 0 until w) {
                val (dx, dy) = expected.third(x, y)
                assertEquals("pixel $x,$y for orientation $orientation", source.getPixel(x, y), out.getPixel(dx, dy))
            }
        }
    }

    private fun media(id: String, mime: String, kind: ContentKind, availability: String = Availability.AVAILABLE.name, state: String = "RETAINED") =
        MediaItem(id, null, "$id.bin", mime, kind.name, null, 10, 1, null, state = state, storage = StorageMode.EXTERNAL.name,
            contentKind = kind.name, externalUri = "content://$id", availability = availability)

    @Test fun playlistQueueKeepsOnlyPlayableAvailableMembers() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), EventDatabase::class.java).build()
        try {
            val dao = db.library()
            dao.insertItem(media("a", "audio/mpeg", ContentKind.AUDIO))
            dao.insertItem(media("gone", "audio/mpeg", ContentKind.AUDIO, availability = Availability.MISSING.name))
            dao.insertItem(media("del", "audio/mpeg", ContentKind.AUDIO, state = "DELETING"))
            dao.insertItem(media("pic", "image/jpeg", ContentKind.IMAGE))
            dao.insertItem(media("v", "video/mp4", ContentKind.VIDEO))
            val list = LibraryOrganize.createCollection(dao, "Mix", CollectionKind.PLAYLIST, 1)!!
            for ((i, id) in listOf("a", "gone", "del", "pic", "v").withIndex()) dao.addToCollection(list.id, id, 10L + i)
            assertEquals(listOf("a", "v"), dao.playableQueue("v").map { it.id })
            assertTrue(dao.playableQueue("a").isNotEmpty())
            assertTrue(dao.playableQueue("unlisted").isEmpty())
        } finally { db.close() }
    }

    @Test fun callRecordingTitlesAreGenericOnTheLockScreen() {
        val call = media("c", "audio/mp4", ContentKind.AUDIO).copy(name = "Mama +255700000000.m4a", kind = "CALL_RECORDING")
        val song = media("s", "audio/mpeg", ContentKind.AUDIO).copy(name = "song.mp3", kind = "IMPORT")
        assertEquals("Private recording", PlaybackLogic.sessionTitle(call, "Private recording"))
        assertEquals("song.mp3", PlaybackLogic.sessionTitle(song, "Private recording"))
    }

    @Test fun onlyContentUrisAreAcceptedFromOutside() {
        assertTrue(com.hellfire.ass.media.MediaVault.isExternalUri(android.net.Uri.parse("content://media/external/audio/1")))
        assertFalse(com.hellfire.ass.media.MediaVault.isExternalUri(android.net.Uri.parse("file:///data/data/com.hellfire.ass/files/x")))
        assertFalse(com.hellfire.ass.media.MediaVault.isExternalUri(android.net.Uri.parse("http://example.com/a")))
    }
}
