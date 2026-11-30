package com.javimetallab.morselightcrypt.video

import com.javimetallab.morselightcrypt.morse.MorseTiming
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PcmStreamTest {

    private val rate = 44_100
    private val stretches = VideoTimeline.stretches(MorseTiming.schedule("SOS"), 100, 2)

    private fun readAll(chunk: Int): ShortArray {
        val stream = PcmStream(stretches)
        val out = ShortArray(stream.totalSamples.toInt())
        val buffer = ShortArray(chunk)
        var at = 0
        while (true) {
            val n = stream.read(buffer)
            if (n == 0) break
            buffer.copyInto(out, at, 0, n)
            at += n
        }
        assertEquals(out.size, at)
        assertEquals(stream.totalSamples, stream.position)
        return out
    }

    @Test
    fun lastsAsLongAsThePicture() {
        assertEquals(VideoTimeline.durationMs(stretches) * rate / 1000, PcmStream(stretches).totalSamples)
    }

    @Test
    fun sameSoundWhateverTheChunkSize() {
        val whole = readAll(1 shl 20)
        assertArrayEquals(whole, readAll(2048))
        assertArrayEquals(whole, readAll(333))
    }

    @Test
    fun beepsOnlyWhileLit() {
        val pcm = readAll(2048)
        for (s in stretches) {
            val from = (s.startMs * rate / 1000).toInt()
            val to = (s.endMs * rate / 1000).toInt()
            val loud = (from until to).count { kotlin.math.abs(pcm[it].toInt()) > 1000 }
            if (s.on) assertTrue("lit $s has $loud loud samples", loud > (to - from) / 2)
            else assertEquals("dark $s", 0, loud)
        }
    }
}
