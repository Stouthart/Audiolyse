package nl.stouthart.audiolyse

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import java.io.BufferedReader
import java.time.LocalDate

const val TAG = "Audiolyse"

/** The app may read dumps: granted over adb, as the README says. */
fun Context.dumpable() = checkSelfPermission(Manifest.permission.DUMP) == PackageManager.PERMISSION_GRANTED

/** Runs dumpsys for one service and hands its output to [read], which may stop early; null on any failure. */
internal fun <T> dumpsys(service: String, read: (BufferedReader) -> T?): T? {
    val p = try {
        // stderr joins stdout, which is read: a full, unread stderr pipe could otherwise stall the dump.
        // -T: a service that hangs gives up after 2 s, not dumpsys's default 10.
        ProcessBuilder("dumpsys", "-T", "2000", service).redirectErrorStream(true).start()
    } catch (e: Exception) {
        Log.w(TAG, "dumpsys $service: no start", e)
        return null
    }
    return try {
        p.inputStream.bufferedReader().use(read)
    } catch (e: Exception) {
        Log.w(TAG, "dumpsys $service", e)
        null
    } finally {
        p.destroy() // Stops the dump once [read] has what it needs.
    }
}

/** A sample rate as every screen shows it: "44.1 kHz", "96 kHz", "22.05 kHz", exact and without trailing zeros. */
fun khz(hz: Int) = if (hz % 1000 == 0) "${hz / 1000} kHz" else "${hz / 1000.0} kHz"

// ---- The mixer side: media.audio_flinger ----

/**
 * A track as an app hands it to Android: its app ([uid], absent from Android 14's table), whether it plays now,
 * its format (an AUDIO_FORMAT_ value), channel mask, rate and usage (1: media), how many frames Android counted short since it
 * opened ([underruns]), and the final volume Android gives it in dB ([gainDb]: 0 for none, minus infinity for
 * silence); each null where the dump has no such column. A [clip] is loaded whole beforehand (Android's static track),
 * as a click or the moment of silence a player keeps beside its music: never the music itself. [session] ties it to
 * the effects that act on this stream, rather than another app's stream on the same output. [pid]: the process that
 * plays it, by which Relay's own track is told apart, on every Android.
 */
class Track(
    val uid: Int?, val active: Boolean, val format: Int, val channels: Int, val hz: Int, val usage: Int,
    val underruns: Long? = null, val gainDb: Double? = null, val clip: Boolean = false, val session: Int? = null,
    val pid: Int? = null,
)

internal val Track.music get() = !clip && (usage == 1 || usage == 14 || usage == 0)

/**
 * An output thread: what Android calls it ([type]: MIXER, DIRECT, OFFLOAD, SPATIALIZER, BIT_PERFECT…), its rate and
 * format toward the hardware, the devices it plays to, its flags (DEEP_BUFFER, PRIMARY, FAST…) and its tracks.
 */
class Output(
    val type: String, val hz: Int, val format: Int, val devices: List<String>, val flags: String, val tracks: List<Track>,
    val effects: List<Effect>, // Its own effect chains: what acts on what it plays.
    val standby: Boolean? = null, // Asleep, as a moment after its music paused; null where the dump doesn't say.
) {
    /** Mixed with whatever else plays, at its own rate: anything but a thread that passes one stream straight on. */
    val mixed get() = type == "MIXER" || type == "SPATIALIZER" || type == "DUPLICATING"
}

/** An audio effect Android has loaded, such as DTS Audio or Dolby, and whether it's on. */
class Effect(val name: String, val on: Boolean, val session: Int = 0)

/**
 * The output threads, and the orphan effects the audio chip switches itself, as DTS on the Astra, which acts on the
 * speaker only. Other orphans are parked, attached to no output, and act on nothing.
 */
