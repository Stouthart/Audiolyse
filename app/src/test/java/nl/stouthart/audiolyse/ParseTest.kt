package nl.stouthart.audiolyse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** The dumps as the S25 Edge (Android 17) and the RedMagic Astra (Android 16) print them. */
class ParseTest {
    private fun reader(s: String) = s.trimIndent().reader().buffered()
    private fun Flinger.effectsOnMusic() = playing()!!.let { effects(it.first, it.second) }

    // An output thread with a track, as the S25 printed it; the pid and uid stand apart, as Android pads them.
    private val flinger = """
        Output thread 0xb400007faea114e0, name AudioOut_D, tid 3066, type 0 (MIXER):
          I/O handle: 13
          Standby: no
          Sample rate: 48000 Hz
          HAL format: 0x1 (AUDIO_FORMAT_PCM_16_BIT)
          Output devices: 0x80 (AUDIO_DEVICE_OUT_BLUETOOTH_A2DP)
          AudioStreamOut: 0xb400007da887a0e0 flags 0x8 (AUDIO_OUTPUT_FLAG_DEEP_BUFFER)
          2 Tracks of which 1 are active
            Type     Id Active Client(pid/uid) Session Port Id S  Flags   Format Chn mask  SRate ST Usg CT  G db  L dB
                    120     no    5190/  10255     889     121 F  0x401 00000001 00000001  44100  2   6  4  -inf     0
                    131    yes    6420/  10301     905     133 A  0x400 00000005 00000003  44100  3   1  2     0     0
          0 Effect Chains
          Local log:
        Output thread 0xb400007faad604e0, name AudioOut_15, tid 3132, type 1 (DIRECT):
          Sample rate: 96000 Hz
          HAL format: 0x6 (AUDIO_FORMAT_PCM_24_BIT_PACKED)
          Output devices: 0x4000 (AUDIO_DEVICE_OUT_USB_DEVICE)
          AudioStreamOut: 0xb400007da887a3f0 flags 0x1 (AUDIO_OUTPUT_FLAG_DIRECT)
          0 Tracks
          0 Effect Chains
          Orphan Effect Chains
            1 effects for session -22
        	Effect ID 419:
        		Session State Registered Internal Enabled Suspended:
        		-0022   000   y          n        n       n
        		Descriptor:
        		- name: DTS Audio
        		- implementor: Xperi Corp
    """

    // The Astra's full table: Android 16 prints the unit after each gain, and the Underruns column after F.
    private fun astra(underruns: Int, gain: String = "0") = """
        Output thread 0xb400007a160c3860, name AudioOut_2DD, tid 11364, type 1 (DIRECT):
          Sample rate: 176400 Hz
          HAL format: 0x6 (AUDIO_FORMAT_PCM_24_BIT_PACKED)
          Output devices: 0x4000 (AUDIO_DEVICE_OUT_USB_DEVICE)
          AudioStreamOut: 0xb4000078960c8110 flags 0x1 (AUDIO_OUTPUT_FLAG_DIRECT)
          1 Tracks of which 1 are active
            Type     Id Active Client(pid/uid) Session Port Id S  Flags   Format Chn mask  SRate ST Usg CT  G db  L dB  R dB  VS dB  PortVol dB  PortMuted   Server FrmCnt  FrmRdy F Underruns  Flushed BitPerfect InternalMute   Latency MuteCheck MutedPlaying
                    236    yes 10989/ 10292    1425     377 A  0x000 00000006 00000003 176400  3   1  0 $gain     0     0      0           0      false 0095F820   7108    3556 A $underruns        0      false        false    355.17 t
          0 Effect Chains
    """

    @Test
    fun aFlingerDumpCutShortByDumpsysIsNoReading() {
        assertNotNull(parseFlinger(reader(flinger)))
        // dumpsys's own line, on a line of its own, as the Legion printed it with a timeout of 1 ms.
        val cut = flinger.trimIndent() + "\n\n*** SERVICE 'media.audio_flinger' DUMP TIMEOUT (1ms) EXPIRED ***\n"
        assertNull(parseFlinger(cut.reader().buffered()))
    }

    @Test
    fun underrunsAreReadByTheHeading() {
        val t = parseFlinger(reader(astra(1764)))!!.outputs[0].tracks[0]
        assertEquals(176400, t.hz)
        assertEquals(1764L, t.underruns)
        assertEquals(0L, parseFlinger(reader(astra(0)))!!.outputs[0].tracks[0].underruns)
        // A table whose heading has no such column, as the shortened one above, says nothing of them.
        assertNull(parseFlinger(reader(flinger))!!.outputs[0].tracks[0].underruns)
    }

