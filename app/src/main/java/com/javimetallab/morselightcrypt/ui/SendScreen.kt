package com.javimetallab.morselightcrypt.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.withResumed
import com.javimetallab.morselightcrypt.R
import com.javimetallab.morselightcrypt.crypto.SecretCodec
import com.javimetallab.morselightcrypt.morse.MorseCode
import com.javimetallab.morselightcrypt.morse.MorseTiming
import com.javimetallab.morselightcrypt.send.SendViewModel
import com.javimetallab.morselightcrypt.video.VideoExport
import com.javimetallab.morselightcrypt.video.VideoTimeline

/**
 * Types a message and sends it by torch, by beeps or both. With [encrypted] the message
 * is encrypted with a password first and the ciphertext is what gets flashed.
 */
@Composable
fun SendScreen(
    model: SendViewModel,
    encrypted: Boolean,
    wpm: Int,
    onWpmChange: (Int) -> Unit,
    light: Boolean,
    onLightChange: (Boolean) -> Unit,
    sound: Boolean,
    onSoundChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    // Leaving the tab ends the transmission: the receiver tabs need the camera
    // and the torch belongs to it.
    // A video being made is dropped too: its share sheet would pop up on another tab.
    DisposableEffect(model) {
        onDispose {
            model.stop()
            model.cancelExport()
        }
    }
    if (model.sending || model.exporting) KeepScreenOn()
    ShareVideo(model)

    Column(
        modifier
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (encrypted) {
            PasswordField(
                value = model.password,
                onValueChange = { model.password = it },
                enabled = !model.sending,
                modifier = Modifier.fillMaxWidth()
            )
        }

        OutlinedTextField(
            value = model.text,
            onValueChange = { model.text = it },
            label = { Text(stringResource(R.string.message)) },
            minLines = 3,
            enabled = !model.sending,
            modifier = Modifier.fillMaxWidth()
        )

        // Always laid out, blank when there is nothing to say, so the buttons
        // below do not jump the moment the first letter is typed.
        Text(
            text = when {
                model.text.isBlank() -> ""
                encrypted -> {
                    stringResource(R.string.encrypted_length, SecretCodec.encryptedLength(model.text))
                }
                else -> {
                    val units = MorseTiming.schedule(model.text).sumOf { it.units }
                    val seconds = (units * MorseTiming.unitMs(wpm) + 999) / 1000
                    stringResource(R.string.send_duration, seconds)
                }
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        SpeedSlider(
            label = R.string.speed_label,
            wpm = wpm,
            onWpmChange = onWpmChange,
            enabled = !model.sending
        )

        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(
                checked = light && model.hasFlash,
                onCheckedChange = onLightChange,
                enabled = !model.sending && model.hasFlash
            )
            Text(stringResource(R.string.by_light))
            Spacer(Modifier.width(16.dp))
            Checkbox(
                checked = sound,
                onCheckedChange = onSoundChange,
                enabled = !model.sending
            )
            Text(stringResource(R.string.by_sound))
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(
                checked = model.repeat,
                onCheckedChange = { model.repeat = it },
                enabled = !model.sending
            )
            Text(stringResource(R.string.repeat))
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Button(
                onClick = { if (model.sending) model.stop() else model.start(wpm, encrypted, light, sound) },
                enabled = model.sending || (!model.exporting && ((light && model.hasFlash) || sound)),
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    stringResource(
                        when {
                            model.encrypting -> R.string.encrypting
                            model.sending -> R.string.stop
                            encrypted -> R.string.encrypt_and_send
                            else -> R.string.send
                        }
                    )
                )
            }
            Lamp(lit = model.lit)
        }

        ExportVideo(model, encrypted, wpm, light, sound)

        if (!model.hasFlash) {
            Text(stringResource(R.string.no_flash), color = MaterialTheme.colorScheme.error)
        }
        model.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }

        Progress(model, encrypted)

        PrivacyPolicy()
    }
}

