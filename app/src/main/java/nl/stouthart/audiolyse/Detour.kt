package nl.stouthart.audiolyse

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioManager
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.locks.LockSupport
import kotlin.concurrent.thread

/**
 * The Relay setting: the music app's sound by way of the relay (Relay.kt), to the direct output at the app's own rate,
 * past Android's mixer. The setting, and how it stands, for the screen; DetourService does the work.
 */
object Detour {
    /** How it stands: off, connecting, no relay, another install's relay, refused by Android, ready. */
    enum class State { OFF, CONNECTING, ABSENT, OLD, REFUSED, READY }

    @Volatile
    var state = State.OFF
        private set

    /** The app whose sound plays through Audiolyse now: its route has started. Null for none. */
    @Volatile
    var app: Int? = null
        private set

    /** Told of each change, on the connection's thread: the screen, while it shows. */
    val listeners = CopyOnWriteArraySet<() -> Unit>()

    internal fun set(s: State = state, uid: Int? = app) {
        if (s == state && uid == app) return
        state = s
        app = uid
        for (l in listeners) l()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("detour", Context.MODE_PRIVATE)

    /** The Relay setting: off until chosen. */
    fun wanted(c: Context) = prefs(c).getBoolean("on", false)

    fun want(c: Context, on: Boolean) = prefs(c).edit().putBoolean("on", on).apply()

    /**
     * The relay has run on this device: Relay shows in App settings from then on. Told by the relay itself, as it
     * starts the service with Relay off, or answers with Relay on.
     */
    fun seen(c: Context) = prefs(c).getBoolean("seen", false)

    internal fun see(c: Context) {
        if (seen(c)) return
        prefs(c).edit().putBoolean("seen", true).apply()
        for (l in listeners) l()
    }

    /**
     * What Relay audio's line in App settings says of [s]: with the app relayed, by its name. A relay from another
     * install isn't this one's: none runs for it.
     */
    fun says(c: Context, s: State = state): String {
        val uid = app
        if (s == State.READY && uid != null) return c.getString(R.string.detour_playing, name(c, uid))
        return c.getString(
            when (s) {
                State.OFF -> R.string.off
                State.CONNECTING -> R.string.detour_connecting
                State.ABSENT, State.OLD -> R.string.detour_absent
                State.REFUSED -> R.string.detour_refused
                State.READY -> R.string.detour_ready
            },
        )
    }

    private var named: Pair<Int, String>? = null // The app relayed last, by uid, and its name: asked of Android once

    private fun name(c: Context, uid: Int): String {
        named?.let { (u, n) -> if (u == uid) return n }
        val pm = c.packageManager
        val pkg = pm.getPackagesForUid(uid)?.firstOrNull() ?: return c.getString(R.string.the_music_app)
        return runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)
            .also { named = uid to it }
    }
}

private val LOOPBACK: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))

/**
 * The resync delay: the digital silence the output plays ahead of the sound each time it opens, in ms. Headphones and
 * DACs need a moment to lock onto a new stream, and what comes in that moment can crackle or be lost; with the silence
 * in front, they lock unheard.
 */
private const val RESYNC_MS = 250

/**
 * The connection to the relay, and the music app's sound from it played as it comes: on the direct output where the
 * device has one, at the app's own rate. Looked for every 2 s while there is no relay, and at once as one starts
 * ([poke]). The output opens with the first sound, and closes as the relay says it ends; the device is kept awake only
 * while it is open.
 */