class Flinger(val outputs: List<Output>, val orphans: List<Effect>) {
    /**
     * The music that plays now, with its output, as Android sorts sound: media (1) first, then a game (14), then an
     * app that names no usage (0). Not a notification, a ringtone, a call, the keyboard's click or navigation, which
     * would take over the screen for the moment they sound. Nor this app's own, of process [own]: Relay plays what
     * a music app does, and that app's track is the one that counts.
     */
    fun playing(own: Int = -1): Pair<Output, Track>? {
        var game: Pair<Output, Track>? = null
        var unnamed: Pair<Output, Track>? = null
        for (o in outputs) for (t in o.tracks) {
            if (!t.active || !t.music || t.pid == own) continue
            when (t.usage) {
                1 -> return o to t
                14 -> if (game == null) game = o to t
                else -> if (unnamed == null) unnamed = o to t
            }
        }
        return game ?: unnamed
    }

    /** Relay's own track, of process [own], where it plays now: a music app's sound on its way to the device. */
    fun detour(own: Int): Pair<Output, Track>? {
        for (o in outputs) for (t in o.tracks) if (t.active && t.pid == own) return o to t
        return null
    }

    /**
     * A single output holding [uid]'s paused music; several could include an older stream, so none is guessed. A clip
     * doesn't count: a player may keep one on the mixer beside its music on a direct output, which is the one meant.
     */
    fun waiting(uid: Int) = outputs.singleOrNull { o -> o.tracks.any { it.uid == uid && !it.active && it.music } }

    /** A music output is still awake after a pause; unrelated sound threads don't keep idle polling fast. */
    val settling get() = outputs.any { o -> o.standby == false && o.tracks.any { it.music } && o.tracks.none { it.active } }

    /** [t]'s session effects, the output-wide ones, and on the speaker the chip's; each name once. */
    fun effects(o: Output, t: Track) = (
        o.effects.filter { it.session <= 0 || it.session == t.session } +
            orphans.takeIf { "AUDIO_DEVICE_OUT_SPEAKER" in o.devices }.orEmpty()
        ).groupBy { it.name }.map { (n, e) -> Effect(n, e.any { it.on }) }
}

fun Context.flinger() = if (dumpable()) dumpsys("media.audio_flinger") { parseFlinger(it) } else null

// "  Id Active Client(pid/uid) Session Port Id S Flags Format Chn mask SRate ST Usg CT": a track's row, after the
// type column, which is empty for a normal track, one mark for another kind and two for a fast track of one sound
// ("F3 S"). The pid and uid may stand apart: "5190/  10255"; Android 14 prints only the pid. S is the track's state.
private val TRACK = Regex("""^\s+(?:[A-Z?][A-Z0-9?]*\s+){0,2}(\d+)\s+(yes|no)\s+(\d+)(?:/\s*(\d+))?\s+(\d+)\s+\d+\s+(\S+)\s+0x[0-9a-fA-F]+\s+([0-9a-fA-F]{8})\s+([0-9a-fA-F]{8})\s+(\d+)\s+\d+\s+([0-9a-fA-F]+)""")

/** Where the "G" (gain) and "Underruns" columns stand among those after "Usg"; null for one the table lacks. */
private class Columns(val gain: Int?, val underruns: Int?)

/**
 * The columns of a track table, by its heading, counting each unit "dB" as part of the column before it, which the
 * rows don't repeat: gain 1 and underruns 11 as Android 16 and 17 print it.
 */
private fun columns(heading: String): Columns {
    val names = heading.trim().split(SPACES).filterNot { it.equals("dB", ignoreCase = true) }
    val usage = names.indexOf("Usg")
    fun at(name: String) = names.indexOf(name).takeIf { usage >= 0 && it > usage }?.let { it - usage - 1 }
    return Columns(at("G"), at("Underruns"))
}

/** A level in dB as the dump prints it: "-20", "-6.2", "-inf". */
private fun dB(text: String): Double? = if (text == "-inf") Double.NEGATIVE_INFINITY else text.toDoubleOrNull()

