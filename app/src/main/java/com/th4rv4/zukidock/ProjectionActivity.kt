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
    private lateinit var musicView: View
    private lateinit var music: MusicCard
    private val onMediaChanged: () -> Unit = {
        music.update(Dock.media)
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
        musicView = layoutInflater.inflate(R.layout.music_card, null)
        music = MusicCard(musicView)
        setContentView(FrameLayout(this).apply {
            addView(view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            addView(musicView, FrameLayout.LayoutParams(0, 0))
            addOnLayoutChangeListener { _, l, t, r, b, _, _, _, _ -> placeMusicCard(r - l, b - t) }
        })
    }

    override fun onStart() {
        super.onStart()
        Dock.listen(onDockChanged)
        Dock.listenMedia(onMediaChanged)
        onMediaChanged()
        if (Dock.state != Dock.State.RUNNING) finish()
    }

    override fun onStop() {
        Dock.unlisten(onDockChanged)
        Dock.unlistenMedia(onMediaChanged)
        main.removeCallbacks(watchPanel)
        music.stop()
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
     * Puts our music card exactly over Android Auto's media card: the left panel of its layout,
     * measured on this screen as a share of its width and height.
     */
    private fun placeMusicCard(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        val lp = musicView.layoutParams as FrameLayout.LayoutParams
        // A couple of pixels larger on every side, so Android Auto's card edge never peeks out
        // from under ours.
        val bleed = Math.round(2 * width / 2340f).coerceAtLeast(1)
        val left = Math.round(width * CARD_LEFT) - bleed
        val top = Math.round(height * CARD_TOP) - bleed
        val w = Math.round(width * CARD_WIDTH) + 2 * bleed
        val h = Math.round(height * CARD_HEIGHT) + 2 * bleed
        // Android Auto's corners are part of its layout, not this phone's display size setting,
        // so match them in screen pixels too (44 px on a 2340 px wide screen).
        (musicView.background?.mutate() as? android.graphics.drawable.GradientDrawable)
            ?.cornerRadius = 44f * width / 2340
        if (lp.leftMargin == left && lp.topMargin == top && lp.width == w && lp.height == h) return
        lp.leftMargin = left
        lp.topMargin = top
        lp.width = w
        lp.height = h
        musicView.post { musicView.layoutParams = lp }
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

    /** True if the page dots of Android Auto's media card are visible, null if we can't tell yet. */
    private fun mediaCardShowing(): Boolean? {
        val w = view.width / 2
        val h = view.height / 2
        if (w <= 0 || h <= 0 || !view.isAvailable) return null
        val bmp = sample?.takeIf { it.width == w && it.height == h }
            ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { sample = it }
        val g = geometry ?: return null
        // getBitmap gives the whole video frame, margins included, without our crop. Turn a
        // position on screen into the same position in the frame.
        view.getBitmap(bmp)
        fun lum(fx: Float, fy: Float): Int {
            val vx = (g.marginWidth / 2f + fx * g.contentWidth) / g.videoWidth
            val vy = (g.marginHeight / 2f + fy * g.contentHeight) / g.videoHeight
            val c = bmp.getPixel((vx * w).toInt().coerceIn(0, w - 1), (vy * h).toInt().coerceIn(0, h - 1))
            return (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000
        }
        val dotA = lum(DOT_A_X, DOT_Y)
        val dotB = lum(DOT_B_X, DOT_Y)
        val between = lum((DOT_A_X + DOT_B_X) / 2, DOT_Y)
        val left = lum(DOT_A_X - DOT_GAP, DOT_Y)
        val right = lum(DOT_B_X + DOT_GAP, DOT_Y)
        // One bright dot, one dim dot, and darker card between them. The card behind can be album
        // art, so only the gap between the dots is compared, not the wider background.
        val bright = maxOf(dotA, dotB)
        val dim = minOf(dotA, dotB)
        val dots = bright > 190 && dim < bright - 40 && dim > between + 20
        // The left dot lit means the card is on its player page, which has the app icon.
        if (dots && dotA > dotB && Dock.media.song != iconSong) {
            iconSong = Dock.media.song
            music.setAppIcon(appIcon(g))
        }
        if (dots != music.panelIsMedia) {
            Log.i("Projection: panel check dots=$dots (dotA=$dotA dotB=$dotB between=$between left=$left right=$right)")
        }
        return dots
    }

    /**
     * Copies the music app's icon from the top left corner of Android Auto's media card, at
     * full resolution, so our card shows the same icon in the same place. Android Auto tints it
     * to suit the album art, so it is taken again for each song.
     */
    private fun appIcon(g: Geometry): Bitmap? {
        val full = view.getBitmap(view.width, view.height) ?: return null
        return try {
            fun px(fx: Float) = ((g.marginWidth / 2f + fx * g.contentWidth) / g.videoWidth * full.width).toInt()
            fun py(fy: Float) = ((g.marginHeight / 2f + fy * g.contentHeight) / g.videoHeight * full.height).toInt()
            val l = px(ICON_LEFT); val t = py(ICON_TOP)
            val r = px(ICON_LEFT + ICON_W); val b = py(ICON_TOP + ICON_H)
            if (r <= l || b <= t || r > full.width || b > full.height) return null
            val crop = Bitmap.createBitmap(full, l, t, r - l, b - t)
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
            val fx = e.x / view.width.coerceAtLeast(1)
            if (fx > RAIL_X || fx < CARD_LEFT + CARD_WIDTH) layoutMayChange()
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
        // Android Auto's media card on this screen, as shares of the screen (measured from a
        // 2340x1080 screenshot: 750x1044 px starting at 18,18).
        private const val CARD_LEFT = 18f / 2340
        private const val CARD_TOP = 18f / 1080
        private const val CARD_WIDTH = 750f / 2340
        private const val CARD_HEIGHT = 1044f / 1080

        // The two page dots in the media card's top right corner, measured from the same
        // screenshots (1280x591 scale: dots at 372,37 and 390,37), and how far either side of
        // them the plain background is read.
        private const val DOT_A_X = 0.2906f
        private const val DOT_B_X = 0.3047f
        private const val DOT_Y = 0.0626f
        private const val DOT_GAP = 0.0141f

        // The app icon in the media card's top left corner (2340x1080 screenshot: 49,49 to 89,89).
        private const val ICON_LEFT = 0.02094f
        private const val ICON_TOP = 0.04537f
        private const val ICON_W = 0.01709f
        private const val ICON_H = 0.03704f
        private const val ICON_PX = 96

        /** Android Auto's side bar of apps starts here, as a share of the screen width. */
        private const val RAIL_X = 0.935f
        private const val CHECK_MS = 500L
        private const val FAST_CHECK_MS = 150L
        private const val FAST_WINDOW_MS = 3_000L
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
