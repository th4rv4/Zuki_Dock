package com.th4rv4.zukidock

import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.Display
import com.th4rv4.zukidock.aa.Geometry
import com.th4rv4.zukidock.aa.Session

/**
 * The one place that knows whether Android Auto is running. Screens read it and listen to it;
 * only [connect] and [disconnect] change it. Lives as long as the app's process.
 */
object Dock {

    enum class State { IDLE, CONNECTING, RUNNING, ENDED }

    var state = State.IDLE
        private set
    /** Why the last session ended, until the next one starts. */
    var lastEnd: Session.End? = null
        private set
    /** True once the phone has set up video, so the projection screen has something to show. */
    var videoReady = false
        private set
    var phoneIp: String? = null
        private set
    var session: Session? = null
        private set
    var geometry: Geometry? = null
        private set
    /** What is playing on the phone, for the music card. */
    var media = Session.Media()
        private set

    /**
     * Auto Connect fires once per app start and once each time the phone's hotspot comes back,
     * never after you stop Android Auto, a failure or a cancel.
     */
    var autoConnectSpent = false
    /** The phone seen at the last hotspot check, so a rejoin can be told apart. */
    var lastSeenPhone: String? = null
    var hotspotSeenBefore = false
    /** Open the Android Auto screen by itself once video is ready, after a connect. */
    var openWhenReady = false

    private val main = Handler(Looper.getMainLooper())
    private val listeners = LinkedHashSet<() -> Unit>()
    private val mediaListeners = LinkedHashSet<() -> Unit>()
    private var lastEndMs = 0L
    private var pendingConnect: Runnable? = null

    fun listen(l: () -> Unit) { listeners += l }
    fun unlisten(l: () -> Unit) { listeners -= l }
    fun listenMedia(l: () -> Unit) { mediaListeners += l }
    fun unlistenMedia(l: () -> Unit) { mediaListeners -= l }

    val busy get() = state == State.CONNECTING || state == State.RUNNING || pendingConnect != null

    /**
     * Starts Android Auto with the phone at [ip]. If a session ended moments ago, waits until the
     * phone has had [PHONE_SETTLE_MS] to close it: dialling sooner gets no answer.
     */
    fun connect(context: Context, ip: String, reason: String) {
        if (busy) return
        val app = context.applicationContext
        autoConnectSpent = true
        openWhenReady = true
        lastEnd = null
        phoneIp = ip
        state = State.CONNECTING
        notifyChanged()
        val wait = lastEndMs + PHONE_SETTLE_MS - SystemClock.elapsedRealtime()
        val go = Runnable {
            pendingConnect = null
            if (state != State.CONNECTING) return@Runnable
            Log.i("Dock: starting Android Auto with $ip ($reason)")
            app.startForegroundService(Intent(app, DockService::class.java))
        }
        if (lastEndMs > 0 && wait > 0) {
            Log.i("Dock: waiting ${wait}ms for the phone to close the last session")
            pendingConnect = go
            main.postDelayed(go, wait)
        } else go.run()
    }

    /** Called by [DockService] once it is in the foreground. */
    internal fun beginSession(context: Context) {
        val ip = phoneIp ?: return
        if (session != null) return
        val g = geometryFor(context)
        geometry = g
        Log.i("Dock: screen ${g.screenWidth}x${g.screenHeight}, video margins ${g.marginWidth}x${g.marginHeight}, density ${g.density}")
        val s = Session(context.applicationContext, ip, g, object : Session.Listener {
            override fun onPhase(phase: Session.Phase) {
                main.post {
                    if (phase == Session.Phase.RUNNING && state == State.CONNECTING) {
                        state = State.RUNNING
                        notifyChanged()
                    }
                }
            }

            override fun onVideoReady() {
                main.post {
                    videoReady = true
                    notifyChanged()
                }
            }

            override fun onMedia(media: Session.Media) {
                main.post {
                    this@Dock.media = media
                    for (l in mediaListeners.toList()) l()
                }
            }

            override fun onEnded(end: Session.End) {
                main.post { onSessionEnded(end) }
            }
        })
        session = s
        s.start()
    }

    /** Stops Android Auto, or cancels a connect that is still waiting or dialling. */
    fun disconnect() {
        autoConnectSpent = true
        pendingConnect?.let {
            main.removeCallbacks(it)
            pendingConnect = null
            state = State.IDLE
            notifyChanged()
            return
        }
        session?.stop() ?: run {
            if (state == State.CONNECTING) {
                state = State.IDLE
                notifyChanged()
            }
        }
    }

    private fun onSessionEnded(end: Session.End) {
        session = null
        videoReady = false
        media = Session.Media()
        for (l in mediaListeners.toList()) l()
        lastEnd = end
        lastEndMs = SystemClock.elapsedRealtime()
        state = State.ENDED
        notifyChanged()
    }

    private fun notifyChanged() {
        for (l in listeners.toList()) l()
    }

    private fun geometryFor(context: Context): Geometry {
        val dm = context.getSystemService(DisplayManager::class.java)
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        dm.getDisplay(Display.DEFAULT_DISPLAY).getRealMetrics(metrics)
        return Geometry.forScreen(metrics.widthPixels, metrics.heightPixels, DENSITY)
    }

    private const val PHONE_SETTLE_MS = 4_000L
    /** Android Auto's UI scale. Higher draws everything bigger. */
    private const val DENSITY = 240
}
