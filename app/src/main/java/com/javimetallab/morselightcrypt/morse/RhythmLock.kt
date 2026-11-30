package com.javimetallab.morselightcrypt.morse

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * Tells Morse from noise by its rhythm.
 *
 * Any light or sound that comes and goes gives stretches of on and off, and
 * the decoder would make letters of them. Morse has a rhythm that noise does
 * not: two lengths of pulse, dots and dashes three times longer, and pauses of
 * one, three and seven of the same unit, kept at a steady speed.
 *
 * So nothing counts until [LOCK_PULSES] pulses in a row keep that rhythm: then
 * the receiver locks on, and those pulses and what follows are Morse. Once
 * locked, each new stretch is checked against the unit. A flash or a dropout
 * far shorter than a dot is noise on top of the message and is absorbed; a
 * few stretches that do not fit release the lock, and the letters since the
 * trouble began are thrown away. A pause long enough to end a line ends the
 * run too. It locks again only when the rhythm comes back, more readily at
 * the speed it has just read.
 *
 * Stateless: it reads the whole list each time, so it works on recordings
 * that are still growing. A stretch may only be judged once it has ended.
 */
object RhythmLock {

    /**
     * Pulses of light (or tone) in Morse rhythm needed to lock. Six is the
     * shortest that random blinking does not pass by chance in the tests, and
     * short words still have it: "OK" and "TEST" are six pulses.
     */
    const val LOCK_PULSES = 6

    /** Slowest and fastest unit the receiver will lock to, whatever the slider says: 2 to 30 wpm. */
    private const val MIN_UNIT_MS = 40.0
    private const val MAX_UNIT_MS = 600.0

    /** The speed may differ from the expected one by up to this factor either way. */
    private const val SPEED_FACTOR = 2.5

    /**
     * On average, the window's stretches must sit this close to their ideal
     * lengths, as a share of the tolerance. Half the time between readings is
     * what sampling alone gets wrong on average, so that much is not counted.
     * Real Morse sits well inside, random blinking that happens to pass the
     * tolerance spreads all over it.
     */
    private const val MEAN_MISS = 0.2

    /**
     * Once locked, the same measure is averaged over the last few stretches
     * (each new one weighs [MISS_WEIGHT]); above [STEADY_MISS] the rhythm is
     * fraying, and each stretch counts as a misfit until it settles again.
     */
    private const val MISS_WEIGHT = 0.25
    private const val STEADY_MISS = 0.45

    /** A speed measured earlier is matched within this share. */
    private const val KNOWN_SPEED_SHARE = 0.25

    /** Weight left to the older stretches each time a new one is added to the fit. */
    private const val FORGET = 0.93

    /** Once locked, stretches may stray this much more than while locking. */
    private const val LOOSE = 1.3

    /**
     * Misfits needed to release the lock; each fitting pulse takes [FORGIVE]
     * off, each fitting pause half that. An absorbed bit of noise is no
     * misfit, but it counts as a stretch [ABSORBED_MISS] off in the average
     * of how well the rhythm holds: one is tolerated, a string of them is not.
     */
    private const val RELEASE = 2.0
    private const val FORGIVE = 0.5
    private const val ABSORBED_MISS = 1.0

    /** A flash shorter than this share of a unit, inside a pause, is noise. */
    private const val TINY_FLASH = 0.5
    /** A dropout shorter than this share of a unit, inside a flash, is noise. */
    private const val TINY_DROPOUT = 0.4

    /** Pause, in units, that ends a line: a new message or a repeat. */
    const val BREAK_UNITS = 10.5

    /**
     * A run of the recording that keeps Morse rhythm: clean segments
     * [start] (an on-pulse) until [end], exclusive.
     */
    class Span(
        val start: Int,
        val end: Int,
        val unitMs: Double,
        /** Still going on at the end of the recording. */
        val open: Boolean,
        /**
         * What to decode: the run with absorbed noise taken out and, while
         * the end is in doubt, only up to the last letter before the doubt.
         */
        val segments: List<Segment>
    )

