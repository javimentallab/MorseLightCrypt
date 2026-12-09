# MorseLightCrypt

<p align="center">English · <a href="README.es.md">Español</a></p>

<p align="center">
  <img src="fastlane/metadata/android/en-US/images/featureGraphic.png" alt="MorseLightCrypt" width="720">
</p>
<p align="center">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1.png" alt="Send" width="150">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/5.png" alt="Export video" width="150">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/2.png" alt="Receive" width="150">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/3.png" alt="Encrypt" width="150">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/4.png" alt="Decrypt" width="150">
</p>

Android app that sends text as **Morse code with the flashlight or as beeps** and reads it back
**with the camera or the microphone**, optionally **encrypted** with a master password. A message
can also be **exported as a video**, with the light blinking, the beeps or both, to share through
any app and play back in front of another phone.

One phone flashes or beeps, another one watches the light or listens and turns the pulses back
into text. It also works with any other blinking light (a lamp, a screen, a torch in the
distance) and any Morse tone (a radio, a computer, another phone, an instrument). The receiver
writes nothing until it recognises a Morse rhythm, so noise, music, voices and LEDs do not turn
into stray letters.

No network permission: nothing leaves the phone except light, sound and the videos you choose to
share. The microphone is open only while receiving by sound; nothing is recorded or stored. The
[privacy policy](PRIVACY.md) can also be read inside the app, in all its languages, from a button
at the bottom of the *Send* and *Encrypt* tabs.

In English, Spanish, Catalan, Galician, Basque, Portuguese, French, German, Italian, Dutch,
Polish, Russian, Ukrainian, Chinese, Japanese, Korean, Thai and Hindi.

