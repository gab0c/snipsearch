package com.snipsearch.extraction

import android.graphics.Bitmap
import android.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CodeLuminanceTest {
    @Test
    fun snapshotsARegionAsZxingLuminanceAndOwnsItsPixels() {
        val source = Bitmap.createBitmap(40, 30, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.WHITE)
            setPixel(10, 5, Color.BLACK)
            setPixel(11, 5, Color.rgb(200, 100, 40))
        }
        val snapshot = requireNotNull(CodeLuminance.snapshot(source, PixelRegion(10, 5, 30, 25)))
        source.recycle()

        val plane = requireNotNull(snapshot.take())
        assertEquals(20, plane.width)
        assertEquals(20, plane.height)
        assertEquals(0, plane.bytes[0].toInt() and 0xff)
        assertEquals((200 + 2 * 100 + 40) / 4, plane.bytes[1].toInt() and 0xff, 1)
        assertEquals(255, plane.bytes[20].toInt() and 0xff)
        assertNull("pixels are handed to one worker only", snapshot.take())

        plane.close()
        assertTrue(plane.bytes.all { it == 0.toByte() })
    }

    @Test
    fun refusesRecycledBitmapsAndRegionsOutsideTheBitmap() {
        val source = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888)
        assertNull(CodeLuminance.snapshot(source, PixelRegion(5, 5, 11, 10)))
        assertNull(CodeLuminance.snapshot(source, PixelRegion(5, 5, 5, 10)))
        val unused = requireNotNull(CodeLuminance.snapshot(source, PixelRegion(0, 0, 10, 10)))
        unused.scrub()
        assertNull("a scrubbed snapshot cannot be read", unused.take())
        source.recycle()
        assertNull(CodeLuminance.snapshot(source, PixelRegion(0, 0, 10, 10)))
    }

    private fun assertEquals(expected: Int, actual: Int, tolerance: Int) {
        assertTrue("$actual is not within $tolerance of $expected", kotlin.math.abs(expected - actual) <= tolerance)
    }
}