class DetourClient(private val context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val awake = context.getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "audiolyse:detour").apply { setReferenceCounted(false) }
    private var out: Sink? = null // The connection's thread's alone
    private var failedAt = 0L // The uptime an output last failed to open: not tried again for 2 s
    private var rate = 0 // The relayed app's, as the relay told it; the output's

    @Volatile
    private var on = false

    @Volatile
    private var socket: Socket? = null
    private var thread: Thread? = null

    /** Connected from now on, until [stop]. */
    fun start() {
        if (on) return
        on = true
        Detour.set(Detour.State.CONNECTING)
        thread = thread(name = "detour", isDaemon = true) {
            while (on) {
                val wait = session()
                if (on) LockSupport.parkNanos(this, wait * 1_000_000L)
            }
        }
    }

    /** Connects at once where it waits for the relay: one that starts starts the service, which pokes this. */
    fun poke() {
        thread?.let(LockSupport::unpark)
    }

    /** Let go of at once: the app's sound goes back to Android's mixer as the relay sees the end. */
    fun stop() {
        on = false
        try {
            socket?.close() // Its read ends, and with it the connection
        } catch (e: IOException) {
            // Closed all the same
        }
        thread?.let { LockSupport.unpark(it) }
        thread = null
        Detour.set(Detour.State.OFF, null)
    }

    /** How it stands now, unless Relay was turned off meanwhile: that stands. */
    private fun set(s: Detour.State, uid: Int? = null) {
        if (on) Detour.set(s, uid)
    }

    /** One connection to the relay, to its end or the setting's: the ms to wait before the next. */
    private fun session(): Long {
        val s = Socket()
        socket = s
        try {
            if (!on) return 0
            s.connect(InetSocketAddress(LOOPBACK, RELAY_PORT), 1000)
            s.soTimeout = 5000 // The relay asks Android for its names first
            s.tcpNoDelay = true
            s.getOutputStream().write("${BuildConfig.VERSION_CODE}\n".toByteArray())
            val input = s.getInputStream()
            val state = when (line(input)) {
                "ready" -> Detour.State.READY
                "old" -> Detour.State.OLD
                "refused" -> Detour.State.REFUSED
                else -> Detour.State.ABSENT
            }
            set(state)
            if (state != Detour.State.ABSENT) Detour.see(context)
            if (state != Detour.State.READY) return if (state == Detour.State.OLD) 2000 else 10_000
            s.soTimeout = 0 // The relay is quiet while no app plays
            play(DataInputStream(input))
            set(Detour.State.ABSENT) // The relay ended
            return 2000
        } catch (e: IOException) {
            set(Detour.State.ABSENT)
            return 2000
        } finally {
            socket = null
            s.close()
            letGo()
        }
    }

    /**
     * The relay's messages, until it ends or Relay is turned off: an app's rate as its sound starts, the sound to the
     * output, its end to let go of it. Sound that waits here plays that much later, and the output takes it at the rate
     * it comes: what piles up while the output starts, a second or more over Bluetooth, would stay behind for good.
     * Past 200 ms, what waits is passed over, down to its last 20 ms.
     */
    private fun play(input: DataInputStream) {
        val message = ByteArray(HEADER + MOST)
        val buffer = ByteBuffer.allocateDirect(MOST)
        var behind = false
        while (on) {
            input.readFully(message, 0, HEADER)
            val size = size(message)
            if (size > MOST) throw IOException("message of $size")
            input.readFully(message, HEADER, size)
            when (message[0].toInt()) {
                ROUTE -> {
                    // Only a rate the relay tells of: one Android's output takes. Another could be no relay's.
                    val (r, uid) = ByteBuffer.wrap(message, HEADER, 8).let { it.int to it.int }
                    if (size != 8 || !fits(r)) throw IOException("route of $size bytes, at $r Hz")
                    if (r != rate) letGo() // Opened for another rate
                    rate = r
                    set(Detour.State.READY, uid)
                }
                IDLE -> {
                    letGo()
                    set(Detour.State.READY, null)
                }
                SOUND -> {
                    val chunk = rate / 50 * FRAME
                    val waiting = input.available()
                    if (waiting > 10 * chunk) behind = true
                    if (behind && waiting >= HEADER + chunk) continue
                    behind = false
                    write(message, size, buffer)
                }
            }
        }
    }

    /** [size] bytes of sound, in whole frames: Android's capture reads those. */
    private fun write(message: ByteArray, size: Int, buffer: ByteBuffer) {
        val whole = size - size % FRAME
        if (whole == 0) return
        if (rate <= 0) return // No route told yet
        val o = out ?: open() ?: return
        buffer.clear()
        buffer.put(message, HEADER, whole)
        put(o, buffer, whole)
    }

    /** [size] bytes of [buffer] to [o]; where that fails, the output is let go of, and the next sound opens one. */
    private fun put(o: Sink, buffer: ByteBuffer, size: Int): Boolean {
        var at = 0
        while (at < size) {
            val w = o.write(buffer, at, size - at)
            if (w <= 0) {
                Log.w(TAG, "detour: write $w")
                letGo()
                return false
            }
            at += w
        }
        return true
    }

    /**
     * An output for the app's sound, at its rate, started, with the resync delay's silence first; the device kept
     * awake until it is let go of, as the relay ends the route.
     */
    @SuppressLint("WakelockTimeout")
    private fun open(): Sink? {
        if (SystemClock.uptimeMillis() < failedAt + 2000) return null
        val o = Sink.open(audio, rate) { !on }
        if (o == null) {
            failedAt = SystemClock.uptimeMillis()
            return null
        }
        awake.acquire()
        out = o
        o.start()
        var left = silenceBytes(rate, RESYNC_MS)
        val zeros = ByteBuffer.allocateDirect(MOST) // Direct buffers start as zeros
        while (left > 0) {
            val n = minOf(left, MOST)
            if (!put(o, zeros, n)) return null
            left -= n
        }
        return o
    }

    /** Lets go of the output, and of the device: as the route ends, or Relay does. The next sound opens one again. */
    private fun letGo() {
        val o = out ?: return
        out = null
        o.close()
        awake.release()
    }
}
