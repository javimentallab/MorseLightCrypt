package com.javimetallab.morselightcrypt.receive

import com.javimetallab.morselightcrypt.morse.MorseTiming
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

/**
 * Made-up but lifelike noise for the receiver: what a phone hears and sees in a
 * room while nobody is sending Morse, and real Morse mixed into it.
 */
object NoiseScenes {

    const val RATE = 44_100

    fun samples(seconds: Double) = (seconds * RATE).toInt()

    // ---------------------------------------------------------------- sound

    /** Morse beeps of [text] with 5 ms ramps, as a speaker plays them. */
    fun beeps(text: String, wpm: Int, hz: Double, amplitude: Double): FloatArray {
        val unit = MorseTiming.unitMs(wpm)
        val pulses = MorseTiming.schedule(text)
        val out = FloatArray(pulses.sumOf { (it.units * unit * RATE / 1000).toInt() })
        val ramp = RATE / 200.0
        var at = 0
        for (p in pulses) {
            val n = (p.units * unit * RATE / 1000).toInt()
            if (p.on) for (i in 0 until n) {
                val env = minOf(1.0, i / ramp, (n - i) / ramp)
                out[at + i] = (amplitude * env * sin(2 * PI * hz * (at + i) / RATE)).toFloat()
            }
            at += n
        }
        return out
    }

    fun mix(base: FloatArray, add: FloatArray, at: Int) {
        for (i in add.indices) if (at + i < base.size) base[at + i] += add[i]
    }

    private fun formant(f: Double, centre: Double, width: Double): Double =
        1.0 / (1.0 + ((f - centre) / width).pow(2))

    /**
     * Someone talking: syllables of 80-350 ms whose pitch glides, every
     * harmonic up to 4 kHz shaped by two formants, now and then a hiss for a
     * consonant, and breaths between phrases.
     */
    fun voice(seconds: Double, random: Random, amplitude: Double = 0.3): FloatArray {
        val n = samples(seconds)
        val out = FloatArray(n)
        val baseF0 = random.nextDouble(100.0, 240.0)
        var t = 0
        while (t < n) {
            repeat(random.nextInt(3, 13)) {
                val len = samples(random.nextDouble(0.08, 0.35))
                val f0a = baseF0 * random.nextDouble(0.8, 1.25)
                val f0b = baseF0 * random.nextDouble(0.8, 1.25)
                val f1 = random.nextDouble(300.0, 850.0)
                val f2 = random.nextDouble(900.0, 2300.0)
                val voiced = random.nextDouble() < 0.85
                var phase = 0.0
                for (i in 0 until len) {
                    if (t + i >= n) break
                    val x = i.toDouble() / len
                    val f0 = (f0a + (f0b - f0a) * x) * (1 + 0.01 * sin(2 * PI * 5.5 * i / RATE))
                    phase += 2 * PI * f0 / RATE
                    val env = minOf(1.0, i / (0.02 * RATE), (len - i) / (0.03 * RATE))
                    var s = 0.0
                    if (voiced) {
                        var k = 1
                        while (k * f0 < 4000) {
                            val f = k * f0
                            s += (formant(f, f1, 120.0) + 0.6 * formant(f, f2, 180.0) + 0.05) / k * sin(k * phase)
                            k++
                        }
                    } else {
                        s = (random.nextDouble() * 2 - 1) * 0.4
                    }
                    out[t + i] += (amplitude * env * s).toFloat()
                }
                t += len + samples(random.nextDouble(0.02, 0.25))
            }
            t += samples(random.nextDouble(0.3, 1.2))
        }
        return out
    }

