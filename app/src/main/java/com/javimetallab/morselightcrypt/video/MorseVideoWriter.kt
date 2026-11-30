package com.javimetallab.morselightcrypt.video

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Writes an MP4 (H.264 picture, AAC sound) with Android's own encoders
 * (MediaCodec and MediaMuxer): no library, nothing leaves the phone.
 *
 * The picture is a lamp, a big white disc on black, lit in the frames
 * [litFrames] marks. Frames are handed to the encoder as plain bytes, each with
 * its exact time, so the video keeps the Morse timing however fast or slow the
 * encoder is. With [pcm], the beeps go in as the sound track.
 *
 * Only two pictures are ever shown, lit and dark: both are drawn once and
 * copied into every frame.
 */
class MorseVideoWriter(
    private val file: File,
    private val litFrames: BooleanArray,
    private val pcm: PcmStream?,
    private val caption: String,
    private val fps: Int = VideoTimeline.FPS
) {
    private class Sample(val data: ByteArray, val timeUs: Long, val flags: Int)

    /** Writes the whole file; [onProgress] gets 0..1. Cancellable between frames. */
    suspend fun write(onProgress: (Float) -> Unit) {
        val audioShare = if (pcm != null) 0.2f else 0f
        val audio = pcm?.let { stream ->
            encodeAudio(stream) { onProgress(it * audioShare) }
        }
        encodeVideo(audio) { onProgress(audioShare + it * (1 - audioShare)) }
    }

    /**
     * The sound, encoded whole into memory first: AAC at 64 kbit/s is under
     * 5 MB even for the longest video, and having it ready lets the picture
     * pass interleave it with the frames as the muxer likes.
     */
    private suspend fun encodeAudio(
        stream: PcmStream,
        onProgress: (Float) -> Unit
    ): Pair<MediaFormat, List<Sample>> {
        val rate = SAMPLE_RATE
        val format = MediaFormat.createAudioFormat(AUDIO_MIME, rate, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, AUDIO_BITRATE)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, PCM_CHUNK * 2)
        }
        val codec = MediaCodec.createEncoderByType(AUDIO_MIME)
        val samples = ArrayList<Sample>()
        var outputFormat: MediaFormat? = null
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val pcmChunk = ShortArray(PCM_CHUNK)
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            while (true) {
                currentCoroutineContext().ensureActive()
                if (!inputDone) {
                    val index = codec.dequeueInputBuffer(TIMEOUT_US)
                    if (index >= 0) {
                        val input = codec.getInputBuffer(index)!!
                        input.clear()
                        val timeUs = stream.position * 1_000_000L / rate
                        val n = stream.read(pcmChunk, minOf(pcmChunk.size, input.remaining() / 2))
                        if (n == 0) {
                            codec.queueInputBuffer(index, 0, 0, timeUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            input.order(ByteOrder.nativeOrder()).asShortBuffer().put(pcmChunk, 0, n)
                            codec.queueInputBuffer(index, 0, n * 2, timeUs, 0)
                            onProgress(stream.position.toFloat() / stream.totalSamples.coerceAtLeast(1))
                        }
                    }
                }
                val out = codec.dequeueOutputBuffer(info, TIMEOUT_US)
                if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    outputFormat = codec.outputFormat
                } else if (out >= 0) {
                    val buffer = codec.getOutputBuffer(out)!!
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0) {
                        val data = ByteArray(info.size)
                        buffer.position(info.offset)
                        buffer.get(data)
                        samples += Sample(data, info.presentationTimeUs, info.flags)
                    }
                    codec.releaseOutputBuffer(out, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
        } finally {
            runCatching { codec.stop() }
            codec.release()
        }
        return (outputFormat ?: error("no audio format")) to samples
    }

    private suspend fun encodeVideo(
        audio: Pair<MediaFormat, List<Sample>>?,
        onProgress: (Float) -> Unit
    ) {
        val codec = MediaCodec.createEncoderByType(VIDEO_MIME)
        var muxer: MediaMuxer? = null
        var muxing = false
        try {
            val caps = codec.codecInfo.getCapabilitiesForType(VIDEO_MIME)
            val (width, height) = SIZES.firstOrNull { (w, h) -> caps.videoCapabilities?.isSizeSupported(w, h) == true }
                ?: SIZES.first()
            val format = MediaFormat.createVideoFormat(VIDEO_MIME, width, height).apply {
                setInteger(
                    MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
                )
                setInteger(MediaFormat.KEY_BIT_RATE, VIDEO_BITRATE)
                setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                val vbr = MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR
                if (caps.encoderCapabilities?.isBitrateModeSupported(vbr) == true) {
                    setInteger(MediaFormat.KEY_BITRATE_MODE, vbr)
                }
            }
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()

            val lit = picture(width, height, lit = true)
            val dark = picture(width, height, lit = false)

            val mux = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = mux
            var videoTrack = -1
            var audioTrack = -1
            var nextAudio = 0
            val audioInfo = MediaCodec.BufferInfo()
            fun writeAudioUntil(timeUs: Long) {
                val samples = audio?.second ?: return
                while (nextAudio < samples.size && samples[nextAudio].timeUs <= timeUs) {
                    val s = samples[nextAudio++]
                    audioInfo.set(0, s.data.size, s.timeUs, s.flags)
                    mux.writeSampleData(audioTrack, ByteBuffer.wrap(s.data), audioInfo)
                }
            }

            val info = MediaCodec.BufferInfo()
            var nextFrame = 0
            var inputDone = false
            var outputDone = false
            while (!outputDone) {
                currentCoroutineContext().ensureActive()
                if (!inputDone) {
                    val index = codec.dequeueInputBuffer(TIMEOUT_US)
                    if (index >= 0) {
                        val timeUs = VideoTimeline.frameTimeUs(nextFrame, fps)
                        if (nextFrame == litFrames.size) {
                            codec.queueInputBuffer(index, 0, 0, timeUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            val size = fill(codec, index, if (litFrames[nextFrame]) lit else dark, width, height)
                            codec.queueInputBuffer(index, 0, size, timeUs, 0)
                            nextFrame++
                            onProgress(nextFrame.toFloat() / litFrames.size)
                        }
                    }
                }
                // Take whatever is ready; once all is in, wait for the end.
                while (true) {
                    val out = codec.dequeueOutputBuffer(info, if (inputDone) TIMEOUT_US else 0L)
                    if (out == MediaCodec.INFO_TRY_AGAIN_LATER) break
                    if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        videoTrack = mux.addTrack(codec.outputFormat)
                        audio?.let { audioTrack = mux.addTrack(it.first) }
                        mux.start()
                        muxing = true
                        continue
                    }
                    if (out < 0) continue
                    val buffer = codec.getOutputBuffer(out)!!
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0) {
                        check(muxing) { "no video format" }
                        writeAudioUntil(info.presentationTimeUs)
                        buffer.position(info.offset)
                        buffer.limit(info.offset + info.size)
                        mux.writeSampleData(videoTrack, buffer, info)
                    }
                    codec.releaseOutputBuffer(out, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                        outputDone = true
                        break
                    }
                }
            }
            writeAudioUntil(Long.MAX_VALUE)
            mux.stop()
            muxing = false
        } finally {
            runCatching { codec.stop() }
            codec.release()
            muxer?.let { m ->
                if (muxing) runCatching { m.stop() }
                runCatching { m.release() }
            }
        }
    }

    /** Puts [luma] into input buffer [index]; returns the bytes to queue. */
    private fun fill(codec: MediaCodec, index: Int, luma: ByteArray, width: Int, height: Int): Int {
        // Read the size before asking for the image: that invalidates the buffer.
        val capacity = codec.getInputBuffer(index)!!.capacity()
        val image = codec.getInputImage(index)
        if (image != null) {
            val y = image.planes[0]
            Luma.copyPlane(luma, width, height, y.buffer, y.rowStride, y.pixelStride)
            for (p in 1 until image.planes.size) Luma.fillChroma(image.planes[p].buffer)
            return capacity
        }
        // No image view of the buffer: lay it out by the stride the encoder reports.
        val input = codec.getInputBuffer(index)!!
        val inputFormat = codec.inputFormat
        val stride = inputFormat.intOr(MediaFormat.KEY_STRIDE, width)
        val sliceHeight = inputFormat.intOr(MediaFormat.KEY_SLICE_HEIGHT, height)
        val size = minOf(input.capacity(), stride * sliceHeight * 3 / 2)
        input.clear()
        Luma.copyPlane(luma, width, height, input, stride, 1)
        input.limit(size)
        input.position(stride * sliceHeight)
        Luma.fillChroma(input)
        return size
    }

    private fun MediaFormat.intOr(key: String, default: Int): Int =
        if (containsKey(key)) getInteger(key).takeIf { it > 0 } ?: default else default

    /**
     * The lamp, lit or dark, as a brightness plane. A disc rather than the
     * whole frame: plenty for the camera, and less glaring to watch. A faint
     * ring shows where it is while dark; the app's name sits below it.
     */
    private fun picture(width: Int, height: Int, lit: Boolean): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.BLACK)
            val cx = width / 2f
            val cy = height / 2f
            val radius = width * 0.42f
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = width * 0.008f
            paint.color = Color.rgb(48, 48, 48)
            canvas.drawCircle(cx, cy, radius, paint)
            if (lit) {
                paint.style = Paint.Style.FILL
                paint.color = Color.WHITE
                canvas.drawCircle(cx, cy, radius, paint)
            }
            paint.style = Paint.Style.FILL
            paint.color = Color.rgb(128, 128, 128)
            paint.textAlign = Paint.Align.CENTER
            paint.textSize = width * 0.05f
            paint.typeface = Typeface.DEFAULT_BOLD
            canvas.drawText(caption, cx, height * 0.92f, paint)
            val pixels = IntArray(width * height)
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
            return Luma.fromArgb(pixels)
        } finally {
            bitmap.recycle()
        }
    }

    companion object {
        private const val VIDEO_MIME = MediaFormat.MIMETYPE_VIDEO_AVC
        private const val AUDIO_MIME = MediaFormat.MIMETYPE_AUDIO_AAC
        /** Portrait, to fill a phone held upright; smaller ones for weaker encoders. */
        private val SIZES = listOf(720 to 1280, 544 to 960, 352 to 640)
        /** Two flat pictures need little: the encoder rarely gets near it. */
        private const val VIDEO_BITRATE = 1_000_000
        private const val AUDIO_BITRATE = 64_000
        private const val SAMPLE_RATE = com.javimetallab.morselightcrypt.send.ToneSynth.SAMPLE_RATE
        private const val PCM_CHUNK = 2048
        private const val TIMEOUT_US = 10_000L
    }
}
