package com.meclean.app.scan

/**
 * Second look at two pictures the 32x32 hashes call similar. Text is invisible at 32x32, so slips,
 * receipts, chats and documents made from one template look identical there. For text-like
 * pictures (many flat blocks) the 256x256 grids are compared block by block: re-compressed or
 * resized copies keep every block, different texts do not. Photos are not affected.
 *
 * Measured on test pictures: the same slip re-compressed (JPEG 30..75, 25..100 % size) = 0 %
 * differing blocks; another amount and date = 18 %; another receiver = 29 %.
 */
internal object DetailCompare {
    private const val N = PerceptualHash.DETAIL
    private const val BLOCK = 16
    private const val FLAT_VAR = 9.0
    private const val TEXTURE_VAR = 36.0
    private const val MIN_FLAT_SHARE = 0.15
    private const val MIN_TEXTURED = 4
    private const val MIN_BLOCK_SIM = 0.5
    private const val MAX_DIFF_SHARE = 0.04

    /** True when both pictures look like text / screenshots and their details differ. */
    fun differentText(a: ByteArray, b: ByteArray): Boolean {
        if (a.size < N * N || b.size < N * N) return false
        var flatA = 0
        var flatB = 0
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
                if (va < FLAT_VAR) flatA++
                if (vb < FLAT_VAR) flatB++
                if (va >= TEXTURE_VAR || vb >= TEXTURE_VAR) {
                    textured++
                    val sim = (2.0 * (sab / px - ma * mb) + 30.0) / (va + vb + 30.0)
                    if (sim < MIN_BLOCK_SIM) different++
                }
                x += BLOCK
            }
            y += BLOCK
        }
        val blocks = (N / BLOCK) * (N / BLOCK)
        if (flatA < blocks * MIN_FLAT_SHARE || flatB < blocks * MIN_FLAT_SHARE) return false
        return textured >= MIN_TEXTURED && different > textured * MAX_DIFF_SHARE
    }
}