Source code available under the [PolyForm Noncommercial 1.0.0](LICENSE) licence (see
[License](#license)).

## Install

- **APK** from the [latest release](https://github.com/javimentallab/MorseLightCrypt/releases/latest).
- **[F-Droid](https://f-droid.org/packages/com.javimetallab.morselightcrypt/)** has the versions released under the MIT licence. F-Droid only accepts
  free software, so it will not get the later ones.

---

## Tabs

**Send** → type a message, pick the speed, tick *Light*, *Sound* or both, *Send*. The screen
shows which letter is going out. *Repeat until stopped* sends it in a loop, with a longer pause
between repeats, so the receiver has time to get settled.

**Receive** → choose *Light signal* or *Sound signal*. By light, aim the square at the light; by
sound, bring the phone near the beeps. Then press *Start receiving*. The text appears as it
comes in, each repeat of a looped message on its own line. Until a Morse rhythm shows up it says
*Searching for a Morse signal…* and writes nothing. *Stop* when done: the received text can then
be edited by hand, to delete stray letters or fix a misread one. The trash icon at the top left
of the box clears it.

**Encrypt** → the same as Send, but the message is first encrypted with a master password and
what goes out by light or sound is the ciphertext: letters and digits in groups of five.

**Decrypt** → receive, type the master password, *Decrypt*. Every received line is decrypted on
its own and shown in order; a line that does not open says so. Nothing is merged or dropped. If a
line fails and at least three lines have the same length, the app also tries a letter-by-letter
majority vote over them and, if that opens, shows it underneath as a guess.

**Export video** (in *Send* and *Encrypt*) → makes an MP4 of the message: a lamp blinking on a
black screen, the beeps, or both, plain or encrypted with the master password, up to five times
in a row and up to ten minutes long. Android's share menu then sends it to the app you pick. To
read it, play it full screen and receive it with MorseLightCrypt on another phone: *Receive* tab,
or *Decrypt* if it is encrypted. The password never goes into the video. Only the latest video is
kept, in the app's cache, until the next one is made or the app starts again.

*Encrypt* and *Decrypt* do not allow screenshots and show no thumbnail in the recent apps.

> ⚠️ The master password has no recovery. Forget it and no message can be opened.

## Receiving well

- **Aim the square at the light** and pinch to zoom if it is far. The square only follows what
  *blinks*: a bright screen or window next to the lamp does not get in the way.
- **Hold still, or rest the phone.** A shaky hand is tolerated (amber warning); moving the phone
  pauses reading (red warning) and it resumes once the picture is still. What was read is kept.
- **The speed is measured automatically.** The *Expected speed* slider is only the first guess
  until dots and dashes have been seen.
- **Use Repeat when sending** and compare the lines: a jolt during one repeat only spoils that
  line.

Tested with the phone's flashlight and with a smart bulb from 100 % down to 2 % brightness,
close up and across a room at 10× zoom, held by hand.

By sound:

- **Bring the phone near the speaker** and keep the room quiet. Voices, coughs and knocks are
  mostly ignored, but a word spoken over a beep can spoil a letter; *Repeat* helps here too.
- **Any pitch between 300 and 1500 Hz** works: the app finds the sender's tone by itself. It
  sends at 700 Hz, a usual sidetone.

Tested both ways between a phone and a computer's speakers and microphone, plain and
encrypted, in an ordinary room with its echo.

## How it works

The camera runs at a fixed 30 fps with the exposure set dark and locked, so a light switching on
does not make the auto exposure undo the contrast. Each frame, the centre square is cut into 8×8
blocks; the app remembers each block's darkest and brightest recent value and measures only the
blocks that swing the most. A blinking light swings, a steady bright screen does not.

Blocks that brighten *and* darken in the same frame mean the phone moved, not the light: reading
pauses and starts over once it is still, keeping the text read so far.

By sound, the microphone (unprocessed where the phone offers it, so no automatic gain) is
measured every 10 ms over 20 ms windows by a bank of Goertzel filters from 300 to 1500 Hz. The
app follows the pitch whose recent peaks stand well above the rest of the spectrum, and counts a
beep only while that pitch is a narrow peak clearly above the noise: a click or a cough is wide.
A beep is "on" while it stays within a few decibels of its own loudness, not halfway between
silence and loudness, because a room's echo keeps it ringing well above the silence after it
stopped and would otherwise swallow the gaps between dots.

Before the decoder sees anything, the on/off durations have to sound like Morse. Any light or
sound that comes and goes gives on and off stretches, but Morse has a rhythm that noise does not:
two pulse lengths, dashes three times the dots, and gaps of one, three and seven of the same unit,
at a steady speed. Nothing counts until six pulses in a row keep that rhythm; then the receiver
locks on. Once locked, a flash or a dropout far shorter than a dot is absorbed, and a few
stretches that do not fit release the lock and drop the letters since the trouble began.

On/off durations go to the decoder, which re-decodes the whole recording each time:

- dots and dashes are told apart by clustering, and the unit length comes from `dash − dot = 2
  units`, which also cancels a lamp's switch-on delay (smart bulbs fade in);
- runs of flashes far shorter than the rest are flicker; a single "flash" many times longer
  than the typical one is a change in the scene, not Morse;
- gaps of 1, 3, 7 and 14 units separate elements, letters, words and repeats.

The exported video is written with Android's own encoders (H.264 picture and AAC sound through
`MediaCodec` and `MediaMuxer`), with no extra library. Every frame is handed over with its exact
time, so the Morse timing holds however fast or slow the phone's encoder is.

## Encryption

Every character sent by light or sound costs seconds, so the format is as short as it can be while
staying sound for personal use:

```
salt (4 bytes) ‖ AES-256-CTR ciphertext ‖ HMAC-SHA256 tag cut to 4 bytes
```

- Keys: PBKDF2-HMAC-SHA256, 600 000 rounds, over the master password (NFC, UTF-8) and
  `"morselightcrypt/v1" ‖ salt`; 64 bytes split into the AES and HMAC keys. A fresh random salt
  gives fresh keys for every message, which is what lets the counter start at zero.
- The plaintext is packed at 6 bits per character (Morse has no lowercase), then everything is
  written in base 32 (`A–Z 2–7`) in groups of five.
- The fixed cost is 13 characters: "HOLA MUNDO" becomes 26.
- The 32-bit tag catches a misread letter or a wrong password; forging a message means getting
  a guess past one in four billion, each attempt flashed by hand.

PBKDF2 is implemented in the app (`Pbkdf2.kt`, checked against the JDK and RFC 7914): Android's
own takes several seconds for 600 000 rounds, this one about 0.75 s.

## Tools

In [`tools/`](tools), for testing the receiver without a second phone:

- `hue_morse.py` flashes a message with a Philips Hue bulb, straight through the bridge's local
  API (`--brightness`, `--repeat`, `--wpm`). Standard library only.
- `blink.html` flashes a message with a whole computer screen, with exact timing.
- `secret_codec.py` encrypts and decrypts in the app's format (needs `cryptography`), so a
  computer can send or read encrypted messages too.

## Building

JDK 21, Android SDK 36:

```
./gradlew testDebugUnitTest assembleDebug
```

Release builds are signed when a `keystore.properties` file (not in the repository) points at
the key.

## Contributing

See [CONTRIBUTING](CONTRIBUTING.md). To report a security problem privately, see [SECURITY](SECURITY.md).

## License

[PolyForm Noncommercial 1.0.0](LICENSE): any noncommercial use is allowed; commercial use needs the author's permission. Versions up to 1.1.8, and version 1.2.1, were released under the MIT licence. Third-party licences are in [NOTICE](NOTICE).
