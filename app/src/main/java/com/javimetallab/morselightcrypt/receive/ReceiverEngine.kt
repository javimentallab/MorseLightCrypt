package com.javimetallab.morselightcrypt.receive

import com.javimetallab.morselightcrypt.morse.Decoded
import com.javimetallab.morselightcrypt.morse.RhythmLock
import com.javimetallab.morselightcrypt.morse.Segment
import com.javimetallab.morselightcrypt.morse.SignalDecoder

/** Snapshot of the receiver for the screen. */
data class ReceiveState(
    val decoded: Decoded = Decoded.EMPTY,
    val isOn: Boolean = false,
    val hasSignal: Boolean = false,
    /** Recent brightness levels, oldest first, for the signal graph. */
    val levels: FloatArray = FloatArray(0),
    val low: Float = 0f,
    val high: Float = 0f,
    val threshold: Float = 0f,
    /** The phone is moving: nothing is being read. */
    val moving: Boolean = false,
    /** The hand trembles: still read, but worth a warning. */
    val shaky: Boolean = false,
    /** By ear: pitch of the tone being followed. */
    val toneHz: Int? = null,
    /** Locked on to Morse rhythm: what comes in now is being written. */
    val locked: Boolean = false
)

/**
 * Turns per-frame brightness into decoded text: [LightTracker] says on or off,
 * this records how long each lasted, [RhythmLock] picks out the runs that keep
 * Morse rhythm and [SignalDecoder] reads them. Everything else is noise and is
 * never written, not even as a letter still coming in.
 *
 * Times come from the camera's frame timestamps, not from when the frame
 * reached us, so processing delays do not stretch the pulses.
 *
 * When the phone moves, what was read so far is kept and the recording starts
 * over once it is still, with the speed learned so far as the first guess.
 * Without that, the jolt would be read as flashes and its made-up timings
 * would also skew the decoding of the real ones.
 *
 * Runs that are over (the rhythm was lost) are written for good and dropped
 * from the recording, and so is noise that can no longer start a run, so the
 * work per frame stays small however long it listens.
 */