private val HEX = Regex("""0x([0-9a-fA-F]+)""")
private val DEVICE = Regex("""AUDIO_DEVICE_OUT_[A-Z0-9_]+""")
private val TRACKS = Regex("""^  (\d+) Tracks\b""")
private val SPACES = Regex("""\s+""")
private val EFFECT_ID = Regex("""^Effect ID (\d+):$""")
private val HAL_DUMP = Regex("""^Effect ID (\d+) HAL dump:$""")

// Android's EFFECT_FLAG_NO_PROCESS in an effect's flags: it processes no audio, as the volume listener a Qualcomm phone
// keeps on while music plays. Such an effect changes nothing, so it isn't listed.
private const val NO_PROCESS = 0x00800000L

// The audio chip's own switch for DTS, which the DTS:X Ultra app on the Astra sets past Android's, whose "Enabled" then
// stays "n": in the effect's HAL dump, oldest first, as "11-15 08:21:05.530 UID 10313, 1 KVP received: DTS_ENABLE_STATE=on".
private val CHIP_SWITCH = Regex("""^(\d\d-\d\d \d\d:\d\d:\d\d\.\d+) UID .*KVP received: DTS_ENABLE_STATE=(on|off)$""")

/** An effect as the dump lists it: its id, by which its HAL dump names it, its name and Android's switch. */
private class Found(val id: Int, val name: String, val on: Boolean, val session: Int)

/**
 * The output threads, their tracks and effects, and the orphan effects in an audio_flinger dump. An input thread's
 * effects, as a call's echo canceling, act on what's recorded: not counted.
 */
