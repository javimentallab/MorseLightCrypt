package com.javimetallab.morselightcrypt.video

import com.javimetallab.morselightcrypt.crypto.SecretCodec
import com.javimetallab.morselightcrypt.morse.MorseCode
import com.javimetallab.morselightcrypt.morse.MorseTiming
import com.javimetallab.morselightcrypt.morse.Pulse

/** A stretch of light (or tone) from [startMs] until [endMs], in video time. */
data class Stretch(val on: Boolean, val startMs: Long, val endMs: Long)

/**
 * When the light is on and when off in an exported video: plain Kotlin, no Android.
 *
 * The timing is the torch's, from [MorseTiming], at the same speed: the app's
 * own receiver reads a video played on another screen like it reads a torch.
 *
 * The video opens with [LEAD_IN_MS] of darkness, to give time to aim the
 * receiving phone. With more than one copy, the copies are [MorseTiming.MESSAGE_GAP]
 * units apart, as with Repeat, so the receiver puts each on its own line. It
 * ends with the same gap, so the last letter is not cut off.
 */
object VideoTimeline {

    const val FPS = 30
    const val LEAD_IN_MS = 3_000L
    /** Long enough for any sensible message; far beyond that it is a mistake. */
    const val MAX_DURATION_MS = 10 * 60 * 1_000L
    const val MAX_MINUTES = (MAX_DURATION_MS / 60_000).toInt()
    const val MAX_COPIES = 5

    fun stretches(pulses: List<Pulse>, unitMs: Long, copies: Int): List<Stretch> {
        val out = mutableListOf<Stretch>()
        var t = 0L
        fun add(on: Boolean, ms: Long) {
            if (ms <= 0) return
            val last = out.lastOrNull()
            if (last != null && last.on == on) out[out.size - 1] = last.copy(endMs = t + ms)
            else out += Stretch(on, t, t + ms)
            t += ms
        }
        add(false, LEAD_IN_MS)
        repeat(copies.coerceAtLeast(1)) { copy ->
            if (copy > 0) add(false, MorseTiming.MESSAGE_GAP * unitMs)
            for (pulse in pulses) add(pulse.on, pulse.units * unitMs)
        }
        add(false, tailMs(unitMs))
        return out
    }

    /** Darkness after the last copy: the repeat gap, and never under a second. */
    fun tailMs(unitMs: Long): Long = maxOf(MorseTiming.MESSAGE_GAP * unitMs, 1_000L)

    fun durationMs(stretches: List<Stretch>): Long = stretches.lastOrNull()?.endMs ?: 0L

    /** Length of a video of [copies] of [pulses], without building it. */
    fun durationMs(pulses: List<Pulse>, unitMs: Long, copies: Int): Long {
        val n = copies.coerceAtLeast(1)
        val message = pulses.sumOf { it.units.toLong() } * unitMs
        return LEAD_IN_MS + n * message + (n - 1) * MorseTiming.MESSAGE_GAP * unitMs + tailMs(unitMs)
    }

    /**
     * Expected length of the video of an encrypted [message]: the ciphertext is
     * not known until the key has been derived, but its length is, and its
     * letters are random base-32 digits, so the mean Morse length of a digit
     * gives a fair estimate.
     */
    fun estimateEncryptedMs(message: String, unitMs: Long, copies: Int): Long {
        val chars = SecretCodec.encryptedLength(message)
        if (chars == 0) return 0L
        val groups = (chars + GROUP - 1) / GROUP
        val units = chars * meanDigitUnits +
            (chars - groups) * MorseTiming.LETTER_GAP +
            (groups - 1) * MorseTiming.WORD_GAP
        val message = Math.round(units * unitMs)
        val n = copies.coerceAtLeast(1)
        return LEAD_IN_MS + n * message + (n - 1) * MorseTiming.MESSAGE_GAP * unitMs + tailMs(unitMs)
    }

    private const val GROUP = 5

    /** Mean units a base-32 digit takes, its inner gaps included. */
    private val meanDigitUnits: Double = SecretCodec.BASE32.map { char ->
        val code = MorseCode.codeOf(char)!!
        code.sumOf { if (it == '.') MorseTiming.DOT else MorseTiming.DASH } +
            (code.length - 1) * MorseTiming.ELEMENT_GAP
    }.average()

    fun frameCount(durationMs: Long, fps: Int = FPS): Int = ((durationMs * fps + 999) / 1000).toInt()

    /** Start of frame [index], in microseconds, as the muxer wants it. */
    fun frameTimeUs(index: Int, fps: Int = FPS): Long = index * 1_000_000L / fps

    /**
     * Whether each frame shows the light. A frame is lit when the middle of its
     * time on screen falls in a lit stretch, which puts every switch on the
     * nearest frame boundary: the error stays under half a frame and never
     * piles up over a long message.
     */
    fun litFrames(stretches: List<Stretch>, fps: Int = FPS): BooleanArray {
        val count = frameCount(durationMs(stretches), fps)
        val frames = BooleanArray(count)
        var s = 0
        for (i in 0 until count) {
            // Middle of frame i, in microseconds, to stay exact at any rate.
            val midUs = (2L * i + 1) * 1_000_000L / (2L * fps)
            while (s < stretches.size - 1 && stretches[s].endMs * 1000 <= midUs) s++
            val stretch = stretches[s]
            frames[i] = stretch.on && midUs >= stretch.startMs * 1000 && midUs < stretch.endMs * 1000
        }
        return frames
    }
}
