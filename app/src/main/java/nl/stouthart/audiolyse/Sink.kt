package nl.stouthart.audiolyse

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.SystemClock
import android.util.Log
import java.nio.ByteBuffer

/** The platform's native player with the direct flag: direct.c. */
object Direct {
    /**
     * Whether this Android has that player in a form direct.c knows. Asked on Android 14 to 17 alone, the versions
     * it was read on: a later one may keep the names and change what is behind them.
     */
    val ready: Boolean by lazy {
        if (Build.VERSION.SDK_INT !in 34..37) return@lazy false
        try {
            System.loadLibrary("audiolyse")
            init()
        } catch (e: UnsatisfiedLinkError) {
            Log.w(TAG, "direct output unavailable", e)
            false
        }
    }

    private external fun init(): Boolean

    external fun open(rate: Int, format: Int, mask: Int): Long

    external fun outputRate(handle: Long): Int

    external fun outputFormat(handle: Long): Int

    external fun granted(handle: Long): Boolean

    external fun start(handle: Long): Int

    external fun write(handle: Long, buffer: ByteBuffer, offset: Int, length: Int): Int

    external fun close(handle: Long)
}

/** How long after a direct stream closed the next first asks for one: Android lets go 0.4 s or later. */
private const val FIRST_TRY_MS = 300L

/** How long after a direct stream closed a 16-bit one is tried in 24-bit too: Android has let go by then. */
private const val WIDEN_AFTER_MS = 600L

/** Where Relay's samples go: 16-bit stereo, at the music app's own rate. */
interface Sink {
    /** The rate the output behind the stream runs at, as it is now; 0 when Android doesn't tell. */
    val outputRate: Int

    /**
     * The stream is on the direct output: the output runs in the stream's own rate and sample format, and the device
     * has a direct output for what it plays to now. A mixer that happens to run in that rate and format isn't one.
     */
    val direct: Boolean

    fun start()

    /** Bytes taken from [buffer], waiting for room while playing; negative when it failed. */
    fun write(buffer: ByteBuffer, offset: Int, length: Int): Int

    fun close()

    companion object {
        /**
         * The direct output where the device has one for what it plays to: Android falls back to its mixer by itself
         * where it hasn't. A 16-bit stream goes to it in 24-bit where it takes that and refuses 16-bit. The public
         * player only on an Android whose native player direct.c doesn't know. Null once [gone], as when Relay is
         * turned off meanwhile.
         */
        fun open(audio: AudioManager, rate: Int, gone: () -> Boolean): Sink? {
            if (Direct.ready) {
                // Android lets go of a direct output a moment after its stream closes, and has only one: a stream
                // opened right after another lands on the mixer. Seen by what the stream got, and tried again,
                // every 50 ms, as soon as Android lets go: only where the device has a direct output for this stream
                // on what it plays to. Without one there is nothing to wait for.
                val closed = closedAt // A try that lands on the mixer sets it anew
                val since = SystemClock.elapsedRealtime() - closed
                val widens = directHere(rate, 24)
                val wait = since < 1000 && (widens || directHere(rate, 16))
                // While the stream before is still held, 16-bit and 24-bit both land on the mixer. Let go between those
                // two tries, the 24-bit one would get it also where 16-bit is taken: 24-bit only once Android has.
                val widenFrom = if (wait) closed + WIDEN_AFTER_MS else 0L
                // Android takes 0.4 to 0.55 s to let go: a try before that only opens a stream on its mixer and shuts
                // it again, for nothing. The first waits for most of it, then every 50 ms.
                while (wait && !gone() && SystemClock.elapsedRealtime() < closed + FIRST_TRY_MS) Thread.sleep(10)
                var tries = if (wait) 18 else 1
                while (true) {
                    if (gone()) return null
                    val handle = Direct.open(rate, 1, 3) // 16-bit, stereo
                    if (handle == 0L) break
                    val o = NativeSink(handle, rate, 16)
                    if (o.outputRate == 0 || o.own && (!widens || o.direct)) return o
                    if (widens && SystemClock.elapsedRealtime() >= widenFrom) {
                        widened(rate)?.let {
                            o.close()
                            return it
                        }
                    }
                    if (--tries == 0) return o
                    o.close()
                    Thread.sleep(50)
                }
            }
            return PublicSink.open(rate)
        }

        /** The direct output in 24-bit for a 16-bit stream, or null where that doesn't get it either. */
        private fun widened(rate: Int): Sink? {
            val handle = Direct.open(rate, 6, 3) // 24-bit packed, stereo
            if (handle == 0L) return null
            val o = NativeSink(handle, rate, 24)
            if (o.own) return WidenedSink(o)
            o.close()
            return null
        }

        /** The elapsed realtime the last direct stream closed at. */
        @Volatile
        var closedAt = 0L
    }
}

