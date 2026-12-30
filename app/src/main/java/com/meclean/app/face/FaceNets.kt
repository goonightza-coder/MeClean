package com.meclean.app.face

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import org.tensorflow.lite.Interpreter
import java.io.Closeable
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * The two on-device face models (tools/face converts and measures them):
 *  - face_yunet.tflite: YuNet face detector, MIT licence, (c) Shiqi Yu, from OpenCV Zoo.
 *  - face_sface.tflite: SFace face recogniser, Apache-2.0, by Yaoyao Zhong, from OpenCV Zoo.
 * Not thread-safe: one instance per thread.
 */
class FaceNets(context: Context, threads: Int) : Closeable {
    private val detector: Interpreter
    private val recogniser: Interpreter
    private val detIn = ByteBuffer.allocateDirect(FaceMath.DETECT * FaceMath.DETECT * 3 * 4).order(ByteOrder.nativeOrder())
    private val detPixels = IntArray(FaceMath.DETECT * FaceMath.DETECT)
    private val detFloats = FloatArray(FaceMath.DETECT * FaceMath.DETECT * 3)
    private val detBitmap = Bitmap.createBitmap(FaceMath.DETECT, FaceMath.DETECT, Bitmap.Config.ARGB_8888)
    private val recIn = ByteBuffer.allocateDirect(FaceMath.CROP * FaceMath.CROP * 3 * 4).order(ByteOrder.nativeOrder())
    private val recPixels = IntArray(FaceMath.CROP * FaceMath.CROP)
    private val recFloats = FloatArray(FaceMath.CROP * FaceMath.CROP * 3)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    /** One detector output: which level it belongs to, values per cell, and its buffer. */
    private class Out(val stride: Int, val values: Int, val buffer: ByteBuffer, val floats: FloatArray)

    private val outs: List<Out>
    private val outMap = HashMap<Int, Any>()