    /**
     * Music: a melody on a pentatonic scale with notes of half a beat to two,
     * some with vibrato, some plucked and fading; a bass on every beat and a
     * hi-hat on every half beat.
     */
    fun music(seconds: Double, random: Random, amplitude: Double = 0.25): FloatArray {
        val n = samples(seconds)
        val out = FloatArray(n)
        val scale = doubleArrayOf(220.0, 261.63, 293.66, 329.63, 392.0, 440.0, 523.25, 587.33, 659.25, 783.99, 880.0)
        val beat = samples(random.nextDouble(0.35, 0.6))
        fun note(at: Int, len: Int, hz: Double, amp: Double, plucked: Boolean, vibrato: Boolean, harmonics: Int) {
            var phase = 0.0
            for (i in 0 until len) {
                if (at + i >= n) break
                val f = hz * (if (vibrato) 1 + 0.006 * sin(2 * PI * 5.0 * i / RATE) else 1.0)
                phase += 2 * PI * f / RATE
                val env = minOf(1.0, i / (0.01 * RATE), (len - i) / (0.02 * RATE)) *
                    (if (plucked) exp(-i / (0.35 * RATE)) else 1.0)
                var s = 0.0
                for (k in 1..harmonics) s += sin(k * phase) / k.toDouble().pow(1.5)
                out[at + i] += (amp * env * s).toFloat()
            }
        }
        // Melody.
        var t = 0
        var index = random.nextInt(scale.size)
        while (t < n) {
            val beats = listOf(0.5, 1.0, 1.0, 1.5, 2.0)[random.nextInt(5)]
            val len = (beat * beats).toInt()
            index = (index + random.nextInt(-2, 3)).coerceIn(0, scale.lastIndex)
            if (random.nextDouble() < 0.9) {
                note(t, (len * random.nextDouble(0.6, 0.95)).toInt(), scale[index], amplitude,
                    plucked = random.nextBoolean(), vibrato = random.nextBoolean(), harmonics = 5)
            }
            t += len
        }
        // Bass, every beat.
        t = 0
        while (t < n) {
            note(t, (beat * 0.8).toInt(), scale[random.nextInt(5)] / 2, amplitude * 0.8,
                plucked = true, vibrato = false, harmonics = 6)
            t += beat
        }
        // Hi-hat, every half beat.
        t = 0
        while (t < n) {
            val len = samples(0.025)
            for (i in 0 until len) if (t + i < n) {
                out[t + i] += ((random.nextDouble() * 2 - 1) * 0.12 * exp(-i / (0.006 * RATE))).toFloat()
            }
            t += beat / 2
        }
        return out
    }

    /**
     * A fan: a steady blade tone at 420 Hz and its harmonic, whose loudness
     * wanders by several decibels as the air swirls, over a broad whoosh.
     */
    fun fan(seconds: Double, random: Random): FloatArray {
        val n = samples(seconds)
        val out = FloatArray(n)
        var walkDb = 0.0
        var target = 0.0
        for (i in 0 until n) {
            if (i % (RATE / 8) == 0) target = random.nextDouble(-8.0, 4.0)
            walkDb += (target - walkDb) * 0.0005
            val a = 0.08 * 10.0.pow(walkDb / 20) * (1 + 0.3 * sin(2 * PI * 0.25 * i / RATE))
            out[i] = (a * sin(2 * PI * 420 * i / RATE) + 0.4 * a * sin(2 * PI * 840 * i / RATE) +
                (random.nextDouble() * 2 - 1) * 0.02).toFloat()
        }
        return out
    }

    /** Typing and knocks: short decaying bursts, about five a second. */
    fun clicks(seconds: Double, random: Random): FloatArray {
        val n = samples(seconds)
        val out = FloatArray(n)
        var t = 0
        while (true) {
            t += samples(-ln(1 - random.nextDouble()) / 5.0)
            if (t >= n) break
            val len = samples(0.008)
            val amp = random.nextDouble(0.2, 0.7)
            for (i in 0 until len) if (t + i < n) {
                out[t + i] += (amp * (random.nextDouble() * 2 - 1) * exp(-i / (0.0015 * RATE))).toFloat()
            }
        }
        return out
    }

    /** A phone's alert, three rising beeps, sounding twice in the recording: at a fifth and at four fifths. */
    fun notification(seconds: Double, random: Random): FloatArray {
        val n = samples(seconds)
        val out = FloatArray(n)
        for (at in listOf(seconds * 0.2, seconds * 0.8)) {
            var t = samples(at + random.nextDouble(0.0, 1.0))
            for (hz in listOf(880.0, 1174.7, 1318.5)) {
                val len = samples(0.11)
                for (i in 0 until len) if (t + i < n) {
                    val env = minOf(1.0, i / (0.005 * RATE), (len - i) / (0.005 * RATE))
                    out[t + i] += (0.3 * env * sin(2 * PI * hz * i / RATE)).toFloat()
                }
                t += len + samples(0.06)
            }
        }
        // A quiet room under it.
        for (i in 0 until n) out[i] += ((random.nextDouble() * 2 - 1) * 0.003).toFloat()
        return out
    }

    /** White noise whose loudness jumps every half second. */
    fun whiteNoise(seconds: Double, random: Random): FloatArray {
        val n = samples(seconds)
        val out = FloatArray(n)
        var amp = 0.1
        for (i in 0 until n) {
            if (i % (RATE / 2) == 0) amp = 0.1 * 10.0.pow(random.nextDouble(-0.5, 0.5))
            out[i] = ((random.nextDouble() * 2 - 1) * amp).toFloat()
        }
        return out
    }

