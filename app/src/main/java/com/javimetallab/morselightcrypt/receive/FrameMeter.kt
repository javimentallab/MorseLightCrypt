package com.javimetallab.morselightcrypt.receive

import androidx.camera.core.ImageProxy
import kotlin.math.max
import kotlin.math.min

/** Side of the measured square, as a fraction of the frame's short side. */
const val ROI_FRACTION = 0.5f

/** Side of the blocks the square is cut into, in camera pixels. */
private const val BLOCK = 8

/**
 * Brightness of whatever is blinking inside the centre square of the frame.
 *
 * The square is cut into 8×8 blocks and each block's mean brightness is
 * followed. Blocks, not pixels, so that a phone held by hand works: a tremor of
 * a few pixels barely changes a block's mean, while a lamp switching on changes
 * its block a lot.
 *
 * It does not look for the brightest blocks: a lit monitor or a window in the
 * square would outshine a dim lamp and hide it. Instead it remembers, for every
 * block, the darkest and brightest value seen lately, and measures the blocks
 * that swing the most: those within half of the strongest swing. A blinking
 * light swings; a steady bright screen, however bright, does not; and edges
 * shaken by the hand swing far less than a lamp.
 *
 * Other things swing too: a television, people walking by, light from a
 * window as clouds pass. A lamp sending Morse differs in how: it jumps from
 * dark to lit within a frame, over and over, and sits at one of the two in
 * between. So each block is also scored by how often lately it jumped across
 * most of its swing ([switches]) and by how much of the time it spends in
 * between its darkest and brightest ([between]). Once some block has jumped,
 * the blocks within half of the best score are measured instead: the lamp,
 * not the screen beside it.
 *
 * Until some block swings clearly ([minSwing]), there is no light to follow
 * and it reports the plain mean of the square, which holds steady.
 *
 * Each block's memory fades slowly, over tens of seconds, so that a pause in
 * the message does not make it forget where the lamp is.
 *
 * It also tells a moving phone from a blinking light. When a lamp switches,
 * the blocks it reaches all brighten (or all darken) together; when the phone
 * moves, edges slide across the square and some blocks brighten while others
 * darken in the same frame. A little of that is a hand holding the phone: it is
 * tolerated and only reported as [Reading.shaky]. A lot of it is the phone being
 * moved: the reading is marked unsteady, the memory is wiped, and it stays
 * unsteady until the picture has been still for a moment.
 *
 * Not thread-safe: feed it from the camera's analysis thread only.
 */
