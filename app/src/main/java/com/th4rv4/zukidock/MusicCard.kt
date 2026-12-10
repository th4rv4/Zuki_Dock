package com.th4rv4.zukidock

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import com.th4rv4.zukidock.aa.Aa
import com.th4rv4.zukidock.aa.Session

/**
 * Zuki Dock's own music card, drawn over Android Auto's media card. Shown only while music is
 * loaded on the phone (playing or paused); hidden otherwise, so stock Android Auto shows through.
 * It replaces both pages of Android Auto's card, so the music app's "For you" page never shows.
 */
class MusicCard(private val root: View) {

    private val icon: ImageView = root.findViewById(R.id.music_icon)
    private val art: ImageView = root.findViewById(R.id.music_art)
    private val title: TextView = root.findViewById(R.id.music_title)
    private val artist: TextView = root.findViewById(R.id.music_artist)
    private val progress: ProgressBar = root.findViewById(R.id.music_progress)
    private val position: TextView = root.findViewById(R.id.music_position)
    private val duration: TextView = root.findViewById(R.id.music_duration)
    private val play: ImageButton = root.findViewById(R.id.music_play)

    private val main = Handler(Looper.getMainLooper())
    private var media = Session.Media()
    /** When the phone last told us the position, to keep the bar moving between updates. */
    private var positionAtMs = 0L
    private var shownArt: ByteArray? = null
    /** The placeholder note's padding, as the layout sets it. */
    private val notePadding = art.paddingLeft

    /**
     * Whether Android Auto's media card is what sits in that panel right now. When a music app is
     * open on the big area, Android Auto moves the map into this panel, and the card must not
     * cover it.
     */
    var panelIsMedia = false
        set(value) {
            if (field == value) return
            field = value
            update(media)
        }

    private val tick = object : Runnable {
        override fun run() {
            showPosition()
            if (media.playing) main.postDelayed(this, 500)
        }
    }

    init {
        art.clipToOutline = true
        icon.clipToOutline = true
        root.findViewById<View>(R.id.music_prev).setOnClickListener { key(Aa.KEY_PREVIOUS) }
        root.findViewById<View>(R.id.music_next).setOnClickListener { key(Aa.KEY_NEXT) }
        play.setOnClickListener { key(Aa.KEY_PLAY_PAUSE) }
        root.visibility = View.GONE
    }

    fun update(m: Session.Media) {
        if (m.positionSeconds != media.positionSeconds || m.state != media.state) positionAtMs = SystemClock.elapsedRealtime()
        media = m
        val show = m.active && panelIsMedia
        root.visibility = if (show) View.VISIBLE else View.GONE
        if (!show) {
            main.removeCallbacks(tick)
            return
        }
        title.text = m.song
        artist.text = listOfNotNull(m.artist, m.album).firstOrNull { it.isNotEmpty() } ?: ""
        play.setImageResource(if (m.playing) R.drawable.ic_pause else R.drawable.ic_play)
        showArt(m.art)
        main.removeCallbacks(tick)
        tick.run()
    }

    fun stop() = main.removeCallbacks(tick)

    /** The music app's icon, as Android Auto draws it on its own card. */
    fun setAppIcon(bitmap: Bitmap?) {
        icon.setImageBitmap(bitmap)
        icon.visibility = if (bitmap == null) View.INVISIBLE else View.VISIBLE
    }

    private fun showArt(bytes: ByteArray?) {
        if (bytes === shownArt) return
        shownArt = bytes
        val bitmap = bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
        if (bitmap != null) {
            art.setPadding(0, 0, 0, 0)
            art.setImageBitmap(bitmap)
        } else {
            art.setPadding(notePadding, notePadding, notePadding, notePadding)
            art.setImageResource(R.drawable.ic_note)
        }
    }

    private fun showPosition() {
        val elapsed = if (media.playing) ((SystemClock.elapsedRealtime() - positionAtMs) / 1000).toInt() else 0
        val total = media.durationSeconds
        val now = (media.positionSeconds + elapsed).let { if (total > 0) it.coerceAtMost(total) else it }
        progress.progress = if (total > 0) now * 1000 / total else 0
        position.text = clock(now)
        duration.text = if (total > 0) clock(total) else ""
    }

    private fun key(code: Int) {
        Dock.session?.sendKey(code)
    }

    private fun clock(s: Int) = "%d:%02d".format(s / 60, s % 60)
}
