package com.meclean.app.scan

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Hamming distance between two 64-bit hashes. */
fun hamming(a: Long, b: Long): Int = java.lang.Long.bitCount(a xor b)

/**
 * Everything the engine needs from one decode of an image.
 *
 * Variant arrays have [PerceptualHash.ORIENTATIONS] (= 8) entries; index 0 is the identity, so
 * `dHashVariants[0] == dHash` and `pHashVariants[0] == pHash`. Variant k is the hash of the image
 * transformed by dihedral transform k (see [PerceptualHash.transformIndex]); the same k applied
 * to [gray32] via [PerceptualHash.transformGray] yields the matching gray grid.
 *
 * [gray32] is a 32x32 luma grid (row-major, unsigned bytes) used for SSIM confirmation. It may be
 * [HashCache.NO_GRAY] (size 0) when the signature was loaded from the cache without the grid.
 */
data class ImageSignature(
    val dHash: Long,
    val pHash: Long,
    val dHashVariants: LongArray,
    val pHashVariants: LongArray,
    val sharpness: Float,
    val meanLuma: Float,
    val gray32: ByteArray,
    val aHash: Long = 0L,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ImageSignature) return false
        return dHash == other.dHash &&
            pHash == other.pHash &&
            aHash == other.aHash &&
            sharpness == other.sharpness &&
            meanLuma == other.meanLuma &&
            dHashVariants.contentEquals(other.dHashVariants) &&
            pHashVariants.contentEquals(other.pHashVariants) &&
            gray32.contentEquals(other.gray32)
    }

    override fun hashCode(): Int {
        var r = dHash.hashCode()
        r = 31 * r + pHash.hashCode()
        r = 31 * r + aHash.hashCode()
        r = 31 * r + sharpness.hashCode()
        r = 31 * r + meanLuma.hashCode()
        r = 31 * r + dHashVariants.contentHashCode()
        r = 31 * r + pHashVariants.contentHashCode()
        r = 31 * r + gray32.contentHashCode()
        return r
    }
}

/**
 * Perceptual hashing from ONE small decode per image:
 *  1. bounds-only decode, 2. inSampleSize decode so the long side is >= [WORK_SIDE]
 *  (never full size), 3. bilinear downscale to long side [WORK_SIDE], 4. luma.
 * From that luma image: mean luma + Laplacian sharpness ([Sharpness]), a 32x32 area-averaged
 * grid, and from the grid: aHash (8x8), dHash (9x8) and pHash (32x32 DCT, top-left 8x8 without
 * DC, median threshold), plus 8 dihedral variants of dHash/pHash.
 *
 * pHash variants are derived directly from the 8x8 DCT block (flip = sign change of odd
 * frequencies, transpose = swap u/v) so no extra DCT is needed. dHash variants are computed from
 * the transformed 32x32 grid. All functions are thread-safe.
 */
object PerceptualHash {

    const val GRID = 32
    const val GRAY_BYTES = GRID * GRID
    const val WORK_SIDE = Sharpness.WORK_SIDE
    const val MIN_DECODE_SIDE = 32
    const val ORIENTATIONS = 8

    private const val DCT_N = 8

    /** Side of the grid used to compare text-like pictures in detail. */
    const val DETAIL = 128
    private const val BACKDROP = 128
    private const val TRIM_DECODE = 640

    fun hamming(a: Long, b: Long): Int = java.lang.Long.bitCount(a xor b)

    /** dctCos[u][x] = cos((2x+1) u pi / 2N), N = 32. */
    private val dctCos: Array<DoubleArray> = Array(DCT_N) { u ->
        DoubleArray(GRID) { x -> cos((2 * x + 1) * u * PI / (2.0 * GRID)) }
    }
    private val dctAlpha: DoubleArray = DoubleArray(DCT_N) { if (it == 0) sqrt(1.0 / GRID) else sqrt(2.0 / GRID) }

    private val pixelBuffer = object : ThreadLocal<IntArray>() {
        override fun initialValue(): IntArray = IntArray(WORK_SIDE * WORK_SIDE)
    }

