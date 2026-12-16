package nl.stouthart.audiolyse

import android.Manifest
import android.animation.LayoutTransition
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Paint
import android.graphics.Rect
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioMixerAttributes
import android.media.AudioPlaybackConfiguration
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.text.SpannableString
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

private const val POLL_MS = 2000L // While the screen shows and music plays: Android's audio state, read again.
private const val READ_MS = 2000L // What a read waits for the music app's state, the phone's abilities and the USB side, each.
private const val IDLE_MS = 10_000L // While nothing plays; playback starting and devices coming are read at once anyway.
private const val MEDIA_QUIET_MS = 300L // Playback notices come several to a change: one read, this long after the last.
private const val FRESH_MS = 1500L // After a Play/Pause tap, the music app's own state settles within this.

private const val SETTINGS_OPEN = "settings_open" // In the screen's saved state: the App settings card is open
private const val DEVICE_OPEN = "device_open" // And This device
private const val PATH_OPEN = "path_open" // And Audio path, which is open unless closed

private var View.shown: Boolean
    get() = visibility == View.VISIBLE
    set(v) {
        visibility = if (v) View.VISIBLE else View.GONE
    }

/** A row's verdict: good (green), a problem (orange), or neither (gray); none hides it. */
private data class Row(val key: Int, val value: String, val chip: String? = null, val color: Int = R.color.text2)

/**
 * The one screen: what plays and its verdict, Relay, the Audio path, This device, and the settings. It reads Android's
 * audio state; Relay, while on, plays a music app's sound itself, past the mixer.
 */
class MainActivity : Activity() {
    private val audio by lazy { getSystemService(AudioManager::class.java) }
    private val main = Handler(Looper.getMainLooper())
    private lateinit var name: TextView
    private lateinit var meta: TextView
    private lateinit var panel: View
    private lateinit var rate: TextView
    private lateinit var format: TextView
    private lateinit var play: ImageView
    private lateinit var spec: TextView
    private lateinit var state: TextView
    private lateinit var deviceSummary: TextView
    private lateinit var deviceRows: LinearLayout
    private lateinit var pathSummary: TextView
    private lateinit var pathRows: LinearLayout
    private lateinit var pathHeader: View
    private lateinit var pathChevron: View
    private lateinit var detourSetting: View
    private lateinit var detourSummary: TextView
    private val pid = Process.myPid() // Relay's track is this process's: not what plays, but where it goes.
    private val detourTold: () -> Unit = { main.post { if (started) detourSetting() } }
    private var left: String? = null // Why the relay leaves the music app that plays as it is, for Relay's line
    private var started = false // Between onStart and onStop.
    private var reading = false // One read at a time; one more if asked meanwhile.
    private var readAgain = false
    private var caps: Caps? = null // What the phone can do: read once per start, and again when a device comes or goes.
    private var capsStale = true
    private var last: Pair<String, Track>? = null // The app that played last and its source, shown while it waits.
    private val pool = Executors.newCachedThreadPool() // The reads, the dumps side by side.
    private val apps = HashMap<Int, String?>() // Each uid's package, and each package's name: asked of Android once.
    private val labels = HashMap<String, String>()
    private val tick = Runnable { if (started) read() }
    // The codec as the Bluetooth stack runs it, read once for what linkKey names: the headphones, their codec and the
    // output's rate. Not again until one of those changes or the screen comes back: on some phones that read itself
    // makes the music skip.
    private var link: Link? = null
    private var linkKey: String? = null
    private var linkGeneration = 0L

    private fun forgetLink() {
        link = null
        linkKey = null
        linkGeneration++
    }

