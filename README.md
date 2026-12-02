<!-- 1.3 - Copyright (C) 2026 Stouthart. All rights reserved. -->

# See what Android does with your music

A small Android app that shows what happens to the music on its way out of your phone: the format the playing app hands to Android, the output and mixer it goes through, whether it's resampled, which sound effects act on it, and the Bluetooth codec. It also shows what the phone itself can do, such as Android's bit-perfect mixer mode for USB. Audiolyse only reads: it changes no setting on the phone. No internet access, no ads, no account, no background service, and nothing beyond Android itself: the app is about 110 KB.

<p align="center"><img src="docs/screenshot-astra.jpg" width="360" alt="Audiolyse on a RedMagic Astra, in light mode: the playing app, its Source 48 kHz with a gray 24-bit badge, PCM · Stereo · 2304 kbps, and the verdict in green, Direct · 48 kHz to Bluetooth; This device, the first part of its name blurred, with Bit-perfect mixer No, Direct output to wired headphones, Bluetooth, HDMI, a USB DAC, Line and Bluetooth LE Audio, up to 384 kHz, no USB DAC connected, and the mixer at 48 kHz for Bluetooth; and the Audio path, the app → direct 48 kHz → Bluetooth, with the output Direct at 48 kHz 24-bit, the device Bluetooth and Effects None, the rows after it below the screen's edge"></p>

This is **version 1.3**. The [release notes](RELEASE.md) list what each version changed.

## What it shows

| Card         | What it shows                                                                                                                                         |
| ------------ | ----------------------------------------------------------------------------------------------------------------------------------------------------- |
| What plays   | The playing app, the **Source** as it hands it to Android (sample rate, bit depth, PCM or float, channels and bit rate), a Play/Pause button, and the verdict: **Not resampled**, **Resampled 44.1 kHz → 48 kHz**, or **Direct**, straight to the device. Where the music isn't resampled but an effect is on, or bits are cut off, the verdict names that instead, in orange: **DAP on**, **Cut to 16-bit** |
| This device  | Whether Android's **bit-perfect mixer** mode is available for USB DACs on the phone's audio setup, and whether a connected one lacks it at 44.1 kHz, to which headphones and outputs, wired, Bluetooth or USB, a player can skip the mixer and up to which rate, a connected **USB DAC** and its rates, and the mixer's rate per device now |
| Audio path   | The **Output** Android chose (deep buffer, fast, direct, offload, bit-perfect), the **Mixer**'s rate and whether it resamples, the **Bit depth** where it's cut to 16-bit, the **Device**, the **Effects** on that output, on or off, the **Underruns** and the **Gain** of the stream, and over Bluetooth the headphones and their **codec**; where the phone's own Bluetooth stack encodes it, also the **Codec**'s rate, depth and bit rate. While the app waits, the output that holds its track, **Awake** or **Asleep** |
| App settings | **Appearance**: System, Light or Dark. The card starts closed each time the app opens                                                                |

Each row ends in a badge: green for good news, such as **Same rate** or effects **Off**; orange, or red in light mode, for what changes the sound, such as **Resamples** or an effect **On**; gray for what simply is, such as **Mixed** or **None**.

## Requirements

