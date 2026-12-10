package com.th4rv4.zukidock

import android.app.Activity
import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import com.th4rv4.zukidock.aa.Session

/** The one screen you see before Android Auto: finds the phone's hotspot and connects to it. */
class HomeActivity : Activity() {

    private val main = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences(PREFS, MODE_PRIVATE) }
    private var phoneIp: String? = null

    private lateinit var stateDot: ImageView
    private lateinit var state: TextView
    private lateinit var title: TextView
    private lateinit var subtitle: TextView
    private lateinit var stepHotspot: TextView
    private lateinit var stepAa: TextView
    private lateinit var primary: Button
    private lateinit var secondary: Button
    private lateinit var autoConnectValue: TextView
    private lateinit var sizeValue: TextView

    private val autoConnectOn get() = prefs.getBoolean(KEY_AUTO_CONNECT, true)

    private val poll = object : Runnable {
        override fun run() {
            checkHotspot()
            render()
            maybeAutoConnect()
            main.postDelayed(this, POLL_MS)
        }
    }

    private val onDockChanged: () -> Unit = {
        render()
        if (Dock.videoReady && Dock.openWhenReady) {
            Dock.openWhenReady = false
            openProjection()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_home)
        stateDot = findViewById(R.id.state_dot)
        state = findViewById(R.id.state)
        title = findViewById(R.id.title)
        subtitle = findViewById(R.id.subtitle)
        stepHotspot = findViewById(R.id.step_hotspot)
        stepAa = findViewById(R.id.step_aa)
        primary = findViewById(R.id.primary)
        secondary = findViewById(R.id.secondary)
        autoConnectValue = findViewById(R.id.auto_connect_value)
        sizeValue = findViewById(R.id.screen_size_value)
        findViewById<View>(R.id.screen_size).setOnClickListener {
            val restarting = Dock.session != null
            Dock.nextSize(this)
            if (restarting) android.widget.Toast.makeText(this, R.string.size_applying, android.widget.Toast.LENGTH_SHORT).show()
            render()
        }
        findViewById<View>(R.id.auto_connect).setOnClickListener {
            prefs.edit().putBoolean(KEY_AUTO_CONNECT, !autoConnectOn).apply()
            render()
        }
    }

    override fun onStart() {
        super.onStart()
        Dock.listen(onDockChanged)
        onDockChanged()
        main.post(poll)
    }

    override fun onStop() {
        main.removeCallbacks(poll)
        Dock.unlisten(onDockChanged)
        super.onStop()
    }

    private fun checkHotspot() {
        phoneIp = PhoneNetwork.findPhone(this)
        if (Dock.lastSeenPhone == null && phoneIp != null && Dock.hotspotSeenBefore) {
            // Rejoined the hotspot: Auto Connect gets a fresh chance.
            Dock.autoConnectSpent = false
        }
        Dock.lastSeenPhone = phoneIp
        Dock.hotspotSeenBefore = true
    }

    private fun maybeAutoConnect() {
        val ip = phoneIp ?: return
        if (!autoConnectOn || Dock.autoConnectSpent || Dock.busy) return
        Dock.connect(this, ip, "auto connect")
    }

    private fun openProjection() {
        startActivity(Intent(this, ProjectionActivity::class.java))
    }

    private fun connect() {
        val ip = phoneIp ?: return
        Dock.connect(this, ip, "tapped Start")
    }

    private fun render() {
        val ip = phoneIp
        autoConnectValue.setText(if (autoConnectOn) R.string.auto_connect_on else R.string.auto_connect_off)
        autoConnectValue.setTextColor(if (autoConnectOn) GREEN else GREY)
        sizeValue.setText(Dock.SIZE_NAMES[Dock.sizeIndex(this)])
        secondary.visibility = View.GONE

        when {
            Dock.state == Dock.State.RUNNING -> {
                val at = Dock.phoneIp ?: ""
                show(GREEN, R.string.state_connected, R.string.title_connected, getString(R.string.sub_connected, at))
                step(stepHotspot, R.string.step_ok, GREEN)
                step(stepAa, R.string.step_ok, GREEN)
                primary.setText(R.string.btn_open)
                primary.isEnabled = Dock.videoReady
                primary.setOnClickListener { openProjection() }
                secondary(R.string.btn_disconnect) { Dock.disconnect() }
            }
            Dock.state == Dock.State.CONNECTING -> {
                val at = Dock.phoneIp ?: ""
                show(AMBER, R.string.state_connecting, R.string.title_connecting, getString(R.string.sub_connecting, at))
                step(stepHotspot, R.string.step_ok, GREEN)
                step(stepAa, R.string.step_starting, AMBER)
                primary.setText(R.string.btn_start)
                primary.isEnabled = false
                secondary(R.string.btn_cancel) { Dock.disconnect() }
            }
            ip == null -> {
                show(GREY, R.string.state_no_wifi, R.string.title_no_wifi, getString(R.string.sub_no_wifi))
                step(stepHotspot, R.string.step_waiting, GREY)
                step(stepAa, R.string.step_waiting, GREY)
                primary.setText(R.string.btn_wifi)
                primary.isEnabled = true
                primary.setOnClickListener { startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) }
            }
            Dock.lastEnd != null && Dock.lastEnd != Session.End.USER && Dock.lastEnd != Session.End.PHONE -> {
                show(RED, R.string.state_failed, R.string.title_failed, getString(R.string.sub_failed, Dock.lastEnd!!.message))
                step(stepHotspot, R.string.step_ok, GREEN)
                step(stepAa, R.string.step_failed, RED)
                primary.setText(R.string.btn_retry)
                primary.isEnabled = true
                primary.setOnClickListener { connect() }
            }
            else -> {
                show(GREEN, R.string.state_ready, R.string.title_ready, getString(R.string.sub_ready, ip))
                step(stepHotspot, R.string.step_ok, GREEN)
                step(stepAa, R.string.step_waiting, GREY)
                primary.setText(R.string.btn_start)
                primary.isEnabled = true
                primary.setOnClickListener { connect() }
            }
        }
    }

    private fun secondary(text: Int, onClick: () -> Unit) {
        secondary.visibility = View.VISIBLE
        secondary.setText(text)
        secondary.setOnClickListener { onClick() }
    }

    private fun show(color: Int, stateText: Int, titleText: Int, sub: String) {
        stateDot.imageTintList = ColorStateList.valueOf(color)
        state.setText(stateText)
        state.setTextColor(color)
        title.setText(titleText)
        subtitle.text = sub
    }

    private fun step(view: TextView, text: Int, color: Int) {
        view.setText(text)
        view.setTextColor(color)
    }

    companion object {
        private const val POLL_MS = 3_000L
        private const val PREFS = "zukidock"
        private const val KEY_AUTO_CONNECT = "auto_connect"
        const val GREEN = 0xFF7FE0B0.toInt()
        const val AMBER = 0xFFFFC46B.toInt()
        const val RED = 0xFFFF7A8A.toInt()
        const val GREY = 0xFFA8B0D4.toInt()
    }
}