    @Test
    fun anUnderrunsMarkDoesntHideItsCount() {
        for (mark in listOf('<', '*', '?')) {
            val dump = astra(1764).replace("236    yes", "F3 236    yes")
                .replace("A 1764 ", "A 1764$mark ")
            assertEquals(1764L, parseFlinger(reader(dump))!!.playing()!!.second.underruns)
        }
    }

    @Test
    fun gainIsReadByTheHeading() {
        assertEquals(0.0, parseFlinger(reader(astra(0)))!!.outputs[0].tracks[0].gainDb!!, 0.0)
        assertEquals(-20.0, parseFlinger(reader(astra(0, "-20")))!!.outputs[0].tracks[0].gainDb!!, 0.0)
        assertEquals(Double.NEGATIVE_INFINITY, parseFlinger(reader(astra(0, "-inf")))!!.outputs[0].tracks[0].gainDb!!, 0.0)
        // The shortened table has the gain column but not the underruns: its first track is silent (-inf), the second at full level.
        val short = parseFlinger(reader(flinger))!!.outputs[0].tracks
        assertEquals(Double.NEGATIVE_INFINITY, short[0].gainDb!!, 0.0)
        assertEquals(0.0, short[1].gainDb!!, 0.0)
    }

    @Test
    fun outputsAndTracks() {
        val f = parseFlinger(reader(flinger))!!
        assertEquals(2, f.outputs.size)
        val o = f.outputs[0]
        assertEquals("MIXER", o.type)
        assertEquals(48000, o.hz)
        assertEquals(listOf("AUDIO_DEVICE_OUT_BLUETOOTH_A2DP"), o.devices)
        assertEquals("Deep buffer", outputName(o))
        assertTrue(o.mixed)
        assertEquals(2, o.tracks.size)
        val (out, t) = f.playing()!!
        assertEquals(o, out)
        assertEquals(10301, t.uid)
        assertEquals(44100, t.hz)
        assertEquals("32-bit", formatShort(t.format))
        assertEquals("PCM float", formatLong(t.format))
        assertEquals(2822, kbps(t)) // 44.1 kHz × 32 × 2.
        assertEquals(2117, kbps(Track(t.uid, true, 0x6, 3, 44100, 1))) // 24-bit packed: 2116.8, rounded.
        assertEquals("Stereo", channels(t.channels))
        val indexed = 0x80000003.toInt() // Two channels by index, not by position.
        assertEquals("Stereo", channels(indexed))
        assertEquals(3072, kbps(Track(t.uid, true, 0x5, indexed, 48000, 1)))
        assertEquals(1, t.usage)
        assertFalse(f.outputs[1].mixed)
        assertEquals("Direct", outputName(f.outputs[1]))
    }

    @Test
    fun android14TracksDontNeedAUid() {
        val dump = flinger.replace("Client(pid/uid)", "Client")
            .replace("5190/  10255", "5190").replace("6420/  10301", "6420")
        val f = parseFlinger(reader(dump))!!
        assertEquals(2, f.outputs[0].tracks.size)
        val track = f.playing()!!.second
        assertNull(track.uid)
        assertEquals(44100, track.hz)
        assertEquals(1, track.usage)
    }

    // Media before a game before a sound that names no usage, wherever each stands; nothing that waits, no notification.
    @Test
    fun playingPrefersMediaThenGamesThenUnnamed() {
        fun source(vararg tracks: Track) = Flinger(
            listOf(Output("MIXER", 48000, 1, emptyList(), "", tracks.asList(), emptyList())), emptyList(),
        ).playing()?.second
        val unnamed = Track(10001, true, 1, 3, 48000, 0)
        val game = Track(10002, true, 1, 3, 48000, 14)
        val media = Track(10003, true, 1, 3, 48000, 1)
        val waiting = Track(10004, false, 1, 3, 48000, 1)
        val notification = Track(10005, true, 1, 3, 48000, 5)
        assertEquals(game, source(unnamed, waiting, notification, game))
        assertEquals(media, source(unnamed, game, media))
        assertEquals(unnamed, source(waiting, notification, unnamed))
        assertNull(source(waiting, notification))
    }

