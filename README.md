<!-- 1.2 - Copyright (C) 2026 Stouthart. All rights reserved. -->

# See what Android does with your music

A small Android app that shows what happens to the music on its way out of your phone: the format the playing app hands to Android, the output and mixer it goes through, whether it's resampled, which sound effects act on it, and the Bluetooth codec. It also shows what the phone itself can do, such as Android's bit-perfect mixer mode for USB. Audiolyse only reads: it changes no setting on the phone. No internet access, no ads, no account, no background service, and nothing beyond Android itself: the app is 106 KB.

<p align="center"><img src="docs/screenshot-astra.jpg" width="360" alt="Audiolyse on a RedMagic Astra, in light mode: the playing app, its Source 48 kHz with a grey 24-bit badge, PCM · Stereo · 2304 kbps, and the verdict in green, Direct · 48 kHz to USB DAC; This device, the first part of its name blurred, with Bit-perfect mixer No, Direct output to wired headphones, Bluetooth, HDMI, a USB DAC, Line and Bluetooth LE Audio, up to 384 kHz, the USB DAC, a Cayin RU7, connected, and the mixer at 48 kHz for the speaker and for the USB DAC; and the Audio path, the app → direct 48 kHz → USB DAC, with the output Direct, the device a USB DAC and Effects None, its Underruns and Gain rows below the screen's edge"></p>

This is **version 1.2**. The [release notes](RELEASE.md) list what each version changed.

## What it shows

| Card         | What it shows                                                                                                                                         |
| ------------ | ----------------------------------------------------------------------------------------------------------------------------------------------------- |
| What plays   | The playing app, the **Source** as it hands it to Android (sample rate, bit depth, PCM or float, channels and bit rate), a Play/Pause button, and the verdict: **Not resampled**, **Resampled 44.1 kHz → 48 kHz**, or **Direct**, straight to the device |
| This device  | Whether Android's **bit-perfect mixer** mode is available for USB DACs on the phone's audio setup, to which headphones and outputs, wired, Bluetooth or USB, a player can skip the mixer and up to which rate, a connected **USB DAC** and its rates, and the mixer's rate per device now |
| Audio path   | The **Output** Android chose (deep buffer, fast, direct, offload, bit-perfect), the **Mixer**'s rate and whether it resamples, the **Device**, the **Effects** on that output, on or off, the **Underruns** and the **Gain** of the stream, and over Bluetooth the headphones and their **codec** |
| App settings | **Appearance**: System, Light or Dark. The card starts closed each time the app opens                                                                |

Each row ends in a badge: green for good news, such as **Same rate** or effects **Off**; orange, or red in light mode, for what changes the sound, such as **Resamples** or an effect **On**; grey for what simply is, such as **Mixed** or **None**.

## Requirements

