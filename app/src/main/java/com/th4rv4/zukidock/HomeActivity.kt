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

/** The one screen you see before Android Auto: finds the phone's hotspot and connects to it. */
class HomeActivity : Activity() {

    private val main = Handler(Looper.getMainLooper())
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

    private val poll = object : Runnable {
        override fun run() {
            phoneIp = PhoneNetwork.findPhone(this@HomeActivity)
            render()
            main.postDelayed(this, POLL_MS)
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
        autoConnectValue.setText(R.string.auto_connect_on)
    }

    override fun onStart() {
        super.onStart()
        main.post(poll)
    }

    override fun onStop() {
        main.removeCallbacks(poll)
        super.onStop()
    }

    private fun render() {
        val ip = phoneIp
        secondary.visibility = View.GONE
        if (ip == null) {
            show(GREY, R.string.state_no_wifi, R.string.title_no_wifi, getString(R.string.sub_no_wifi))
            step(stepHotspot, R.string.step_waiting, GREY)
            step(stepAa, R.string.step_waiting, GREY)
            primary.setText(R.string.btn_wifi)
            primary.setOnClickListener { startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) }
        } else {
            show(GREEN, R.string.state_ready, R.string.title_ready, getString(R.string.sub_ready, ip))
            step(stepHotspot, R.string.step_ok, GREEN)
            step(stepAa, R.string.step_waiting, GREY)
            primary.setText(R.string.btn_start)
            primary.setOnClickListener { Log.i("Home: Start tapped, phone at $ip (connecting comes next)") }
        }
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
        const val GREEN = 0xFF7FE0B0.toInt()
        const val AMBER = 0xFFFFC46B.toInt()
        const val RED = 0xFFFF7A8A.toInt()
        const val GREY = 0xFFA8B0D4.toInt()
    }
}