    @Test
    fun anActiveClipDoesNotHideTheMusic() {
        val clip = flinger.replace("131    yes", "F2 S 131    yes")
        val f = parseFlinger(reader(clip + astra(0)))!!
        assertEquals(10292, f.playing()!!.second.uid)
        assertEquals(176400, f.playing()!!.second.hz)
        assertNull(parseFlinger(reader(clip))!!.playing())
    }

    // The Astra with DTS switched on in the DTS:X Ultra app: its HAL dump's newest switch, while Android's says "n".
    private val dtsOn = flinger + """
        	Effect ID 419 HAL dump:
         ## BEGIN setParameters dump
          App setParameters:
            11-15 08:19:37.895 UID 10321, 1 KVP received: DTS_ENABLE_STATE=off
            11-15 08:21:05.530 UID 10313, 1 KVP received: DTS_ENABLE_STATE=on
          System setParameters:
            11-14 19:12:53.734 UID  1000, 1 KVP received: screen_state=on
    """

    @Test
    fun aParkedEffectActsOnNothing() {
        val f = parseFlinger(reader(flinger))!!
        assertTrue(f.orphans.isEmpty())
        assertTrue(f.effectsOnMusic().isEmpty())
    }

    // The same output on the speaker, the one the chip's DTS acts on.
    private val dtsOnSpeaker = dtsOn.replace("0x80 (AUDIO_DEVICE_OUT_BLUETOOTH_A2DP)", "0x2 (AUDIO_DEVICE_OUT_SPEAKER)")

    @Test
    fun dtsByTheChipsSwitch() {
        val f = parseFlinger(reader(dtsOn))!!
        assertEquals(listOf("DTS Audio"), f.orphans.map { it.name })
        assertTrue(f.orphans[0].on)
        assertTrue(f.effectsOnMusic().isEmpty()) // Not on Bluetooth: tested by ear on the Astra.
        assertTrue(parseFlinger(reader(dtsOnSpeaker))!!.effectsOnMusic().single().on)
        val off = parseFlinger(reader(dtsOn.replace("=on", "=off")))!!
        assertFalse(off.orphans.single().on)
    }

    @Test
    fun chipSwitchesStayInOrderAcrossNewYear() {
        val dump = dtsOnSpeaker
            .replace("11-15 08:19:37.895", "12-31 23:59:58.000")
            .replace("11-15 08:21:05.530", "01-01 00:00:01.000")
            .replace("11-14 19:12:53.734", "12-31 23:59:59.000")
            .replace("screen_state=on", "DTS_ENABLE_STATE=off")
        val f = parseFlinger(reader(dump), LocalDate.of(2027, 1, 1))!!
        assertTrue(f.effectsOnMusic().single().on)
        val ordinary = dtsOnSpeaker.replace("screen_state=on", "DTS_ENABLE_STATE=off")
        val sameYear = parseFlinger(reader(ordinary), LocalDate.of(2026, 11, 15))!!
        assertTrue(sameYear.effectsOnMusic().single().on)
    }

    // A call: the recording thread's echo canceling, switched on, acts on the microphone, not on the music.
    private val recording = """
          Input thread 0xb400007f39a15650, name AudioIn_2E, tid 3301, type 3 (RECORD):
          1 Effect Chains
        	Effect ID 501:
        		Session State Registered Internal Enabled Suspended:
        		0129   001   y          n        y       n
        		Descriptor:
        		- name: Acoustic Echo Canceler
    """

    @Test
    fun aRecordingsEffectsDontCount() {
        val f = parseFlinger(reader(recording + "\n" + dtsOnSpeaker))!!
        assertEquals(listOf("DTS Audio"), f.effectsOnMusic().map { it.name })
    }

    // A Qualcomm phone keeps its volume listener on while music plays, with or without an effect that changes the sound.
    // Names and flags as the Legion Tab printed them: the listener's say it processes no audio, Dolby's DAP's don't.
    @Test
    fun anEffectThatProcessesNothingIsLeftOut() {
        fun effect(id: Int, flags: String, name: String) = listOf(
            "        \tEffect ID $id:", "        \t\tSession State Registered Internal Enabled Suspended:",
            "        \t\t00905   003   y          n        y       n", "        \t\t- flags: $flags (conn. mode: insert)",
            "        \t\t- name: $name",
        )
        val chain = listOf("          1 Effect Chains") + effect(501, "00C00290", "Music Volume Listener") +
            effect(502, "00040288", "DAP") + "          Local log:"
        val dump = flinger.replaceFirst("          0 Effect Chains\n          Local log:", chain.joinToString("\n"))
        val f = parseFlinger(reader(dump))!!
        assertEquals(listOf("DAP"), f.effectsOnMusic().map { it.name })
        assertTrue(f.effectsOnMusic().single().on)
    }

