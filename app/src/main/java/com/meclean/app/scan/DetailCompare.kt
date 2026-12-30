package com.meclean.app.scan

/**
 * Second look at two pictures the 32x32 hashes call similar. Text is invisible at 32x32, so slips,
 * receipts, chats and documents made from one template look identical there. Pictures with one
 * plain background shade ([isTextLike]) are compared block by block on 128x128 grids:
 * re-compressed or resized copies keep every block, different texts do not.
 *
 * Measured on test pictures: the same slip re-compressed (JPEG 30..75, 25..100 % size) = 0 %
 * differing blocks; another amount and date = 17 %; another receiver = 25 %. Share of the
 * background shade: slips and app screens 47..71 %, twelve sample photos at most 25 %.
 */
internal object DetailCompare {
    private const val N = PerceptualHash.DETAIL
    private const val BLOCK = 8
    private const val TEXTURE_VAR = 36.0
    private const val MIN_BACKGROUND_SHARE = 0.35
    private const val MIN_TEXTURED = 4
    private const val GRADIENT = 30
    private const val MIN_BLOCK_SIM = 0.5
    private const val MAX_DIFF_SHARE = 0.04

    /** One luma level (+-1) fills a third of the picture: screenshots, slips, documents, icons. */
    fun isTextLike(g: ByteArray): Boolean {
        if (g.size < N * N) return false
        val h = IntArray(258)
        for (i in 0 until N * N) h[(g[i].toInt() and 0xFF) + 1]++
        var best = 0
        for (v in 1..256) {
            val c = h[v - 1] + h[v] + h[v + 1]
            if (c > best) best = c
        }
        return best >= N * N * MIN_BACKGROUND_SHARE
    }

    /**
     * There may be writing on it that matters: like [isTextLike], but the background may also be a soft
     * gradient. Also true for photos with much sky; those are only looked at more closely.
     */
    fun mayHoldWriting(g: ByteArray): Boolean {
        if (g.size < N * N) return false
        val h = IntArray(256)
        for (i in 0 until N * N) h[g[i].toInt() and 0xFF]++
        var n = 0
        var best = 0
        for (v in 0..255) {
            n += h[v]
            if (v >= GRADIENT) n -= h[v - GRADIENT]
            if (n > best) best = n
        }
        return best >= N * N * MIN_BACKGROUND_SHARE
    }

    /** True when the details of two text-like pictures differ. */
    fun differentText(a: ByteArray, b: ByteArray): Boolean {
        if (a.size < N * N || b.size < N * N) return false
        var textured = 0
        var different = 0
        val px = (BLOCK * BLOCK).toDouble()
        var y = 0
        while (y < N) {
            var x = 0
            while (x < N) {
                var sa = 0L
                var sb = 0L
                var saa = 0L
                var sbb = 0L
                var sab = 0L
                for (dy in 0 until BLOCK) {
                    val row = (y + dy) * N + x
                    for (dx in 0 until BLOCK) {
                        val p = a[row + dx].toInt() and 0xFF
                        val q = b[row + dx].toInt() and 0xFF
                        sa += p
                        sb += q
                        saa += p * p
                        sbb += q * q
                        sab += p * q
                    }
                }
                val ma = sa / px
                val mb = sb / px
                val va = saa / px - ma * ma
                val vb = sbb / px - mb * mb
                if (va >= TEXTURE_VAR || vb >= TEXTURE_VAR) {
                    textured++
                    val sim = (2.0 * (sab / px - ma * mb) + 30.0) / (va + vb + 30.0)
                    if (sim < MIN_BLOCK_SIM) different++
                }
                x += BLOCK
            }
            y += BLOCK
        }
        return textured >= MIN_TEXTURED && different > textured * MAX_DIFF_SHARE
    }
}
