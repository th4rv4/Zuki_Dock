package com.th4rv4.zukidock

/** One tag for the whole app, so `adb logcat -s ZukiDock` shows everything Zuki Dock does. */
object Log {
    private const val TAG = "ZukiDock"

    fun i(msg: String) { android.util.Log.i(TAG, msg) }
    fun w(msg: String) { android.util.Log.w(TAG, msg) }
    fun e(msg: String, t: Throwable? = null) { android.util.Log.e(TAG, msg, t) }
}
