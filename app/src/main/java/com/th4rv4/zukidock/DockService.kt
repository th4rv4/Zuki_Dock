package com.th4rv4.zukidock

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager

/**
 * Keeps the app alive while Android Auto runs, so the session survives the screen going to the
 * background. Starts the session when it comes up and goes away when the session ends.
 */
class DockService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null
    private val onChange: () -> Unit = {
        if (Dock.state == Dock.State.ENDED || Dock.state == Dock.State.IDLE) stopSelf()
        else updateNotification()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW))
        startForeground(NOTIF_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "zukidock:session").apply { acquire(6 * 60 * 60 * 1000L) }
        Dock.listen(onChange)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Dock.beginSession(this)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        Dock.unlisten(onChange)
        wakeLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    private fun updateNotification() {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notification())
    }

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val text = if (Dock.state == Dock.State.RUNNING) R.string.notif_running else R.string.notif_connecting
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_fg)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(text))
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val CHANNEL = "session"
        private const val NOTIF_ID = 1
    }
}
