package com.meclean.app.face

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * A face found in a picture, in pixels of that picture. [points]: x, y of the eye on the left side
 * of the picture, the other eye, the nose tip and the two mouth corners.
 */
class FaceBox(val score: Float, val left: Float, val top: Float, val right: Float, val bottom: Float, val points: FloatArray) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top

    /** The same face when the picture is scaled by [k] and then moved by ([dx], [dy]). */
    fun mapped(k: Float, dx: Float, dy: Float): FaceBox = FaceBox(
        score, left * k + dx, top * k + dy, right * k + dx, bottom * k + dy,
        FloatArray(points.size) { points[it] * k + if (it % 2 == 0) dx else dy },
    )
}

/** Geometry of the face models. No Android classes, so tools/face can run it on a desktop. */
object FaceMath {
    /** Side of the detector's square input. */
    const val DETECT = 640

    /** Side of the recogniser's square input. */
    const val CROP = 112

    /** Where the recogniser expects the five points inside its [CROP] x [CROP] picture. */
    private val REFERENCE = floatArrayOf(38.2946f, 51.6963f, 73.5318f, 51.5014f, 56.0252f, 71.7366f, 41.5493f, 92.3655f, 70.7299f, 92.2041f)

    /**
     * Reads the detector's output of one level ([stride] 8, 16 or 32): [a] and [b] are the two score
     * maps (their product counts, so the order does not matter), [box] 4 and [pts] 10 values per cell.
     */
    fun decode(stride: Int, a: FloatArray, b: FloatArray, box: FloatArray, pts: FloatArray, minScore: Float, out: MutableList<FaceBox>) {
        val side = DETECT / stride
        for (k in 0 until side * side) {
            val score = sqrt(a[k].coerceIn(0f, 1f) * b[k].coerceIn(0f, 1f))
            if (!(score >= minScore)) continue
            val col = k % side
            val row = k / side
            val cx = (col + box[k * 4]) * stride
            val cy = (row + box[k * 4 + 1]) * stride
            val w = exp(box[k * 4 + 2]) * stride
            val h = exp(box[k * 4 + 3]) * stride
            if (!(w > 1f) || !(h > 1f) || w > 4 * DETECT || h > 4 * DETECT) continue
            val p = FloatArray(10) { (pts[k * 10 + it] + if (it % 2 == 0) col else row) * stride }
            out.add(FaceBox(score, cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2, p))
        }
    }

    private fun shared(a: FaceBox, b: FaceBox): Float {
        val w = min(a.right, b.right) - max(a.left, b.left)
        val h = min(a.bottom, b.bottom) - max(a.top, b.top)
        return if (w <= 0f || h <= 0f) 0f else w * h
    }

    /** Shared part of two boxes of all that they cover: 1 = the same. */
    fun overlap(a: FaceBox, b: FaceBox): Float = shared(a, b).let { it / (a.width * a.height + b.width * b.height - it) }

    /** One box per face: the best score wins; a box mostly inside a better one is the same face. */
    fun distinct(faces: List<FaceBox>): List<FaceBox> {
        val keep = ArrayList<FaceBox>()
        for (f in faces.sortedByDescending { it.score }) {
            val area = f.width * f.height
            val same = keep.any { g ->
                val s = shared(f, g)
                val other = g.width * g.height
                s > 0.35f * (area + other - s) || s > 0.7f * min(area, other)
            }
            if (!same) keep.add(f)
        }
        return keep
    }

    /**
     * The shift, turn and scale that put the five points best on [REFERENCE]:
     * x' = m0 x - m1 y + m2, y' = m1 x + m0 y + m3. Null when the points are useless.
     */
    fun align(points: FloatArray): FloatArray? {
        var ax = 0f; var ay = 0f; var bx = 0f; var by = 0f
        for (i in 0 until 5) {
            ax += points[2 * i] / 5; ay += points[2 * i + 1] / 5
            bx += REFERENCE[2 * i] / 5; by += REFERENCE[2 * i + 1] / 5
        }
        var den = 0f; var p = 0f; var q = 0f
        for (i in 0 until 5) {
            val sx = points[2 * i] - ax; val sy = points[2 * i + 1] - ay
            val dx = REFERENCE[2 * i] - bx; val dy = REFERENCE[2 * i + 1] - by
            den += sx * sx + sy * sy
            p += sx * dx + sy * dy
            q += sx * dy - sy * dx
        }
        if (!(den > 1e-3f)) return null
        p /= den; q /= den
        if (!(hypot(p, q) > 1e-6f)) return null
        return floatArrayOf(p, q, bx - (p * ax - q * ay), by - (q * ax + p * ay))
    }

    /** 1 = looks straight at the camera, 0 = side view: where the nose lies between the eyes. */
    fun frontal(p: FloatArray): Float {
        val ex = p[2] - p[0]
        val ey = p[3] - p[1]
        val d2 = ex * ex + ey * ey
        if (!(d2 > 1e-3f)) return 0f
        val t = ((p[4] - p[0]) * ex + (p[5] - p[1]) * ey) / d2
        return (1f - 2f * abs(t - 0.5f)).coerceIn(0f, 1f)
    }

    fun eyeDistance(p: FloatArray): Float = hypot(p[2] - p[0], p[3] - p[1])
}