- **Android 14** or newer
- **adb** on a computer, to grant one permission once (see [Installation](#installation))
- To build it yourself: **JDK 21** and the **Android SDK** command-line tools with `platforms;android-37.0` and `build-tools;37.0.0`. The project brings its own Gradle.

Developed on a **RedMagic Astra** (REDMAGIC OS 11, Android 16) and a **Samsung Galaxy S25 Edge** (One UI 9, Android 17), with Spotify playing over LDAC to Noble FoKus Amadeus headphones, and on a **Lenovo Legion Tab** (ZUI 18.0 and 18.5, Android 16 and 17). Other phones should work alike, as the dumps it reads are Android's own; Android 14 and 15 are untested.

## Installation

Download `Audiolyse-1.3.apk` from the [latest release] and open it on the phone; Android asks to allow installing apps from that source first. Or install it from a computer with the phone connected over USB or wireless debugging:

```bash
adb install Audiolyse-1.3.apk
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

`./gradlew test` runs the unit tests of the dump readers, on the computer, with lines from real dumps of those devices.

Your build is signed with your own debug key, the release APK with mine. Android won't update one with the other, so uninstall the downloaded app before installing your own build, and grant `DUMP` again afterward.

[latest release]: https://github.com/Stouthart/Audiolyse/releases/latest

## Usage

Open **Audiolyse** while music plays on the phone. It reads Android's audio state every 2 seconds while its screen shows, and every 10 seconds while nothing plays; playback starting or stopping and a device coming or going are read at once. The Bluetooth stack's own state, for **Codec**, is read once when music plays to the headphones, and again only for other headphones, another codec or another rate, after a reconnect, or when the screen comes back: on some phones that read itself can make the music skip for a moment, so it isn't repeated. Headphones with the same name are kept apart by their Bluetooth address, and a late answer from before the screen closed or the headphones disconnected is discarded. The kept codec reading is a snapshot, not continuous monitoring of quality changes; reopening the screen refreshes it.

- **Source:** what the playing app hands to Android, before anything else happens to it. Most music apps decode to 32-bit float; the rate is the file's. A compressed stream that the audio chip decodes itself shows its codec instead, such as **FLAC**.
- **Resampled:** the mixer runs at one rate for everything that plays, and converts what comes in at another. A phone whose mixer is fixed at 48 kHz, as the Astra's, resamples music at 44.1 kHz, as nearly all music is.
- **Cut to 16-bit:** music of 24 or 32 bits, or float, as most players hand it over, loses bits on an output that runs at 16, even at its own rate.
- **Direct output:** a player can ask Android for a direct output, which skips the mixer: some players do, Spotify doesn't. The verdict names the rate that output runs at, as the **Output** row does. On the Astra, music at 44.1 kHz then leaves Android for the Bluetooth headphones at 44.1 kHz; what the codec does with it after that is the **Bluetooth** row's. **Direct output** under **This device** lists where the phone allows it.
- **Play/Pause:** sends the key a headset's button sends, to the app that plays or played last.
- **Bluetooth:** the headphones and their codec, with **Hi-Res** for LDAC.
- **Codec:** where the phone's own Bluetooth stack encodes the codec, as on a Galaxy, the rate and depth it runs at, and for LDAC its bit rate and quality mode, such as `48 kHz 24-bit · 990 kbps · HIGH`: **Same rate** in green when that is the rate the output hands it, **Resamples** in orange when it isn't. Without a known output rate, the format still shows but neither comparison badge is claimed. Where the audio chip encodes the codec, as on the Astra and the Legion Tab, the stack doesn't say, and there is no such row: a settings-only codec block isn't a live encoder reading. The chip may still convert the rate after Android has handed the music on, as from 44.1 to LDAC at 48 kHz; Audiolyse can't see that.
- **Awake, Asleep:** while the music app waits, as after a pause, the **Output** row stays for the single output that holds its paused music: **Awake** for a few seconds more, then **Asleep**. Notifications and calls don't count, nor does a short sound an app keeps loaded beside its music; if several outputs hold its paused music, no output is guessed. Only a music output waiting to sleep keeps the idle reads at 2 seconds. A Bluetooth codec that the audio chip encodes can be changed only once it sleeps.
- **Effects:** only those on the music's session or shared by its output; another session's effects don't count, nor an effect on a call's microphone, one Android has parked, or one that processes no audio, as the volume listener a Qualcomm phone keeps on while music plays. A suspended effect is off even if its app still asks for it. DTS on the Astra is switched in the audio chip, past Android, by the DTS:X Ultra app, and acts on the speaker only: Audiolyse reads that switch.
- **Underruns:** Android's raw frame count since the stream opened, including a count marked as underrunning now. It is not the number or duration of audible gaps: Android can count source frames or output frames, and whole buffers.
- **Gain:** the level Android reports for the stream, before the output. **None** means it reports zero dB; even a small reduction is shown, without rounding it away. A volume applied later in the audio chip is not in this reading.

## Permissions

| Permission              | Why                                                                                                                                                                         |
| ----------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `DUMP`, granted over adb | Reads Android's audio state: the tracks, outputs and effects from `dumpsys media.audio_flinger`, the outputs the phone declares from `dumpsys media.audio_policy`, the music app's state from `dumpsys media_session`, the Bluetooth headphones and codec from `dumpsys audio`, the codec's rate from `dumpsys bluetooth_manager`, and with a USB DAC connected, which app drives it itself, from `dumpsys usb` |

No internet permission: nothing can leave the phone. `DUMP` only reads.

## Notes

- Nothing runs in the background: Audiolyse reads only while its screen shows. Each read gives up after 2 seconds.
- The playing app counts as music when it streams its sound and Android sorts that as media, a game, or nothing in particular; a notification, the keyboard's click or a short sound an app has loaded whole doesn't take over the screen.
- Android 14's track table has no app uid: the source still shows, with the media session's app name where available, or **Unknown app**.
- A player with its own USB driver sends the music to a USB DAC itself, past Android's audio altogether. Audiolyse recognizes it by the DAC access Android gave the app, and shows **Past Android · the app drives the DAC itself**, with no format: only the player knows what it sends. Not while the player says it is paused: it shows as paused then, as any app does. What Android plays for such an app meanwhile isn't the music, as a near-silent track on the speaker.
- An app that says it plays while Android has no streamed track for it, as when it casts to a speaker, shows **Not through Android**.
- The screen stays upright on a phone; on a tablet, from 600dp wide, it turns.
- The text is Roboto, asked for by its own name: a device's theme can put a font of its own under Android's default name. A device without Roboto shows its system font.
- Build output goes to `build.nosync` folders, which iCloud Drive doesn't sync.

## Credits

The icons are Google's Material Icons `error`, `check_circle`, `expand_more`, `pause` and `play_arrow`, under the Apache License 2.0.

## License

Copyright (C) 2026 Stouthart. All rights reserved.

_The source code in this repository is free for personal use. However, it is NOT published under a software license. This implies - as stated in the [GitHub Docs] - that standard copyright law applies, meaning the owner retains all rights to the source code and no one may reproduce, distribute, or create derivative works from this work._

[GitHub Docs]: https://docs.github.com/en/repositories/managing-your-repositorys-settings-and-features/customizing-your-repository/licensing-a-repository
