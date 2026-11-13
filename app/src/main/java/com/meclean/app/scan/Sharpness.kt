package com.meclean.app.scan

/**
 * Blur / darkness metrics computed on the small grayscale work image (long side
 * [WORK_SIDE] px) that [PerceptualHash] decodes once per image.
 *
 * Sharpness = variance of the 4-neighbour Laplacian (0..255 luma units).
 * Tuning notes for a 256 px long side: downscaling sharpens, so only clearly out-of-focus
 * / heavily motion-blurred shots stay low. Typical sharp photos score 150..3000; strongly
 * blurred ones < 40. Flat, low-texture scenes (fog, plain wall) can also land below the
 * threshold, so it is deliberately conservative.
 */
object Sharpness {

    /** Long side (px) of the grayscale work image. */
    const val WORK_SIDE = 256

    /** Laplacian variance below this (at [WORK_SIDE]) = blurry. */
    const val BLUR_VARIANCE_THRESHOLD = 40f

    /** Mean luma (0..255) below this = too dark. */
    const val DARK_LUMA_THRESHOLD = 25f

    fun isBlurry(variance: Float): Boolean = variance < BLUR_VARIANCE_THRESHOLD

    fun isDark(meanLuma: Float): Boolean = meanLuma < DARK_LUMA_THRESHOLD

    fun isBlurryOrDark(variance: Float, meanLuma: Float): Boolean =
        isBlurry(variance) || isDark(meanLuma)

    /** Mean of the first [count] luma values (0..255). */
    fun meanLuma(gray: IntArray, count: Int): Float {
        if (count <= 0) return 0f
        var sum = 0L
        for (i in 0 until count) sum += gray[i]
        return (sum.toDouble() / count).toFloat()
    }

    /** Variance of the 4-neighbour Laplacian over the interior of a [w]x[h] luma image. */
    fun laplacianVariance(gray: IntArray, w: Int, h: Int): Float {
        if (w < 3 || h < 3) return 0f
        var sum = 0L
        var sumSq = 0L
        var count = 0L
        for (y in 1 until h - 1) {
            val row = y * w
            for (x in 1 until w - 1) {
                val i = row + x
                val lap = gray[i - 1] + gray[i + 1] + gray[i - w] + gray[i + w] - 4 * gray[i]
                sum += lap
                sumSq += lap.toLong() * lap
                count++
            }
        }
        if (count == 0L) return 0f
        val mean = sum.toDouble() / count
        val variance = sumSq.toDouble() / count - mean * mean
        return if (variance > 0.0) variance.toFloat() else 0f
    }
}
