package com.javimetallab.morselightcrypt.video

import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LumaTest {

    @Test
    fun videoRangeBlackWhiteAndGrey() {
        assertEquals(16, Luma.of(0xFF000000.toInt()))
        assertEquals(235, Luma.of(0xFFFFFFFF.toInt()))
        assertEquals(126, Luma.of(0xFF808080.toInt()))
    }

    @Test
    fun copiesRowsIntoAPaddedPlane() {
        val src = ByteArray(4 * 3) { it.toByte() }
        val dst = ByteBuffer.allocate(8 * 3)
        Luma.copyPlane(src, width = 4, height = 3, dst = dst, rowStride = 8, pixelStride = 1)
        for (y in 0 until 3) for (x in 0 until 4) {
            assertEquals((y * 4 + x).toByte(), dst.get(y * 8 + x))
        }
        assertEquals(0.toByte(), dst.get(5)) // padding left alone
    }

    @Test
    fun copiesIntoAnInterleavedPlane() {
        val src = ByteArray(2 * 2) { (10 + it).toByte() }
        val dst = ByteBuffer.allocate(16)
        Luma.copyPlane(src, width = 2, height = 2, dst = dst, rowStride = 8, pixelStride = 2)
        assertEquals(10.toByte(), dst.get(0))
        assertEquals(11.toByte(), dst.get(2))
        assertEquals(12.toByte(), dst.get(8))
        assertEquals(13.toByte(), dst.get(10))
    }

    @Test
    fun chromaIsNeutralToTheEnd() {
        val dst = ByteBuffer.allocate(10_000)
        dst.position(1_000)
        Luma.fillChroma(dst)
        assertEquals(0.toByte(), dst.get(999))
        assertTrue((1_000 until 10_000).all { dst.get(it) == Luma.NEUTRAL_CHROMA })
    }
}
