package com.javimetallab.morselightcrypt.send

import android.app.Application
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.javimetallab.morselightcrypt.BuildConfig
import com.javimetallab.morselightcrypt.R
import com.javimetallab.morselightcrypt.crypto.SecretCodec
import com.javimetallab.morselightcrypt.morse.MorseCode
import com.javimetallab.morselightcrypt.morse.MorseTiming
import com.javimetallab.morselightcrypt.morse.Pulse
import com.javimetallab.morselightcrypt.video.VideoExport
import com.javimetallab.morselightcrypt.video.VideoTimeline
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Sends a message by torch, by beeps or both at once. The encrypted tab uses its own instance and
 * starts it with `encrypted = true`: the message is then encrypted with
 * [password] first and what goes out by light is the ciphertext.
 */
class SendViewModel(app: Application) : AndroidViewModel(app) {

    private val torch = Torch(app)
    private val beeper = Beeper()
    private var job: Job? = null

    val hasFlash: Boolean get() = torch.isAvailable

    var text by mutableStateOf("")
    var repeat by mutableStateOf(false)
    /** Kept in memory only, never written anywhere. */
    var password by mutableStateOf("")

    /** What is being flashed when encrypted; a new salt makes it differ each time. */
    var cipherText by mutableStateOf("")
        private set
    var encrypting by mutableStateOf(false)
        private set

    var sending by mutableStateOf(false)
        private set
    /** The text going out by light, normalized; [currentIndex] points into it. */
    var outgoing by mutableStateOf("")
        private set
    /** Letter going out, as an index into [outgoing]; -1 when idle. */
    var currentIndex by mutableIntStateOf(-1)
        private set
    /** Mirrors the torch, so the screen can show it too. */
    var lit by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    fun start(wpm: Int, encrypted: Boolean, light: Boolean, sound: Boolean) {
        val app = getApplication<Application>()
        val useLight = light && hasFlash
        if (!useLight && !sound) {
            error = app.getString(R.string.choose_light_or_sound)
            return
        }
        if (encrypted && password.isEmpty()) {
            error = app.getString(R.string.password_missing)
            return
        }
        if (MorseTiming.schedule(text).isEmpty()) {
            error = app.getString(R.string.nothing_to_send)
            return
        }
        error = null
        job?.cancel()
        job = viewModelScope.launch {
            sending = true
            val unitMs = MorseTiming.unitMs(wpm)
            try {
                val message = if (encrypted) {
                    encrypting = true
                    // Key stretching takes about a second: off the main thread.
                    val (plain, key) = text to password
                    val started = System.nanoTime()
                    withContext(Dispatchers.Default) { SecretCodec.encrypt(plain, key) }
                        .also { cipherText = it; encrypting = false }
                        .also {
                            if (BuildConfig.DEBUG) {
                                Log.d("MorseLight", "encrypt took ${(System.nanoTime() - started) / 1_000_000} ms")
                            }
                        }
                } else {
                    text
                }
                outgoing = MorseCode.normalize(message)
                val pulses = MorseTiming.schedule(outgoing)
                do {
                    val show = { pulse: Pulse ->
                        lit = pulse.on
                        currentIndex = pulse.charIndex
                    }
                    // Both at once when both are chosen; the screen follows the torch then.
                    coroutineScope {
                        if (useLight) launch { torch.play(pulses, unitMs, show) }
                        if (sound) launch { beeper.play(pulses, unitMs, if (useLight) ({}) else show) }
                    }
                    lit = false
                    // A long gap between repeats: the receiver puts each on its own line.
                    if (repeat) delay(unitMs * MorseTiming.MESSAGE_GAP)
                } while (repeat && isActive)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = getApplication<Application>()
                    .getString(R.string.send_error, e.message ?: e.javaClass.simpleName)
            } finally {
                encrypting = false
                sending = false
                lit = false
                currentIndex = -1
            }
        }
    }

    fun stop() {
        job?.cancel()
    }

    // --- Video export ---------------------------------------------------------

    private var exportJob: Job? = null

    var exporting by mutableStateOf(false)
        private set
    /** Deriving the key before a video, which takes about a second. */
    var exportEncrypting by mutableStateOf(false)
        private set
    /** 0..1 while the video is being made. */
    var exportProgress by mutableFloatStateOf(0f)
        private set
    /** A finished video waiting for the share sheet; see [videoShared]. */
    var videoToShare by mutableStateOf<File?>(null)
        private set

    /**
     * Makes a video of the message at [wpm], the torch's own speed, so that the
     * app's receiver can read it from another screen. With [encrypted], what
     * the video carries is the ciphertext, made with [password] like the
     * Encrypt tab does.
     */
    fun exportVideo(wpm: Int, encrypted: Boolean, light: Boolean, sound: Boolean, copies: Int) {
        val app = getApplication<Application>()
        if (!light && !sound) {
            error = app.getString(R.string.choose_light_or_sound)
            return
        }
        if (encrypted && password.isEmpty()) {
            error = app.getString(R.string.password_missing)
            return
        }
        if (MorseTiming.schedule(text).isEmpty()) {
            error = app.getString(R.string.nothing_to_send)
            return
        }
        error = null
        exportJob?.cancel()
        videoToShare = null
        exportJob = viewModelScope.launch {
            exporting = true
            exportProgress = 0f
            val unitMs = MorseTiming.unitMs(wpm)
            try {
                val message = if (encrypted) {
                    exportEncrypting = true
                    val (plain, key) = text to password
                    withContext(Dispatchers.Default) { SecretCodec.encrypt(plain, key) }
                        .also { cipherText = it; exportEncrypting = false }
                } else {
                    text
                }
                val outgoing = MorseCode.normalize(message)
                val pulses = MorseTiming.schedule(outgoing)
                if (VideoTimeline.durationMs(pulses, unitMs, copies) > VideoTimeline.MAX_DURATION_MS) {
                    error = app.resources.getQuantityString(
                        R.plurals.video_too_long, VideoTimeline.MAX_MINUTES, VideoTimeline.MAX_MINUTES
                    )
                    return@launch
                }
                val create: suspend () -> File = {
                    VideoExport.create(
                        context = app,
                        message = outgoing,
                        unitMs = unitMs,
                        copies = copies,
                        light = light,
                        sound = sound,
                        caption = app.getString(R.string.app_name)
                    ) { progress ->
                        // Per frame is far more often than a progress bar can show.
                        if (progress - exportProgress >= 0.01f || progress >= 1f) exportProgress = progress
                    }
                }
                // The hardware encoder sometimes refuses to start when the phone is
                // busy; a second go usually works, so one silent retry first.
                videoToShare = try {
                    create()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (BuildConfig.DEBUG) Log.w("MorseLight", "video export failed, retrying", e)
                    exportProgress = 0f
                    create()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (BuildConfig.DEBUG) Log.w("MorseLight", "video export failed", e)
                // The raw exception is technical and in English; the user only
                // needs to know it failed and can try again.
                error = app.getString(R.string.video_error)
            } finally {
                exportEncrypting = false
                exporting = false
            }
        }
    }

    fun cancelExport() {
        exportJob?.cancel()
        videoToShare = null
    }

    /** The share sheet is open: nothing more to hand over. */
    fun videoShared() {
        videoToShare = null
    }
}
