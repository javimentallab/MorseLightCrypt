package com.javimetallab.morselightcrypt.video

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.javimetallab.morselightcrypt.morse.MorseTiming
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Makes the video of a message and hands it to Android's share sheet.
 *
 * The file goes to the app's cache, which needs no permission and no backup
 * covers, and is shared through a [FileProvider] link that only the chosen
 * app may read. Only the latest video is kept: it is deleted when the next one
 * is made or the app starts afresh.
 */
object VideoExport {

    private const val DIR = "videos"
    private const val MIME = "video/mp4"

    private fun directory(context: Context) = File(context.cacheDir, DIR)

    /** Deletes the videos made before. Quick, but disk work: not on the main thread. */
    fun clear(context: Context) {
        directory(context).listFiles()?.forEach { it.delete() }
    }

    /**
     * The video of [message] (what goes out by light: the text or its
     * ciphertext) at [unitMs] per unit, [copies] times over, with the light
     * blinking when [light] and beeping when [sound].
     */
    suspend fun create(
        context: Context,
        message: String,
        unitMs: Long,
        copies: Int,
        light: Boolean,
        sound: Boolean,
        caption: String,
        onProgress: (Float) -> Unit
    ): File = withContext(Dispatchers.Default) {
        val stretches = VideoTimeline.stretches(MorseTiming.schedule(message), unitMs, copies)
        val frames = if (light) {
            VideoTimeline.litFrames(stretches)
        } else {
            // Sound only: the lamp stays dark all along.
            BooleanArray(VideoTimeline.frameCount(VideoTimeline.durationMs(stretches)))
        }
        val pcm = if (sound) PcmStream(stretches) else null

        clear(context)
        val dir = directory(context).apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date())
        val file = File(dir, "MorseLightCrypt-$stamp.mp4")
        try {
            MorseVideoWriter(file, frames, pcm, caption).write(onProgress)
        } catch (t: Throwable) {
            file.delete()
            throw t
        }
        file
    }

    /** The share sheet for [file], letting whichever app is picked read it. */
    fun shareIntent(context: Context, file: File, title: String): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.videos", file)
        val send = Intent(Intent.ACTION_SEND)
            .setType(MIME)
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // The grant reaches the picked app through the chooser only via ClipData.
        send.clipData = ClipData.newRawUri(null, uri)
        return Intent.createChooser(send, title)
    }
}
