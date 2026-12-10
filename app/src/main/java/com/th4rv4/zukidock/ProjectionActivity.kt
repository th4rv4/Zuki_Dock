package com.th4rv4.zukidock

import android.app.Activity
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import com.th4rv4.zukidock.aa.AaLayout
import com.th4rv4.zukidock.aa.Geometry
import com.th4rv4.zukidock.aa.VideoDecoder

/**
 * Android Auto, full screen. Shows the phone's video and sends touches back. Back returns to the
 * home screen and leaves Android Auto running.
 */
class ProjectionActivity : Activity(), TextureView.SurfaceTextureListener {

    private lateinit var view: TextureView
    private var surface: Surface? = null
    private var decoder: VideoDecoder? = null
    private var geometry: Geometry? = null
    /** The tall card for the full-height media card, the compact one for the short one. */
    private lateinit var fullView: View
    private lateinit var compactView: View
    private lateinit var fullCard: MusicCard
    private lateinit var compactCard: MusicCard
    /** The card in use for Android Auto's current layout. */
    private lateinit var musicView: View
    private lateinit var music: MusicCard
    private val onMediaChanged: () -> Unit = {
        fullCard.update(Dock.media)
        compactCard.update(Dock.media)
        main.removeCallbacks(watchPanel)
        if (Dock.media.active) main.post(watchPanel)
    }
    private val main = Handler(Looper.getMainLooper())
    private var sample: Bitmap? = null
    private var mediaVotes = 0
    /** Until when to check quickly, after a tap that may have changed Android Auto's layout. */
    private var fastUntilMs = 0L
    /** The song whose app icon we last took from Android Auto's card. */
    private var iconSong: String? = null
    /** Reads Android Auto's layout from its picture; set once the screen has a size. */
    private var layout: AaLayout? = null
    /** Android Auto's left panel, once found twice in the same place. */
    private var panel: AaLayout.Box? = null
    private var panelCandidate: AaLayout.Box? = null
    private var candidateSinceMs = 0L

    private val onDockChanged: () -> Unit = {
        if (Dock.state != Dock.State.RUNNING) finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        geometry = Dock.geometry
        view = TextureView(this)
        view.surfaceTextureListener = this
        view.setOnTouchListener { _, e -> onTouch(e); true }
        fullView = layoutInflater.inflate(R.layout.music_card, null)
        compactView = layoutInflater.inflate(R.layout.music_card_compact, null)
        fullCard = MusicCard(fullView)
        compactCard = MusicCard(compactView)
        musicView = fullView
        music = fullCard
        setContentView(FrameLayout(this).apply {
            addView(view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            addView(fullView, FrameLayout.LayoutParams(0, 0))
            addView(compactView, FrameLayout.LayoutParams(0, 0))
            addOnLayoutChangeListener { _, l, t, r, b, _, _, _, _ ->
                val g = geometry
                if (g != null && r - l > 0 && b - t > 0) layout = AaLayout(g, r - l, b - t)
            }
        })
    }

    override fun onStart() {
        super.onStart()
        Dock.listen(onDockChanged)
        Dock.listenMedia(onMediaChanged)
        // Check quickly at first, so the card appears soon after Android Auto does.
        fastUntilMs = android.os.SystemClock.elapsedRealtime() + FAST_WINDOW_MS
        onMediaChanged()
        if (Dock.state != Dock.State.RUNNING) finish()
    }

    override fun onStop() {
        Dock.unlisten(onDockChanged)
        Dock.unlistenMedia(onMediaChanged)
        main.removeCallbacks(watchPanel)
        fullCard.stop()
        compactCard.stop()
        super.onStop()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val night = newConfig.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        Dock.session?.sendNight(night)
    }

    // ---- Video ----

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        val g = geometry ?: return
        texture.setDefaultBufferSize(g.videoWidth, g.videoHeight)
        val s = Surface(texture)
        surface = s
        fitVideo(width, height)
        try {
            val d = VideoDecoder(s, g.videoWidth, g.videoHeight)
            decoder = d
            Dock.session?.setVideoSink(d)
        } catch (e: Exception) {
            Log.e("Projection: couldn't start the video decoder", e)
        }
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = fitVideo(width, height)

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        Dock.session?.setVideoSink(null)
        decoder?.release()
        decoder = null
        surface?.release()
        surface = null
        return true
    }

    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit

    /** Scales the video so Android Auto's content area fills the screen and the margins fall off. */
    private fun fitVideo(width: Int, height: Int) {
        val g = geometry ?: return
        val sx = g.videoWidth.toFloat() / g.contentWidth
        val sy = g.videoHeight.toFloat() / g.contentHeight
        view.setTransform(Matrix().apply { setScale(sx, sy, width / 2f, height / 2f) })
        Log.i("Projection: view ${width}x$height, video scaled ${"%.3f".format(sx)} x ${"%.3f".format(sy)}")
    }