    @Test
    fun anotherSessionsEffectDoesNotChangeTheMusic() {
        fun effect(id: Int, session: Int, on: Boolean, name: String) = """
            Effect ID $id:
              Session State Registered Internal Enabled Suspended:
              $session 003 y n ${if (on) "y" else "n"} n
              - name: $name
        """.trimIndent()
        val own = effect(501, 905, false, "Equalizer")
        val other = effect(502, 889, true, "Equalizer")
        for (chain in listOf("$own\n$other", "$other\n$own")) {
            val dump = flinger.trimIndent().replaceFirst("  0 Effect Chains\n  Local log:", chain)
            val f = parseFlinger(reader(dump))!!
            val effects = f.effectsOnMusic()
            assertEquals(listOf("Equalizer"), effects.map { it.name })
            assertFalse(effects.single().on)
            for (global in listOf(0, -1)) {
                val g = parseFlinger(reader(dump.replace(chain, "$chain\n${effect(503, global, true, "Global effect")}")))!!
                assertTrue(g.effectsOnMusic().single { it.name == "Global effect" }.on)
            }
        }
    }

    @Test
    fun aSuspendedEffectIsNotOn() {
        for ((suspended, on) in listOf("y" to false, "n" to true)) {
            val chain = """
                Effect ID 501:
                  Session State Registered Internal Enabled Suspended:
                  00905 000 y n y $suspended
                  - name: Equalizer
            """.trimIndent()
            val f = parseFlinger(reader(flinger.trimIndent().replaceFirst("  0 Effect Chains\n  Local log:", chain)))!!
            assertEquals(on, f.effectsOnMusic().single().on)
        }
    }

    @Test
    fun deeperPcmIntoSixteenBitsIsACut() {
        fun track(format: Int) = Track(10301, true, format, 0x3, 48000, 1)
        fun output(format: Int) = Output("MIXER", 48000, format, emptyList(), "", emptyList(), emptyList())
        for (deeper in listOf(0x3, 0x4, 0x5, 0x6)) assertTrue(cutTo16(track(deeper), output(0x1)))
        assertFalse(cutTo16(track(0x1), output(0x1))) // 16 bits stay 16.
        assertFalse(cutTo16(track(0x5), output(0x4))) // Float into 24 bits.
        assertFalse(cutTo16(track(0x1B000000), output(0x1))) // A compressed stream has no depth of its own.
    }

    // Android prints the usage in hex: the S25 printed a music app's track with usage e (14, a game).
    @Test
    fun usageInHex() {
        val f = parseFlinger(reader(flinger.replace("44100  3   1  2", "44100  3   e  2")))!!
        val (_, t) = f.playing()!!
        assertEquals(10301, t.uid)
        assertEquals(14, t.usage)
    }

    @Test
    fun aFastTracksRowDoesntEndTheTable() {
        // A fast track, and one of a single sound, before the music: their types are a mark with a number, and two.
        val fast = "                    F3     118    yes    5190/  10255     889     119 A  0x401 00000001 00000001  48000  2   d  4     0     0\n" +
            "                  F2 S     119     no    5190/  10255     889     120 I  0x401 00000001 00000001  48000  2   5  4     0     0\n"
        val f = parseFlinger(reader(flinger.replace("2 Tracks of which 1", "4 Tracks of which 2")
            .replace("                    120     no", fast + "                    120     no")))!!
        assertEquals(4, f.outputs[0].tracks.size)
        assertEquals(44100, f.playing()!!.second.hz)
        assertEquals(1, f.playing()!!.second.usage)
    }

    @Test
    fun anUnreadableTrackDoesntHideTheNextOne() {
        for (dump in listOf(
            flinger.replace("00000001 00000001", "unknown 00000001"),
            flinger.replace("5190/  10255", "5190/  9999999999"),
        )) {
            val f = parseFlinger(reader(dump))!!
            assertEquals(10301, f.playing()?.second?.uid)
        }
    }