fun parseFlinger(r: BufferedReader, date: LocalDate = LocalDate.now()): Flinger? {
    val outputs = ArrayList<Output>()
    val found = ArrayList<List<Found>>() // Each output's effects, settled once the chip's switches are read.
    val orphans = ArrayList<Found>()
    var effects = ArrayList<Found>() // The current output's.
    val switches = HashMap<Int, Pair<String, Boolean>>() // The chip's newest switch per effect id, with its time.
    val today = date.toString().substring(5)
    var effectId = -1
    var halId = -1 // The effect whose HAL dump this is.
    var section = 0 // Where an effect block belongs: 1 the current output, 2 an input (none), 3 the orphans.
    var type: String? = null
    var hz = 0
    var format = 0
    var devices = emptyList<String>()
    var flags = ""
    var standby: Boolean? = null
    var tracks = ArrayList<Track>()
    var trackRows = 0
    var columns = Columns(null, null) // Where the table's columns after the usage stand, by its heading.
    var effectOn: Boolean? = null // The state line's "Enabled", until the effect's name.
    var effectSession: Int? = null
    var stateNext = false
    var silent = false // The current effect processes no audio, by its flags.
    fun close() {
        type?.let {
            outputs += Output(it, hz, format, devices, flags, tracks, emptyList(), standby)
            found += effects
        }
        type = null
    }
    while (true) {
        val l = r.readLine() ?: break
        // dumpsys's own line, "*** SERVICE '…' DUMP TIMEOUT (2000ms) EXPIRED ***": not every line searched for it.
        if (l.startsWith("*** ") && "DUMP TIMEOUT" in l) return null
        // The pattern only where a count can stand: about 25 to 150 of the 1,000 and more lines it was tried on.
        val count = if (type != null && l.length > 2 && l[2] in '0'..'9' && l.startsWith("  "))
            TRACKS.find(l)?.groupValues?.get(1)?.toIntOrNull() else null
        when {
            l.startsWith("Output thread ") -> {
                close()
                type = l.substringAfterLast('(').substringBefore(')')
                hz = 0
                format = 0
                devices = emptyList()
                flags = ""
                standby = null
                tracks = ArrayList()
                effects = ArrayList()
                trackRows = 0
                columns = Columns(null, null)
                section = 1
            }
            l.startsWith("Input thread ") || l.startsWith("Record thread ") -> {
                close()
                trackRows = 0
                section = 2
            }
            type != null && l.startsWith("  Standby: ") -> standby = l.substring(11).trim() == "yes"
            type != null && l.startsWith("  Sample rate: ") -> hz = l.substring(15).substringBefore(' ').toIntOrNull() ?: 0
            type != null && l.startsWith("  HAL format: ") -> format = HEX.find(l)?.groupValues?.get(1)?.toLong(16)?.toInt() ?: 0
            type != null && l.startsWith("  Output devices:") -> devices = DEVICE.findAll(l).map { it.value }.toList()
            type != null && l.startsWith("  AudioStreamOut: ") -> flags = l.substringAfterLast('(').substringBefore(')')
            count != null -> trackRows = count
            type != null && trackRows > 0 && l.startsWith("    ") -> {
                if (l.trimStart().startsWith("Type ")) {
                    columns = columns(l)
                } else {
                    // The table has as many rows as its first line tells: a row that can't be read is one of
                    // them, and is passed over, the music after it not; and what follows the table, as the
                    // thread's log of earlier tracks, isn't taken for its rows.
                    trackRows--
                    TRACK.find(l)?.let { m ->
                        val (_, active, pid, uid, session, state, fmt, mask, rate, usage) = m.destructured
                        val owner = uid.toIntOrNull()
                        if (uid.isNotEmpty() && owner == null) return@let
                        val hz = rate.toIntOrNull() ?: return@let
                        val kind = usage.toIntOrNull(16) ?: return@let
                        // A track that is paused ("P"), or about to be ("p"), may be listed as playing for a moment more.
                        val plays = active == "yes" && state != "P" && state != "p"
                        val rest = l.substring(m.range.last + 1).trim().split(SPACES)
                        // A fast track's count may end in its current underrun mark.
                        val frames = columns.underruns?.let { rest.getOrNull(it)?.trimEnd('<', '*', '?')?.toLongOrNull() }
                        val gain = columns.gain?.let { rest.getOrNull(it)?.let(::dB) }
                        // The table's Type, before the id: "S" for a static track, after "F1" and the like on a fast one.
                        val clip = "S" in l.substring(0, m.groups[1]!!.range.first).trim().split(SPACES)
                        tracks += Track(owner, plays, fmt.toLong(16).toInt(), mask.toLong(16).toInt(), hz, kind, frames, gain, clip, session.toIntOrNull(), pid.toIntOrNull())
                    }
                }
            }
            trackRows > 0 -> trackRows = 0
        }
        // An effect block, in a thread's chains or among the orphans: its state line, then its name. Each line tested
        // where its text starts; only those taken are trimmed, not a copy of every line.
        var i = 0
        while (i < l.length && l[i].isWhitespace()) i++
        when {
            l.startsWith("Orphan Effect Chains", i) -> section = 3
            l.startsWith("Effect ID ", i) -> {
                val t = l.trim()
                effectId = EFFECT_ID.find(t)?.groupValues?.get(1)?.toInt() ?: effectId
                halId = HAL_DUMP.find(t)?.groupValues?.get(1)?.toInt() ?: -1
            }
            halId >= 0 && "DTS_ENABLE_STATE=" in l -> CHIP_SWITCH.find(l.trim())?.let { m ->
                val (at, state) = m.destructured
                // The log omits the year: a month and day ahead of today belong to the year before.
                val year = if (at.substring(0, 5) > today) date.year - 1 else date.year
                val stamp = "$year-$at"
                if (stamp >= (switches[halId]?.first ?: "")) switches[halId] = stamp to (state == "on")
            }
            l.startsWith("Session State Registered Internal Enabled", i) -> stateNext = true
            stateNext -> {
                stateNext = false
                val fields = l.trim().split(SPACES)
                effectSession = fields.firstOrNull()?.toIntOrNull()
                effectOn = fields.getOrNull(4)?.let { it == "y" && fields.getOrNull(5) != "y" }
                silent = false
            }
            effectOn != null && l.startsWith("- flags: ", i) ->
                silent = (l.trim().removePrefix("- flags: ").substringBefore(' ').toLongOrNull(16) ?: 0L) and NO_PROCESS != 0L
            l.startsWith("- name: ", i) && effectOn != null -> {
                val name = l.trim().removePrefix("- name: ")
                val into = when (section) {
                    1 -> effects
                    3 -> orphans
                    else -> null
                }
                if (!silent) effectSession?.let { into?.add(Found(effectId, name, effectOn == true, it)) }
                effectOn = null
            }
        }
    }
    close()
    // Keep sessions apart until the playing track is known; the chip's switch wins where it has one.
    fun settle(f: List<Found>) = f.groupBy { it.session to it.name }
        .map { (key, e) -> Effect(key.second, e.any { switches[it.id]?.second ?: it.on }, key.first) }
    return Flinger(
        outputs.mapIndexed { i, o -> Output(o.type, o.hz, o.format, o.devices, o.flags, o.tracks, settle(found[i]), o.standby) },
        settle(orphans.filter { it.id in switches }),
    )
}

