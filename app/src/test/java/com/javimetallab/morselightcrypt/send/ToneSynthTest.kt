package com.javimetallab.morselightcrypt.send

import kotlin.math.abs
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ToneSynthTest {

    private val rate = ToneSynth.SAMPLE_RATE

    private fun render(on: Boolean, total: Int, chunk: Int = total, synth: ToneSynth = ToneSynth()): ShortArray {
        val out = ShortArray(total)
        var done = 0
        while (done < total) {
            val n = minOf(chunk, total - done)
            synth.render(on, total, done, out, done, n)
            done += n
        }
        return out
    }

    @Test
    fun silenceIsZero() {
        assertTrue(render(on = false, total = 1000).all { it.toInt() == 0 })
    }

    @Test
    fun beepFadesInAndOutWithoutAClick() {
        val beep = render(on = true, total = rate / 10)
        assertEquals(0, beep.first().toInt())
        assertTrue("ends at ${beep.last()}", abs(beep.last().toInt()) < 200)
        val peak = beep.maxOf { abs(it.toInt()) }
        assertTrue("peak $peak", peak <= (ToneSynth.AMPLITUDE * Short.MAX_VALUE).toInt())
        assertTrue("peak $peak", peak > (0.7 * Short.MAX_VALUE).toInt())
    }

    @Test
    fun beepIsAtTheSidetonePitch() {
        val beep = render(on = true, total = rate) // one second
        var crossings = 0
        for (i in 1 until beep.size) if (beep[i - 1] < 0 && beep[i] >= 0) crossings++
        assertTrue("$crossings Hz", abs(crossings - ToneSynth.TONE_HZ) <= 2)
    }

    @Test
    fun chunksMakeTheSameSoundAsOneGo() {
        // The speaker writes 10 ms at a time and the video 2048 samples at a time.
        val whole = render(on = true, total = 5000)
        assertArrayEquals(whole, render(on = true, total = 5000, chunk = 441))
        assertArrayEquals(whole, render(on = true, total = 5000, chunk = 2048))
    }

    @Test
    fun samplesForFollowsTheUnit() {
        val synth = ToneSynth()
        assertEquals(rate * 150 / 1000, synth.samplesFor(1, 150))
        assertEquals(3 * rate * 60 / 1000, synth.samplesFor(3, 60))
    }
}