    @Test
    fun theTrackCountKeepsRowsOutsideTheTableOut() {
        val row = flinger.lineSequence().first { "131    yes" in it }
        val dump = flinger.replace(row, "${row.replace("yes", " no")}\n$row")
        val f = parseFlinger(reader(dump))!!
        assertEquals(2, f.outputs[0].tracks.size)
        assertNull(f.playing())
    }

    @Test
    fun aPausedTrackDoesntPlay() {
        // Android lists a track as playing for a moment after its app paused it: its state says paused.
        for (state in listOf("P", "p")) {
            val f = parseFlinger(reader(flinger.replace("905     133 A ", "905     133 $state ")))!!
            assertNull(f.playing())
        }
    }

    @Test
    fun nothingPlays() {
        val f = parseFlinger(reader(flinger.replace("   yes  ", "    no  ")))!!
        assertNull(f.playing())
    }

    @Test
    fun aNotificationIsntMusic() {
        // The media track paused, a notification sounding (usage 5): nothing plays, as music goes.
        val f = parseFlinger(reader(flinger.replace("   yes  ", "    no  ").replace("     no    5190/", "    yes    5190/").replace("44100  2   6  4", "44100  5   5  4")))!!
        assertTrue(f.outputs[0].tracks.any { it.active && it.usage == 5 })
        assertNull(f.playing())
    }

    // The Astra's ports: hi-fi USB through the mixer, a direct port for wired headphones, and no bit-perfect one.
    private val policy = """
        - Available output devices:
         1. Handle: 10; "primary"
           - Output MixPorts (2):
              7. "hifi_playback"; 0x0000 (AUDIO_OUTPUT_FLAG_NONE)
                 Port Hal ID: 7
               - Profiles (1):
                  1. ""; [dynamic format][dynamic channels][dynamic rates]; AUDIO_FORMAT_DEFAULT (0x0)
               - Supported devices (2):
                1. "usb_device_out"; {AUDIO_DEVICE_OUT_USB_DEVICE, @:}
                2. "usb_headset"; {AUDIO_DEVICE_OUT_USB_HEADSET, @:}
               - maxOpenCount: 1; curOpenCount: 0
              9. "direct_pcm_out"; 0x0001 (AUDIO_OUTPUT_FLAG_DIRECT)
               - Profiles (2):
                  1. ""; AUDIO_FORMAT_PCM_16_BIT (0x1)
                     sampling rates: 44100, 48000, 96000, 192000
                  2. ""; AUDIO_FORMAT_PCM_8_24_BIT (0x4)
                     sampling rates: 44100, 48000, 96000, 192000, 352800, 384000
               - Supported devices (2):
                1. "wired_headset"; {AUDIO_DEVICE_OUT_WIRED_HEADSET, @:}
                2. "bt_sco_out"; {AUDIO_DEVICE_OUT_BLUETOOTH_SCO, @:}
               - maxOpenCount: 1; curOpenCount: 0
           - Input MixPorts (1):
              1. "primary input"; 0x0000 (AUDIO_INPUT_FLAG_NONE)
    """

    @Test
    fun ports() {
        val c = parsePolicy(reader(policy))!!
        assertEquals(listOf("hifi_playback", "direct_pcm_out"), c.ports.map { it.name })
        assertFalse(c.bitPerfect)
        assertEquals(listOf("direct_pcm_out"), c.direct.map { it.name })
        assertEquals(384000, c.direct[0].maxHz)
        assertEquals(listOf("AUDIO_DEVICE_OUT_WIRED_HEADSET", "AUDIO_DEVICE_OUT_BLUETOOTH_SCO"), c.direct[0].devices)
        assertEquals(0, c.ports[0].maxHz) // Dynamic: whatever the DAC offers.
    }

    @Test
    fun bitPerfectPort() {
        val c = parsePolicy(reader(policy.replace("0x0000 (AUDIO_OUTPUT_FLAG_NONE)", "0x2000000 (AUDIO_OUTPUT_FLAG_BIT_PERFECT)")))!!
        assertTrue(c.bitPerfect)
    }

    @Test
    fun anUnroutedBitPerfectPortDoesNotBorrowAnotherPortsDevices() {
        val dump = policy.replace("0x0000 (AUDIO_OUTPUT_FLAG_NONE)", "0x2000000 (AUDIO_OUTPUT_FLAG_BIT_PERFECT)")
            .replaceFirst("- Supported devices (2)", "- Supported devices (0)")
            .lineSequence().filterNot { "AUDIO_DEVICE_OUT_USB_" in it }.joinToString("\n")
        val c = parsePolicy(reader(dump))!!
        assertTrue(c.ports[0].devices.isEmpty())
        assertTrue(c.ports[1].devices.isNotEmpty())
        assertFalse(c.bitPerfect)
    }

