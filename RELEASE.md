<!-- 1.0 - Copyright (C) 2026 Stouthart. All rights reserved. -->

# Release notes

Highlights per version, newest first.

## 1.0 - November 2026

- **What plays:** the playing app, its source as it hands it to Android, with the sample rate, bit depth, PCM or float, channels and bit rate, and a Play/Pause button. The verdict says whether the music reaches the device at its own rate, is resampled, or skips the mixer. A player that drives a USB DAC with its own driver, as USB Audio Player PRO, shows as playing past Android; an app that casts, as not through Android.
- **This device:** bit-perfect output over USB as the phone's audio setup declares it, the headphones and outputs a player can reach past the mixer, wired, Bluetooth or USB, and their highest rate, a connected USB DAC, and the mixer's rate per device.
- **Audio path:** the output Android chose, the mixer and whether it resamples, the device, the effects on that output, DTS on the Astra's speaker included, and over Bluetooth the headphones and their codec. A player that asks for a direct output, as USB Audio Player PRO does, shows as **Not mixed**.
- **One permission:** `DUMP`, granted once over adb, and nothing else; no internet access.