    /**
     * Puts our music card exactly over Android Auto's left panel, as found in its picture. The
     * card is laid out at a reference size and scaled to the panel, so its text and buttons stay
     * in proportion to Android Auto's whatever the screen size setting, and it is drawn a couple
     * of pixels larger on every side so Android Auto's edge never peeks out from under it.
     */
    private fun placeMusicCard(box: AaLayout.Box, l: AaLayout) {
        // A tall card gets the full layout; the short one under a Maps suggestion card gets the
        // compact layout.
        val compact = box.height < box.width * 1.15f
        val (useView, useCard, refDp) =
            if (compact) Triple(compactView, compactCard, REF_COMPACT_HEIGHT_DP) else Triple(fullView, fullCard, REF_CARD_HEIGHT_DP)
        if (useCard !== music) {
            val showing = music.panelIsMedia
            music.panelIsMedia = false
            musicView = useView
            music = useCard
            music.panelIsMedia = showing
        }
        val bleed = Math.round(2 * view.width / 2340f).coerceAtLeast(1)
        val scale = box.height / (refDp * resources.displayMetrics.density)
        val lp = musicView.layoutParams as FrameLayout.LayoutParams
        lp.leftMargin = Math.round(box.left) - bleed
        lp.topMargin = Math.round(box.top) - bleed
        lp.width = Math.round((box.width + 2 * bleed) / scale)
        lp.height = Math.round((box.height + 2 * bleed) / scale)
        musicView.pivotX = 0f
        musicView.pivotY = 0f
        musicView.scaleX = scale
        musicView.scaleY = scale
        (musicView.background?.mutate() as? android.graphics.drawable.GradientDrawable)
            ?.cornerRadius = l.cornerRadius / scale
        musicView.layoutParams = lp
        Log.i("Projection: Android Auto's media card is at ${box.left.toInt()},${box.top.toInt()} " +
            "${box.width.toInt()}x${box.height.toInt()}; ${if (compact) "compact" else "full"} card scaled ${"%.2f".format(scale)}")
    }

    /**
     * Looks at Android Auto's picture under our card to tell whether its media card is there.
     * The media card has two page dots in its top right corner, one white and one dim; a map in
     * that panel doesn't.
     *
     * Normally this checks twice a second and needs two readings in a row to switch, so a passing
     * frame can't make the card flicker. A tap on Android Auto's side bar or on the left panel
     * can change the layout, so for a few seconds after one the picture is checked every 150 ms
     * and a single reading is enough to switch either way.
     */
    private val watchPanel = object : Runnable {
        override fun run() {
            if (!Dock.media.active) return
            val fast = android.os.SystemClock.elapsedRealtime() < fastUntilMs
            val isMedia = mediaCardShowing()
            if (isMedia != null) {
                mediaVotes = if (isMedia) (mediaVotes + 1).coerceAtLeast(1) else (mediaVotes - 1).coerceAtMost(-1)
                val needed = if (fast) 1 else 2
                if (mediaVotes >= needed && !music.panelIsMedia) {
                    Log.i("Projection: Android Auto's media card is in the left panel; showing our card")
                    music.panelIsMedia = true
                } else if (mediaVotes <= -needed && music.panelIsMedia) {
                    Log.i("Projection: something else is in the left panel; hiding our card")
                    music.panelIsMedia = false
                }
            }
            main.postDelayed(this, if (fast) FAST_CHECK_MS else CHECK_MS)
        }
    }

    /** A tap that may change what Android Auto shows where. */
    private fun layoutMayChange() {
        if (!Dock.media.active) return
        fastUntilMs = android.os.SystemClock.elapsedRealtime() + FAST_WINDOW_MS
        main.removeCallbacks(watchPanel)
        main.postDelayed(watchPanel, FAST_CHECK_MS)
    }

