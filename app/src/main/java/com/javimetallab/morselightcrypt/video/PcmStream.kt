package com.javimetallab.morselightcrypt.video

import com.javimetallab.morselightcrypt.send.ToneSynth

/**
 * The sound track of a video, read a piece at a time: 16-bit mono PCM with the
 * beeps of [stretches], made by the same [ToneSynth] as the speaker's.
 *
 * Each stretch starts on the sample nearest its start time, so the sound keeps
 * time with the picture all along. Plain Kotlin, no Android.
 */
class PcmStream(
    private val stretches: List<Stretch>,
    private val synth: ToneSynth = ToneSynth()
) {
    private val rate = synth.sampleRate

    val totalSamples: Long = sampleAt(VideoTimeline.durationMs(stretches))

    /** Samples handed out so far. */
    var position: Long = 0L
        private set

    private var index = 0

    /** Fills up to [count] samples of [out]; returns how many, 0 at the end. */
    fun read(out: ShortArray, count: Int = out.size): Int {
        var written = 0
        while (written < count && index < stretches.size) {
            val stretch = stretches[index]
            val start = sampleAt(stretch.startMs)
            val end = sampleAt(stretch.endMs)
            val n = minOf((end - position).toInt(), count - written)
            synth.render(stretch.on, (end - start).toInt(), (position - start).toInt(), out, written, n)
            written += n
            position += n
            if (position >= end) index++
        }
        return written
    }

    private fun sampleAt(ms: Long): Long = ms * rate / 1000
}