/** The bit depth, as the source's badge and the rows show it; float counts as 32-bit. The codec for a compressed stream. */
fun formatShort(f: Int) = when (f) {
    0x1 -> "16-bit"
    0x2 -> "8-bit"
    0x3, 0x5 -> "32-bit"
    0x4, 0x6 -> "24-bit"
    else -> codec(f) ?: "Compressed"
}

/** Whether [o] cuts [t] to 16 bits on its way to the hardware: the app hands it PCM of 24 or 32 bits, or float. */
fun cutTo16(t: Track, o: Output) = o.format == 0x1 && t.format in 0x3..0x6

/**
 * The bit rate of PCM as the app hands it to Android: rate × bits × channels, in kb/s, as 2822 for 44.1 kHz float
 * stereo; the 24 bits of 8_24 travel in 32. 0 for a compressed stream, whose rate isn't in the dump.
 */
fun kbps(t: Track): Int {
    val bits = when (t.format) {
        0x1 -> 16
        0x2 -> 8
        0x3, 0x4, 0x5 -> 32
        0x6 -> 24
        else -> return 0
    }
    return ((t.hz.toLong() * bits * Integer.bitCount(t.channels and CHANNEL_BITS) + 500) / 1000).toInt() // Rounded: 2116.8 is 2117.
}

/** The kind of samples, for the spec line: PCM, PCM float, or a compressed stream the audio chip decodes. */
fun formatLong(f: Int) = when (f) {
    0x1, 0x2, 0x3, 0x4, 0x6 -> "PCM"
    0x5 -> "PCM float"
    else -> "Decoded by the audio chip"
}

private fun codec(f: Int) = when (f.toLong() and 0xFF000000L) {
    0x01000000L -> "MP3"
    0x04000000L, 0x05000000L, 0x06000000L -> "AAC"
    0x07000000L -> "Vorbis"
    0x08000000L -> "Opus"
    0x09000000L -> "AC-3"
    0x0A000000L -> "E-AC-3"
    0x1B000000L -> "FLAC"
    0x1C000000L -> "ALAC"
    else -> null
}

/** A channel mask's channels: its top two bits say whether they're positions or indexes, as 0x80000003 for two. */
private const val CHANNEL_BITS = 0x3fffffff

/** Mono, Stereo or "6 channels", from a channel mask. */
fun channels(mask: Int) = when (val n = Integer.bitCount(mask and CHANNEL_BITS)) {
    1 -> "Mono"
    2 -> "Stereo"
    else -> "$n channels"
}