    /**
     * True if Android Auto's media card is in the left panel, null if we can't tell yet.
     * Finds the panel first, then looks for the media card's page dots in its top right corner:
     * one bright, one dim, darker card between them. A map in that panel has no dots.
     */
    private fun mediaCardShowing(): Boolean? {
        val l = layout ?: return null
        val w = view.width / 2
        val h = view.height / 2
        if (w <= 0 || h <= 0 || !view.isAvailable) return null
        val bmp = sample?.takeIf { it.width == w && it.height == h }
            ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { sample = it }
        // getBitmap gives the whole video frame, margins included, without our crop.
        view.getBitmap(bmp)
        val cards = l.findCards(w, h) { x, y -> bmp.getPixel(x, y) }
        fun lum(pt: FloatArray): Int {
            val q = l.toFrame(pt[0], pt[1], w, h)
            val c = bmp.getPixel(q[0], q[1])
            return (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000
        }
        // The media card is the one with the page dots: one bright, one dim, darker card
        // between them. A Maps suggestion card or a map has none.
        var dotA = 0
        var dotB = 0
        var between = 0
        val found = cards.lastOrNull { card ->
            val (a, b) = l.dots(card)
            dotA = lum(a)
            dotB = lum(b)
            between = lum(floatArrayOf((a[0] + b[0]) / 2, a[1]))
            val bright = maxOf(dotA, dotB)
            val dim = minOf(dotA, dotB)
            bright > 190 && dim < bright - 40 && dim > between + 20
        }
        if (found == null) {
            if (music.panelIsMedia) Log.i("Projection: no media card in the left column (${cards.size} cards)")
            return false
        }
        // Android Auto animates its panels when the layout changes. While the panel is moving,
        // the card stays hidden; it is placed and shown once the panel has held still for a
        // moment, so it never jumps around mid-animation.
        val now = android.os.SystemClock.elapsedRealtime()
        val current = panel
        if (current == null || !close(current, found)) {
            val candidate = panelCandidate
            if (candidate == null || !close(candidate, found)) {
                panelCandidate = found
                candidateSinceMs = now
                return false
            }
            if (now - candidateSinceMs < PANEL_STILL_MS) return false
            panel = found
            placeMusicCard(found, l)
        }
        panelCandidate = found
        val p = panel ?: return null
        // The left dot lit means the card is on its player page, which has the app icon.
        if (dotA > dotB && Dock.media.song != iconSong) {
            iconSong = Dock.media.song
            val icon = appIcon(l, p)
            fullCard.setAppIcon(icon)
            compactCard.setAppIcon(icon)
        }
        if (!music.panelIsMedia) Log.i("Projection: media card found (dotA=$dotA dotB=$dotB between=$between)")
        return true
    }

    private fun close(x: AaLayout.Box, y: AaLayout.Box) =
        Math.abs(x.left - y.left) < 4 && Math.abs(x.top - y.top) < 4 &&
            Math.abs(x.right - y.right) < 4 && Math.abs(x.bottom - y.bottom) < 4

    /**
     * Copies the music app's icon from the top left corner of Android Auto's media card, at
     * full resolution, so our card shows the same icon in the same place. Android Auto tints it
     * to suit the album art, so it is taken again for each song.
     */
    private fun appIcon(l: AaLayout, p: AaLayout.Box): Bitmap? {
        val full = view.getBitmap(view.width, view.height) ?: return null
        return try {
            val box = l.icon(p)
            val tl = l.toFrame(box.left, box.top, full.width, full.height)
            val br = l.toFrame(box.right, box.bottom, full.width, full.height)
            if (br[0] <= tl[0] || br[1] <= tl[1]) return null
            val crop = Bitmap.createBitmap(full, tl[0], tl[1], br[0] - tl[0] + 1, br[1] - tl[1] + 1)
            // The frame is squeezed vertically before our crop; scaling to a square undoes that.
            Bitmap.createScaledBitmap(crop, ICON_PX, ICON_PX, true)
        } catch (e: Exception) {
            Log.w("Projection: couldn't take the app icon: $e")
            null
        } finally {
            full.recycle()
        }
    }

    // ---- Touch ----

    private fun onTouch(e: MotionEvent) {
        val g = geometry ?: return
        val session = Dock.session ?: return
        if (e.actionMasked == MotionEvent.ACTION_UP && e.pointerCount == 1) {
            // Our card takes its own taps, so a tap reaching the picture on the left means the map
            // is there; and the side bar on the right switches apps.
            val l = layout
            val p = panel
            if (l != null && (e.x > l.railLeft || (p != null && e.x <= p.right))) layoutMayChange()
        }
        val action = when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> 0
            MotionEvent.ACTION_UP -> 1
            MotionEvent.ACTION_MOVE -> 2
            MotionEvent.ACTION_CANCEL -> 3
            MotionEvent.ACTION_POINTER_DOWN -> 5
            MotionEvent.ACTION_POINTER_UP -> 6
            else -> return
        }
        val vw = view.width.toFloat().coerceAtLeast(1f)
        val vh = view.height.toFloat().coerceAtLeast(1f)
        val pointers = ArrayList<IntArray>(e.pointerCount)
        for (i in 0 until e.pointerCount) {
            // Android Auto reads touches in its content area, which starts after the margin, so
            // the screen maps straight onto it.
            val x = e.getX(i) * g.contentWidth / vw
            val y = e.getY(i) * g.contentHeight / vh
            pointers += intArrayOf(
                x.toInt().coerceIn(0, g.contentWidth - 1),
                y.toInt().coerceIn(0, g.contentHeight - 1),
                e.getPointerId(i),
            )
        }
        session.sendTouch(action, e.actionIndex, pointers)
    }

    companion object {
        /** Our card's layout height in dp before it is scaled to Android Auto's panel. */
        private const val REF_CARD_HEIGHT_DP = 398f
        /** The same for the compact card, which matches Android Auto's shorter media card. */
        private const val REF_COMPACT_HEIGHT_DP = 232f
        private const val ICON_PX = 96
        private const val CHECK_MS = 500L
        private const val FAST_CHECK_MS = 150L
        private const val FAST_WINDOW_MS = 3_000L
        /** How long Android Auto's panel must hold still before the card is placed on it. */
        private const val PANEL_STILL_MS = 400L
    }

    private fun hideSystemBars() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.let {
                it.hide(WindowInsets.Type.systemBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN)
        }
    }
}