    /** Decodes [uri] once (small) and computes the full signature. Null if undecodable / too small. */
    fun compute(resolver: ContentResolver, uri: Uri): ImageSignature? {
        var bitmap: Bitmap? = null
        try {
            val bounds = BitmapFactory.Options()
            bounds.inJustDecodeBounds = true
            val boundsStream = resolver.openInputStream(uri) ?: return null
            boundsStream.use { BitmapFactory.decodeStream(it, null, bounds) }
            val srcW = bounds.outWidth
            val srcH = bounds.outHeight
            if (srcW < MIN_DECODE_SIDE || srcH < MIN_DECODE_SIDE) return null

            val opts = BitmapFactory.Options()
            opts.inSampleSize = sampleSizeForLongSide(srcW, srcH, WORK_SIDE)
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888
            val decoded = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
                ?: return null
            bitmap = decoded
            val work = scaleToFit(decoded, WORK_SIDE)
            if (work !== decoded) {
                decoded.recycle()
                bitmap = work
            }
            val w = work.width
            val h = work.height
            if (w < 8 || h < 8) return null
            val n = w * h
            var gray = pixelBuffer.get() ?: IntArray(WORK_SIDE * WORK_SIDE)
            if (gray.size < n) gray = IntArray(n)
            work.getPixels(gray, 0, w, 0, 0, w, h)
            work.recycle()
            bitmap = null
            for (i in 0 until n) {
                gray[i] = lumaOf(gray[i])
            }
            return fromGray(gray, w, h)
        } catch (e: OutOfMemoryError) {
            // fall through
        } catch (e: Exception) {
            // fall through
        } finally {
            bitmap?.recycle()
        }
        return null
    }

    /**
     * Luma of an ARGB pixel laid over mid grey. Transparent pixels come back as RGB 0, so without
     * this every black-on-transparent PNG (signatures, icons, stickers) would be the same black image.
     */
    private fun lumaOf(c: Int): Int {
        val y = (((c shr 16) and 0xFF) * 77 + ((c shr 8) and 0xFF) * 150 + (c and 0xFF) * 29) shr 8
        val a = c ushr 24
        return if (a == 255) y else (y * a + BACKDROP * (255 - a)) / 255
    }

    /** [DETAIL] x [DETAIL] luma grid for [DetailCompare], or null when the image cannot be decoded. */
    fun detailGrid(resolver: ContentResolver, uri: Uri): ByteArray? {
        val bmp = decodeSquare(resolver, uri, DETAIL) ?: return null
        try {
            val px = IntArray(DETAIL * DETAIL)
            bmp.getPixels(px, 0, DETAIL, 0, 0, DETAIL, DETAIL)
            return ByteArray(px.size) { lumaOf(px[it]).coerceIn(0, 255).toByte() }
        } finally {
            bmp.recycle()
        }
    }