    init {
        detector = open(context, "face_yunet.tflite", threads)
        try {
            recogniser = open(context, "face_sface.tflite", threads)
        } catch (e: Throwable) {
            detector.close()
            throw e
        }
        outs = (0 until detector.outputTensorCount).map { i ->
            val shape = detector.getOutputTensor(i).shape() // [1, cells, values]
            val stride = when (shape[1]) {
                80 * 80 -> 8
                40 * 40 -> 16
                20 * 20 -> 32
                else -> throw IllegalStateException("face_yunet output $i: ${shape.joinToString()}")
            }
            val n = shape[1] * shape[2]
            val o = Out(stride, shape[2], ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder()), FloatArray(n))
            outMap[i] = o.buffer
            o
        }
    }

    private fun open(context: Context, asset: String, threads: Int): Interpreter {
        val map = context.assets.openFd(asset).use { fd ->
            FileInputStream(fd.fileDescriptor).use { it.channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength) }
        }
        return Interpreter(map, Interpreter.Options().setNumThreads(threads))
    }

    /**
     * Every face in [picture], best first. Looks at the whole picture; when that shows people, looks
     * again at enlarged tiles for the small faces of a group photo, and when it shows nothing certain,
     * at half size for a face that fills the picture.
     */
    fun detect(picture: Bitmap): List<FaceBox> {
        val w = picture.width
        val h = picture.height
        val long = max(w, h)
        val fit = FaceMath.DETECT.toFloat() / long
        val found = ArrayList<FaceBox>()
        val hints = pass(picture, fit, 0f, 0f, HINT)
        found += hints
        if (hints.none { it.score >= SURE }) found += pass(picture, fit / 2, 0f, 0f, HINT)

        val sizes = hints.map { it.width * fit }
        val crowd = hints.count { it.score >= MIN_SCORE } >= 3
        if (long > FaceMath.DETECT * 5 / 4 && hints.isNotEmpty() && (crowd || sizes.any { it < SMALL })) {
            // tiles of the picture at up to twice the first look, overlapping so no face is cut everywhere
            val zoom = min(1f, fit * 2)
            val view = FaceMath.DETECT / zoom
            for (y in starts(h.toFloat(), view)) for (x in starts(w.toFloat(), view)) {
                for (f in pass(picture, zoom, x, y, HINT)) {
                    val edge = 4 / zoom
                    val cut = (x > 0 && f.left < x + edge) || (y > 0 && f.top < y + edge) ||
                        (x + view < w && f.right > x + view - edge) || (y + view < h && f.bottom > y + view - edge)
                    if (!cut) found += f
                }
            }
        }
        return FaceMath.distinct(found.filter { it.score >= MIN_SCORE })
    }

    private fun starts(total: Float, view: Float): List<Float> {
        if (total <= view + 1) return listOf(0f)
        val n = ceil((total - view) / (view * 0.7f)).toInt().coerceAtLeast(1)
        return (0..n).map { (total - view) * it / n }
    }

    /** Runs the detector on the part of [picture] that starts at ([x], [y]), shown at [scale]. */
    private fun pass(picture: Bitmap, scale: Float, x: Float, y: Float, minScore: Float): List<FaceBox> {
        val c = Canvas(detBitmap)
        c.drawColor(Color.BLACK)
        val m = Matrix()
        m.setTranslate(-x, -y)
        m.postScale(scale, scale)
        // halve first when shrinking a lot: one bilinear step would skip pixels
        val half = if (scale < 0.45f) shrink(picture, scale) else picture
        if (half !== picture) m.preScale(picture.width.toFloat() / half.width, picture.height.toFloat() / half.height)
        c.drawBitmap(half, m, paint)
        if (half !== picture) half.recycle()
        detBitmap.getPixels(detPixels, 0, FaceMath.DETECT, 0, 0, FaceMath.DETECT, FaceMath.DETECT)
        var o = 0
        for (p in detPixels) { // the detector was trained on blue, green, red
            detFloats[o++] = (p and 0xFF).toFloat()
            detFloats[o++] = (p shr 8 and 0xFF).toFloat()
            detFloats[o++] = (p shr 16 and 0xFF).toFloat()
        }
        detIn.rewind()
        detIn.asFloatBuffer().put(detFloats)
        for (out in outs) out.buffer.rewind()
        detector.runForMultipleInputsOutputs(arrayOf<Any>(detIn), outMap)
        for (out in outs) {
            out.buffer.rewind()
            out.buffer.asFloatBuffer().get(out.floats)
        }
        val faces = ArrayList<FaceBox>()
        for (stride in intArrayOf(8, 16, 32)) {
            val level = outs.filter { it.stride == stride }
            val scores = level.filter { it.values == 1 }
            FaceMath.decode(
                stride, scores[0].floats, scores[1].floats,
                level.first { it.values == 4 }.floats, level.first { it.values == 10 }.floats, minScore, faces,
            )
        }
        return FaceMath.distinct(faces).map { it.mapped(1 / scale, x, y) }
    }

    /** Halves [b] until one more bilinear step to [scale] is clean. Always a new bitmap or [b]. */
    private fun shrink(b: Bitmap, scale: Float): Bitmap {
        var cur = b
        var s = scale
        while (s < 0.5f && min(cur.width, cur.height) > 2) {
            val n = Bitmap.createScaledBitmap(cur, max(1, cur.width / 2), max(1, cur.height / 2), true)
            if (cur !== b) cur.recycle()
            cur = n
            s *= 2
        }
        return cur
    }

    /**
     * The five points of [f], looked up again with the face shown in three sizes: the first look saw
     * the whole picture, where a small face is only a few cells wide. Exact points make the biggest
     * difference to what the recogniser sees (tools/face/README.md).
     */
    private fun again(picture: Bitmap, f: FaceBox): FloatArray {
        val sum = FloatArray(10)
        var n = 0
        for (wide in LOOKS) {
            val scale = wide / max(f.width, f.height)
            val view = FaceMath.DETECT / scale
            val cx = (f.left + f.right) / 2
            val cy = (f.top + f.bottom) / 2
            val best = pass(picture, scale, cx - view / 2, cy - view / 2, 0.4f).filter {
                val size = max(it.width, it.height) * scale
                kotlin.math.abs((it.left + it.right) / 2 - cx) * scale < wide * 0.35f && kotlin.math.abs((it.top + it.bottom) / 2 - cy) * scale < wide * 0.35f &&
                    size > wide * 0.55f && size < wide * 1.7f
            }.maxByOrNull { FaceMath.overlap(it, f) } ?: continue // not the best score: that may be a neighbour
            for (k in 0 until 10) sum[k] += best.points[k]
            n++
        }
        return if (n == 0) f.points else FloatArray(10) { sum[it] / n }
    }

    /** What the recogniser says about one face: [emb] has length 1, [clarity] = length before that. */
    class Reading(val emb: FloatArray, val clarity: Float)

    /** Turns the face [f] of [picture] upright and reads it. */
    fun read(picture: Bitmap, f: FaceBox): Reading? {
        val points = again(picture, f)
        // cut the face out (the reference square plus a margin) and halve it while it is much too big
        val side = max(f.width, f.height)
        val l = (f.left - side * 0.6f).toInt().coerceIn(0, picture.width - 1)
        val t = (f.top - side * 0.6f).toInt().coerceIn(0, picture.height - 1)
        val r = (f.right + side * 0.6f).toInt().coerceIn(l + 1, picture.width)
        val b = (f.bottom + side * 0.6f).toInt().coerceIn(t + 1, picture.height)
        var cut = Bitmap.createBitmap(picture, l, t, r - l, b - t)
        val a = FaceMath.align(FloatArray(10) { points[it] - if (it % 2 == 0) l else t }) ?: return null
        val straight = Bitmap.createBitmap(FaceMath.CROP, FaceMath.CROP, Bitmap.Config.ARGB_8888)
        try {
            val m = Matrix()
            m.setValues(floatArrayOf(a[0], -a[1], a[2], a[1], a[0], a[3], 0f, 0f, 1f))
            val scale = kotlin.math.hypot(a[0], a[1])
            if (scale < 0.5f) {
                val small = shrink(cut, scale)
                if (small !== cut) {
                    m.preScale(cut.width.toFloat() / small.width, cut.height.toFloat() / small.height)
                    if (cut !== picture) cut.recycle()
                    cut = small
                }
            }
            Canvas(straight).drawBitmap(cut, m, paint)
            straight.getPixels(recPixels, 0, FaceMath.CROP, 0, 0, FaceMath.CROP, FaceMath.CROP)
        } finally {
            if (cut !== picture) cut.recycle()
            straight.recycle()
        }
        val one = recognise(false)
        val len = kotlin.math.sqrt(PeopleClusterer.dot(one, one))
        val two = recognise(true)
        if (!PeopleClusterer.normalize(one) || !PeopleClusterer.normalize(two)) return null
        for (d in one.indices) one[d] += two[d]
        return if (PeopleClusterer.normalize(one)) Reading(one, len) else null
    }

    /** The recogniser on [recPixels], as they are or mirrored. */
    private fun recognise(mirrored: Boolean): FloatArray {
        val out = Array(1) { FloatArray(DIM) }
        var o = 0
        for (y in 0 until FaceMath.CROP) for (x in 0 until FaceMath.CROP) {
            val p = recPixels[y * FaceMath.CROP + if (mirrored) FaceMath.CROP - 1 - x else x]
            recFloats[o++] = (p shr 16 and 0xFF).toFloat()
            recFloats[o++] = (p shr 8 and 0xFF).toFloat()
            recFloats[o++] = (p and 0xFF).toFloat()
        }
        recIn.rewind()
        recIn.asFloatBuffer().put(recFloats)
        recogniser.run(recIn, out)
        return out[0]
    }

    override fun close() {
        detector.close()
        recogniser.close()
        detBitmap.recycle()
    }

    companion object {
        const val DIM = 128

        /** Raise when [read] gives other numbers for the same face: every photo is read again then. */
        const val READER = 2

        /** Widths of a face, in the detector's picture, at which its points are looked up again. */
        private val LOOKS = floatArrayOf(140f, 220f, 320f)
        private const val MIN_SCORE = 0.7f
        private const val HINT = 0.35f
        private const val SURE = 0.8f

        /** A face narrower than this (of 640) in the first look is worth a second, closer look. */
        private const val SMALL = 56f
    }
}