class ReceiverEngine(
    private val historySize: Int = 150,
    /** On/off decision; the microphone needs other thresholds than the camera. */
    private val tracker: LightTracker = LightTracker(minContrast = 24f, minShare = 0.35f),
    /** Called with every finished stretch, for diagnostics. */
    private val onSegment: (Segment, level: Float) -> Unit = { _, _ -> }
) {

    private val segments = ArrayList<Segment>()
    private val levels = ArrayDeque<Float>(historySize)
    private var currentOn = false
    private var currentStartNs = -1L

    /** Text read before the last time the phone moved, or in runs already over. */
    private var kept = Decoded.EMPTY
    /** The run being read now, if locked. */
    private var latest = Decoded.EMPTY
    private var locked = false

    /** Unit measured from real dots and dashes; locking at that speed needs less proof. */
    private var knownUnitMs: Double? = null

    /** Time between readings, averaged: the time resolution of every stretch. */
    private var readingMs = Double.NaN
    private var lastTimestampNs = -1L

    /** Recording time, in ms, where [segments] starts, and where [kept] text ended. */
    private var originMs = 0.0
    private var keptEndMs = Double.NaN

    fun onFrame(
        level: Float,
        timestampNs: Long,
        hintUnitMs: Double,
        steady: Boolean = true,
        shaky: Boolean = false,
        /**
         * By ear: the pitch followed. Another pitch is another sound, maybe
         * a phone's alert or a voice: its beeps must not join the message's
         * rhythm, so the recording starts over, keeping what was read. The
         * levels learned stay, or the first beep of the new tone would go
         * into learning them.
         */
        toneHz: Int? = null,
        /**
         * By sight: the meter now measures other blocks (see
         * [LightMeter.Reading.regrouped]). Unless locked, the recording
         * starts over, after a pause, with [history]: what the new blocks
         * measured in the frames before. A lamp that just started blinking is
         * read from its first flash, not glued to the room before it.
         */
        regrouped: Boolean = false,
        history: FloatArray? = null
    ): ReceiveState {
        if (regrouped && !locked && (segments.isNotEmpty() || currentStartNs >= 0)) {
            keepAndCut()
            tracker.reset()
            segments += Segment(false, 0.0)
            if (history != null) {
                val count = minOf(history.size, recentNs.size)
                for (k in 0 until count) {
                    advance(history[history.size - count + k], recentNs[recentNs.size - count + k])
                }
            }
        }
        if (toneHz != null) {
            val before = sourceHz
            if (before != null && kotlin.math.abs(toneHz - before) > SAME_PITCH_HZ) {
                if (segments.isNotEmpty() || currentStartNs >= 0) keepAndCut()
            }
            sourceHz = toneHz
        }
        if (!steady) {
            if (segments.isNotEmpty() || currentStartNs >= 0) keepAndRestart()
            return ReceiveState(
                decoded = kept,
                levels = levels.toFloatArray(),
                moving = true,
                shaky = shaky
            )
        }

        if (lastTimestampNs >= 0 && timestampNs > lastTimestampNs) {
            val step = (timestampNs - lastTimestampNs) / 1e6
            readingMs = if (readingMs.isNaN()) step else readingMs + (step - readingMs) * 0.05
        }
        lastTimestampNs = timestampNs

        advance(level, timestampNs)
        recentNs.addLast(timestampNs)
        if (recentNs.size > RECENT_FRAMES) recentNs.removeFirst()

        if (levels.size == historySize) levels.removeFirst()
        levels.addLast(level)

        val running = Segment(currentOn, (timestampNs - currentStartNs) / 1e6)
        read(running, hintUnitMs)
        return ReceiveState(
            decoded = join(kept, latest, keptEndMs),
            isOn = tracker.isOn,
            hasSignal = tracker.hasSignal,
            levels = levels.toFloatArray(),
            low = tracker.low,
            high = tracker.high,
            threshold = tracker.onThreshold,
            shaky = shaky,
            locked = locked
        )
    }

    /** Times of the last frames, for [LightMeter.Reading.history]. */
    private val recentNs = ArrayDeque<Long>()

    /** On or off for one reading, and the stretch it ends, if any. */
    private fun advance(level: Float, timestampNs: Long) {
        tracker.update(level)
        if (currentStartNs < 0) {
            currentStartNs = timestampNs
            currentOn = tracker.isOn
        } else if (tracker.isOn != currentOn) {
            val finished = Segment(currentOn, (timestampNs - currentStartNs) / 1e6)
            segments += finished
            onSegment(finished, level)
            currentOn = tracker.isOn
            currentStartNs = timestampNs
        }
    }

    /** Pitch followed lately, by ear. */
    private var sourceHz: Int? = null

    /** Where the current run started, in recording ms, for the gap before it. */
    private var latestStartMs = Double.NaN

    private fun read(running: Segment, hintUnitMs: Double) {
        val hint = knownUnitMs ?: hintUnitMs
        val clean = SignalDecoder.filterGlitches(segments + running, SignalDecoder.defaultGlitchMs(hint))
        val resolution = if (readingMs.isNaN()) DEFAULT_READING_MS else readingMs.coerceIn(5.0, 100.0)
        val result = RhythmLock.find(clean, hintUnitMs, knownUnitMs, resolution)

        val starts = DoubleArray(clean.size + 1)
        for (i in clean.indices) starts[i + 1] = starts[i] + clean[i].ms

        latest = Decoded.EMPTY
        locked = false
        var closedUntil = 0
        for (span in result.spans) {
            if (span.open) {
                locked = true
                if (span.segments.isNotEmpty()) {
                    latest = SignalDecoder.decode(span.segments, span.unitMs)
                    latestStartMs = originMs + starts[span.start]
                }
                continue
            }
            val decoded = SignalDecoder.decode(span.segments, span.unitMs).copy(pending = "")
            // The lock checked this speed against the rhythm: the next message may lock on it sooner.
            knownUnitMs = span.unitMs
            kept = join(kept, decoded, keptEndMs, originMs + starts[span.start])
            // The run ends with the pause after its last letter: the letter ended where it began.
            keptEndMs = originMs + starts[span.end - 1]
            // Its closing pause stays, to show that a letter may start after it.
            closedUntil = span.end - 1
        }

        // Forget what is settled: closed runs are in [kept], the rest was noise.
        // The last two stretches stay, as filtering may still merge them.
        val settled = maxOf(minOf(result.settled, clean.size - 2), closedUntil)
        if (settled > 0) drop(starts[settled])
    }

    /** Drops the recorded stretches that end by [ms] into [segments]. */
    private fun drop(ms: Double) {
        var total = 0.0
        var count = 0
        while (count < segments.size && total + segments[count].ms <= ms + 1e-6) {
            total += segments[count].ms
            count++
        }
        if (count == 0) return
        segments.subList(0, count).clear()
        originMs += total
    }

    /** Forgets the message but keeps the light levels learned so far. */
    fun clearText() {
        segments.clear()
        currentStartNs = -1L
        kept = Decoded.EMPTY
        latest = Decoded.EMPTY
        locked = false
        originMs = 0.0
        keptEndMs = Double.NaN
        sourceHz = null
    }

    /**
     * Relearns the light from scratch, for when the exposure or zoom changed.
     * What was read so far stays: only the Clear button erases it.
     */
    fun resetLight() {
        keepAndRestart()
        levels.clear()
    }

    /** Text read so far, for the screen while the light is being relearned. */
    val text: Decoded get() = kept

    private fun keepAndRestart() {
        keepAndCut()
        lastTimestampNs = -1L
        recentNs.clear()
        tracker.reset()
    }

    /** Keeps what was read and starts a new recording, with the levels learned so far. */
    private fun keepAndCut() {
        // A letter cut short by the jolt is not trustworthy: only finished ones stay.
        kept = join(kept, latest.copy(pending = ""), Double.NaN)
        latest = Decoded.EMPTY
        locked = false
        segments.clear()
        currentStartNs = -1L
        originMs = 0.0
        keptEndMs = Double.NaN
    }

    /**
     * [after] read after [before]: on the same line unless a pause long
     * enough for a new line ([RhythmLock.BREAK_UNITS]) parted them.
     */
    private fun join(before: Decoded, after: Decoded, beforeEndMs: Double, afterStartMs: Double = latestStartMs): Decoded {
        if (before.text.isEmpty()) return after.copy(unitMs = after.unitMs ?: before.unitMs)
        if (after.text.isEmpty() && after.pending.isEmpty()) return before.copy(unitMs = after.unitMs ?: before.unitMs)
        val unit = after.unitMs ?: before.unitMs ?: DEFAULT_UNIT_MS
        val newLine = !beforeEndMs.isNaN() && !afterStartMs.isNaN() &&
            afterStartMs - beforeEndMs >= RhythmLock.BREAK_UNITS * unit
        val head = before.text.trimEnd()
        val tail = after.text.trimStart()
        val separator = when {
            tail.isEmpty() -> if (before.text.endsWith('\n') || newLine) "\n" else if (before.text.endsWith(' ')) " " else ""
            newLine || before.text.endsWith('\n') -> "\n"
            else -> " "
        }
        return Decoded(
            text = head + separator + tail,
            morse = (before.morse + (if (newLine) " // " else " / ") + after.morse).trim(),
            pending = after.pending,
            unitMs = after.unitMs ?: before.unitMs,
            measured = after.measured || before.measured
        )
    }

    private companion object {
        /** As many frames as [LightMeter] keeps for its history. */
        const val RECENT_FRAMES = 30
        /** A camera frame at 30 fps, until the real interval is known. */
        const val DEFAULT_READING_MS = 33.0
        const val DEFAULT_UNIT_MS = 150.0
        /** Two filters of [ToneMeter] apart: a tone between them is still the same one. */
        const val SAME_PITCH_HZ = 2 * ToneMeter.STEP_HZ
    }
}
