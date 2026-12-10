package com.th4rv4.zukidock.aa

/**
 * Finds things in Android Auto's own picture: the cards in its left column (the media card,
 * a Maps suggestion card, or the map), the media card's page dots and the music app's icon. Nothing here is hard-coded to one
 * screen: the cards are found by scanning for the black gaps around them, and the dots and icon
 * are placed from a card's corner in Android Auto's own units, which grow with the density the
 * dock announces.
 *
 * Works on a copy of the raw video frame (margins included, before our crop) of any size, read
 * through [pixel]; everything it returns is in screen pixels of a [viewWidth] x [viewHeight] view.
 */
class AaLayout(
    private val g: Geometry,
    private val viewWidth: Int,
    private val viewHeight: Int,
) {
    /** A rectangle in screen pixels; right and bottom are the last pixels inside it. */
    data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val width get() = right - left + 1
        val height get() = bottom - top + 1
    }

    /** Screen pixels for a length measured on the reference setup (2340x1080 screen, density 240). */
    fun aa(referencePx: Float): Float =
        referencePx * (1920f / 2340f) * (g.density / 240f) * (viewWidth / g.contentWidth.toFloat())

    /** Where Android Auto's side bar of apps starts, in screen pixels. */
    val railLeft get() = viewWidth - aa(140f)

    /** The media card's corner radius, in screen pixels. */
    val cornerRadius get() = aa(44f)

    /** The two page dots (bright and dim) in the media card's top right corner, as screen points. */
    fun dots(panel: Box): Pair<FloatArray, FloatArray> {
        val y = panel.top + aa(51f)
        return floatArrayOf(panel.right - aa(86f), y) to floatArrayOf(panel.right - aa(53f), y)
    }

    /** The music app's round icon in the media card's top left corner. */
    fun icon(panel: Box): Box {
        val l = panel.left + aa(31f)
        val t = panel.top + aa(31f)
        val s = aa(40f)
        return Box(l, t, l + s - 1, t + s - 1)
    }

    /**
     * Finds the cards in Android Auto's left column in a frame of [w] x [h] pixels, top to
     * bottom. The column sits on pure black: black columns to its left, a black gap of several
     * columns to its right before the big area, and black rows above, below and between its
     * cards (at larger sizes Android Auto stacks a Maps suggestion card above the media card).
     * Rows and columns away from the rounded corners are tested. Empty if the picture doesn't
     * look like that (still loading, or a layout without the column).
     */
    fun findCards(w: Int, h: Int, pixel: (Int, Int) -> Int): List<Box> {
        fun black(x: Int, y: Int): Boolean {
            val c = pixel(x, y)
            return ((c shr 16) and 0xFF) + ((c shr 8) and 0xFF) + (c and 0xFF) < 40
        }
        // The content area inside the frame.
        val x0 = (g.marginWidth / 2f / g.videoWidth * w).toInt()
        val x1 = ((g.marginWidth / 2f + g.contentWidth) / g.videoWidth * w).toInt() - 1
        val y0 = (g.marginHeight / 2f / g.videoHeight * h).toInt()
        val y1 = ((g.marginHeight / 2f + g.contentHeight) / g.videoHeight * h).toInt() - 1
        val cw = x1 - x0
        val ch = y1 - y0
        if (cw < 50 || ch < 50) return emptyList()

        val rows = (1..19).map { y0 + ch * it / 20 }
        fun columnBlack(x: Int) = rows.all { black(x, it) }
        var left = x0
        while (left < x0 + cw / 5 && columnBlack(left)) left++
        if (left >= x0 + cw / 5) return emptyList()

        val gapRun = maxOf(3, w / 400)
        var right = -1
        var run = 0
        var x = left + cw / 8
        while (x < x0 + cw * 6 / 10) {
            if (columnBlack(x)) {
                if (++run >= gapRun) { right = x - run; break }
            } else run = 0
            x++
        }
        if (right < 0) return emptyList()

        // Split the column into cards at black rows.
        val cols = (1..5).map { left + (right - left) * it / 6 }
        fun rowBlack(y: Int) = cols.all { black(it, y) }
        val spans = ArrayList<IntArray>()
        var start = -1
        var blackRun = 0
        for (y in y0..y1) {
            if (rowBlack(y)) {
                blackRun++
                if (start >= 0 && blackRun >= gapRun) {
                    spans += intArrayOf(start, y - blackRun)
                    start = -1
                }
            } else {
                if (start < 0) start = y
                blackRun = 0
            }
        }
        if (start >= 0) spans += intArrayOf(start, y1)

        // Frame pixels to screen pixels; drop slivers that can't be a card.
        fun sx(px: Int) = ((px + 0.5f) / w * g.videoWidth - g.marginWidth / 2f) / g.contentWidth * viewWidth
        fun sy(py: Int) = ((py + 0.5f) / h * g.videoHeight - g.marginHeight / 2f) / g.contentHeight * viewHeight
        return spans.filter { it[1] - it[0] >= ch / 6 }.map { Box(sx(left), sy(it[0]), sx(right), sy(it[1])) }
    }

    /** A screen point to the matching pixel in a [w] x [h] frame. */
    fun toFrame(sx: Float, sy: Float, w: Int, h: Int): IntArray {
        val fx = (g.marginWidth / 2f + sx / viewWidth * g.contentWidth) / g.videoWidth
        val fy = (g.marginHeight / 2f + sy / viewHeight * g.contentHeight) / g.videoHeight
        return intArrayOf((fx * w).toInt().coerceIn(0, w - 1), (fy * h).toInt().coerceIn(0, h - 1))
    }
}