/**
 * Takes 16-bit samples for a 24-bit stream, where a direct output refuses 16-bit and takes 24-bit, as a Legion Tab's
 * over Bluetooth at 44.1 kHz. The zero byte below each sample changes none of them.
 */
private class WidenedSink(private val wide: Sink) : Sink by wide {
    private var packed = ByteBuffer.allocateDirect(0)

    /** Bytes of [buffer] taken, as 16-bit counts them: the stream takes whole frames, so whole samples. */
    override fun write(buffer: ByteBuffer, offset: Int, length: Int): Int {
        val size = length / 2 * 3
        if (packed.capacity() < size) packed = ByteBuffer.allocateDirect(size)
        widen(buffer, offset, length, packed)
        val taken = wide.write(packed, 0, size)
        return if (taken < 0) taken else taken / 3 * 2
    }
}

/** The 16-bit samples of [from] as packed 24-bit at the start of [to], each with a zero byte below it. */
internal fun widen(from: ByteBuffer, offset: Int, length: Int, to: ByteBuffer) {
    for (i in 0 until length / 2) {
        to.put(3 * i, 0)
        to.put(3 * i + 1, from.get(offset + 2 * i))
        to.put(3 * i + 2, from.get(offset + 2 * i + 1))
    }
}

/** The bytes of [ms] of silence for 16-bit stereo at [rate] Hz: whole frames. */
internal fun silenceBytes(rate: Int, ms: Int): Int = if (rate <= 0 || ms <= 0) 0 else (rate.toLong() * ms / 1000).toInt() * 4

// Made at first use: the tests of this file's other functions run without Android's.
private val MUSIC by lazy {
    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
}

/**
 * What Android itself says of this kind of stream on the device it plays to now: whether a direct output takes it.
 * Asked each time: the device may be another by now, as headphones for the speaker.
 */
internal fun directHere(rate: Int, bits: Int): Boolean {
    val format = AudioFormat.Builder()
        .setSampleRate(rate)
        .setEncoding(if (bits == 16) AudioFormat.ENCODING_PCM_16BIT else AudioFormat.ENCODING_PCM_24BIT_PACKED)
        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
        .build()
    return AudioManager.getDirectPlaybackSupport(format, MUSIC) != AudioManager.DIRECT_PLAYBACK_NOT_SUPPORTED
}

private class NativeSink(private val handle: Long, private val rate: Int, private val bits: Int) : Sink {
    /** On a direct output, not a mixer standing in for one, that runs in the stream's own rate and sample format. */
    val own
        get() = Direct.granted(handle) && Direct.outputRate(handle) == rate &&
            Direct.outputFormat(handle) == if (bits == 16) 1 else 6

    override val direct get() = own && directHere(rate, bits)

    override val outputRate get() = Direct.outputRate(handle) // Asked each time: it follows a change of the codec's rate

    override fun start() {
        Direct.start(handle)
    }

    override fun write(buffer: ByteBuffer, offset: Int, length: Int) = Direct.write(handle, buffer, offset, length)

    override fun close() {
        Direct.close(handle)
        Sink.closedAt = SystemClock.elapsedRealtime()
    }
}

private class PublicSink(private val track: AudioTrack) : Sink {
    override val outputRate = 0
    override val direct = false

    override fun start() = track.play()

    override fun write(buffer: ByteBuffer, offset: Int, length: Int): Int {
        val part = buffer.duplicate()
        part.limit(offset + length).position(offset)
        return track.write(part, length, AudioTrack.WRITE_BLOCKING)
    }

    override fun close() = track.release()

    companion object {
        fun open(rate: Int): Sink? = try {
            val mask = AudioFormat.CHANNEL_OUT_STEREO
            val encoding = AudioFormat.ENCODING_PCM_16BIT
            val format = AudioFormat.Builder().setSampleRate(rate).setEncoding(encoding).setChannelMask(mask).build()
            PublicSink(
                AudioTrack.Builder()
                    .setAudioAttributes(MUSIC)
                    .setAudioFormat(format)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setBufferSizeInBytes(AudioTrack.getMinBufferSize(rate, mask, encoding).coerceAtLeast(1) * 2)
                    .build(),
            )
        } catch (e: RuntimeException) { // A format this device's public player refuses.
            null
        }
    }
}