    class Result(
        /** Runs in Morse rhythm, oldest first; only the last can be [Span.open]. */
        val spans: List<Span>,
        /** Clean segments before this index will never change their verdict. */
        val settled: Int
    ) {
        val locked: Boolean get() = spans.lastOrNull()?.open == true
    }

    /** Unit and offset of the sender, refined with every stretch that fits. */
    private class Fit(var unit: Double, var offset: Double) {
        // Least squares for: light = n·unit + offset, dark = m·unit − offset.
        private var aa = 0.0
        private var ab = 0.0
        private var bb = 0.0
        private var at = 0.0
        private var bt = 0.0

        fun add(units: Int, on: Boolean, ms: Double, forget: Double = FORGET) {
            val s = if (on) 1.0 else -1.0
            aa = aa * forget + units * units
            ab = ab * forget + units * s
            bb = bb * forget + 1
            at = at * forget + units * ms
            bt = bt * forget + s * ms
        }

        /** Solves the fit; keeps the old values if it is degenerate or implausible. */
        fun solve(): Boolean {
            val det = aa * bb - ab * ab
            if (abs(det) < 1e-9) return false
            val u = (at * bb - ab * bt) / det
            val o = (aa * bt - ab * at) / det
            if (u <= 0 || o < -0.5 * u || o > 0.6 * u) return false
            unit = u
            offset = o
            return true
        }
    }

    /** Units a stretch stands for, or [MISFIT]; long pauses are [BREAK]. */
    private const val MISFIT = -1
    private const val BREAK = 0

    /**
     * How far a stretch of [units] may be from its ideal length: the time
     * resolution of the measurement, plus a share of the unit that grows
     * slowly with the length, as a sender's timing does.
     */
    private fun tolerance(units: Int, fit: Fit, resolutionMs: Double): Double =
        resolutionMs + 0.15 * fit.unit + 0.05 * units * fit.unit

    private fun classify(segment: Segment, fit: Fit, resolutionMs: Double, loose: Double): Int {
        val u = fit.unit
        if (segment.on) {
            val ms = segment.ms - fit.offset
            for (n in intArrayOf(1, 3)) if (abs(ms - n * u) <= tolerance(n, fit, resolutionMs) * loose) return n
            return MISFIT
        }
        val ms = segment.ms + fit.offset
        if (abs(ms - u) <= tolerance(1, fit, resolutionMs) * loose) return 1
        if (abs(ms - 3 * u) <= tolerance(3, fit, resolutionMs) * loose) return 3
        // Word gaps vary the most; anything from well past a letter gap counts.
        val wordFrom = min(7 * u - tolerance(7, fit, resolutionMs) * loose, 4.3 * u)
        if (ms >= wordFrom && ms < BREAK_UNITS * u) return 7
        if (ms >= BREAK_UNITS * u) return BREAK
        return MISFIT
    }

    /**
     * @param clean segments after glitch filtering, alternating, oldest first;
     *   the last one may still be running.
     * @param hintUnitMs unit of the speed on the slider.
     * @param knownUnitMs unit measured from an earlier message, if any.
     * @param resolutionMs time between two readings: a frame or an audio hop.
     */
    fun find(
        clean: List<Segment>,
        hintUnitMs: Double,
        knownUnitMs: Double?,
        resolutionMs: Double
    ): Result {
        val spans = ArrayList<Span>()
        val n = clean.size
        var known = knownUnitMs
        var from = 0
        while (true) {
            // Searching: the first on-pulse from which LOCK_PULSES keep the rhythm.
            var start = -1
            var fit: Fit? = null
            var s = from
            while (s < n) {
                if (!clean[s].on) { s++; continue }
                // The window needs its last pulse ended: a segment after it.
                if (s + 2 * LOCK_PULSES - 1 >= n) return Result(spans, max(from - 1, settledBefore(clean, s)))
                fit = tryLock(clean, s, hintUnitMs, known, resolutionMs)
                if (fit != null) {
                    start = letterStart(clean, s, from, fit, resolutionMs)
                    break
                }
                s++
            }
            if (start < 0 || fit == null) return Result(spans, max(from - 1, settledBefore(clean, n)))

            val run = follow(clean, start, fit, resolutionMs)
            run.span?.let { spans += it }
            // The pause before an open run stays: it says a letter starts there.
            if (run.span?.open == true) return Result(spans, start - 1)
            if (run.span != null) known = fit.unit
            from = run.next
            if (from >= n) return Result(spans, max(from - 1, settledBefore(clean, n)))
        }
    }