/** A device as people know it. */
fun deviceName(d: String) = when {
    "BLUETOOTH_A2DP" in d -> "Bluetooth"
    "BLE_" in d -> "Bluetooth LE Audio"
    "USB_DEVICE" in d || "USB_HEADSET" in d -> "USB DAC"
    "WIRED_HEAD" in d -> "wired headphones"
    "SPEAKER" in d -> "the speaker"
    "EARPIECE" in d -> "the earpiece"
    "HDMI" in d -> "HDMI"
    else -> d.removePrefix("AUDIO_DEVICE_OUT_").lowercase().replace('_', ' ')
}

/** An output's kind, by its flags and type: what the Output row says. */
fun outputName(o: Output) = when {
    o.type == "BIT_PERFECT" -> "Bit-perfect"
    o.type == "OFFLOAD" -> "Offload"
    o.type == "DIRECT" -> "Direct"
    o.type == "SPATIALIZER" -> "Spatializer"
    "DEEP_BUFFER" in o.flags -> "Deep buffer"
    "PRIMARY" in o.flags -> "Primary"
    "FAST" in o.flags -> "Fast"
    else -> "Mixer"
}

// ---- The headphones: audio ----

/** The Bluetooth headphones Android plays to, by name, and their codec (an AUDIO_FORMAT_ value, as LDAC's 0x23000000). */
class Headphones(val name: String, val codec: Int, val address: String = "")

fun Context.headphones() = if (dumpable()) dumpsys("audio") { parseHeadphones(it) } else null

/**
 * From the audio service's dump, its A2DP device: "[DeviceInfo: type:0x80 (bt_a2dp) name:Noble FoKus Amadeus addr:…
 * codec: 23000000 …]". Read without Bluetooth's own permission, which shows the codec only to an app the headphones
 * are paired with as a companion device.
 */
fun parseHeadphones(r: BufferedReader): Headphones? {
    while (true) {
        val l = r.readLine() ?: return null
        if ("DUMP TIMEOUT" in l) return null
        if ("(bt_a2dp) name:" !in l) continue
        val name = l.substringAfter("name:").substringBefore(" addr:").trim()
        val address = l.substringAfter(" addr:", "").substringBefore(' ').trim()
        val codec = l.substringAfter(" codec: ", "").substringBefore(' ').toLongOrNull(16)?.toInt() ?: 0
        return Headphones(name, codec, address)
    }
}

/** A Bluetooth codec by its AUDIO_FORMAT_ value. */
fun codecName(f: Int) = when (f.toLong() and 0xFF000000L) {
    0x1F000000L -> "SBC"
    0x04000000L -> "AAC"
    0x20000000L -> "aptX"
    0x21000000L -> "aptX HD"
    0x23000000L -> "LDAC"
    0x27000000L -> "aptX Adaptive"
    0x2B000000L -> "LC3"
    0x08000000L -> "Opus"
    else -> null
}

// ---- The Bluetooth codec as it runs: bluetooth_manager ----

/**
 * The codec as the phone's own Bluetooth stack runs it, where the stack encodes it itself (not where the audio chip
 * does, whose state isn't in the dump): its rate and depth ([hz], [bits]; 0 bits where it doesn't say), and for LDAC
 * its bit rate and quality mode ([kbps], [quality]: HIGH, MID, LOW or ABR).
 */
class Link(val hz: Int, val bits: Int, val kbps: Int, val quality: String)

/** Read once for what plays, not at every read: on some phones the Bluetooth stack's dump itself makes the music skip. */
fun Context.link(codec: String) = if (dumpable()) dumpsys("bluetooth_manager") { parseLink(it, codec) } else null

/** A codec's name as a heading has it and as [codecName] does, alike: "aptX-HD" and "aptX HD" are "aptxhd". */
private fun plain(name: String) = name.filter { it.isLetterOrDigit() }.lowercase()

/**
 * From the Bluetooth dump, the block of the codec in use, [codec] by its name, as "A2DP LDAC State:" with
 * "  Config: Rate=48000 Bits=24 Mode=STEREO", "  LDAC quality mode : HIGH" and "  LDAC transmission bitrate (Kbps) :
 * 990". Every codec has such a block, in use or not: only the one named counts. Null without that block or its rate,
 * as from a phone whose audio chip encodes. A settings-only block is not an encoder reading: encoder details must
 * be present too. The read ends with the block: the dump goes on for thousands of lines.
 */
