package com.th4rv4.zukidock

import android.app.Activity
import android.content.res.Configuration
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.os.Build
import android.os.Bundle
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
    private val onMediaChanged: () -> Unit = { music.update(Dock.media) }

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
        music.update(Dock.media)
        if (Dock.state != Dock.State.RUNNING) finish()
    }

    override fun onStop() {
        Dock.unlisten(onDockChanged)
        Dock.unlistenMedia(onMediaChanged)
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
        val left = (width * CARD_LEFT).toInt()
        val top = (height * CARD_TOP).toInt()
        val w = (width * CARD_WIDTH).toInt()
        val h = (height * CARD_HEIGHT).toInt()
        if (lp.leftMargin == left && lp.topMargin == top && lp.width == w && lp.height == h) return
        lp.leftMargin = left
        lp.topMargin = top
        lp.width = w
        lp.height = h
        musicView.post { musicView.layoutParams = lp }
    }

    // ---- Touch ----

    private fun onTouch(e: MotionEvent) {
        val g = geometry ?: return
        val session = Dock.session ?: return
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
            val x = g.marginWidth / 2f + e.getX(i) * g.contentWidth / vw
            val y = g.marginHeight / 2f + e.getY(i) * g.contentHeight / vh
            pointers += intArrayOf(
                x.toInt().coerceIn(0, g.videoWidth - 1),
                y.toInt().coerceIn(0, g.videoHeight - 1),
                e.getPointerId(i),
            )
        }
        session.sendTouch(action, e.actionIndex, pointers)
    }

    companion object {
        // Android Auto's media card on this screen, as shares of the screen (measured from a
        // 2340x1080 screenshot: 18,18 to 768,1062 px).
        private const val CARD_LEFT = 0.0078f
        private const val CARD_TOP = 0.0169f
        private const val CARD_WIDTH = 0.3203f
        private const val CARD_HEIGHT = 0.9662f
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
