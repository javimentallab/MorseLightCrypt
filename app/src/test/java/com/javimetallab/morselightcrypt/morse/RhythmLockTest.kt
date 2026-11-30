package com.javimetallab.morselightcrypt.morse

import kotlin.math.exp
import kotlin.math.ln
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RhythmLockTest {

    /** A message as clean stretches, after [lead] ms of darkness and followed by [tail] units of it. */
    private fun segments(text: String, unitMs: Double, lead: Double = 2000.0, tail: Double = 8.0): List<Segment> {
        val out = mutableListOf(Segment(false, lead))
        for (pulse in MorseTiming.schedule(text)) out += Segment(pulse.on, pulse.units * unitMs)
        out += Segment(false, unitMs * tail)
        return out
    }

    /** Alternating stretches from their lengths, the first one lit if [firstOn]. */
    private fun stretches(firstOn: Boolean, vararg ms: Double): List<Segment> =
        ms.mapIndexed { i, length -> Segment((i % 2 == 0) == firstOn, length) }

    /** What the receiver writes: only the runs in Morse rhythm, decoded. */
    private fun read(clean: List<Segment>, hintUnitMs: Double = 150.0, resolutionMs: Double = 33.0): String {
        val result = RhythmLock.find(clean, hintUnitMs, null, resolutionMs)
        return result.spans.joinToString(" ") { SignalDecoder.decode(it.segments, it.unitMs).text.trim() }.trim()
    }

    @Test
    fun aCleanMessageLocksFromItsFirstLetter() {
        // "H" is four dots: no dash yet, so the window locks later and reaches back for it.
        assertEquals("HELLO WORLD", read(segments("HELLO WORLD", 150.0)))
    }

    @Test
    fun theShortestWordsStillLock() {
        assertEquals("OK", read(segments("OK", 120.0)))
        assertEquals("TEST", read(segments("TEST", 120.0)))
    }

    @Test
    fun fivePulsesAreNotEnough() {
        // "SI" is five pulses, all alike: nothing in it proves it is Morse.
        assertEquals("", read(segments("SI", 150.0)))
    }

    @Test
    fun evenBlinkingNeverLocks() {
        // A strobe or LED flicker: all pulses and all pauses alike, at any speed.
        for (ms in listOf(60.0, 100.0, 150.0, 300.0)) {
            val strobe = listOf(Segment(false, 1000.0)) + List(80) { Segment(it % 2 == 0, ms) }
            assertEquals("strobe $ms ms", "", read(strobe))
        }
    }

    /**
     * Random lights and pauses of 40 to 1500 ms, spread evenly on a log
     * scale, as a camera (a frame every 33 ms) and a microphone (a reading
     * every 10 ms) would measure them: 200 runs of 150 stretches each.
     */
    @Test
    fun randomBlinkingNeverLocks() {
        for (resolution in listOf(1000.0 / 30, 10.0)) {
            var letters = 0
            repeat(200) { seed ->
                val random = Random(seed)
                val noise = List(150) {
                    val ms = exp(random.nextDouble(ln(40.0), ln(1500.0)))
                    Segment(it % 2 == 0, maxOf(1.0, Math.round(ms / resolution).toDouble()) * resolution)
                }
                letters += read(listOf(Segment(false, 1000.0)) + noise, resolutionMs = resolution).count { !it.isWhitespace() }
            }
            assertEquals("every $resolution ms", 0, letters)
        }
    }

    @Test
    fun noiseAfterTheMessageIsDropped() {
        val random = Random(4)
        val noise = List(60) { Segment(it % 2 == 0, exp(random.nextDouble(ln(40.0), ln(1500.0)))) }
        // The message ends with a letter gap, and noise follows right away.
        val clean = segments("CQ DE EA4", 120.0, tail = 3.0) + noise
        assertEquals("CQ DE EA4", read(clean))
    }

    @Test
    fun aTinyFlashInsideTheMessageIsAbsorbed() {
        val unit = 150.0
        val clean = segments("HOLA MUNDO", unit).toMutableList()
        // A 30 ms reflection in the middle of the word gap, and a 30 ms dropout inside a dash.
        val word = clean.indexOfFirst { !it.on && it.ms == 7 * unit }
        clean[word] = Segment(false, 3 * unit)
        clean.add(word + 1, Segment(true, 30.0))
        clean.add(word + 2, Segment(false, 4 * unit - 30))
        val dash = clean.indexOfLast { it.on && it.ms == 3 * unit }
        clean[dash] = Segment(true, 200.0)
        clean.add(dash + 1, Segment(false, 30.0))
        clean.add(dash + 2, Segment(true, 3 * unit - 230))
        assertEquals("HOLA MUNDO", read(clean, resolutionMs = 10.0))
    }

    @Test
    fun eachRepeatLocksOnItsOwn() {
        val unit = 100.0
        val once = segments("HOLA", unit).drop(1).dropLast(1)
        val gap = Segment(false, 14 * unit)
        val clean = listOf(Segment(false, 2000.0)) + once + gap + once + gap + once + Segment(false, 20 * unit)
        val result = RhythmLock.find(clean, 150.0, null, 10.0)
        assertEquals(3, result.spans.size)
        assertFalse(result.locked)
        assertTrue(result.spans.all { SignalDecoder.decode(it.segments, it.unitMs).text.trim() == "HOLA" })
    }

    /**
     * Measured on a Galaxy Z Flip4, 14-oct-2026 (see [RecordedSignalTest]): a
     * Hue bulb at 10 % flashing "HOLA" at 4 WPM, held by hand, after a false
     * 6 s "flash" while the phone was turned. The bulb fades in, so every
     * flash is some 30 ms long and every pause as much short.
     */
    @Test
    fun theHueBulbHeldByHandStillLocks() {
        val handheld = stretches(
            false, 433.0, 6265.0, 533.0, 300.0, 300.0, 367.0, 233.0, 300.0, 300.0, 333.0, 866.0, 900.0,
            300.0, 900.0, 300.0, 933.0, 866.0, 300.0, 300.0, 900.0, 300.0, 300.0, 300.0, 300.0, 900.0,
            367.0, 233.0, 933.0, 3000.0
        )
        assertEquals("HOLA", read(SignalDecoder.filterGlitches(handheld, 40.0)))
    }

    /** The same bulb on a table, with the dozens of 33-67 ms flickers that followed the message. */
    @Test
    fun theHueBulbFlickerAfterTheMessageWritesNothing() {
        val recorded = stretches(
            true, 3266.0, 500.0, 200.0, 666.0, 200.0, 4865.0, 333.0, 300.0, 300.0, 267.0, 333.0, 300.0,
            300.0, 900.0, 900.0, 300.0, 900.0, 300.0, 900.0, 866.0, 333.0, 300.0, 900.0, 267.0, 367.0,
            233.0, 333.0, 866.0, 333.0, 300.0, 900.0, 7098.0, 67.0, 67.0, 33.0, 67.0, 67.0, 67.0, 67.0,
            133.0, 33.0, 100.0, 33.0, 100.0, 33.0, 100.0, 33.0, 133.0, 33.0, 133.0, 33.0, 133.0, 33.0,
            167.0, 33.0, 133.0, 67.0, 167.0, 33.0, 167.0, 33.0, 200.0, 67.0, 200.0, 33.0, 233.0, 67.0,
            233.0, 33.0, 300.0, 67.0, 300.0, 67.0, 333.0, 67.0, 367.0, 167.0, 3333.0
        )
        assertEquals("HOLA", read(SignalDecoder.filterGlitches(recorded, 40.0)))
    }
}