    /** Runs [audio] through the meter and the receiver the app uses by ear. */
    fun hear(audio: FloatArray, hintWpm: Int, log: StringBuilder? = null): String {
        val meter = ToneMeter(RATE)
        val engine = ReceiverEngine(historySize = 400, tracker = ToneMeter.tracker(),
            onSegment = { s, _ -> log?.append(if (s.on) "+" else "-")?.append(s.ms.toInt())?.append(' ') })
        var state = ReceiveState()
        var samples = 0L
        val chunk = meter.hopSize
        var i = 0
        val piece = FloatArray(chunk)
        while (i < audio.size) {
            val n = minOf(chunk, audio.size - i)
            System.arraycopy(audio, i, piece, 0, n)
            for (r in meter.feed(piece, n)) {
                state = engine.onFrame(r.level, (samples + n) * 1_000_000_000L / RATE, MorseTiming.unitMs(hintWpm).toDouble(), toneHz = r.toneHz)
            }
            samples += n
            i += n
        }
        return (state.decoded.text + state.decoded.pending).trim()
    }

    // ---------------------------------------------------------------- sight

    /** Blocks per side of the measured square: 240 camera pixels in 8×8 blocks. */
    const val SIDE = 30
    /** A rolling shutter reads the rows of the square over this time. */
    private const val READOUT_MS = 10.0

    /** Brightness of block ([row], [col]) at [ms], before sensor noise. */
    fun interface Scene {
        fun level(ms: Double, row: Int, col: Int): Double
    }

    /** A room: a fixed texture of mid greys. */
    fun texture(random: Random): Array<DoubleArray> =
        Array(SIDE) { DoubleArray(SIDE) { random.nextDouble(60.0, 180.0) } }

    /** Lit by LEDs whose light dips [depth] at [hz]; the rolling shutter shows it as bands. */
    fun ledRoom(random: Random, hz: Double, depth: Double): Scene {
        val base = texture(random)
        return Scene { ms, r, c -> base[r][c] * (1 - depth * (0.5 + 0.5 * cos(2 * PI * hz * ms / 1000))) }
    }

    /** Light from a window: slow swells, and clouds that dim it over half a second. */
    fun slowExposure(random: Random): Scene {
        val base = texture(random)
        val p1 = random.nextDouble(5000.0, 9000.0)
        val p2 = random.nextDouble(1800.0, 3000.0)
        val clouds = (0 until 20).map { random.nextDouble(0.0, 60_000.0) to random.nextDouble(-0.25, 0.25) }
        return Scene { ms, r, c ->
            var g = 1 + 0.35 * sin(2 * PI * ms / p1) + 0.15 * sin(2 * PI * ms / p2)
            for ((at, step) in clouds) if (ms > at) g += step * minOf(1.0, (ms - at) / 500)
            (base[r][c] * g.coerceIn(0.2, 2.0)).coerceIn(0.0, 255.0)
        }
    }

    /**
     * People walking across: dark or light bands 5-9 blocks wide crossing at
     * different speeds, and one who stands swaying in front.
     */
    fun peoplePassing(random: Random, durationMs: Double): Scene {
        val base = texture(random)
        data class Walker(val startMs: Double, val speed: Double, val width: Int, val shade: Double)
        val walkers = ArrayList<Walker>()
        var t = 500.0
        while (t < durationMs) {
            walkers += Walker(t, random.nextDouble(8.0, 40.0) * (if (random.nextBoolean()) 1 else -1),
                random.nextInt(5, 10), if (random.nextBoolean()) 35.0 else 215.0)
            t += random.nextDouble(1500.0, 5000.0)
        }
        return Scene { ms, r, c ->
            var v = base[r][c]
            // Swaying in front, slowly, over the left third.
            val sway = 5 + 3 * sin(2 * PI * ms / 2300)
            if (c < sway && r > 8) v = 50.0
            for (w in walkers) {
                val travelled = (ms - w.startMs) / 1000 * w.speed
                val x = if (w.speed > 0) -w.width + travelled else SIDE - travelled
                if (c >= x && c < x + w.width) v = w.shade
            }
            v
        }
    }