class LightMeter(
    private val roiFraction: Float = ROI_FRACTION,
    /** How fast each block's memory fades, per frame. */
    private val drift: Float = 0.003f,
    /** Swing below which a block is just sensor noise. */
    private val minSwing: Int = 24,
    /** Change between frames that counts a block as having moved. */
    private val motionStep: Int = 24,
    /** Share of blocks brightening AND darkening at once that is a shaky hand. */
    private val shakeShare: Float = 0.015f,
    /** Share of blocks brightening AND darkening at once that is the phone moving. */
    private val motionShare: Float = 0.08f,
    /** Still frames needed after motion before readings count again. */
    private val settleFrames: Int = 15,
    /** Frames a shake keeps being reported, so the warning does not flicker. */
    private val shakeHoldFrames: Int = 20
) {
    /**
     * [level] is meaningless while not [steady]: the phone is moving.
     * [shaky]: the hand trembles, still readable, worth a warning.
     * [motion]: share of blocks that moved both ways this frame, for tuning.
     * [regrouped]: the level now comes from other blocks than in the last
     * frame, so it cannot be compared with the levels before: say, a lamp
     * just started blinking and is measured from now on, not the room.
     * [history] then holds what the new blocks measured in the frames before
     * (oldest first, up to a second), so its first flashes are not lost: a
     * lamp is only told from a person walking by once it has flashed again.
     */
    data class Reading(
        val level: Float,
        val steady: Boolean,
        val shaky: Boolean = false,
        val motion: Float = 0f,
        val regrouped: Boolean = false,
        val history: FloatArray? = null
    )

    private var values = IntArray(0)
    private var previous = IntArray(0)
    private var low = FloatArray(0)
    private var high = FloatArray(0)
    private var unsettled = 0
    private var shakeHeld = 0
    /** Per block: recent jumps across most of its swing, slowly forgotten. */
    private var switches = FloatArray(0)
    /** Per block: how far between its two levels it usually sits, 0 (at one) to 0.5. */
    private var between = FloatArray(0)
    /** The blocks of the last [HISTORY] frames, oldest first. */
    private val history = ArrayDeque<IntArray>()
    /** Blocks measured in the last frame, and how many. */
    private var measuredLast = BooleanArray(0)
    private var measuredCount = 0

    fun measure(image: ImageProxy): Reading {
        val plane = image.planes[0]
        val buffer = plane.buffer
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride

        val blocks = (min(image.width, image.height) * roiFraction).toInt() / BLOCK
        val side = blocks * BLOCK
        val x0 = (image.width - side) / 2
        val y0 = (image.height - side) / 2
        val count = blocks * blocks
        if (values.size != count) values = IntArray(count)

        // Each block's mean, from every other pixel in both directions.
        var i = 0
        for (by in 0 until blocks) {
            for (bx in 0 until blocks) {
                var sum = 0
                for (dy in 0 until BLOCK step 2) {
                    val row = (y0 + by * BLOCK + dy) * rowStride
                    for (dx in 0 until BLOCK step 2) {
                        sum += buffer.get(row + (x0 + bx * BLOCK + dx) * pixelStride).toInt() and 0xFF
                    }
                }
                values[i++] = sum / ((BLOCK / 2) * (BLOCK / 2))
            }
        }
        return update(values)
    }

    /** Forgets every block's history, for when the exposure has changed. */
    fun reset() {
        low = FloatArray(0)
        high = FloatArray(0)
        previous = IntArray(0)
        switches = FloatArray(0)
        between = FloatArray(0)
        measuredLast = BooleanArray(0)
        measuredCount = 0
        history.clear()
    }

    /** One frame of block values; returns the level of the swinging ones. */
    internal fun update(blocks: IntArray): Reading {
        val n = blocks.size
        val motion = if (previous.size == n) motionShare(blocks) else 0f
        val moved = motion >= motionShare
        val before = previous
        previous = blocks.copyOf()
        if (moved || before.size != n) history.clear() else {
            history.addLast(before)
            if (history.size > HISTORY) history.removeFirst()
        }

        if (low.size != n || moved) {
            low = FloatArray(n) { blocks[it].toFloat() }
            high = FloatArray(n) { blocks[it].toFloat() }
            switches = FloatArray(n)
            between = FloatArray(n)
        }
        if (moved) unsettled = settleFrames else if (unsettled > 0) unsettled--
        if (motion >= shakeShare) shakeHeld = shakeHoldFrames else if (shakeHeld > 0) shakeHeld--

        var strongest = 0f
        for (i in 0 until n) {
            val v = blocks[i].toFloat()
            high[i] = if (v > high[i]) v else high[i] - (high[i] - v) * drift
            low[i] = if (v < low[i]) v else low[i] + (v - low[i]) * drift
            strongest = max(strongest, high[i] - low[i])
        }

        // How each block swings: sharp jumps between two levels, or anything else.
        var best = 0f
        val scores = FloatArray(n)
        for (i in 0 until n) {
            val swing = high[i] - low[i]
            if (swing >= minSwing) {
                val v = blocks[i]
                val d = minOf(v - low[i], high[i] - v) / swing
                between[i] += (d - between[i]) * BETWEEN_RATE
                if (before.size == n && kotlin.math.abs(v - before[i]) >= swing * JUMP_SHARE) switches[i] += 1f
            }
            switches[i] *= SWITCH_KEEP
            // Squared swing: a lamp's full jumps outweigh many small flickers.
            scores[i] = swing * swing * max(0f, 1 - BETWEEN_WEIGHT * between[i]) * min(switches[i], SWITCH_CAP) / SWITCH_CAP
            best = max(best, scores[i])
        }

        // Nothing blinks yet: the whole square. Otherwise the blocks that
        // swing at least half as much as the strongest one or, once something
        // jumps like a lamp, those scoring at least half the best.
        val cut = if (strongest < minSwing) 0f else strongest / 2
        val byScore = strongest >= minSwing && best > 0f

        var sum = 0L
        var count = 0
        var common = 0
        val same = measuredLast.size == n
        if (!same) measuredLast = BooleanArray(n)
        for (i in 0 until n) {
            // A block measured last frame stays in down to a quarter of the best,
            // so the rows of one lamp, read a little apart, do not take turns.
            val bar = if (same && measuredLast[i]) best / 4 else best / 2
            val measured = if (byScore) scores[i] >= bar else high[i] - low[i] >= cut
            if (measured) {
                sum += blocks[i]
                count++
                if (same && measuredLast[i]) common++
            }
            measuredLast[i] = measured
        }
        // A third or more of the blocks not measured last frame: the level jumped
        // for that reason alone. Dropping some of the same blocks, or adding a
        // few, is no regrouping.
        val regrouped = same && measuredCount > 0 && count > 0 && (count - common) * 3 >= count
        measuredCount = count
        val level = if (count == 0) 0f else sum.toFloat() / count
        val past = if (regrouped) FloatArray(history.size) { f ->
            val frame = history[f]
            var total = 0L
            for (i in 0 until n) if (measuredLast[i]) total += frame[i]
            total.toFloat() / count
        } else null
        return Reading(
            level, steady = unsettled == 0, shaky = shakeHeld > 0, motion = motion,
            regrouped = regrouped, history = past
        )
    }

    /**
     * Share of blocks that both brightened and darkened past [motionStep], the
     * smaller side, counted row by row.
     *
     * Moving edges brighten about as many blocks as they darken. A light
     * filling the room brightens most blocks, and the camera's local tone
     * mapping then darkens a few others: lopsided, so it does not count.
     *
     * LED lighting flickers at 100 Hz and the sensor reads the rows one after
     * another, so it shows as bands: whole rows brighten while others darken.
     * Counted per row, where all blocks change alike, that is not motion; a
     * moving phone mixes both within every row.
     */
    private fun motionShare(blocks: IntArray): Float {
        val side = kotlin.math.sqrt(blocks.size.toDouble()).toInt()
        val rows = if (side * side == blocks.size) side else 1
        val width = blocks.size / rows
        var brighter = 0
        var darker = 0
        var mixed = 0
        for (r in 0 until rows) {
            var up = 0
            var down = 0
            for (i in r * width until (r + 1) * width) {
                val step = blocks[i] - previous[i]
                if (step > motionStep) up++ else if (step < -motionStep) down++
            }
            brighter += up
            darker += down
            mixed += min(up, down)
        }
        val fewer = min(brighter, darker)
        if (fewer * MOTION_BALANCE < max(brighter, darker)) return 0f
        return mixed.toFloat() / blocks.size
    }

    private companion object {
        /** One side may outnumber the other at most this much for it to be motion. */
        const val MOTION_BALANCE = 3
        /** Frames kept to measure anew when the measured blocks change: a second at 30 fps. */
        const val HISTORY = 30
        /** A change of this share of a block's swing within one frame is a jump. */
        const val JUMP_SHARE = 0.5f
        /** Jumps fade with a time constant of 1.5 s at 30 fps. */
        const val SWITCH_KEEP = 1f - 1f / 45f
        /** Past this many recent jumps a block blinks fast enough: flicker gets no more credit. */
        const val SWITCH_CAP = 4f
        /** How fast [between] follows, per frame: about two seconds. */
        const val BETWEEN_RATE = 0.02f
        /** A block that sits a quarter of the way between its levels on average scores nothing. */
        const val BETWEEN_WEIGHT = 4f
    }
}