    /** A run followed from its start: the span, if anything in it is good, and where to search on. */
    private class Followed(val span: Span?, val next: Int)

    /** Follows the rhythm from [start] until it is lost, a line ends or the recording does. */
    private fun follow(clean: List<Segment>, start: Int, fit: Fit, resolutionMs: Double): Followed {
        val n = clean.size
        val out = ArrayList<Segment>()
        var budget = 0.0
        // The last pause between letters while all was well, in the recording and in [out].
        var boundary = -1
        var outAtBoundary = 0
        // How well the recent stretches fit; the window fitted well to lock.
        var missAverage = MEAN_MISS

        fun closed(end: Int, outSize: Int) =
            Followed(Span(start, end, fit.unit, open = false, segments = out.subList(0, outSize).toList()), end)

        // What stays of a run that lost its rhythm must hold as many pulses as it took to lock.
        fun lost(): Followed =
            if (boundary >= 0 && out.subList(0, outAtBoundary).count { it.on } >= LOCK_PULSES) {
                closed(boundary + 1, outAtBoundary)
            } else Followed(null, start + 1)

        var j = start
        while (j < n) {
            // A tiny flash in a pause, or a dropout in a flash, is noise on top
            // of the message: the stretches around it are joined first, as long
            // as what they make fits and the one after is over.
            var segment = clean[j]
            var last = j
            while (last + 2 < n - 1) {
                val inner = clean[last + 1]
                val tiny = if (inner.on) inner.ms - fit.offset < TINY_FLASH * fit.unit
                else inner.ms + fit.offset < TINY_DROPOUT * fit.unit
                if (!tiny) break
                val joined = Segment(segment.on, segment.ms + inner.ms + clean[last + 2].ms)
                val units = classify(joined, fit, resolutionMs, LOOSE)
                if (units == MISFIT || units == BREAK) break
                segment = joined
                last += 2
                missAverage += (ABSORBED_MISS - missAverage) * MISS_WEIGHT
            }
            val running = last == n - 1

            val units = classify(segment, fit, resolutionMs, LOOSE)
            if (running) {
                // The message is over: a pause long enough to end the line.
                if (!segment.on && units == BREAK) {
                    if (budget > 0) return lost()
                    out += segment
                    return closed(n, out.size)
                }
                // A stretch still going on is judged only once it is already too long to fit.
                val tooLong = segment.on && units == MISFIT && segment.ms > fit.offset + 3 * fit.unit
                if (!tooLong) {
                    out += segment
                    break
                }
            }

            out += segment
            if (units != MISFIT && units != BREAK) {
                missAverage += (minOf(missOf(segment, units, fit, resolutionMs), 1.2) - missAverage) * MISS_WEIGHT
            }
            if (units == MISFIT || (units != BREAK && missAverage > STEADY_MISS)) {
                budget += 1
                if (budget >= RELEASE) return lost()
            } else {
                budget = max(0.0, budget - if (segment.on) FORGIVE else FORGIVE / 2)
                if (units == BREAK) {
                    // A line ends: the run ends with it, if it ended well.
                    return if (budget == 0.0) closed(last + 1, out.size) else lost()
                }
                if (!segment.on && units >= 3 && budget == 0.0) {
                    boundary = last
                    outAtBoundary = out.size
                }
                fit.add(units, segment.on, segment.ms)
                fit.solve()
            }
            j = last + 1
        }

        // Still locked at the end. While in doubt, only the part before the doubt shows.
        val shown = if (budget == 0.0) out.toList() else out.subList(0, if (boundary >= 0) outAtBoundary else 0).toList()
        return Followed(Span(start, n, fit.unit, open = true, segments = shown), n)
    }

