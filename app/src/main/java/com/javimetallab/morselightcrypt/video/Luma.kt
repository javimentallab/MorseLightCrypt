package com.javimetallab.morselightcrypt.video

import java.nio.ByteBuffer

/**
 * The video's pictures are grey only (black, white and grey letters), so in
 * YUV 4:2:0 they are just the brightness plane: both colour planes stay at the
 * neutral 128. That makes them the same in every 4:2:0 layout an encoder may
 * ask for, planar or interleaved. Plain Kotlin, no Android.
 */
object Luma {

    const val NEUTRAL_CHROMA: Byte = 128.toByte()

    /** Video ("limited") range, BT.601, which encoders assume: black 16, white 235. */
    fun of(argb: Int): Int {
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val b = argb and 0xFF
        return 16 + (65_738 * r + 129_057 * g + 25_064 * b + 128_000) / 256_000
    }

    fun fromArgb(pixels: IntArray): ByteArray = ByteArray(pixels.size) { of(pixels[it]).toByte() }

    /**
     * Copies a [width]×[height] brightness plane into [dst], which an encoder
     * laid out with [rowStride] bytes per row and [pixelStride] bytes per pixel.
     */
    fun copyPlane(src: ByteArray, width: Int, height: Int, dst: ByteBuffer, rowStride: Int, pixelStride: Int) {
        val base = dst.position()
        if (pixelStride == 1) {
            for (y in 0 until height) {
                dst.position(base + y * rowStride)
                dst.put(src, y * width, width)
            }
        } else {
            for (y in 0 until height) {
                val row = base + y * rowStride
                for (x in 0 until width) dst.put(row + x * pixelStride, src[y * width + x])
            }
        }
    }

    /** Fills what is left of [dst] with neutral colour. */
    fun fillChroma(dst: ByteBuffer) {
        val block = ByteArray(minOf(dst.remaining(), 4096)) { NEUTRAL_CHROMA }
        while (dst.hasRemaining()) dst.put(block, 0, minOf(block.size, dst.remaining()))
    }
}