    /**
     * A television over a third of the square: cuts to a new brightness every
     * 0.1-3 s, slow pans in between, and bursts of strobing in action scenes.
     */
    fun screenOn(random: Random, durationMs: Double): Scene {
        val base = texture(random)
        data class Shot(val startMs: Double, val level: Double, val pan: Double, val strobe: Boolean)
        val shots = ArrayList<Shot>()
        var t = 0.0
        while (t < durationMs + 1000) {
            shots += Shot(t, random.nextDouble(30.0, 230.0), random.nextDouble(-20.0, 20.0), random.nextDouble() < 0.15)
            t += random.nextDouble(100.0, 3000.0)
        }
        val picture = Array(SIDE) { DoubleArray(SIDE) { random.nextDouble(-40.0, 40.0) } }
        return Scene { ms, r, c ->
            if (r in 4 until 20 && c in 4 until 24) {
                val shot = shots.last { it.startMs <= ms }
                val since = ms - shot.startMs
                val strobe = if (shot.strobe && (since / 100).toInt() % 2 == 0) 90.0 else 0.0
                val shift = ((since / 1000 * shot.pan).toInt() % SIDE + SIDE) % SIDE
                (shot.level + picture[r][(c + shift) % SIDE] + strobe).coerceIn(0.0, 255.0)
            } else base[r][c]
        }
    }

    /** A lamp in the middle of the square flashing [text], from [atMs], over [under]. */
    fun withLamp(under: Scene, text: String, wpm: Int, atMs: Double, dark: Double = 35.0, bright: Double = 220.0): Scene {
        val unit = MorseTiming.unitMs(wpm)
        val lit = ArrayList<ClosedFloatingPointRange<Double>>()
        var t = atMs
        for (p in MorseTiming.schedule(text)) {
            val len = p.units * unit.toDouble()
            if (p.on) lit += t..(t + len)
            t += len
        }
        return Scene { ms, r, c ->
            if (r in 13..16 && c in 13..16) {
                if (lit.any { ms in it }) bright else dark
            } else under.level(ms, r, c)
        }
    }

    /** Films [scene] at 30 fps with sensor noise and reads it as the app does. */
    fun watch(scene: Scene, durationMs: Double, hintWpm: Int, seed: Int, log: StringBuilder? = null): String {
        val random = Random(seed)
        val meter = LightMeter()
        val engine = ReceiverEngine(onSegment = { s, _ -> log?.append(if (s.on) "+" else "-")?.append(s.ms.toInt())?.append(' ') })
        val frameNs = 1_000_000_000L / 30
        var ns = random.nextLong(frameNs)
        var state = ReceiveState()
        val blocks = IntArray(SIDE * SIDE)
        while (ns / 1e6 < durationMs) {
            val ms = ns / 1e6
            for (r in 0 until SIDE) {
                val rowMs = ms + r * READOUT_MS / SIDE
                for (c in 0 until SIDE) {
                    blocks[r * SIDE + c] = (scene.level(rowMs, r, c) + random.nextDouble(-4.0, 4.0)).toInt().coerceIn(0, 255)
                }
            }
            val reading = meter.update(blocks)
            if (log != null && reading.regrouped) log.append("[R@${ms.toInt()}] ")
            state = engine.onFrame(
                reading.level, ns, MorseTiming.unitMs(hintWpm).toDouble(), reading.steady, reading.shaky,
                regrouped = reading.regrouped, history = reading.history
            )
            ns += frameNs
        }
        return (state.decoded.text + state.decoded.pending).trim()
    }

    // ---------------------------------------------------------------- rhythm

    /**
     * Random light and darkness with no rhythm: durations spread evenly on a
     * log scale between [minMs] and [maxMs], filmed at 30 fps.
     */
    fun randomBlinks(
        seconds: Double, seed: Int, minMs: Double = 40.0, maxMs: Double = 2000.0, hintWpm: Int = 8,
        log: MutableList<com.javimetallab.morselightcrypt.morse.Segment>? = null
    ): String {
        val random = Random(seed)
        val edges = ArrayList<Double>()
        var t = 500.0
        while (t < seconds * 1000) {
            t += exp(random.nextDouble(ln(minMs), ln(maxMs)))
            edges += t
        }
        val engine = ReceiverEngine(onSegment = { s, _ -> log?.add(s) })
        val frameNs = 1_000_000_000L / 30
        var ns = random.nextLong(frameNs)
        var state = ReceiveState()
        var edge = 0
        var lit = false
        while (ns / 1e6 < seconds * 1000 + 3000) {
            val ms = ns / 1e6
            while (edge < edges.size && edges[edge] <= ms) { lit = !lit; edge++ }
            val level = (if (lit && edge < edges.size) 200f else 30f) + random.nextFloat() * 12f - 6f
            state = engine.onFrame(level, ns, MorseTiming.unitMs(hintWpm).toDouble())
            ns += frameNs
        }
        return (state.decoded.text + state.decoded.pending).trim()
    }

    /** Characters written: everything but spaces and line breaks. */
    fun letters(text: String): Int = text.count { !it.isWhitespace() }
}
