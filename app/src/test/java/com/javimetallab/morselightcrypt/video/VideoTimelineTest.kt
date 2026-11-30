package com.javimetallab.morselightcrypt.video

import com.javimetallab.morselightcrypt.crypto.SecretCodec
import com.javimetallab.morselightcrypt.morse.MorseCode
import com.javimetallab.morselightcrypt.morse.MorseTiming
import com.javimetallab.morselightcrypt.receive.ReceiverEngine
import com.javimetallab.morselightcrypt.receive.ToneMeter
import com.javimetallab.morselightcrypt.receive.ReceiveState
import java.security.SecureRandom
import kotlin.math.abs
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoTimelineTest {

    private val fps = VideoTimeline.FPS

    @Test
    fun opensDarkThenFollowsTheTorchTiming() {
        val unit = MorseTiming.unitMs(8)
        val stretches = VideoTimeline.stretches(MorseTiming.schedule("ET"), unit, copies = 1)
        // E = dot, letter gap, T = dash.
        assertEquals(
            listOf(
                Stretch(false, 0, VideoTimeline.LEAD_IN_MS),
                Stretch(true, 3000, 3000 + unit),
                Stretch(false, 3000 + unit, 3000 + 4 * unit),
                Stretch(true, 3000 + 4 * unit, 3000 + 7 * unit),
                Stretch(false, 3000 + 7 * unit, 3000 + 7 * unit + VideoTimeline.tailMs(unit))
            ),
            stretches
        )
    }

    @Test
    fun copiesAreARepeatGapApart() {
        val unit = 100L
        val stretches = VideoTimeline.stretches(MorseTiming.schedule("E"), unit, copies = 3)
        val gaps = stretches.filter { !it.on }.map { it.endMs - it.startMs }
        assertEquals(listOf(3000L, 1400L, 1400L, 1400L), gaps)
        assertEquals(3, stretches.count { it.on })
    }

    @Test
    fun tailIsNeverUnderASecond() {
        assertEquals(1000L, VideoTimeline.tailMs(MorseTiming.unitMs(20)))
        assertEquals(14 * 400L, VideoTimeline.tailMs(MorseTiming.unitMs(3)))
    }

    @Test
    fun durationWithoutBuildingMatchesTheStretches() {
        for (wpm in listOf(3, 8, 20)) for (copies in 1..VideoTimeline.MAX_COPIES) {
            val pulses = MorseTiming.schedule("HOLA MUNDO")
            val unit = MorseTiming.unitMs(wpm)
            assertEquals(
                VideoTimeline.durationMs(VideoTimeline.stretches(pulses, unit, copies)),
                VideoTimeline.durationMs(pulses, unit, copies)
            )
        }
    }

    @Test
    fun framesCoverTheWholeVideo() {
        val stretches = VideoTimeline.stretches(MorseTiming.schedule("SOS"), 150, 1)
        val frames = VideoTimeline.litFrames(stretches)
        val duration = VideoTimeline.durationMs(stretches)
        assertEquals(VideoTimeline.frameCount(duration), frames.size)
        assertTrue(frames.size * 1000L / fps >= duration)
        assertFalse(frames.first())
        assertFalse(frames.last())
    }

    @Test
    fun everySwitchLandsWithinHalfAFrameEvenAfterMinutes() {
        // A long message at 20 wpm (60 ms units, under two frames): no drift.
        val text = "THE QUICK BROWN FOX JUMPS OVER THE LAZY DOG 0123456789 ".repeat(4)
        val stretches = VideoTimeline.stretches(MorseTiming.schedule(text), MorseTiming.unitMs(20), 2)
        val frames = VideoTimeline.litFrames(stretches)
        val switchesMs = stretches.drop(1).map { it.startMs }
        val frameSwitchesUs = (1 until frames.size)
            .filter { frames[it] != frames[it - 1] }
            .map { VideoTimeline.frameTimeUs(it) }
        assertEquals(switchesMs.size, frameSwitchesUs.size)
        val halfFrameUs = 1_000_000L / fps / 2 + 1
        switchesMs.zip(frameSwitchesUs).forEach { (ms, us) ->
            assertTrue("switch at $ms ms shown at $us µs", abs(ms * 1000 - us) <= halfFrameUs)
        }
    }

    @Test
    fun estimateOfAnEncryptedVideoIsClose() {
        val random = SecureRandom()
        val unit = MorseTiming.unitMs(10)
        for (message in listOf("HOLA", "HOLA MUNDO", "NOS VEMOS A LAS 8 EN LA PLAZA, TRAE LA LLAVE")) {
            val estimate = VideoTimeline.estimateEncryptedMs(message, unit, 1)
            repeat(5) {
                val cipher = SecretCodec.encrypt(message, "pw", iterations = 10, random = random)
                val real = VideoTimeline.durationMs(MorseTiming.schedule(cipher), unit, 1)
                assertTrue("$message: estimated $estimate, real $real", abs(estimate - real) <= real * 0.15)
            }
        }
    }

    /**
     * End to end: the video plays on a screen at its frame rate, another phone's
     * camera films it at about 30 fps with noise, out of step with the screen,
     * and the app's receiver must read it back. [hintWpm] is the speed set on the
     * receiving phone: from 18 wpm up it has to match, as with the torch.
     */
    private fun receiveFromScreen(
        text: String, wpm: Int, copies: Int, cameraFps: Double, seed: Int, hintWpm: Int = 8
    ): String {
        val unit = MorseTiming.unitMs(wpm)
        val frames = VideoTimeline.litFrames(VideoTimeline.stretches(MorseTiming.schedule(text), unit, copies))
        val random = Random(seed)
        val engine = ReceiverEngine()
        val stepNs = (1e9 / cameraFps).toLong()
        var ns = random.nextLong(stepNs)
        var state = ReceiveState()
        while (true) {
            val frame = (ns * fps / 1_000_000_000L).toInt()
            if (frame >= frames.size) break
            val level = (if (frames[frame]) 200f else 30f) + random.nextFloat() * 12f - 6f
            state = engine.onFrame(level, ns, MorseTiming.unitMs(hintWpm).toDouble())
            ns += stepNs
        }
        return state.decoded.text.trim()
    }

    @Test
    fun receiverReadsTheVideoAtEightWpm() {
        assertEquals("HELLO WORLD", receiveFromScreen("hello world", wpm = 8, copies = 1, cameraFps = 30.0, seed = 1))
    }

    @Test
    fun receiverReadsTheVideoAtTwentyWpmOutOfStep() {
        // 60 ms units, under two frames, filmed out of step with the screen.
        assertEquals(
            "SOS SOS",
            receiveFromScreen("sos sos", wpm = 20, copies = 1, cameraFps = 29.97, seed = 2, hintWpm = 20)
        )
    }

    @Test
    fun receiverLearnsTheSpeedOfAFifteenWpmVideo() {
        assertEquals("HELLO WORLD", receiveFromScreen("hello world", wpm = 15, copies = 1, cameraFps = 30.0, seed = 5))
    }

    @Test
    fun receiverPutsEachCopyOnItsOwnLine() {
        val text = receiveFromScreen("HOLA", wpm = 12, copies = 3, cameraFps = 30.0, seed = 3)
        assertEquals(listOf("HOLA", "HOLA", "HOLA"), text.lines().map { it.trim() }.filter { it.isNotEmpty() })
    }

    @Test
    fun receiverReadsAnEncryptedVideo() {
        // Fixed salts, so every run sees the same ciphertexts. At 10 wpm: from 15 up a 30 fps
        // camera misreads about half of them, from a torch as much as from a video.
        for (salt in 0 until 10) {
            val cipher = SecretCodec.encryptWithSalt("HOLA MUNDO", "pw", byteArrayOf(salt.toByte(), 1, 2, 3), 10)
            val read = receiveFromScreen(cipher, wpm = 10, copies = 1, cameraFps = 30.0, seed = salt, hintWpm = 10)
            assertEquals(MorseCode.normalize(cipher), read)
            assertEquals("HOLA MUNDO", SecretCodec.decrypt(read, "pw", iterations = 10))
        }
    }

    @Test
    fun receiverHearsTheVideosSoundTrack() {
        val unit = MorseTiming.unitMs(12)
        val pcm = PcmStream(VideoTimeline.stretches(MorseTiming.schedule("CQ DE EA4"), unit, 1))
        val rate = 44_100
        val meter = ToneMeter(rate)
        val engine = ReceiverEngine(historySize = 400, tracker = ToneMeter.tracker())
        val shorts = ShortArray(meter.hopSize)
        val floats = FloatArray(meter.hopSize)
        var samples = 0L
        var state = ReceiveState()
        while (true) {
            val n = pcm.read(shorts)
            if (n == 0) break
            for (i in 0 until n) floats[i] = shorts[i] / 32768f
            samples += n
            for (r in meter.feed(floats, n)) {
                state = engine.onFrame(r.level, samples * 1_000_000_000L / rate, unit.toDouble())
            }
        }
        assertEquals("CQ DE EA4", state.decoded.text.trim())
    }
}
