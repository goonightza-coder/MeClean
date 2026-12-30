package com.meclean.app.scan

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Finds the picture inside a picture: without the plain bars of a gallery screenshot, a white frame or
 * the black edges of a story. The same as trim() in tools/photo/embed.py, which was used to measure it.
 */
internal object PhotoTrim {
    /** Long side of the small luma picture given to [find]. */
    const val SIDE = 128
    private const val NEAR = 10

    /** x0, y0, x1, y1 (exclusive) in [w] x [h] pixels, or null when there is nothing to take off. */
    fun find(px: IntArray, w: Int, h: Int): IntArray? {
        if (w < 8 || h < 8) return null
        val edge = IntArray(256)
        for (x in 0 until w) {
            edge[px[x]]++
            edge[px[(h - 1) * w + x]]++
        }
        for (y in 0 until h) {
            edge[px[y * w]]++
            edge[px[y * w + w - 1]]++
        }
        var shade = 0
        var most = -1
        for (v in 0..255) {
            var n = 0
            for (k in max(0, v - 4)..minOf(255, v + 4)) n += edge[k]
            if (n > most) {
                most = n
                shade = v
            }
        }
        val plain = BooleanArray(w * h) { abs(px[it] - shade) <= NEAR }
        if (plain.count { it } < 0.08 * w * h) return null
        val (y0, y1) = run(BooleanArray(h) { y -> (0 until w).count { plain[y * w + it] } < 0.75 * w })
        if (y1 - y0 < 8) return null
        val (x0, x1) = run(BooleanArray(w) { x -> (y0 until y1).count { plain[it * w + x] } < 0.75 * (y1 - y0) })
        if (x1 - x0 < 8 || (y1 - y0) * (x1 - x0) < 0.12 * w * h) return null
        var left = 0
        for (y in y0 until y1) for (x in x0 until x1) if (plain[y * w + x]) left++
        // writing on a plain page is not a picture with bars
        if (left > 0.3 * (y1 - y0) * (x1 - x0)) return null
        if (x0 == 0 && y0 == 0 && x1 == w && y1 == h) return null
        return intArrayOf(x0, y0, x1, y1)
    }

    /** The longest row of true, single gaps allowed. */
    private fun run(v: BooleanArray): Pair<Int, Int> {
        var best = 0 to 0
        var start = -1
        var last = 0
        for (i in 0..v.size + 1) {
            if (i < v.size && v[i]) {
                if (start < 0) start = i
                last = i
            } else if (start >= 0 && i - last > 1) {
                if (last + 1 - start > best.second - best.first) best = start to last + 1
                start = -1
            }
        }
        return best
    }

    /** [box] of the small picture as pixels of the [w] x [h] one it was made from. */
    fun scale(box: IntArray, sw: Int, sh: Int, w: Int, h: Int): IntArray {
        val x0 = (box[0].toFloat() / sw * w).roundToInt().coerceIn(0, w - 1)
        val y0 = (box[1].toFloat() / sh * h).roundToInt().coerceIn(0, h - 1)
        return intArrayOf(x0, y0, (box[2].toFloat() / sw * w).roundToInt().coerceIn(x0 + 1, w), (box[3].toFloat() / sh * h).roundToInt().coerceIn(y0 + 1, h))
    }
}
