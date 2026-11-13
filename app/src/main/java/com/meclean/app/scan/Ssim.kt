package com.meclean.app.scan

/**
 * Mean SSIM over 8x8 windows (stride 4 -> 7x7 = 49 windows) of two 32x32 luma grids
 * (unsigned bytes). Result clamped to 0..1. Used only to confirm hash candidate pairs.
 */
object Ssim {

    private const val C1 = 6.5025 // (0.01 * 255)^2
    private const val C2 = 58.5225 // (0.03 * 255)^2

    fun compute(
        a: ByteArray,
        b: ByteArray,
        size: Int = PerceptualHash.GRID,
        window: Int = 8,
        step: Int = 4,
    ): Float {
        val n = size * size
        if (a.size < n || b.size < n || window <= 0 || size < window || step <= 0) return 0f
        val pixels = (window * window).toDouble()
        var total = 0.0
        var windows = 0
        var y = 0
        while (y + window <= size) {
            var x = 0
            while (x + window <= size) {
                var sa = 0L
                var sb = 0L
                var saa = 0L
                var sbb = 0L
                var sab = 0L
                for (dy in 0 until window) {
                    val row = (y + dy) * size + x
                    for (dx in 0 until window) {
                        val pa = a[row + dx].toInt() and 0xFF
                        val pb = b[row + dx].toInt() and 0xFF
                        sa += pa
                        sb += pb
                        saa += pa * pa
                        sbb += pb * pb
                        sab += pa * pb
                    }
                }
                val ma = sa / pixels
                val mb = sb / pixels
                val varA = saa / pixels - ma * ma
                val varB = sbb / pixels - mb * mb
                val cov = sab / pixels - ma * mb
                val ssim = ((2.0 * ma * mb + C1) * (2.0 * cov + C2)) /
                    ((ma * ma + mb * mb + C1) * (varA + varB + C2))
                total += ssim
                windows++
                x += step
            }
            y += step
        }
        if (windows == 0) return 0f
        return (total / windows).coerceIn(0.0, 1.0).toFloat()
    }
}
