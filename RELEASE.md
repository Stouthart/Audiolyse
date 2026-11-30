<!-- 1.2 - Copyright (C) 2026 Stouthart. All rights reserved. -->

# Release notes

Highlights per version, newest first.

## 1.2 - November 2026

- **Underruns:** under **Audio path**, a row shows Android's underrun frame count for the playing stream since it opened: **None** in green, or the count in orange, such as `1764 frames`. A mark for an underrun now doesn't hide it. This is not a measure of how many gaps were heard or how long they lasted.
- **Gain:** under **Audio path**, a row tells whether Android lowers the playing stream before the output: **None** in green at full level, or in orange by how much, such as `-20 dB`, which is the volume setting where Android applies it, and **Muted**. It is Android's own stage; a volume applied further down, in the audio chip, is not in it.
- **Shorter verdict:** music that skips the mixer gets **Direct · 96 kHz to Bluetooth**, where it read **Direct output · 96 kHz to Bluetooth**; the **Direct output** row in **This device** keeps its name, as a heading.
- **Clearer wording for bit-perfect:** in **This device** the row is **Bit-perfect mixer**, and says `Android's bit-perfect mixer mode is available` or `isn't available`, where it read `Bit-perfect` with `Declared by this phone's audio setup`. It reports Android's bit-perfect mixer mode alone: a direct output skips the mixer another way, and has its own row.
- **Sturdier:** Android 14's shorter track table still shows the music; every app given access to a USB DAC counts, not another accessory's apps; DTS's newest switch wins across New Year too; a small gain reduction isn't shown as **None**; and a read of the music app's state that never answers no longer stops the screen from refreshing.

## 1.1 - November 2026

- **Rows of choices:** Appearance is one track, the chosen one a pill on it, which slides to the one you tap; a choice is no wider than three times its height.
- **Appearance** has shorter names: **System**, **Light** and **Dark**.
- **App settings** starts closed each time the app opens, rather than as it was left, and opens and closes as quickly as the pill slides.
- **Easier to read:** the **Source** heading is as bright as the text below it, rather than dimmed; and music that skips the mixer gets the verdict **Direct output · 96 kHz to Bluetooth**, in the words of the rows below it, where it said **Not mixed**.
- **Sturdier:** a fast sound listed before the music, as a tap's click or a notification's, no longer hides the music from what plays, nor does a track's line that can't be read; a track Android still lists for a moment after its app paused it doesn't count as playing; a read that is under way while Android rebuilds the screen, as for a new Appearance, can't stop the app; and with a game and a sound that names no kind playing at once, the game is the one shown, wherever Android lists it. A paused player with its own USB driver shows as paused, rather than as driving the DAC.

## 1.0 - November 2026

- **What plays:** the playing app, its source as it hands it to Android, with the sample rate, bit depth, PCM or float, channels and bit rate, and a Play/Pause button. The verdict says whether the music reaches the device at its own rate, is resampled, or skips the mixer. A player that drives a USB DAC with its own driver shows as playing past Android; an app that casts, as not through Android.
- **This device:** bit-perfect output over USB as the phone's audio setup declares it, the headphones and outputs a player can reach past the mixer, wired, Bluetooth or USB, and their highest rate, a connected USB DAC, and the mixer's rate per device.
- **Audio path:** the output Android chose, the mixer and whether it resamples, the device, the effects on that output, DTS on the Astra's speaker included, and over Bluetooth the headphones and their codec. A player that asks for a direct output shows as **Not mixed**.
- **One permission:** `DUMP`, granted once over adb, and nothing else; no internet access.