    // Any app's playback starting, pausing or stopping, while visible: read once it settled.
    private val playback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>) {
            main.removeCallbacks(tick)
            main.postDelayed(tick, MEDIA_QUIET_MS)
        }
    }

    // A USB DAC or headphones coming or going: what the phone can do is read again.
    private val devices = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) = changed()

        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) {
            if (removed.any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }) forgetLink()
            changed()
        }

        private fun changed() {
            capsStale = true
            main.removeCallbacks(tick)
            main.postDelayed(tick, MEDIA_QUIET_MS)
        }
    }

    private var playing: Boolean? = null // What the play button shows: playing, waiting, or no app (no button).
    private var tapped = 0L // The uptime of the last Play/Pause tap here; for FRESH_MS on, see heeds().

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        uprightOnPhone()
        setContentView(R.layout.activity_main)
        name = findViewById(R.id.name)
        meta = findViewById(R.id.meta)
        panel = findViewById(R.id.panel)
        rate = findViewById(R.id.rate)
        format = findViewById(R.id.format)
        play = findViewById(R.id.play)
        play.setOnClickListener {
            val p = playing ?: return@setOnClickListener
            // The key a headset's button sends: Android hands it to the app that plays, or that played last.
            val key = if (p) KeyEvent.KEYCODE_MEDIA_PAUSE else KeyEvent.KEYCODE_MEDIA_PLAY
            audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))
            audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key))
            // At once; a read once the music app followed confirms it.
            playButton(!p)
            tapped = SystemClock.uptimeMillis()
            main.removeCallbacks(tick)
            main.postDelayed(tick, FRESH_MS)
        }
        spec = findViewById(R.id.spec)
        state = findViewById(R.id.state)
        deviceSummary = findViewById(R.id.device_summary)
        deviceRows = findViewById(R.id.device_rows)
        pathSummary = findViewById(R.id.path_summary)
        pathRows = findViewById(R.id.path_rows)
        pathHeader = findViewById(R.id.path_header)
        pathChevron = findViewById(R.id.path_chevron)
        detourSetting = findViewById(R.id.detour_setting)
        detourSummary = findViewById(R.id.detour_summary)
        detour()
        findViewById<TextView>(R.id.copyright).text = getString(R.string.copyright, BuildConfig.VERSION_NAME)
        val device = Settings.Global.getString(contentResolver, Settings.Global.DEVICE_NAME) ?: Build.MODEL
        deviceSummary.text = getString(R.string.device_summary, device, Build.VERSION.RELEASE)
        appearance()
        fold(b?.getBoolean(PATH_OPEN, true) != false, R.id.path_header, R.id.path_rows, R.id.path_chevron)
        fold(b?.getBoolean(DEVICE_OPEN) == true, R.id.device_header, R.id.device_rows, R.id.device_chevron)
        fold(b?.getBoolean(SETTINGS_OPEN) == true, R.id.settings_header, R.id.settings_body, R.id.settings_chevron)
    }

    /**
     * The Relay, Audio path, This device and App settings cards open and close with a tap on their title row, the
     * whole card while closed.
     * As [saved] has it: Audio path open at each start, the others closed; where Android rebuilds the screen, as for a
     * new Appearance, each as it was left.
     */
    private fun fold(saved: Boolean, headerId: Int, bodyId: Int, chevronId: Int) {
        val header: View = findViewById(headerId)
        val body: View = findViewById(bodyId)
        val chevron: View = findViewById(chevronId)
        fun open(o: Boolean) {
            body.shown = o
            header.stateDescription = getString(if (o) R.string.expanded else R.string.collapsed)
        }
        open(saved)
        chevron.rotation = if (body.shown) 180f else 0f
        val card = body.parent as ViewGroup
        card.layoutTransition.apply {
            setDuration(MOVE_MS)
            // The card grows while its rows fade in, and shrinks while they fade out: not one after the other.
            setStartDelay(LayoutTransition.APPEARING, 0)
            setStartDelay(LayoutTransition.CHANGE_DISAPPEARING, 0)
        }
        var scroll: LayoutTransition.TransitionListener? = null // An open still to scroll into view.
        header.setOnClickListener {
            val o = !body.shown
            scroll?.let { card.layoutTransition.removeTransitionListener(it) }
            scroll = null
            open(o)
            chevron.animate().rotation(if (o) 180f else 0f).duration = MOVE_MS
            if (o) scroll = into(card) { scroll === it }.also { card.layoutTransition.addTransitionListener(it) }
        }
    }

    /**
     * Scrolls all of [card] into view, with the margin below it, once it has grown: App settings is the last on the
     * screen, so it opens below the fold, and the others may on a small screen. Not before: while the card and the
     * screen grow, animated, a scroll stops at their height so far. [current]: the open is still the latest.
     */
    private fun into(card: ViewGroup, current: (LayoutTransition.TransitionListener) -> Boolean) =
        object : LayoutTransition.TransitionListener {
            private var done = false

            override fun startTransition(t: LayoutTransition, c: ViewGroup?, v: View?, type: Int) = Unit

            override fun endTransition(t: LayoutTransition, c: ViewGroup?, v: View?, type: Int) {
                if (done || type != LayoutTransition.CHANGE_APPEARING || t.isChangingLayout) return
                done = true
                card.post { t.removeTransitionListener(this) } // Not while it calls its listeners.
                if (!current(this)) return
                val gap = (16 * resources.displayMetrics.density).toInt()
                card.requestRectangleOnScreen(Rect(0, 0, card.width, card.height + gap), false)
            }
        }

    /** Relay, Off or On, from now on: its service starts or ends with it. */
    private fun detour() {
        val row: Choices = findViewById(R.id.detour)
        row.choose(if (Detour.wanted(this)) 1 else 0)
        for (i in 0 until row.childCount) row.getChildAt(i).setOnClickListener {
            if (i == row.chosen) return@setOnClickListener
            row.choose(i, slide = true)
            Detour.want(this, i == 1)
            val service = Intent(this, DetourService::class.java)
            if (i == 1) {
                // Its notification, which Android shows only where Audiolyse may notify: asked as Relay is turned on.
                if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)
                }
                startForegroundService(service)
            } else stopService(service)
            detourSetting()
        }
    }

    /**
     * Relay audio in App settings, once the relay has run on this device or while it is on; while on, how it stands
     * under it: in orange where it can't work.
     */
    private fun detourSetting() {
        val on = Detour.wanted(this)
        detourSetting.shown = on || Detour.seen(this)
        detourSummary.shown = on
        if (!on) return
        // With the service yet to start: looking for the relay, as it will.
        val s = if (Detour.state == Detour.State.OFF) Detour.State.CONNECTING else Detour.state
        detourSummary.put(left.takeIf { s == Detour.State.READY && Detour.app == null } ?: Detour.says(this, s))
        val fine = s == Detour.State.CONNECTING || s == Detour.State.READY
        detourSummary.setTextColor(getColor(if (fine) R.color.text2 else R.color.warning))
    }

    /** System, Light, Dark: Android recreates the screen in the new mode. */
    private fun appearance() {
        val row: Choices = findViewById(R.id.appearance)
        val choices = Array(row.childCount) { row.getChildAt(it) as TextView }
        row.choose(Appearance.get(this))
        for ((i, v) in choices.withIndex()) v.setOnClickListener {
            if (i == row.chosen) return@setOnClickListener
            // The pill slides first: a new mode has Android rebuild the screen, which would cut the slide short.
            row.choose(i, slide = true) { Appearance.set(this, i) }
        }
        fit(choices)
    }

    /** A row's labels at one size: the largest, from 14 sp down to 11, at which the longest fits its share of the row. */
    private fun fit(choices: Array<TextView>) {
        choices[0].addOnLayoutChangeListener { v, l, _, r, _, ol, _, or, _ ->
            if (r - l == or - ol) return@addOnLayoutChangeListener // Only on a new width.
            val t = v as TextView
            val room = t.width - t.paddingLeft - t.paddingRight
            val paint = Paint(t.paint)
            var sp = 14f
            while (sp > 11f) {
                paint.textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, resources.displayMetrics)
                if (choices.all { paint.measureText(it.text.toString()) <= room }) break
                sp -= 0.5f
            }
            t.post { for (c in choices) c.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp) } // Not inside the layout pass.
        }
    }


    // Allowed to notify: Relay's notification shows now, as its service posts it anew.
    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (results.firstOrNull() == PackageManager.PERMISSION_GRANTED && Detour.wanted(this)) {
            startForegroundService(Intent(this, DetourService::class.java))
        }
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putBoolean(SETTINGS_OPEN, findViewById<View>(R.id.settings_body).shown)
        out.putBoolean(DEVICE_OPEN, findViewById<View>(R.id.device_rows).shown)
        out.putBoolean(PATH_OPEN, pathRows.shown)
    }

    override fun onStart() {
        super.onStart()
        started = true
        audio.registerAudioPlaybackCallback(playback, main)
        audio.registerAudioDeviceCallback(devices, main)
        capsStale = true
        Detour.listeners += detourTold
        // Relay on, and its service not running, as after an update: started from here, as Android allows.
        if (Detour.wanted(this) && Detour.state == Detour.State.OFF) startForegroundService(Intent(this, DetourService::class.java))
        detourSetting()
        read()
    }

    override fun onDestroy() {
        pool.shutdownNow()
        super.onDestroy()
    }

    override fun onStop() {
        started = false
        audio.unregisterAudioPlaybackCallback(playback)
        audio.unregisterAudioDeviceCallback(devices)
        Detour.listeners -= detourTold
        main.removeCallbacks(tick)
        tapped = 0L // Back on screen, the first read shows what is.
        forgetLink() // A late answer from this start must not fill the next start's cache.
        super.onStop()
    }

    /** Android's audio state, read off the main thread (~20 ms), then shown; again in POLL_MS while the screen shows. */
    private fun read() {
        main.removeCallbacks(tick)
        if (reading) {
            readAgain = true
            return
        }
        reading = true
        val at = SystemClock.uptimeMillis()
        val needCaps = capsStale
        capsStale = false // A device that comes or goes during the read marks it stale again.
        val keyWas = linkKey
        val generation = linkGeneration
        runCatching {
            // All of it is handed over here, on the main thread: a read that handed over more from its own thread
            // could find the pool shut meanwhile, as when Android rebuilds the screen, and that stops the app.
            // The music app's state and, when asked, what the phone can do, beside the mixer's dump (~25 ms each).
            val sf = pool.submit<Session?> { session() }
            val cf = if (needCaps) pool.submit<Caps?> { caps() } else null
            // With a USB DAC connected: whether an app drives it itself, past Android.
            val df = pool.submit<List<Dac>?> {
                val usb = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                    .any { it.type == AudioDeviceInfo.TYPE_USB_DEVICE || it.type == AudioDeviceInfo.TYPE_USB_HEADSET }
                if (usb) dacs() else null
            }
            pool.execute {
                val f = flinger()
                val music = f?.playing(pid) // Once a read: what shows and how soon the next read comes go by the same.
                // A music app's sound relayed: Android's capture has the app's track, this app's own the device.
                val mine = music?.takeIf { m -> m.first.devices.any { "REMOTE_SUBMIX" in it } }?.let { f?.detour(pid) }
                val out = mine?.first ?: music?.first
                // The headphones' codec only while music plays to them: the audio service's dump is the longest.
                val h = if (out?.devices?.any { "BLUETOOTH_A2DP" in it } == true) headphones() else null
                // The codec as the phone's own Bluetooth stack runs it, where it tells: once, for other headphones,
                // another codec or another rate than the last read was for.
                val codec = h?.let { codecName(it.codec) }
                val key = if (h != null && codec != null && out != null) "${h.address}|${h.name}|$codec|${out.hz}" else null
                val readLink = key != null && key != keyWas
                val l = if (readLink && codec != null) link(codec) else null
                // Each with a deadline: one that never answers would leave the read unfinished, and the screen unrefreshed.
                val s = runCatching { sf.get(READ_MS, TimeUnit.MILLISECONDS) }.getOrNull()
                val c = runCatching { cf?.get(READ_MS, TimeUnit.MILLISECONDS) }.getOrNull()
                val u = runCatching { df.get(READ_MS, TimeUnit.MILLISECONDS) }.getOrNull()
                runOnUiThread {
                    reading = false
                    if (!started) return@runOnUiThread
                    if (generation != linkGeneration) {
                        if (readAgain) {
                            readAgain = false
                            read()
                        } // Otherwise the device callback's delayed read is already waiting.
                        return@runOnUiThread
                    }
                    if (readLink) { // Also when it gave nothing, as on a phone whose chip encodes: not asked again.
                        link = l
                        linkKey = key
                    }
                    // A failed read is tried again next time; the last good one stays meanwhile.
                    if (needCaps) if (c != null) caps = c else capsStale = true
                    if (readAgain) {
                        readAgain = false
                        return@runOnUiThread read()
                    }
                    // With DUMP, the music app's own state; without, only whether anything plays.
                    val p = s?.playing ?: audio.isMusicActive.takeIf { it }
                    if (heeds(at, p)) playButton(p)
                    show(f, music, mine, s, h, u, link.takeIf { key != null && key == linkKey })
                    // Soon again too while an output is still awake after its music paused: it sleeps within seconds.
                    main.postDelayed(tick, if (music != null || s?.playing == true || f?.settling == true) POLL_MS else IDLE_MS)
                }
                }
        }.onFailure { // Refused once the screen is gone.
            reading = false
            if (needCaps) capsStale = true
        }
    }

    /**
     * Whether a read begun at [at] that found [p] may show, after a Play/Pause tap here: not one begun before the tap,
     * nor one that still disagrees with it while the music app follows. Either would flip the button back.
     */
    private fun heeds(at: Long, p: Boolean?) = at >= tapped + FRESH_MS || at > tapped && p == playing

    private fun playButton(p: Boolean?) {
        val was = playing
        playing = p
        play.shown = p != null
        if (p == null || p == was) return // Its icon already: set again, it would be loaded and drawn again
        play.setImageResource(if (p) R.drawable.ic_pause else R.drawable.ic_play)
        play.contentDescription = getString(if (p) R.string.pause else R.string.play)
    }

    private var stated: Triple<Int, Int, String>? = null // The verdict shown: its icon, color and text

    private fun state(icon: Int, color: Int, text: CharSequence) {
        state.shown = true
        val now = Triple(icon, color, text.toString())
        if (now == stated) return // Set again, it would be laid out and drawn again, at each read
        stated = now
        val c = getColor(color)
        state.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0)
        state.compoundDrawableTintList = ColorStateList.valueOf(c)
        state.setTextColor(c)
        state.text = text
    }

    /** A text, set only where it changed: set again, even the same, a view is laid out and drawn again. */
    private fun TextView.put(s: CharSequence) {
        if (!TextUtils.equals(text, s)) text = s
    }

    /** The app's line: [what] in blue, as Playing, then the rest in gray. */
    private fun meta(what: String, rest: String?) {
        val line = listOfNotNull(what, rest).joinToString(" · ")
        if (!TextUtils.equals(meta.text, line)) meta.text = SpannableString(line).apply {
            setSpan(ForegroundColorSpan(getColor(R.color.accent_text)), 0, what.length, 0)
        }
        meta.setTextColor(getColor(R.color.text2))
        meta.shown = true
    }

    private fun label(pkg: String) = labels.getOrPut(pkg) {
        runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)
    }

    private fun app(uid: Int) = apps.getOrPut(uid) { packageManager.getPackagesForUid(uid)?.firstOrNull() }

    private fun show(
        f: Flinger?, p: Pair<Output, Track>?, mine: Pair<Output, Track>?, s: Session?, h: Headphones?, u: List<Dac>?, l: Link?,
    ) {
        showDevice(f)
        if (!dumpable()) {
            name.setText(R.string.needs_dump)
            name.setTextColor(getColor(R.color.warning))
            meta.text = getString(R.string.dump_hint)
            meta.setTextColor(getColor(R.color.text2))
            meta.shown = true
            panel.shown = false
            state.shown = false
            pathSummary.setText(R.string.path_idle)
            path(emptyList())
            return
        }
        name.setTextColor(getColor(R.color.text))
        val app = p?.second?.uid?.let { app(it) } ?: s?.app
        // The app drives a USB DAC itself, as a player with its own USB driver: what Android plays for it then, if
        // anything, isn't the music (such a player may keep a near-silent track on the speaker). Not when Android
        // plays its track anywhere else, as to the DAC or Bluetooth: Android keeps the app's access to the DAC
        // until it's unplugged, used or not. Nor while the app itself says it waits: nothing is sent then.
        val uid = p?.second?.uid ?: app?.let { runCatching { packageManager.getPackageUid(it, 0) }.getOrNull() }
        val own = u?.firstOrNull { uid != null && uid in it.uids }
            ?.takeIf { p == null || p.first.devices.isNotEmpty() && p.first.devices.all { it == "AUDIO_DEVICE_OUT_SPEAKER" } }
            ?.takeIf { !(s?.app == app && s?.playing == false) }
        if (p != null && app != null && own == null) last = app to p.second
        // A music app that plays while the relay waits, but on its own: it plays direct already, or this device has no
        // direct output for its rate, as the relay asks for one. Only while the relay waits: Relay's line in App
        // settings says so then.
        left = if (Detour.state != Detour.State.READY || Detour.app != null || mine != null || own != null) null
        else p?.let { (o, t) ->
            val who = app?.let { label(it) } ?: getString(R.string.the_music_app)
            when {
                !o.mixed -> getString(R.string.detour_left_direct, who)
                !directHere(t.hz, 16) && !directHere(t.hz, 24) -> getString(R.string.detour_left_mixer, who)
                else -> null
            }
        }
        detourSetting()
        when {
            p != null -> {
                name.put(app?.let { label(it) } ?: p.second.uid?.let { getString(R.string.app_uid, it) }
                    ?: getString(R.string.app_unknown))
                meta(getString(R.string.playing), getString(R.string.usage_media).takeIf { p.second.usage == 1 })
            }
            app != null -> {
                name.put(label(app))
                meta(getString(if (s?.playing == true) R.string.playing else R.string.paused), null)
            }
            else -> {
                name.put(getString(R.string.nothing_plays))
                meta.shown = false
            }
        }
        panel.shown = p != null || app != null
        if (own != null) return showOwn(own, name.text.toString())
        // The app says it plays, but Android has no track for it, as when it casts: what it played last isn't it.
        val elsewhere = p == null && s?.playing == true
        val src = p?.second ?: last?.takeIf { it.first == app && !elsewhere }?.second
        if (src != null) {
            rate.put(khz(src.hz))
            format.put(formatShort(src.format))
            format.shown = true
            // As a codec's line: the kind of samples, the channels, then the bit rate where it's known.
            val k = kbps(src)
            spec.put(if (k > 0) getString(R.string.spec_rate, formatLong(src.format), channels(src.channels), getString(R.string.kbps, k))
            else getString(R.string.spec, formatLong(src.format), channels(src.channels)))
        } else {
            rate.put(getString(R.string.no_rate))
            format.shown = false
            spec.put(getString(if (elsewhere) R.string.not_through_android else R.string.shows_when_playing))
        }
        if (p == null) {
            state.shown = false
            pathSummary.put(getString(if (elsewhere) R.string.not_through_android else R.string.path_idle))
            // While the app waits, the output that holds its track: awake a moment after the pause, then asleep.
            val waits = if (elsewhere) null else uid?.let { f?.waiting(it) }?.takeIf { it.standby != null }
            path(listOfNotNull(waits?.let {
                Row(R.string.output, getString(R.string.kind_rate, outputName(it), khz(it.hz), formatShort(it.format)),
                    getString(if (it.standby == true) R.string.chip_asleep else R.string.chip_awake))
            }))
            return
        }
        val fl = f ?: return // What plays came from f: it is there.
        if (mine != null) showDetoured(fl, p.first, p.second, mine, name.text.toString(), h, l)
        else showPath(fl, p.first, p.second, name.text.toString(), h, l)
    }

    /** An app that sends the music to [dac] itself: Android doesn't see its format, so none is shown, and no mixer. */
    private fun showOwn(dac: Dac, app: String) {
        rate.put(getString(R.string.no_rate))
        format.shown = false
        spec.put(getString(R.string.own_spec, dac.name))
        state(R.drawable.ic_check, R.color.text2, getString(R.string.own_state, dac.name))
        pathSummary.put(getString(R.string.own_path, app, dac.name))
        path(listOf(Row(R.string.output, getString(R.string.own_output)), Row(R.string.device, dac.name)))
    }

    /** The verdict under the source, and the Audio path's rows. */
    private fun showPath(f: Flinger, o: Output, t: Track, app: String, h: Headphones?, l: Link?) {
        // The relay's capture, the moment before Audiolyse's own output plays: the app's sound on its way to Audiolyse.
        val to = o.devices.firstOrNull()?.let { if ("REMOTE_SUBMIX" in it && Detour.app != null) "Audiolyse" else deviceName(it) } ?: "?"
        val effects = f.effects(o, t)
        val on = effects.filter { it.on }.joinToString(", ") { it.name }
        val cut = cutTo16(t, o)
        // What changes the sound without resampling it: an effect first, else bits cut off.
        val change = when {
            on.isNotEmpty() -> getString(R.string.effect_on, on)
            cut -> getString(R.string.cut_to, formatShort(o.format))
            else -> null
        }
        when {
            o.mixed && t.hz != o.hz -> state(R.drawable.ic_warning, R.color.warning, getString(R.string.resampled, khz(t.hz), khz(o.hz)))
            change != null -> {
                val text = if (o.hz > 0) getString(R.string.changed, change, khz(o.hz), to) else change
                state(R.drawable.ic_warning, R.color.warning, text)
            }
            o.mixed -> state(R.drawable.ic_check, R.color.success, getString(R.string.not_resampled, khz(t.hz), to))
            else -> { // By the output's rate, as the Output row below has it; without one, the words alone
                val text = if (o.hz > 0) getString(R.string.direct, khz(o.hz), to) else getString(R.string.direct_verdict)
                state(R.drawable.ic_check, R.color.success, text)
            }
        }
        pathSummary.put(getString(R.string.path_summary, app, outputName(o).lowercase(), khz(o.hz), to.removePrefix("the ")))
        val rows = ArrayList<Row>()
        outputRows(o, t, rows)
        if (cut) {
            val depths = getString(R.string.depth_change, formatShort(t.format), formatShort(o.format))
            rows += Row(R.string.bit_depth, depths, getString(R.string.chip_reduced), R.color.warning)
        }
        rows += Row(R.string.device, to.removePrefix("the ").replaceFirstChar { it.uppercase() })
        rows += effectsRow(effects)
        underrunsRow(t)?.let { rows += it }
        gainRow(t)?.let { rows += it }
        if (o.devices.any { "BLUETOOTH_A2DP" in it }) {
            rows += bluetoothRow(h)
            if (l != null) rows += codecRow(l, o)
        }
        path(rows)
    }

    /**
     * The verdict and the Audio path of a music app's sound relayed: Android's capture takes [t] at [o]'s rate
     * and depth, and this app's own track, [mine], plays it to the device. The capture's 16 bits are a limit of
     * Android's, not a fault: gray, as a limit of the phone is in This device.
     */
    private fun showDetoured(f: Flinger, o: Output, t: Track, mine: Pair<Output, Track>, app: String, h: Headphones?, l: Link?) {
        val (out, own) = mine
        val to = out.devices.firstOrNull()?.let { deviceName(it) } ?: "?"
        // The app's own on the capture's side, as its session's, and those on the way out.
        val effects = (f.effects(o, t) + f.effects(out, own)).groupBy { it.name }.map { (n, e) -> Effect(n, e.any { it.on }) }
        val on = effects.filter { it.on }.joinToString(", ") { it.name }
        when {
            t.hz != o.hz -> state(R.drawable.ic_warning, R.color.warning, getString(R.string.resampled, khz(t.hz), khz(o.hz)))
            out.mixed && own.hz != out.hz ->
                state(R.drawable.ic_warning, R.color.warning, getString(R.string.resampled, khz(own.hz), khz(out.hz)))
            on.isNotEmpty() ->
                state(R.drawable.ic_warning, R.color.warning, getString(R.string.changed, getString(R.string.effect_on, on), khz(out.hz), to))
            out.mixed -> state(R.drawable.ic_check, R.color.success, getString(R.string.detour_not_resampled, khz(own.hz), to))
            else -> state(R.drawable.ic_check, R.color.success, getString(R.string.detour_direct, khz(out.hz), to))
        }
        pathSummary.put(getString(R.string.detour_path, app, outputName(out).lowercase(), khz(out.hz), to.removePrefix("the ")))
        val rows = ArrayList<Row>()
        val capture = getString(R.string.rate_depth, khz(o.hz), formatShort(o.format))
        rows += if (t.hz == o.hz) Row(R.string.capture, capture, getString(R.string.chip_same_rate), R.color.success)
        else Row(R.string.capture, capture, getString(R.string.chip_resamples), R.color.warning)
        if (cutTo16(t, o)) {
            val depths = getString(R.string.depth_change, formatShort(t.format), formatShort(o.format))
            rows += Row(R.string.bit_depth, depths, getString(R.string.chip_reduced))
        }
        outputRows(out, own, rows)
        rows += Row(R.string.device, to.removePrefix("the ").replaceFirstChar { it.uppercase() })
        rows += effectsRow(effects)
        underrunsRow(own)?.let { rows += it }
        gainRow(own)?.let { rows += it }
        if (out.devices.any { "BLUETOOTH_A2DP" in it }) {
            rows += bluetoothRow(h)
            if (l != null) rows += codecRow(l, out)
        }
        path(rows)
    }

    /** The Output row for [o], and on a mixer the Mixer row: its rate against [t]'s, the same or resampled. */
    private fun outputRows(o: Output, t: Track, rows: MutableList<Row>) {
        val kind = getString(R.string.kind_rate, outputName(o), khz(o.hz), formatShort(o.format))
        rows += if (o.mixed) Row(R.string.output, kind, getString(R.string.chip_mixed))
        else Row(R.string.output, kind, getString(R.string.chip_direct), R.color.success)
        val mixer = getString(R.string.rate_depth, khz(o.hz), formatShort(o.format))
        if (o.mixed) rows += if (t.hz == o.hz) Row(R.string.mixer, mixer, getString(R.string.chip_same_rate), R.color.success)
        else Row(R.string.mixer, mixer, getString(R.string.chip_resamples), R.color.warning)
    }

    /**
     * Android's underrun frame count: none in green, else in orange. It can count source or output frames,
     * so dividing by one rate doesn't give the time of a gap. None where the dump doesn't have the column.
     */
    private fun underrunsRow(t: Track): Row? {
        val frames = t.underruns ?: return null
        if (frames == 0L) return Row(R.string.underruns, getString(R.string.underruns_none), getString(R.string.chip_none), R.color.success)
        val quantity = frames.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        return Row(R.string.underruns, getString(R.string.underruns_some), resources.getQuantityString(R.plurals.chip_frames, quantity, frames), R.color.warning)
    }

    /**
     * The gain Android gives the stream, the volume it asks of the output: none in green, else in orange, as it
     * lowers the level before the output. None where the dump has no such column.
     */
    private fun gainRow(t: Track): Row? {
        val db = t.gainDb ?: return null
        return when {
            db == Double.NEGATIVE_INFINITY -> Row(R.string.gain, getString(R.string.gain_muted), getString(R.string.chip_muted), R.color.warning)
            db == 0.0 -> Row(R.string.gain, getString(R.string.gain_none), getString(R.string.chip_none), R.color.success)
            else -> {
                val level = if (db % 1.0 == 0.0) db.toInt().toString() else db.toString()
                Row(R.string.gain, getString(R.string.gain_some), getString(R.string.chip_db, level), R.color.warning)
            }
        }
    }

    /** The effects on the playing output: on in orange, as they change the sound; off or none in green. */
    private fun effectsRow(e: List<Effect>): Row {
        if (e.isEmpty()) return Row(R.string.effects, getString(R.string.effects_none), getString(R.string.chip_none), R.color.success)
        // The badge says on or off; each effect only says it when they differ.
        val text = if (e.all { it.on } || e.none { it.on }) e.joinToString(" · ") { it.name }
        else e.joinToString(" · ") { getString(if (it.on) R.string.effect_on else R.string.effect_off, it.name) }
        return if (e.any { it.on }) Row(R.string.effects, text, getString(R.string.chip_on), R.color.warning)
        else Row(R.string.effects, text, getString(R.string.chip_off), R.color.success)
    }

    /**
     * The codec as the phone's Bluetooth stack runs it, against the rate the output hands it: the same in green, or
     * another in orange, as the music is then resampled on its way to the headphones.
     */
    private fun codecRow(l: Link, o: Output): Row {
        val text = listOfNotNull(
            if (l.bits > 0) getString(R.string.rate_depth, khz(l.hz), getString(R.string.bits, l.bits)) else khz(l.hz),
            getString(R.string.kbps, l.kbps).takeIf { l.kbps > 0 },
            l.quality.ifEmpty { null },
        ).joinToString(" · ")
        return when {
            o.hz <= 0 -> Row(R.string.codec, text)
            o.hz == l.hz -> Row(R.string.codec, text, getString(R.string.chip_same_rate), R.color.success)
            else -> Row(R.string.codec, text, getString(R.string.chip_resamples), R.color.warning)
        }
    }

    /** The headphones and their codec; LDAC with Hi-Res, as its badge has it. Its rate is the Codec row's, where read. */
    private fun bluetoothRow(h: Headphones?): Row {
        h ?: return Row(R.string.bluetooth, getString(R.string.codec_unreadable))
        val codec = codecName(h.codec)
        val text = listOfNotNull(h.name.ifEmpty { null }, codec).joinToString(" · ")
        return if (codec == "LDAC") Row(R.string.bluetooth, text, getString(R.string.chip_hi_res), R.color.success) else Row(R.string.bluetooth, text)
    }

    /** What the phone can do: bit-perfect over USB, direct output, a USB DAC, the mixer's rates now. */
    private fun showDevice(f: Flinger?) {
        val rows = ArrayList<Row>()
        val dac = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .firstOrNull { it.type == AudioDeviceInfo.TYPE_USB_DEVICE || it.type == AudioDeviceInfo.TYPE_USB_HEADSET }
        caps?.let { c ->
            // Without it, a limit of the phone rather than a fault: gray, not orange.
            rows += if (c.bitPerfect) {
                val text = if (dac != null && lacks441(dac)) R.string.bit_perfect_not_441 else R.string.bit_perfect_yes
                Row(R.string.bit_perfect, getString(text), getString(R.string.chip_yes), R.color.success)
            } else Row(R.string.bit_perfect, getString(R.string.bit_perfect_no), getString(R.string.chip_no))
            // Where skipping the mixer matters for music: headphones, wired or Bluetooth (a direct stream reaches the codec
            // at its own rate, as a player that asks for it shows), a USB DAC, line out, HDMI. Not the speaker or a call.
            val music = listOf(
                "WIRED_HEADPHONE", "WIRED_HEADSET", "BLUETOOTH_A2DP", "BLUETOOTH_A2DP_HEADPHONES", "BLUETOOTH_A2DP_SPEAKER",
                "BLE_HEADSET", "BLE_SPEAKER", "USB_DEVICE", "USB_HEADSET", "LINE", "HDMI",
            ).map { "AUDIO_DEVICE_OUT_$it" }
            val direct = c.direct.flatMap { it.devices }.filter { it in music }
                .map { deviceName(it).removePrefix("the ").replaceFirstChar { c -> c.uppercase() } }.distinct()
            val top = c.direct.filter { p -> p.devices.any { it in music } }.maxOfOrNull { it.maxHz } ?: 0
            val list = direct.joinToString(", ")
            rows += if (direct.isEmpty()) Row(R.string.direct_output, getString(R.string.direct_none), getString(R.string.chip_none))
            else Row(R.string.direct_output, if (top > 0) getString(R.string.up_to, list, khz(top)) else list, getString(R.string.chip_direct), R.color.success)
        }
        rows += if (dac == null) Row(R.string.usb_dac, getString(R.string.usb_none), getString(R.string.chip_none))
        else {
            val top = dac.sampleRates.maxOrNull()
            val name = dac.productName.toString()
            Row(R.string.usb_dac, if (top != null) getString(R.string.up_to, name, khz(top)) else name, getString(R.string.chip_connected), R.color.success)
        }
        f?.let { fl ->
            val rates = fl.outputs.filter { it.mixed && ("DEEP_BUFFER" in it.flags || "PRIMARY" in it.flags) && it.devices.isNotEmpty() }
                .map { "${deviceName(it.devices.first()).removePrefix("the ").replaceFirstChar { c -> c.uppercase() }} ${khz(it.hz)}" }.distinct()
            if (rates.isNotEmpty()) rows += Row(R.string.mixer, rates.joinToString(" · "))
        }
        rows(deviceRows, rows)
    }

    /** Whether bit-perfect mode lists rates for [dac], and 44.1 kHz, as nearly all music is, isn't one of them. */
    private fun lacks441(dac: AudioDeviceInfo): Boolean {
        val rates = runCatching { audio.getSupportedMixerAttributes(dac) }.getOrNull().orEmpty()
            .filter { it.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT }.map { it.format.sampleRate }
        return rates.isNotEmpty() && 44100 !in rates
    }

    /** Audio path's rows; its chevron and fold only while it has some: nothing playing has none. */
    private fun path(rows: List<Row>) {
        rows(pathRows, rows)
        val any = rows.isNotEmpty()
        pathChevron.shown = any
        pathHeader.isClickable = any
        pathHeader.stateDescription = if (!any) null
        else getString(if (pathRows.shown) R.string.expanded else R.string.collapsed)
    }

    /**
     * [rows] into [parent], 20dp below the title, 8dp apart, each with its verdict in its color. Only when they
     * changed: drawn again every read, TalkBack would lose its place, and the screen redo its layout for nothing.
     */
    private fun rows(parent: LinearLayout, rows: List<Row>) {
        if (parent.tag == rows) return
        parent.tag = rows
        parent.removeAllViews()
        val dp = resources.displayMetrics.density
        for ((i, r) in rows.withIndex()) {
            val v = layoutInflater.inflate(R.layout.row, parent, false)
            v.findViewById<TextView>(R.id.key).setText(r.key)
            v.findViewById<TextView>(R.id.value).text = r.value
            val chip = v.findViewById<TextView>(R.id.chip)
            chip.shown = r.chip != null
            chip.text = r.chip
            chip.backgroundTintList = ColorStateList.valueOf(getColor(r.color))
            (v.layoutParams as LinearLayout.LayoutParams).topMargin = ((if (i == 0) 20 else 8) * dp).toInt()
            parent.addView(v)
        }
    }
}
