package com.hellfire.ass

import com.hellfire.ass.media.FolderImport
import com.hellfire.ass.media.FolderImport.Listed
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import android.graphics.Bitmap
import androidx.exifinterface.media.ExifInterface
import com.hellfire.ass.sharing.ImageOrientation

@RunWith(RobolectricTestRunner::class)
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
}