    @Test
    fun aFailedPolicyDumpIsNotAnUnsupportedDevice() {
        for (dump in listOf("", "Can't find service: media.audio_policy", "Permission Denial: can't dump AudioPolicyService")) {
            assertNull(parsePolicy(reader(dump)))
        }
        assertTrue(parsePolicy(reader("- Output MixPorts (0):\n- Input MixPorts (0):"))!!.ports.isEmpty())
    }

    @Test
    fun session() {
        val s = parseSession(
            reader(
                """
                MEDIA SESSION SERVICE (dumpsys media_session)
                  Media button session is com.example.music/media-session/3 (userId=0)
                    media-session com.example.music/media-session/3 (userId=0)
                      package=com.example.music
                      state=PlaybackState {state=PAUSED(2), position=1000}
                """,
            ),
        )!!
        assertEquals("com.example.music", s.app)
        assertEquals(false, s.playing)
        assertNull(parseSession(reader("MEDIA SESSION SERVICE\n  Media button session is null"))!!.app)
    }

    @Test
    fun headphones() {
        val h = parseHeadphones(
            reader(
                """
                Devices:
                    [DeviceInfo: type:0x10 (bt_sco) name: addr:XX:XX:XX:XX:00:00 codec: 0 group:-1]
                    [DeviceInfo: type:0x80 (bt_a2dp) name:Noble FoKus Amadeus addr:XX:XX:XX:XX:3E:95 identity addr:XX:XX:XX:XX:3E:95 codec: 23000000 group:-1 peer addr: peer identity addr: disabled modes: {}]
                """,
            ),
        )!!
        assertEquals("Noble FoKus Amadeus", h.name)
        assertEquals("XX:XX:XX:XX:3E:95", h.address)
        assertEquals("LDAC", codecName(h.codec))
        assertEquals("AAC", codecName(0x04000002))
    }

    // The Astra with a Cayin RU7, played by an app (uid 10484) through its own driver.
    private val usb = """
                USB MANAGER STATE (dumpsys usb):
                  alsa_manager={
                    cards_parser=0
                    alsa_devices={
                      card=1
                      device=0
                      name=Cayin RU7
                      has_output=true
                      has_input=false
                      address=/dev/bus/usb/001/002
                    }
                  }
                  permissions_manager={
                    user_permissions={
                      user_id=0
                      device_permissions={
                        device_name=/dev/bus/usb/001/002
                        uids=10484
                      }
                    }
                  }
                """

    @Test
    fun dacsAndWhoDrivesThem() {
        val d = parseUsb(reader(usb))!!
        assertEquals(1, d.size)
        assertEquals("Cayin RU7", d[0].name)
        assertEquals(setOf(10484), d[0].uids)
    }

    @Test
    fun aDacKeepsEveryAppGivenAccess() {
        val dump = usb.replace("uids=10484", "uids=10484\nuids=10485")
        assertEquals(setOf(10484, 10485), parseUsb(reader(dump))!!.single().uids)
    }

    @Test
    fun anAccessorysPermissionsDontBelongToTheDac() {
        val dump = usb.replace("uids=10484", """
            uids=10484
          }
          accessory_permissions={
            accessory_description=Another accessory
            uids=10485
        """.trimIndent())
        assertEquals(setOf(10484), parseUsb(reader(dump))!!.single().uids)
    }

    @Test
    fun names() {
        assertEquals("44.1 kHz", khz(44100))
        assertEquals("FLAC", formatShort(0x1B000000))
        assertEquals("24-bit", formatShort(0x6))
        assertEquals("PCM", formatLong(0x6))
        assertEquals("Bluetooth", deviceName("AUDIO_DEVICE_OUT_BLUETOOTH_A2DP"))
        assertEquals("wired headphones", deviceName("AUDIO_DEVICE_OUT_WIRED_HEADPHONE"))
    }

