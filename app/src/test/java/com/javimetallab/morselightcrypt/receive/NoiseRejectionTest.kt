package com.javimetallab.morselightcrypt.receive

import com.javimetallab.morselightcrypt.receive.NoiseScenes.letters
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Noise must write nothing, and a real message in the middle of that same
 * noise must still be read. Each test prints what it got, as
 * `NOISE|<kind>|<scene>|<seed>|<letters>|<text>`, so the numbers can be
 * compared from one version of the receiver to the next.
 */
class NoiseRejectionTest {

    private val message = "HOLA MUNDO"

    private fun report(kind: String, scene: String, seed: Int, text: String) {
        println("NOISE|$kind|$scene|$seed|${letters(text)}|${text.replace("\n", "⏎")}")
    }

    /** True when the message came through whole; extra letters around it are counted apart. */
    private fun found(text: String) = text.split(Regex("\\s+")).joinToString(" ").contains(message)

    /** Letters around the message, in a run that read it whole. */
    private fun extra(text: String) = if (found(text)) letters(text) - letters(message) else 0

    private val sounds = mapOf<String, (Double, Random) -> FloatArray>(
        "voz" to { s, r -> NoiseScenes.voice(s, r) },
        "musica" to { s, r -> NoiseScenes.music(s, r) },
        "ventilador" to { s, r -> NoiseScenes.fan(s, r) },
        "clics" to { s, r -> NoiseScenes.clicks(s, r) },
        "aviso" to { s, r -> NoiseScenes.notification(s, r) },
        "ruido_blanco" to { s, r -> NoiseScenes.whiteNoise(s, r) }
    )

    @Test
    fun soundNoiseWritesNothing() {
        var total = 0
        for ((name, make) in sounds) for (seed in 1..4) {
            val text = NoiseScenes.hear(make(30.0, Random(seed)), hintWpm = 10)
            report("oido-ruido", name, seed, text)
            total += letters(text)
        }
        println("NOISE|oido-ruido|TOTAL||$total|")
        assertEquals(0, total)
    }

    /**
     * The beeps at 0.25 over each noise. Music plays at half that, as in the
     * background of a room: as loud as the beeps, its steady notes would take
     * the place of the tone being followed, which is right for a tone meter.
     */
    @Test
    fun messageIsHeardThroughNoise() {
        var hits = 0
        var runs = 0
        var extras = 0
        for ((name, make) in sounds) for (seed in 1..3) {
            val audio = if (name == "musica") NoiseScenes.music(25.0, Random(seed), amplitude = 0.12) else make(25.0, Random(seed))
            NoiseScenes.mix(audio, NoiseScenes.beeps(message, wpm = 12, hz = 700.0, amplitude = 0.25), NoiseScenes.samples(8.0))
            val text = NoiseScenes.hear(audio, hintWpm = 10)
            report("oido-mensaje", name, seed, text)
            runs++
            if (found(text)) hits++
            extras += extra(text)
        }
        println("NOISE|oido-mensaje|TOTAL|$runs|$hits|extra=$extras")
        // Talking or music over the beeps can spoil a letter, which is then
        // dropped rather than misread: most runs still read the whole message.
        assertTrue("$hits of $runs", hits >= 14)
        assertTrue("extra letters $extras", extras <= 3)
    }

    private val sights = mapOf<String, (Random, Double) -> NoiseScenes.Scene>(
        "led100" to { r, _ -> NoiseScenes.ledRoom(r, 100.0, 0.3) },
        "led50" to { r, _ -> NoiseScenes.ledRoom(r, 50.0, 0.3) },
        "exposicion" to { r, _ -> NoiseScenes.slowExposure(r) },
        "gente" to { r, d -> NoiseScenes.peoplePassing(r, d) },
        "pantalla" to { r, d -> NoiseScenes.screenOn(r, d) }
    )

    @Test
    fun sightNoiseWritesNothing() {
        var total = 0
        for ((name, make) in sights) for (seed in 1..4) {
            val text = NoiseScenes.watch(make(Random(seed), 40_000.0), 40_000.0, hintWpm = 8, seed = seed)
            report("vista-ruido", name, seed, text)
            total += letters(text)
        }
        println("NOISE|vista-ruido|TOTAL||$total|")
        assertEquals(0, total)
    }

    @Test
    fun messageIsSeenThroughNoise() {
        var hits = 0
        var runs = 0
        var extras = 0
        for ((name, make) in sights) for (seed in 1..3) {
            val scene = NoiseScenes.withLamp(make(Random(seed), 35_000.0), message, wpm = 8, atMs = 10_000.0)
            val text = NoiseScenes.watch(scene, 35_000.0, hintWpm = 8, seed = seed)
            report("vista-mensaje", name, seed, text)
            runs++
            if (found(text)) hits++
            extras += extra(text)
        }
        println("NOISE|vista-mensaje|TOTAL|$runs|$hits|extra=$extras")
        // People crossing in front as the lamp starts can cost its first dot:
        // a person and a lamp are told apart only once the lamp flashes again.
        assertTrue("$hits of $runs", hits >= 11)
        assertTrue("extra letters $extras", extras <= 5)
    }

    @Test
    fun randomBlinkingWritesNothing() {
        var total = 0
        for (seed in 1..20) {
            val wide = NoiseScenes.randomBlinks(60.0, seed)
            report("ritmo-40a2000ms", "aleatorio", seed, wide)
            val narrow = NoiseScenes.randomBlinks(60.0, seed + 100, minMs = 80.0, maxMs = 700.0)
            report("ritmo-80a700ms", "aleatorio", seed, narrow)
            total += letters(wide) + letters(narrow)
        }
        println("NOISE|ritmo|TOTAL||$total|")
        assertTrue("letters $total", total == 0)
    }
}