- **Android 14** or newer
- **adb** on a computer, to grant one permission once (see [Installation](#installation))
- To build it yourself: **JDK 21** and the **Android SDK** command-line tools with `platforms;android-37.0` and `build-tools;37.0.0`. The project brings its own Gradle.

Developed on a **RedMagic Astra** (REDMAGIC OS 11, Android 16) and a **Samsung Galaxy S25 Edge** (One UI 9, Android 17), with Spotify playing over LDAC to Noble FoKus Amadeus headphones. Other phones should work alike, as the dumps it reads are Android's own; Android 14 and 15 are untested.

## Installation

Download `Audiolyse-1.2.apk` from the [latest release] and open it on the phone; Android asks to allow installing apps from that source first. Or install it from a computer with the phone connected over USB or wireless debugging:

```bash
adb install Audiolyse-1.2.apk
```

Then grant the one permission an app can't ask for itself:

```bash
adb shell pm grant nl.stouthart.audiolyse android.permission.DUMP
```

Without `DUMP`, Audiolyse shows **Needs DUMP** and only a connected USB DAC.

### Building it yourself

```bash
git clone https://github.com/Stouthart/Audiolyse.git
cd Audiolyse
echo "sdk.dir=$ANDROID_HOME" >local.properties   # the SDK's location
./gradlew assembleRelease
adb install app/build.nosync/outputs/apk/release/app-release.apk
```

`./gradlew test` runs the unit tests of the dump readers, on the computer, with lines from real dumps of both phones.

Your build is signed with your own debug key, the release APK with mine. Android won't update one with the other, so uninstall the downloaded app before installing your own build, and grant `DUMP` again afterwards.

[latest release]: https://github.com/Stouthart/Audiolyse/releases/latest

## Usage

Open **Audiolyse** while music plays on the phone. It reads Android's audio state every 2 seconds while its screen shows, and every 10 seconds while nothing plays; playback starting or stopping and a device coming or going are read at once.

- **Source:** what the playing app hands to Android, before anything else happens to it. Most music apps decode to 32-bit float; the rate is the file's. A compressed stream that the audio chip decodes itself shows its codec instead, such as **FLAC**.
- **Resampled:** the mixer runs at one rate for everything that plays, and converts what comes in at another. A phone whose mixer is fixed at 48 kHz, as the Astra's, resamples music at 44.1 kHz, as nearly all music is.
- **Direct output:** a player can ask Android for a direct output, which skips the mixer: some players do, Spotify doesn't. The verdict names the rate that output runs at, as the **Output** row does. On the Astra, music at 44.1 kHz then leaves Android for the Bluetooth headphones at 44.1 kHz; what the codec does with it after that is the **Bluetooth** row's. **Direct output** under **This device** lists where the phone allows it.
- **Play/Pause:** sends the key a headset's button sends, to the app that plays or played last.
- **Bluetooth:** the headphones and their codec, with **Hi-Res** for LDAC. Android doesn't say at which rate the codec runs, so the row can't compare it with the mixer. Where the audio chip encodes the codec, as on the Astra, it may still convert the rate after Android has handed the music on, as from 44.1 to LDAC at 48 kHz; Audiolyse can't see that.
- **Effects:** only those on the output the music plays through; an effect on a call's microphone doesn't count, nor one Android has parked. DTS on the Astra is switched in the audio chip, past Android, by the DTS:X Ultra app, and acts on the speaker only: Audiolyse reads that switch.
- **Underruns:** Android's raw frame count since the stream opened, including a count marked as underrunning now. It is not the number or duration of audible gaps: Android can count source frames or output frames, and whole buffers.
- **Gain:** the level Android reports for the stream, before the output. **None** means it reports zero dB; even a small reduction is shown, without rounding it away. A volume applied later in the audio chip is not in this reading.

## Permissions

| Permission              | Why                                                                                                                                                                         |
| ----------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `DUMP`, granted over adb | Reads Android's audio state: the tracks, outputs and effects from `dumpsys media.audio_flinger`, the outputs the phone declares from `dumpsys media.audio_policy`, the music app's state from `dumpsys media_session`, the Bluetooth headphones and codec from `dumpsys audio`, and with a USB DAC connected, which app drives it itself, from `dumpsys usb` |

No internet permission: nothing can leave the phone. `DUMP` only reads.

## Notes

- Nothing runs in the background: Audiolyse reads only while its screen shows. Each read gives up after 2 seconds.
- The playing app counts as music when Android sorts its sound as media, a game, or nothing in particular; a notification or the keyboard's click doesn't take over the screen.
- Android 14's track table has no app uid: the source still shows, with the media session's app name where available, or **Unknown app**.
- A player with its own USB driver sends the music to a USB DAC itself, past Android's audio altogether. Audiolyse recognises it by the DAC access Android gave the app, and shows **Past Android · the app drives the DAC itself**, with no format: only the player knows what it sends. Not while the player says it is paused: it shows as paused then, as any app does. What Android plays for such an app meanwhile isn't the music, as a near-silent track on the speaker.
- An app that says it plays while Android has no track for it, as when it casts to a speaker, shows **Not through Android**.
- The screen stays upright on a phone; on a tablet, from 600dp wide, it turns.
- Build output goes to `build.nosync` folders, which iCloud Drive doesn't sync.

## Credits

The icons are Google's Material Icons `error`, `check_circle`, `expand_more`, `pause` and `play_arrow`, under the Apache License 2.0.

## License

Copyright (C) 2026 Stouthart. All rights reserved.

_The source code in this repository is free for personal use. However, it is NOT published under a software license. This implies - as stated in the [GitHub Docs] - that standard copyright law applies, meaning the owner retains all rights to the source code and no one may reproduce, distribute, or create derivative works from this work._

[GitHub Docs]: https://docs.github.com/en/repositories/managing-your-repositorys-settings-and-features/customizing-your-repository/licensing-a-repository