    /**
     * Where the locked run really starts. The window may have begun after the
     * first letters (their first dots were all alike, so it could not lock
     * there): back over the stretches before it, letter by letter, while they
     * fit, to a pause that is clearly not inside a letter. Where something
     * does not fit, the run starts at the next whole letter after it.
     */
    private fun letterStart(clean: List<Segment>, s: Int, from: Int, fit: Fit, resolutionMs: Double): Int {
        var trusted = -1
        fun fallback() = if (trusted >= 0) trusted else nextLetter(clean, s, fit, resolutionMs)
        var k = s - 1
        var pulses = 0
        while (true) {
            // Back at the end of an earlier run: a letter starts after it. At the
            // very start of the recording, the first light may have been cut short.
            if (k < from) return if (k >= 0) k + 1 else fallback()
            // The recording began in the dark here: whatever its length, a letter starts after it.
            if (k == 0) return 1
            val gap = classify(clean[k], fit, resolutionMs, 1.0)
            if (gap == BREAK) return k + 1
            if (gap == MISFIT) {
                // Longer than a pause inside a letter, though it fits nothing: still a start.
                val longer = clean[k].ms + fit.offset > fit.unit + tolerance(1, fit, resolutionMs)
                return if (longer) k + 1 else fallback()
            }
            if (gap >= 3) trusted = k + 1
            // Not further back than the receiver keeps before a window.
            if (++pulses >= MARGIN_PULSES - 1 || k - 1 < from) return fallback()
            if (classify(clean[k - 1], fit, resolutionMs, 1.0) == MISFIT) return fallback()
            k -= 2
        }
    }

    /** The first on-pulse after a pause between letters, from [s] on. */
    private fun nextLetter(clean: List<Segment>, s: Int, fit: Fit, resolutionMs: Double): Int {
        var k = s + 1
        while (k + 1 < clean.size) {
            val units = classify(clean[k], fit, resolutionMs, 1.0)
            if (!clean[k].on && (units >= 3 || units == BREAK)) return k + 1
            k += 2
        }
        return s
    }

    /**
     * Before [index] nothing can lock any more, but a lock found later may
     * reach back to the start of its letter: a margin of [MARGIN_PULSES]
     * stays, starting at a pause.
     */
    private fun settledBefore(clean: List<Segment>, index: Int): Int {
        var settled = max(0, index - 2 * MARGIN_PULSES)
        if (settled < clean.size && clean[settled].on) settled--
        return max(0, settled)
    }

    /** More pulses than the longest letter: SOS sent as one, nine. */
    private const val MARGIN_PULSES = 10

    /** How far [segment] is from [units] long, beyond what sampling explains, as a share of the tolerance. */
    private fun missOf(segment: Segment, units: Int, fit: Fit, resolutionMs: Double): Double {
        val ideal = if (segment.on) units * fit.unit + fit.offset else units * fit.unit - fit.offset
        val sampling = resolutionMs / 2
        return max(0.0, abs(segment.ms - ideal) - sampling) / (tolerance(units, fit, resolutionMs) - sampling)
    }

