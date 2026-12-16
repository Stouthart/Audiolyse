<!-- 2.0 - Copyright (C) 2026 Stouthart. All rights reserved. -->

# Release notes

Highlights per version, newest first.

## 2.0 - December 2026

- **Relay:** a music app that goes through Android's mixer can play past it instead, at its own rate: Android's capture takes the app's sound, and Audiolyse plays it on a direct output. It takes a relay that runs as the adb shell, started from a computer once per restart of the phone; the README has the line. **Relay audio** shows in **App settings** once the relay has run on the phone, Off or On, and while on, how it stands, such as **Relaying** and the app's name, or **Not relaying** and why. Android's capture gives 16-bit.
- **Relayed:** the verdict reads **Relayed · direct 44.1 kHz to Bluetooth**, and **Audio path** follows the sound from the app's **Capture** through Audiolyse to the device.
- **Cards fold:** **Audio path** and **This device** open and close with a tap on their title, as **App settings** does; closed, each sums itself up in one line. **Audio path** is open each time the app opens. The order is Audio path, This device, App settings.
- **Labels:** **Source** has the style of the other labels.
- **Bit rates in kb/s:** the **Source** and the **Codec** row write a bit rate as `990 kb/s`, rather than `990 kbps`.
- **Permissions, for Relay alone:** network access, to reach the relay on the phone itself; a service in the foreground while Relay is on, with a notification, asked for as **Relay audio** is turned On; and keeping the phone awake while it relays. Nothing leaves the phone.

## 1.3 - December 2026

- **Verdict:** where the music isn't resampled but something else changes it, the verdict is orange and names it, such as **DAP on · 96 kHz to Bluetooth** or **Cut to 16-bit · 48 kHz to the speaker**.
- **Bit depth:** when the output takes music of 24 or 32 bits, or float, down to 16, a **Bit depth** row under **Audio path** shows it, such as `32-bit → 16-bit`, with **Reduced** in orange.
- **Bit-perfect mixer:** the row says it is for USB DACs, and says so when the connected DAC lacks it at 44.1 kHz.
- **Effects:** only those that act on the music: one that processes no audio, such as the volume listener a Qualcomm phone keeps on while music plays, isn't listed, another session's don't count, and a suspended one shows as off.
- **Codec:** over Bluetooth, on a phone whose own Bluetooth stack encodes the codec, as a Galaxy, a row under **Audio path** names the rate, depth, bit rate and quality mode the codec runs at, such as `48 kHz 24-bit · 990 kbps · HIGH`, with **Same rate** in green or **Resamples** in orange against the rate the output hands it. With an unknown output rate, neither badge is claimed; settings-only blocks from hardware encoders are not shown as live readings. It is read once when music plays to the headphones, and again only for other headphones, another codec or another rate, a reconnect, or when the screen comes back, as on some phones that read itself can make the music skip for a moment. Headphones with the same name are kept apart by their address, and late answers from an earlier connection or screen visit are discarded.
- **Awake, Asleep:** while the music app waits, as after a pause, the **Output** row stays for the single output holding its paused music, **Awake** for a few seconds more and then **Asleep**; the screen reads every 2 seconds until it sleeps. An unrelated sound track neither supplies that row nor keeps idle polling fast, a short sound an app keeps loaded beside its music isn't taken for the music, and several matching outputs are not guessed between.
- **The text is Roboto on every device,** also where a device's theme has a font of its own.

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
