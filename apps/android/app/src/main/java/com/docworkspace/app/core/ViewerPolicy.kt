package com.docworkspace.app.core

/** Pure decode sizing rules for the document viewer. */
object ViewerPolicy {
    /**
     * BitmapFactory requires a power-of-two sample size. Choose the smallest
     * power of two whose decoded longest edge still meets [maxDimension], so
     * detail is preserved without decoding a wall-sized photo into memory.
     */
    fun imageSampleSize(width: Int, height: Int, maxDimension: Int): Int {
        if (width <= 0 || height <= 0 || maxDimension <= 0) return 1
        val longest = maxOf(width, height)
        var sample = 1
        while (longest / (sample * 2) >= maxDimension) sample *= 2
        return sample
    }

    /** PDF pages need enough pixels to remain readable but never an unbounded bitmap. */
    fun pdfRenderWidth(availableWidthPx: Int): Int =
        availableWidthPx.coerceIn(720, 1800)

    /**
     * Preserve aspect ratio while capping the longest rendered edge. Very tall
     * or malformed page boxes must not turn one page into a huge allocation.
     */
    fun pdfRenderSize(pageWidth: Int, pageHeight: Int, availableWidthPx: Int): Pair<Int, Int> {
        if (pageWidth <= 0 || pageHeight <= 0) return 0 to 0
        var width = pdfRenderWidth(availableWidthPx)
        var height = ((pageHeight.toFloat() / pageWidth.toFloat()) * width).toInt().coerceAtLeast(1)
        val longest = maxOf(width, height)
        if (longest > 2400) {
            val scale = 2400f / longest.toFloat()
            width = (width * scale).toInt().coerceAtLeast(360)
            height = (height * scale).toInt().coerceAtLeast(1)
        }
        return width to height
    }
}
