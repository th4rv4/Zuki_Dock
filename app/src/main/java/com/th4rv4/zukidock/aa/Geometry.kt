package com.th4rv4.zukidock.aa

/**
 * How Android Auto's picture fits this screen. The phone always draws a standard video size
 * (1920x1080 here); margins tell it which part of that frame our screen can show, so the UI is
 * laid out for our real shape and nothing is stretched. The margins are cropped off on screen.
 */
data class Geometry(
    val screenWidth: Int,
    val screenHeight: Int,
    val videoWidth: Int = 1920,
    val videoHeight: Int = 1080,
    val marginWidth: Int,
    val marginHeight: Int,
    val density: Int,
) {
    /** The part of the video frame Android Auto draws its UI in. */
    val contentWidth get() = videoWidth - marginWidth
    val contentHeight get() = videoHeight - marginHeight

    companion object {
        /** Our resolution code for 1920x1080 in the video configuration. */
        const val RES_1920x1080 = 3

        /** [w] x [h] is the screen in landscape, in pixels. */
        fun forScreen(w: Int, h: Int, density: Int): Geometry {
            val width = maxOf(w, h)
            val height = minOf(w, h)
            // Wider than 16:9 (most phones): keep the full video width, crop top and bottom.
            return if (width * 1080L >= height * 1920L) {
                val content = Math.round(1920.0 * height / width).toInt()
                Geometry(width, height, marginWidth = 0, marginHeight = 1080 - content, density = density)
            } else {
                val content = Math.round(1080.0 * width / height).toInt()
                Geometry(width, height, marginWidth = 1920 - content, marginHeight = 0, density = density)
            }
        }
    }
}
