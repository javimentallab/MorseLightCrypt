package com.javimetallab.morselightcrypt.send

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * The beep itself, sample by sample: a sine at [toneHz] that fades in and out
 * over [rampMs], otherwise it would click and the clicks would spread across
 * every pitch.
 *
 * The speaker ([Beeper]) and the exported video both take their sound from
 * here, so a video beeps exactly like the phone does. Plain Kotlin, no Android.
 *
 * The phase runs on through the silences, so it keeps state: one instance per
 * sound being made.
 */
class ToneSynth(
    val sampleRate: Int = SAMPLE_RATE,
    toneHz: Int = TONE_HZ,
    rampMs: Int = RAMP_MS,
    private val amplitude: Double = AMPLITUDE
) {
    private val ramp = sampleRate * rampMs / 1000
    private val step = 2 * PI * toneHz / sampleRate
    private var phase = 0.0

    /** How many samples [units] last at [unitMs] per unit. */
    fun samplesFor(units: Int, unitMs: Long): Int = (units * unitMs * sampleRate / 1000).toInt()

    /**
     * Writes samples `from until from + count` of a stretch [total] samples long
     * into [out] at [offset]: the tone when [on], silence otherwise.
     */
    fun render(on: Boolean, total: Int, from: Int, out: ShortArray, offset: Int, count: Int) {
        for (i in 0 until count) {
            val at = from + i
            out[offset + i] = if (!on) 0 else {
                val edge = minOf(at, total - 1 - at)
                val gain = if (edge >= ramp) 1.0 else 0.5 - 0.5 * cos(PI * edge / ramp)
                (sin(phase) * gain * amplitude * Short.MAX_VALUE).toInt().toShort()
            }
            phase += step
        }
        if (phase > 2 * PI) phase %= 2 * PI
    }

    companion object {
        const val SAMPLE_RATE = 44_100
        /** Usual sidetone pitch: clear on phone speakers, easy on the ear. */
        const val TONE_HZ = 700
        const val RAMP_MS = 5
        const val AMPLITUDE = 0.8
    }
}