fun parseLink(r: BufferedReader, codec: String): Link? {
    val want = plain(codec)
    var mine = false // Inside the block of the codec in use
    var hz = 0
    var bits = 0
    var kbps = 0
    var quality = ""
    var encoder = false
    while (true) {
        val l = r.readLine() ?: break
        if ("DUMP TIMEOUT" in l) return null
        if (l.isBlank()) continue
        if (!l.startsWith(" ")) { // A heading
            if (mine) break // Past the block
            mine = l.startsWith("A2DP ") && l.endsWith(" State:") && plain(l.removePrefix("A2DP ").removeSuffix(" State:")) == want
            continue
        }
        if (!mine) continue
        when {
            l.startsWith("  Config: ") -> {
                hz = l.substringAfter("Rate=", "").substringBefore(' ').toIntOrNull() ?: 0
                bits = l.substringAfter("Bits=", "").substringBefore(' ').toIntOrNull() ?: 0
            }
            l.startsWith("  LDAC quality mode") -> {
                quality = l.substringAfter(": ", "").trim()
                if (quality.isNotEmpty()) encoder = true
            }
            l.startsWith("  LDAC transmission bitrate") -> kbps = l.substringAfter(": ", "").trim().toIntOrNull() ?: 0
            l.startsWith("  Encoder interval (ms):") || l.startsWith("  PCM read counts (expected/actual)") -> encoder = true
        }
    }
    return if (hz > 0 && encoder) Link(hz, bits, kbps, quality) else null
}

// ---- A USB DAC an app drives itself: usb ----

/**
 * A USB DAC as Android's sound layer lists it ([name], as "Cayin RU7"), and the apps (by [uids]) given direct access
 * to it: a player with its own USB driver, which sends it the music past Android.
 */
class Dac(val name: String, val uids: Set<Int>)

fun Context.dacs() = if (dumpable()) dumpsys("usb") { parseUsb(it) } else null

/**
 * From the USB service's dump: each output in "alsa_devices" by its name and address, and in "device_permissions"
 * the uids that may open that address.
 */
fun parseUsb(r: BufferedReader): List<Dac>? {
    val outputs = LinkedHashMap<String, String>() // Address → name.
    val access = HashMap<String, MutableSet<Int>>()
    var name = ""
    var output = false
    var device = ""
    while (true) {
        val l = r.readLine() ?: break
        if ("DUMP TIMEOUT" in l) return null
        val t = l.trim()
        when {
            t.startsWith("card=") || t == "}" -> { // A device's block starts or ends.
                name = ""
                output = false
                device = ""
            }
            t.startsWith("name=") -> name = t.removePrefix("name=")
            t.startsWith("has_output=") -> output = t == "has_output=true"
            t.startsWith("address=") && output -> outputs[t.removePrefix("address=")] = name
            t.startsWith("device_name=") -> device = t.removePrefix("device_name=")
            t.startsWith("uids=") && device.isNotEmpty() ->
                access.getOrPut(device) { HashSet() }.addAll(t.removePrefix("uids=").split(Regex("[^0-9]+")).mapNotNull { it.toIntOrNull() })
        }
    }
    return outputs.map { (address, n) -> Dac(n, access[address] ?: emptySet()) }
}

// ---- What the phone can do: media.audio_policy ----

/** An output port the phone's audio setup declares: its flags, its highest rate (0: whatever the device offers). */
class Port(val name: String, val flags: String, val maxHz: Int, val devices: List<String>)

class Caps(val ports: List<Port>) {
    /** A port that hands a stream on untouched, as Android 14's bit-perfect mode needs. */
    val bitPerfect get() = ports.any { "BIT_PERFECT" in it.flags && it.devices.isNotEmpty() }