    // The S25's Bluetooth dump while LDAC played at 48 kHz: the send queue's counts, then every codec's block, the
    // one in use and the others, then the peers; the dump goes on after that. Only the block of the codec in use is read.
    private val bluetooth = """
        Bluetooth Status
          enabled: true
        A2DP State:
          TxQueue:
          Counts (enqueue/dequeue/readbuf)                        : 16322 / 54829 / 62333
          Counts (flushed/dropped/dropouts)                       : 0 / 1653 / 87
          Counts (max dropped)                                    : 19

          SS info:
          alf : 1 alf_ddb : 0 dm_level : 2

        A2DP LDAC State:
          Priority: 1000000
          Config: Rate=48000 Bits=24 Mode=STEREO
          Selectable: Rate=44100|48000|88200|96000 Bits=16|24|32 Mode=STEREO
          LDAC quality mode                                       : HIGH
          LDAC transmission bitrate (Kbps)                        : 990
          Effective MTU: 879

        A2DP AptX State:
          Priority: 3001
          Config: Rate=NONE Bits=NONE Mode=NONE

        A2DP AAC State:
          Priority: 2001
          Config: Rate=44100 Bits=16 Mode=STEREO
          Encoder interval (ms): 20

        A2DP Peers State:
          Source: active peer: xx:xx:xx:xx:3e:95
        A2DP State:
          Counts (flushed/dropped/dropouts)                       : 9 / 9 / 9
    """

    @Test
    fun theCodecInUseIsReadFromItsOwnBlock() {
        val l = parseLink(reader(bluetooth), "LDAC")!!
        assertEquals(48000, l.hz)
        assertEquals(24, l.bits)
        assertEquals(990, l.kbps)
        assertEquals("HIGH", l.quality)
        val aac = parseLink(reader(bluetooth), "AAC")!!
        assertEquals(44100, aac.hz)
        assertEquals(16, aac.bits)
        assertEquals(0, aac.kbps) // Only LDAC's block names a bit rate.
        assertEquals("", aac.quality)
    }

    @Test
    fun aCodecWithoutARateGivesNothing() {
        assertNull(parseLink(reader(bluetooth), "aptX")) // Its block is there, written "AptX", but names no rate.
        assertNull(parseLink(reader(bluetooth), "LC3")) // No block at all.
        // A phone whose audio chip encodes: no such blocks.
        assertNull(parseLink(reader("""
            Bluetooth Status
              enabled: true
              A2dpOffloadEnabled: true
        """), "LDAC"))
        assertNull(parseLink(reader("""
            A2DP LDAC State:
              Priority: 1000000
            DUMP TIMEOUT (2000ms) EXPIRED
        """), "LDAC"))
    }

    @Test
    fun codecSettingsAloneAreNotAnEncoderReading() {
        for (codec in listOf("LDAC", "AAC", "SBC", "aptX-HD", "Opus")) {
            val dump = """
                Bluetooth Status
                  A2dpOffloadEnabled: true
                A2DP $codec State:
                  Priority: 1000000
                  Config: Rate=48000 Bits=32 Mode=STEREO
                  Selectable: Rate=44100|48000|96000 Bits=16|24|32 Mode=STEREO
                  Local capability: Rate=44100|48000|96000 Bits=16|24|32 Mode=STEREO
                A2DP Other State:
                  Encoder interval (ms): 20
            """.trimIndent()
            assertNull(codec, parseLink(reader(dump), codec))
            val detail = if (codec == "Opus") "PCM read counts (expected/actual) : 1 / 1" else "Encoder interval (ms): 20"
            val software = dump.replace("A2DP Other State:", "  $detail\nA2DP Other State:")
            assertEquals(48000, parseLink(reader(software), codec)!!.hz)
        }
    }

    @Test
    fun anOutputSaysWhetherItSleeps() {
        val f = parseFlinger(reader(flinger))!!
        assertEquals(false, f.outputs[0].standby)
        assertNull(f.outputs[1].standby) // Its block has no such line.
        assertFalse(f.settling) // Awake, but a track plays on it.
        assertNull(f.waiting(10255)) // Its inactive ringtone is not paused music.
        assertNull(f.waiting(10301)) // Its track plays.
    }

