package com.meclean.app.scan

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Third look at two slips, receipts, chats or documents that [DetailCompare] takes for the same: at
 * this size single digits can be told apart. Pure Kotlin, measured with tools/photo.
 *
 * Every block with writing must look the same. Measured on made-up transfer slips: the same slip saved
 * again (JPEG 45..85, filters) nearly always at least 0.88 everywhere, one digit changed at most 0.86
 * somewhere, also small, grey or on a dark page (156 pairs, none missed). Small copies cannot be told
 * from another slip for sure and count as different.
 */
internal object TextCompare {
    /** Pixels of the pictures given to [different], whatever their shape. */
    const val PIXELS = 2_400_000

    /** Longer pages (scrolling screenshots) would be too small to read. */
    private const val LONGEST = 2.5
    private const val BLOCK = 12
    private const val MOVE = 2
    private const val CONTRAST = 300.0
    private const val NOISE = 8.0
    private const val SAME = 0.88

    /** Sharpness to compare at. */
    fun prepare(g: CopyMatch.Gray): CopyMatch.Gray = CopyMatch.blur(CopyMatch.blur(CopyMatch.blur(g)))

    /** The smallest likeness of all blocks with writing in either picture; both already [prepare]d. 1 = nothing to compare. */
    fun worst(a: CopyMatch.Gray, b: CopyMatch.Gray): Double {
        val w = min(a.w, b.w)
        val h = min(a.h, b.h)
        val nx = (w - 2 * MOVE) / BLOCK
        val ny = (h - 2 * MOVE) / BLOCK
        // the clock and battery of a phone screenshot say nothing about its content
        val top = if (h > 1.7 * w) (h * 0.045).toInt() else 0
        var worst = 1.0
        for (y in 0 until ny) for (x in 0 until nx) {
            val x0 = MOVE + x * BLOCK
            val y0 = MOVE + y * BLOCK
            if (y0 < top) continue
            var best = -1.0
            // the exact place first: it nearly always settles it
            for (m in ORDER) {
                val c = like(a, b, x0, y0, m[0], m[1])
                if (c > best) best = c
                if (best >= 0.9) break
            }
            if (best < worst) worst = best
        }
        return worst
    }

    fun tooLong(w: Int, h: Int): Boolean = max(w, h) > LONGEST * min(w, h)

    /** True when some writing differs or cannot be compared (another shape, too long). */
    fun different(a: CopyMatch.Gray, b: CopyMatch.Gray): Boolean =
        abs(a.w - b.w) > max(4, a.w / 100) || abs(a.h - b.h) > max(4, a.h / 100) ||
            tooLong(a.w, a.h) || worst(a, b) < SAME

    private val ORDER = (-MOVE..MOVE).flatMap { y -> (-MOVE..MOVE).map { x -> intArrayOf(x, y) } }.sortedBy { abs(it[0]) + abs(it[1]) }

    private fun like(a: CopyMatch.Gray, b: CopyMatch.Gray, x0: Int, y0: Int, mx: Int, my: Int): Double {
        var sa = 0.0
        var sb = 0.0
        var aa = 0.0
        var bb = 0.0
        var ab = 0.0
        for (y in 0 until BLOCK) {
            val i = (y0 + y) * a.w + x0
            val j = (y0 + y + my) * b.w + x0 + mx
            for (x in 0 until BLOCK) {
                val p = a.px[i + x]
                val q = b.px[j + x]
                sa += p
                sb += q
                aa += p * p
                bb += q * q
                ab += p * q
            }
        }
        val n = (BLOCK * BLOCK).toDouble()
        val va = aa / n - sa / n * (sa / n)
        val vb = bb / n - sb / n * (sb / n)
        if (max(va, vb) < CONTRAST) return 1.0
        return (ab / n - sa / n * (sb / n)) / sqrt((va + NOISE) * (vb + NOISE))
    }
}