    /** Direct PCM ports, without the mixer: not offload, not the low-latency mmap ones. */
    val direct get() = ports.filter { "DIRECT" in it.flags && "COMPRESS_OFFLOAD" !in it.flags && "MMAP" !in it.flags }
}

fun Context.caps() = if (dumpable()) dumpsys("media.audio_policy") { parsePolicy(it) } else null

private val PORT = Regex("""^\s+\d+\. "([^"]*)"; 0x[0-9a-fA-F]+ \(([^)]*)\)""")

/** The output ports of every module in an audio_policy dump; null if no output section was read. */
fun parsePolicy(r: BufferedReader): Caps? {
    val ports = ArrayList<Port>()
    var outputs = false
    var sawOutputs = false
    var name: String? = null
    var flags = ""
    var maxHz = 0
    var devices = ArrayList<String>()
    var inDevices = false
    fun close() {
        name?.let { ports += Port(it, flags, maxHz, devices) }
        name = null
    }
    while (true) {
        val l = r.readLine() ?: break
        if ("DUMP TIMEOUT" in l) return null
        val t = l.trim()
        when {
            t.startsWith("- Output MixPorts") -> {
                outputs = true
                sawOutputs = true
            }
            t.startsWith("- Input MixPorts") || t.startsWith("- Declared devices") || t.startsWith("- Audio Routes") -> {
                close()
                outputs = false
            }
            !outputs -> Unit
            // A port's line: "7. "hifi_playback"; 0x0000 (AUDIO_OUTPUT_FLAG_NONE)". A device's has "; {" instead.
            PORT.containsMatchIn(l) -> {
                val m = PORT.find(l)!!
                close()
                name = m.groupValues[1]
                flags = m.groupValues[2]
                maxHz = 0
                devices = ArrayList()
                inDevices = false
            }
            t.startsWith("sampling rates: ") ->
                maxHz = maxOf(maxHz, t.removePrefix("sampling rates: ").split(", ").maxOf { it.trim().toIntOrNull() ?: 0 })
            t.startsWith("- Supported devices") -> inDevices = true
            inDevices && "AUDIO_DEVICE_OUT_" in t -> devices += DEVICE.find(t)!!.value
            t.startsWith("- maxOpenCount") -> inDevices = false
        }
    }
    close()
    return if (sawOutputs) Caps(ports) else null
}

// ---- The music app: media_session ----

/** The app that gets the play and pause keys, and whether it plays (true), waits (false) or neither (null). */
class Session(val app: String?, val playing: Boolean?)

fun Context.session() = if (dumpable()) dumpsys("media_session") { parseSession(it) } else null

/**
 * From a media session dump: the session named in "Media button session is <package>/<tag>/<n> (userId=0)", then its
 * own block's "state=PlaybackState {state=PLAYING(3), …". Buffering, seeking or skipping counts as playing; stopped
 * as waiting, as Play starts it again; none, an error or no state at all as nothing to control.
 */
fun parseSession(r: BufferedReader): Session? {
    var id = ""
    var mine = false
    while (true) {
        val l = r.readLine() ?: return Session(null, null)
        if ("DUMP TIMEOUT" in l) return null
        if (id.isEmpty()) {
            if (l.startsWith("  Media button session is ")) {
                id = l.removePrefix("  Media button session is ").substringBefore(" (userId")
                if ('/' !in id) return Session(null, null) // "null": no app takes the keys.
            }
            continue
        }
        val t = l.trim()
        if (t.endsWith(")") && " $id (userId" in t) mine = true // The block's first line: "<tag> <id> (userId=0)".
        else if (mine && t.startsWith("state=")) {
            val p = when (t.substringAfter("state=PlaybackState {state=", "").substringAfter('(').substringBefore(')').toIntOrNull()) {
                3, 4, 5, 6, 8, 9, 10, 11 -> true
                1, 2 -> false
                else -> null
            }
            return Session(id.substringBefore('/'), p)
        }
    }
}