    @Test
    fun anOutputAwakeAfterAPauseIsSettling() {
        fun paused(standby: String) = parseFlinger(reader("""
            Output thread 0xb400007a160da0b0, name AudioOut_975, tid 7817, type 1 (DIRECT):
              Standby: $standby
              Sample rate: 48000 Hz
              HAL format: 0x6 (AUDIO_FORMAT_PCM_24_BIT_PACKED)
              Output devices: 0x80 (AUDIO_DEVICE_OUT_BLUETOOTH_A2DP)
              AudioStreamOut: 0xb4000078960c8110 flags 0x1 (AUDIO_OUTPUT_FLAG_DIRECT)
              1 Tracks of which 0 are active
                Type     Id Active Client(pid/uid) Session Port Id S  Flags   Format Chn mask  SRate ST Usg CT  G db  L dB
                        236     no 10989/ 10292    1425     377 P  0x000 00000006 00000003  48000  3   1  0     0     0
              0 Effect Chains
        """))!!
        assertTrue(paused("no").settling)
        assertEquals(false, paused("no").waiting(10292)!!.standby)
        assertFalse(paused("yes").settling)
        assertEquals(true, paused("yes").waiting(10292)!!.standby)
    }

    @Test
    fun aPausedMusicTrackWinsOverTheAppsOtherSounds() {
        fun output(usage: Int, asleep: Boolean) = Output("MIXER", 48000, 1, emptyList(), "",
            listOf(Track(10001, false, 1, 3, 48000, usage)), emptyList(), asleep)
        val notification = output(5, true)
        val media = output(1, false)
        val f = Flinger(listOf(notification, media), emptyList())
        assertEquals(media, f.waiting(10001))
        assertNull(Flinger(listOf(notification), emptyList()).waiting(10001))
    }

    @Test
    fun unrelatedSoundThreadsDoNotKeepIdlePollingFast() {
        val notification = Output("MIXER", 48000, 1, emptyList(), "",
            listOf(Track(10001, false, 1, 3, 48000, 5)), emptyList(), false)
        assertFalse(Flinger(listOf(notification), emptyList()).settling)
    }

    @Test
    fun aPausedClipDoesNotKeepIdlePollingFast() {
        val dump = flinger.replace("131    yes", "F2 S 131     no")
        assertFalse(parseFlinger(reader(dump))!!.settling)
    }

    @Test
    fun severalPausedMusicOutputsDoNotGuessWhichOneWasPlaying() {
        fun output(asleep: Boolean) = Output("DIRECT", 48000, 1, emptyList(), "",
            listOf(Track(10001, false, 1, 3, 48000, 1)), emptyList(), asleep)
        assertNull(Flinger(listOf(output(true), output(false)), emptyList()).waiting(10001))
    }

    @Test
    fun aClipBesideThePausedMusicIsNotTheMusic() {
        // A player's moment of silence, loaded whole, on the mixer, and its paused music on a direct output: as the
        // Astra lists them.
        val f = parseFlinger(reader("""
            Output thread 0xb400007b07e07650, name AudioOut_1D, tid 2935, type 0 (MIXER):
              Standby: yes
              Sample rate: 48000 Hz
              HAL format: 0x3 (AUDIO_FORMAT_PCM_32_BIT)
              Output devices: 0x80 (AUDIO_DEVICE_OUT_BLUETOOTH_A2DP)
              AudioStreamOut: 0xb4000078960c2550 flags 0x8 (AUDIO_OUTPUT_FLAG_DEEP_BUFFER)
              1 Tracks of which 0 are active
                Type     Id Active Client(pid/uid) Session Port Id S  Flags   Format Chn mask  SRate ST Usg CT  G db  L dB
                   S   1390     no   14410/  10292   10625    2311 p  0x600 00000001 00000001  48000  3   1  2     0     0
              0 Effect Chains
            Output thread 0xb400007a160da0b0, name AudioOut_F4D, tid 21486, type 1 (DIRECT):
              Standby: no
              Sample rate: 48000 Hz
              HAL format: 0x6 (AUDIO_FORMAT_PCM_24_BIT_PACKED)
              Output devices: 0x80 (AUDIO_DEVICE_OUT_BLUETOOTH_A2DP)
              AudioStreamOut: 0xb4000078960c8110 flags 0x1 (AUDIO_OUTPUT_FLAG_DIRECT)
              1 Tracks of which 0 are active
                Type     Id Active Client(pid/uid) Session Port Id S  Flags   Format Chn mask  SRate ST Usg CT  G db  L dB
                       1391     no   14410/  10292   10633    2315 P  0x000 00000006 00000003  48000  3   1  0     0     0
              0 Effect Chains
        """))!!
        assertTrue(f.outputs[0].tracks.single().clip)
        assertFalse(f.outputs[1].tracks.single().clip)
        assertEquals("DIRECT", f.waiting(10292)!!.type)
        assertEquals(false, f.waiting(10292)!!.standby)
        assertTrue(f.settling) // The direct output is still awake.
    }
}