    private fun tryLock(
        clean: List<Segment>,
        s: Int,
        hintUnitMs: Double,
        knownUnitMs: Double?,
        resolutionMs: Double
    ): Fit? {
        val ons = DoubleArray(LOCK_PULSES) { clean[s + 2 * it].ms }
        val fit = firstGuess(ons, knownUnitMs) ?: return null

        // Two rounds: name each stretch with the guess, then fit the unit to all of them.
        val window = clean.subList(s, s + 2 * LOCK_PULSES - 1)
        repeat(2) {
            val refined = Fit(fit.unit, fit.offset)
            for (segment in window) {
                val units = nearest(segment, fit) ?: return null
                refined.add(units, segment.on, segment.ms, forget = 1.0)
            }
            if (!refined.solve()) return null
            fit.unit = refined.unit
            fit.offset = refined.offset
        }

        val u = fit.unit
        val known = knownUnitMs != null && abs(u - knownUnitMs) <= knownUnitMs * KNOWN_SPEED_SHARE
        if (u < MIN_UNIT_MS || u > MAX_UNIT_MS) return null
        if (!known && (u < hintUnitMs / SPEED_FACTOR || u > hintUnitMs * SPEED_FACTOR)) return null

        // Every stretch in the window close to its ideal length, and most of them very close.
        val letters = StringBuilder()
        val letter = StringBuilder()
        var miss = 0.0
        var letterGaps = 0
        for (segment in window) {
            val units = classify(segment, fit, resolutionMs, 1.0)
            if (units == MISFIT || units == BREAK) return null
            val ideal = if (segment.on) units * u + fit.offset else units * u - fit.offset
            miss += missOf(segment, units, fit, resolutionMs)
            if (segment.on) letter.append(if (units == 1) '.' else '-')
            else if (units >= 3) {
                letters.append(MorseCode.decodeLetter(letter.toString()))
                letter.clear()
                letterGaps++
            }
        }
        if (miss / window.size > MEAN_MISS) return null
        // Letters are short: six pulses always hold a pause between two of them.
        // Steady blinking, all alike and evenly spaced, has none.
        if (letterGaps == 0) return null
        // Both kinds of pulse, unless the speed is already known.
        val kinds = (0 until LOCK_PULSES).map { classify(window[2 * it], fit, resolutionMs, 1.0) }.toSet()
        if (kinds.size < 2 && !known) return null
        // Whole letters must be real ones.
        if (letters.contains(MorseCode.UNKNOWN)) return null

        // Ready to follow: the fit starts from the window.
        val follow = Fit(fit.unit, fit.offset)
        for (segment in window) follow.add(classify(segment, fit, resolutionMs, 1.0), segment.on, segment.ms)
        follow.solve()
        return follow
    }

    /** Unit and offset from the pulse lengths alone, or null if they are not dots and dashes. */
    private fun firstGuess(ons: DoubleArray, knownUnitMs: Double?): Fit? {
        val shortest = ons.min()
        val longest = ons.max()
        if (shortest <= 0) return null
        if (longest / shortest >= 1.8) {
            // Two clusters on a log scale.
            var split = kotlin.math.sqrt(shortest * longest)
            repeat(6) {
                val low = ons.filter { it < split }
                val high = ons.filter { it >= split }
                if (low.isEmpty() || high.isEmpty()) return null
                split = kotlin.math.exp((low.sumOf { ln(it) } / low.size + high.sumOf { ln(it) } / high.size) / 2)
            }
            val dot = ons.filter { it < split }.sorted().let { it[it.size / 2] }
            val dash = ons.filter { it >= split }.sorted().let { it[it.size / 2] }
            val ratio = dash / dot
            if (ratio < 1.8 || ratio > 5.5) return null
            val unit = (dash - dot) / 2
            return Fit(unit, dot - unit)
        }
        // One cluster: only with a speed already measured.
        if (knownUnitMs == null) return null
        val mean = ons.average()
        val units = if (mean > 2 * knownUnitMs) 3 else 1
        if (abs(mean / units - knownUnitMs) > knownUnitMs * KNOWN_SPEED_SHARE) return null
        return Fit(knownUnitMs, 0.0)
    }

    /** The ideal length a stretch is closest to, in units, or null for a pause too long for a window. */
    private fun nearest(segment: Segment, fit: Fit): Int? {
        val u = fit.unit
        return if (segment.on) {
            if ((segment.ms - fit.offset) / u < 2.0) 1 else 3
        } else {
            val units = (segment.ms + fit.offset) / u
            when {
                units < 2.0 -> 1
                units < 5.0 -> 3
                units < BREAK_UNITS -> 7
                else -> null
            }
        }
    }
}