/** What goes out, with the letter being flashed highlighted. */
@Composable
private fun Progress(model: SendViewModel, encrypted: Boolean) {
    val outgoing = model.outgoing
    val index = model.currentIndex
    val highlight = SpanStyle(background = MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when {
                model.sending && outgoing.isNotEmpty() && index in outgoing.indices -> {
                    Text(
                        buildAnnotatedString {
                            append(outgoing.substring(0, index))
                            withStyle(highlight) { append(outgoing[index]) }
                            append(outgoing.substring(index + 1))
                        },
                        style = MorseStyle
                    )
                    Text(
                        "${outgoing[index]}  ${MorseCode.codeOf(outgoing[index]).orEmpty()}",
                        style = MaterialTheme.typography.headlineMedium
                    )
                }

                encrypted && model.cipherText.isNotEmpty() -> {
                    Text(stringResource(R.string.last_ciphertext), style = MaterialTheme.typography.labelMedium)
                    SelectionContainer { Text(model.cipherText, style = MorseStyle) }
                }

                !encrypted && model.text.isNotBlank() -> {
                    Text(MorseCode.toMorse(model.text), style = MorseStyle)
                }

                else -> Text(
                    stringResource(if (encrypted) R.string.cipher_preview_empty else R.string.morse_preview_empty),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/** Mirrors the torch on screen, so you can see what is being sent. */
@Composable
private fun Lamp(lit: Boolean) {
    Box(
        Modifier
            .size(36.dp)
            .background(if (lit) LampColor else MaterialTheme.colorScheme.surfaceVariant, CircleShape)
            .border(2.dp, LampColor, CircleShape)
    )
}

/** Opens the share sheet once a video is ready, when the app is in front to show it. */
@Composable
private fun ShareVideo(model: SendViewModel) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val video = model.videoToShare
    val title = stringResource(R.string.share_video)
    LaunchedEffect(video) {
        if (video == null) return@LaunchedEffect
        lifecycle.withResumed {
            model.videoShared()
            context.startActivity(VideoExport.shareIntent(context, video, title))
        }
    }
}

/** The Export video button, or the progress of the video being made. */
@Composable
private fun ExportVideo(
    model: SendViewModel,
    encrypted: Boolean,
    wpm: Int,
    light: Boolean,
    sound: Boolean
) {
    var asking by rememberSaveable { mutableStateOf(false) }
    if (model.exporting) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    if (model.exportEncrypting) stringResource(R.string.encrypting)
                    else stringResource(R.string.creating_video, (model.exportProgress * 100).toInt()),
                    style = MaterialTheme.typography.bodyMedium
                )
                if (model.exportEncrypting) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                } else {
                    LinearProgressIndicator(progress = { model.exportProgress }, modifier = Modifier.fillMaxWidth())
                }
            }
            TextButton(onClick = model::cancelExport) { Text(stringResource(android.R.string.cancel)) }
        }
    } else {
        OutlinedButton(
            onClick = { asking = true },
            enabled = !model.sending,
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Filled.Movie, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.export_video))
        }
    }
    if (asking) {
        ExportDialog(
            model = model,
            wpm = wpm,
            initialEncrypted = encrypted,
            initialLight = light || !sound,
            initialSound = sound,
            onDismiss = { asking = false }
        )
    }
}

/**
 * What goes into the video: light, sound or both, encrypted or not, and how many
 * times. Never in screenshots, as it may hold the master password.
 */
@Composable
private fun ExportDialog(
    model: SendViewModel,
    wpm: Int,
    initialEncrypted: Boolean,
    initialLight: Boolean,
    initialSound: Boolean,
    onDismiss: () -> Unit
) {
    var light by rememberSaveable { mutableStateOf(initialLight) }
    var sound by rememberSaveable { mutableStateOf(initialSound) }
    var encrypt by rememberSaveable { mutableStateOf(initialEncrypted) }
    var copies by rememberSaveable { mutableIntStateOf(1) }

    val unitMs = MorseTiming.unitMs(wpm)
    val pulses = MorseTiming.schedule(model.text)
    val sendable = pulses.isNotEmpty()
    val durationMs = when {
        !sendable -> 0L
        encrypt -> VideoTimeline.estimateEncryptedMs(model.text, unitMs, copies)
        else -> VideoTimeline.durationMs(pulses, unitMs, copies)
    }
    val tooLong = durationMs > VideoTimeline.MAX_DURATION_MS
    val ready = sendable && (light || sound) && !tooLong && (!encrypt || model.password.isNotEmpty())

    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text(stringResource(R.string.export_video)) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(stringResource(R.string.video_contents), style = MaterialTheme.typography.labelLarge)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = light, onCheckedChange = { light = it })
                    Text(stringResource(R.string.by_light))
                    Spacer(Modifier.width(16.dp))
                    Checkbox(checked = sound, onCheckedChange = { sound = it })
                    Text(stringResource(R.string.by_sound))
                }

                ChoiceRow(selected = !encrypt, text = stringResource(R.string.video_plain)) { encrypt = false }
                ChoiceRow(selected = encrypt, text = stringResource(R.string.video_encrypted)) { encrypt = true }
                if (encrypt) {
                    PasswordField(
                        value = model.password,
                        onValueChange = { model.password = it },
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                Text(pluralStringResource(R.plurals.video_copies, copies, copies))
                Slider(
                    value = copies.toFloat(),
                    onValueChange = { copies = it.toInt() },
                    valueRange = 1f..VideoTimeline.MAX_COPIES.toFloat(),
                    steps = VideoTimeline.MAX_COPIES - 2
                )

                val seconds = ((durationMs + 999) / 1000).toInt()
                Text(
                    when {
                        !sendable -> stringResource(R.string.nothing_to_send)
                        tooLong -> pluralStringResource(
                            R.plurals.video_too_long, VideoTimeline.MAX_MINUTES, VideoTimeline.MAX_MINUTES
                        )
                        else -> pluralStringResource(R.plurals.video_duration, seconds, seconds)
                    },
                    color = if (!sendable || tooLong) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    stringResource(R.string.video_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    model.exportVideo(wpm, encrypt, light, sound, copies)
                    onDismiss()
                },
                enabled = ready
            ) { Text(stringResource(R.string.create_video)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) }
        }
    )
}

@Composable
private fun ChoiceRow(selected: Boolean, text: String, onSelect: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .selectable(selected = selected, onClick = onSelect, role = Role.RadioButton),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = null)
        Spacer(Modifier.width(8.dp))
        Text(text)
    }
}