    /** Decodes [uri] so that its long side is at least [side] (of its width and height) when the file is that big (at most twice that), over grey. */
    private fun decodeLong(resolver: ContentResolver, uri: Uri, side: (Int, Int) -> Int): Bitmap? {
        val bounds = BitmapFactory.Options()
        bounds.inJustDecodeBounds = true
        val boundsStream = resolver.openInputStream(uri) ?: return null
        boundsStream.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth < MIN_DECODE_SIDE || bounds.outHeight < MIN_DECODE_SIDE) return null
        val opts = BitmapFactory.Options()
        opts.inSampleSize = sampleSizeForLongSide(bounds.outWidth, bounds.outHeight, max(1, side(bounds.outWidth, bounds.outHeight)))
        opts.inPreferredConfig = Bitmap.Config.ARGB_8888
        return resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
    }

    /** Luma picture with its long side at [side]; a smaller file keeps its size. Null when it cannot be decoded. */
    fun grayLong(resolver: ContentResolver, uri: Uri, side: Int): CopyMatch.Gray? =
        gray(resolver, uri, { _, _ -> side }) { w, h -> min(1f, side.toFloat() / max(w, h)) }

    /** Luma picture of about [pixels] pixels, smaller files enlarged. */
    fun grayPixels(resolver: ContentResolver, uri: Uri, pixels: Int): CopyMatch.Gray? =
        gray(resolver, uri, { w, h -> (max(w, h) * sqrt(pixels.toDouble() / (w.toDouble() * h))).toInt() }) { w, h -> sqrt(pixels.toDouble() / (w.toDouble() * h)).toFloat() }

    private fun gray(resolver: ContentResolver, uri: Uri, decode: (Int, Int) -> Int, scale: (Int, Int) -> Float): CopyMatch.Gray? {
        var bitmap: Bitmap? = null
        try {
            val d = decodeLong(resolver, uri, decode) ?: return null
            bitmap = d
            val k = scale(d.width, d.height)
            val work = if (k == 1f) d else {
                Bitmap.createScaledBitmap(d, max(1, (d.width * k).roundToInt()), max(1, (d.height * k).roundToInt()), true)
            }
            if (work !== d) {
                d.recycle()
                bitmap = work
            }
            val w = work.width
            val h = work.height
            val px = IntArray(w * h)
            work.getPixels(px, 0, w, 0, 0, w, h)
            return CopyMatch.Gray(w, h, FloatArray(w * h) { lumaOf(px[it]).toFloat() })
        } catch (e: OutOfMemoryError) {
            // fall through
        } catch (e: Exception) {
            // fall through
        } finally {
            bitmap?.recycle()
        }
        return null
    }

    /** [size] x [size] picture for the copy model, without plain bars around the photo ([PhotoTrim]). Caller recycles. */
    fun decodeTrimmed(resolver: ContentResolver, uri: Uri, size: Int): Bitmap? {
        var bitmap: Bitmap? = null
        try {
            var d = decodeLong(resolver, uri) { _, _ -> TRIM_DECODE } ?: return null
            bitmap = d
            if (d.hasAlpha()) {
                val flat = Bitmap.createBitmap(d.width, d.height, Bitmap.Config.ARGB_8888)
                flat.eraseColor(android.graphics.Color.rgb(BACKDROP, BACKDROP, BACKDROP))
                android.graphics.Canvas(flat).drawBitmap(d, 0f, 0f, null)
                d.recycle()
                d = flat
                bitmap = flat
            }
            val long = max(d.width, d.height)
            val sw = max(8, (d.width.toFloat() * PhotoTrim.SIDE / long).roundToInt())
            val sh = max(8, (d.height.toFloat() * PhotoTrim.SIDE / long).roundToInt())
            val small = Bitmap.createScaledBitmap(d, sw, sh, true)
            val px = IntArray(sw * sh)
            small.getPixels(px, 0, sw, 0, 0, sw, sh)
            if (small !== d) small.recycle()
            for (i in px.indices) px[i] = lumaOf(px[i]).coerceIn(0, 255)
            val box = PhotoTrim.find(px, sw, sh)
            if (box != null) {
                val b = PhotoTrim.scale(box, sw, sh, d.width, d.height)
                val cut = Bitmap.createBitmap(d, b[0], b[1], b[2] - b[0], b[3] - b[1])
                if (cut !== d) d.recycle()
                d = cut
                bitmap = cut
            }
            // by halves first: one big bilinear step would skip pixels
            while (min(d.width, d.height) >= 2 * size) {
                val half = Bitmap.createScaledBitmap(d, d.width / 2, d.height / 2, true)
                d.recycle()
                d = half
                bitmap = half
            }
            val out = Bitmap.createScaledBitmap(d, size, size, true)
            if (out === d) bitmap = null
            return out
        } catch (e: OutOfMemoryError) {
            // fall through
        } catch (e: Exception) {
            // fall through
        } finally {
            bitmap?.recycle()
        }
        return null
    }

    /** Builds the signature from a [w]x[h] luma image (values 0..255, first w*h entries used). */
    fun fromGray(gray: IntArray, w: Int, h: Int): ImageSignature {
        val n = w * h
        val meanLuma = Sharpness.meanLuma(gray, n)
        val sharpness = Sharpness.laplacianVariance(gray, w, h)
        val grid = areaResample(gray, w, h, GRID, GRID)
        val gray32 = ByteArray(GRAY_BYTES) { grid[it].roundToInt().coerceIn(0, 255).toByte() }
        val aHash = averageHash(grid)
        val coeffs = dct8x8(grid)
        val pVariants = LongArray(ORIENTATIONS) { k -> pHashFromDct(coeffs, k) }
        val tmp = FloatArray(GRAY_BYTES)
        val dVariants = LongArray(ORIENTATIONS) { k ->
            transformGrid(grid, tmp, GRID, k)
            dHashOfGrid(tmp, GRID)
        }
        return ImageSignature(
            dHash = dVariants[0],
            pHash = pVariants[0],
            dHashVariants = dVariants,
            pHashVariants = pVariants,
            sharpness = sharpness,
            meanLuma = meanLuma,
            gray32 = gray32,
            aHash = aHash,
        )
    }

    /**
     * Decodes [uri] to exactly [size]x[size] (inSampleSize decode so the short side >= size, then
     * Bitmap.createScaledBitmap). Caller must recycle the result. Null on failure.
     */
    fun decodeSquare(resolver: ContentResolver, uri: Uri, size: Int): Bitmap? {
        if (size <= 0) return null
        var decoded: Bitmap? = null
        try {
            val bounds = BitmapFactory.Options()
            bounds.inJustDecodeBounds = true
            val boundsStream = resolver.openInputStream(uri) ?: return null
            boundsStream.use { BitmapFactory.decodeStream(it, null, bounds) }
            val srcW = bounds.outWidth
            val srcH = bounds.outHeight
            if (srcW <= 0 || srcH <= 0) return null
            val opts = BitmapFactory.Options()
            opts.inSampleSize = sampleSizeForShortSide(srcW, srcH, size)
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888
            val d = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
                ?: return null
            decoded = d
            val scaled = Bitmap.createScaledBitmap(d, size, size, true)
            if (scaled !== d) d.recycle()
            decoded = null
            if (!scaled.hasAlpha()) return scaled
            decoded = scaled
            val flat = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            flat.eraseColor(android.graphics.Color.rgb(BACKDROP, BACKDROP, BACKDROP))
            android.graphics.Canvas(flat).drawBitmap(scaled, 0f, 0f, null)
            return flat
        } catch (e: OutOfMemoryError) {
            // fall through
        } catch (e: Exception) {
            // fall through
        } finally {
            decoded?.recycle()
        }
        return null
    }

    // ---------------------------------------------------------------- dihedral transforms

    /**
     * Source index for destination pixel (x, y) of an n x n grid under dihedral transform [k]
     * (bit0 = horizontal flip, bit1 = vertical flip, bit2 = transpose, applied as
     * f'(x,y) = f(px,py) with x1 = hflip(x), y1 = vflip(y), (px,py) = transpose ? (y1,x1) : (x1,y1)).
     * The 8 values of k cover all 4 rotations x optional mirror.
     */
    fun transformIndex(x: Int, y: Int, n: Int, k: Int): Int {
        val x1 = if ((k and 1) != 0) n - 1 - x else x
        val y1 = if ((k and 2) != 0) n - 1 - y else y
        return if ((k and 4) != 0) x1 * n + y1 else y1 * n + x1
    }

    /** Applies dihedral transform [k] to an n x n byte grid (e.g. gray32). */
    fun transformGray(src: ByteArray, n: Int, k: Int): ByteArray {
        if (k == 0 || src.size < n * n) return src
        val out = ByteArray(n * n)
        for (y in 0 until n) {
            val row = y * n
            for (x in 0 until n) out[row + x] = src[transformIndex(x, y, n, k)]
        }
        return out
    }

    /** Applies dihedral transform [k] to a picture of any shape. */
    fun transform(g: CopyMatch.Gray, k: Int): CopyMatch.Gray {
        if (k == 0) return g
        val turn = (k and 4) != 0
        val w = if (turn) g.h else g.w
        val h = if (turn) g.w else g.h
        val out = FloatArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val x1 = if ((k and 1) != 0) w - 1 - x else x
            val y1 = if ((k and 2) != 0) h - 1 - y else y
            out[y * w + x] = g.px[if (turn) x1 * g.w + y1 else y1 * g.w + x1]
        }
        return CopyMatch.Gray(w, h, out)
    }

    private fun transformGrid(src: FloatArray, dst: FloatArray, n: Int, k: Int) {
        for (y in 0 until n) {
            val row = y * n
            for (x in 0 until n) dst[row + x] = src[transformIndex(x, y, n, k)]
        }
    }

    // ---------------------------------------------------------------- hashes

    /** dHash over a 9x8 area resample of an n x n grid: bit(row*8+col) = left < right. */
    private fun dHashOfGrid(grid: FloatArray, n: Int): Long {
        val small = areaResampleF(grid, n, n, 9, 8)
        var hash = 0L
        for (row in 0 until 8) {
            val base = row * 9
            for (col in 0 until 8) {
                if (small[base + col] < small[base + col + 1]) hash = hash or (1L shl (row * 8 + col))
            }
        }
        return hash
    }

    private fun averageHash(grid: FloatArray): Long {
        val small = areaResampleF(grid, GRID, GRID, 8, 8)
        var mean = 0.0
        for (v in small) mean += v
        mean /= 64.0
        var hash = 0L
        for (i in 0 until 64) if (small[i] > mean) hash = hash or (1L shl i)
        return hash
    }

    /** Orthonormal 2-D DCT-II, low 8x8 block only. Result index = v*8 + u (u horizontal). */
    private fun dct8x8(grid: FloatArray): DoubleArray {
        val rows = DoubleArray(GRID * DCT_N)
        for (y in 0 until GRID) {
            val base = y * GRID
            for (u in 0 until DCT_N) {
                val cu = dctCos[u]
                var s = 0.0
                for (x in 0 until GRID) s += grid[base + x] * cu[x]
                rows[y * DCT_N + u] = s
            }
        }
        val out = DoubleArray(DCT_N * DCT_N)
        for (v in 0 until DCT_N) {
            val cv = dctCos[v]
            for (u in 0 until DCT_N) {
                var s = 0.0
                for (y in 0 until GRID) s += rows[y * DCT_N + u] * cv[y]
                out[v * DCT_N + u] = s * dctAlpha[u] * dctAlpha[v]
            }
        }
        return out
    }

    /**
     * pHash of the image transformed by dihedral [k], computed from the original DCT block:
     * C'(u,v) = (-1)^(u*H + v*V) * (T ? C(v,u) : C(u,v)). Bit 0 (DC) is always 0; the other 63
     * bits are set when the coefficient is above the median of the 63 AC coefficients.
     */
    private fun pHashFromDct(c: DoubleArray, k: Int): Long {
        val hf = (k and 1) != 0
        val vf = (k and 2) != 0
        val tr = (k and 4) != 0
        val t = DoubleArray(DCT_N * DCT_N)
        for (v in 0 until DCT_N) {
            for (u in 0 until DCT_N) {
                var value = if (tr) c[u * DCT_N + v] else c[v * DCT_N + u]
                if (hf && (u and 1) == 1) value = -value
                if (vf && (v and 1) == 1) value = -value
                t[v * DCT_N + u] = value
            }
        }
        val ac = t.copyOfRange(1, DCT_N * DCT_N)
        ac.sort()
        val median = ac[ac.size / 2]
        var hash = 0L
        for (idx in 1 until DCT_N * DCT_N) {
            if (t[idx] > median) hash = hash or (1L shl idx)
        }
        return hash
    }

    // ---------------------------------------------------------------- resampling

    private fun areaResample(src: IntArray, w: Int, h: Int, outW: Int, outH: Int): FloatArray {
        val out = FloatArray(outW * outH)
        for (oy in 0 until outH) {
            val y0 = oy * h / outH
            var y1 = (oy + 1) * h / outH
            if (y1 <= y0) y1 = y0 + 1
            for (ox in 0 until outW) {
                val x0 = ox * w / outW
                var x1 = (ox + 1) * w / outW
                if (x1 <= x0) x1 = x0 + 1
                var sum = 0L
                for (y in y0 until y1) {
                    val row = y * w
                    for (x in x0 until x1) sum += src[row + x]
                }
                out[oy * outW + ox] = (sum.toDouble() / ((y1 - y0) * (x1 - x0))).toFloat()
            }
        }
        return out
    }

    private fun areaResampleF(src: FloatArray, w: Int, h: Int, outW: Int, outH: Int): FloatArray {
        val out = FloatArray(outW * outH)
        for (oy in 0 until outH) {
            val y0 = oy * h / outH
            var y1 = (oy + 1) * h / outH
            if (y1 <= y0) y1 = y0 + 1
            for (ox in 0 until outW) {
                val x0 = ox * w / outW
                var x1 = (ox + 1) * w / outW
                if (x1 <= x0) x1 = x0 + 1
                var sum = 0.0
                for (y in y0 until y1) {
                    val row = y * w
                    for (x in x0 until x1) sum += src[row + x]
                }
                out[oy * outW + ox] = (sum / ((y1 - y0) * (x1 - x0))).toFloat()
            }
        }
        return out
    }

    // ---------------------------------------------------------------- decode helpers

    /** Largest power of two such that the decoded long side stays >= [target]. */
    private fun sampleSizeForLongSide(w: Int, h: Int, target: Int): Int {
        val longSide = max(w, h)
        var s = 1
        while (longSide / (s * 2) >= target) s *= 2
        return s
    }

    /** Largest power of two such that the decoded short side stays >= [target]. */
    private fun sampleSizeForShortSide(w: Int, h: Int, target: Int): Int {
        val shortSide = min(w, h)
        var s = 1
        while (shortSide / (s * 2) >= target) s *= 2
        return s
    }

    private fun scaleToFit(b: Bitmap, side: Int): Bitmap {
        val w = b.width
        val h = b.height
        val longSide = max(w, h)
        if (longSide <= side) return b
        val nw = max(1, (w.toLong() * side / longSide).toInt())
        val nh = max(1, (h.toLong() * side / longSide).toInt())
        return Bitmap.createScaledBitmap(b, nw, nh, true)
    }
}
