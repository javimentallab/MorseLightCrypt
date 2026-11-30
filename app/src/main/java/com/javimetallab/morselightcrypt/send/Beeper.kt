package com.javimetallab.morselightcrypt.send

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.javimetallab.morselightcrypt.morse.Pulse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Plays Morse as beeps through the speaker, like a radio operator's sidetone.
 *
 * The sound is written sample by sample, so the timing is as exact as the
 * audio clock; the samples come from [ToneSynth], which the exported video
 * uses too.
 */
class Beeper(private val toneHz: Int = TONE_HZ) {

    /**
     * Beeps [pulses] at [unitMs] per unit, calling [onPulse] as each is queued
     * (a few tens of ms ahead of the speaker, fine for the screen).
     */
    suspend fun play(
        pulses: List<Pulse>,
        unitMs: Long,
        onPulse: (Pulse) -> Unit = {}
    ) = withContext(Dispatchers.IO) {
        val minBuffer = AudioTrack.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build()
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(minBuffer)
            .build()

        val chunk = ShortArray(SAMPLE_RATE / 100)
        val synth = ToneSynth(SAMPLE_RATE, toneHz)
        try {
            track.play()
            for (pulse in pulses) {
                onPulse(pulse)
                val total = synth.samplesFor(pulse.units, unitMs)
                var done = 0
                // Written in 10 ms chunks so that Stop is heard at once.
                while (done < total) {
                    currentCoroutineContext().ensureActive()
                    val n = minOf(chunk.size, total - done)
                    synth.render(pulse.on, total, done, chunk, 0, n)
                    track.write(chunk, 0, n)
                    done += n
                }
            }
            // Let the tail of the last beep out before stopping.
            track.write(ShortArray(minBuffer), 0, minBuffer)
        } finally {
            runCatching { track.pause(); track.flush() }
            track.release()
        }
    }

    companion object {
        const val SAMPLE_RATE = ToneSynth.SAMPLE_RATE
        const val TONE_HZ = ToneSynth.TONE_HZ
    }
}
