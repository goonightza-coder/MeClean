package com.meclean.app.scan

import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Decides whether two pictures are the same photo after editing: other colours, a filter, cropped,
 * resized, turned, mirrored, with text, stickers or a frame on top. Pure Kotlin (no Android
 * classes), measured on a desktop with tools/photo.
 *
 * 1. Up to [MAX_POINTS] corners per picture on several scales, each described by 256 brightness
 *    comparisons around it. A filter changes brightness but rarely which of two spots is brighter.
 * 2. Corners that fit each other best are paired; the one placement (move, turn, scale) most pairs
 *    agree on is searched, everything else is dropped.
 * 3. One picture is laid over the other with that placement and compared block by block. An edited
 *    copy agrees nearly everywhere; a second shot of the same scene does not, because people and the
 *    camera have moved.
 */
object CopyMatch {

    /** Long side of the luma pictures given to [describe]. */
    const val SIDE = 512
    const val MAX_POINTS = 700

    private const val LEVELS = 7
    private const val STEP = 1.25f
    private const val EDGE = 18
    private const val WORDS = 4
    private const val CELLS = 8
    private const val BLOCK = 8

    /** Luma picture, values 0..255. */
    class Gray(val w: Int, val h: Int, val px: FloatArray)

    /**
     * Corners of a [w] x [h] picture ([x], [y] in its pixels, [level] = scale found at) and what is
     * needed to compare them. [luma] = the picture itself, one byte per pixel.
     */
    class Points(
        val w: Int, val h: Int, val luma: ByteArray, val n: Int,
        val x: FloatArray, val y: FloatArray, val level: ByteArray, val angle: FloatArray, val bits: LongArray,
    ) {
        fun gray() = Gray(w, h, FloatArray(w * h) { (luma[it].toInt() and 0xFF).toFloat() })
    }

    /** The picture at full, half, quarter, ... size down to [level], for comparing at the same sharpness. */
    private fun shrunk(p: Points, level: Int): Gray {
        var g = blur(p.gray())
        for (k in 0 until level) if (min(g.w, g.h) >= 32) g = half(g)
        return g
    }

    /**
     * [inliers] pairs of corners agree on one placement, out of [pairs]. [overlap] = part of the
     * smaller picture that lies on the other one; [cover] = the same for the bigger one.
     * [agree] = part of the blocks with any detail that look the same, [blocks] = their number.
     * [scale] = size of a in b, [turn] = degrees. [wobble] = how far small details are from where one
     * flat picture would have them, in pixels of the coarser picture (middle value of [spots] details):
     * an edited copy stays below about a third of a pixel, a second shot does not. [plain] = part of the
     * common area that has the shade of the background (slips, chats, documents: a third and more),
     * [worst] = how alike the least alike block is.
     */
    class Match(
        val inliers: Int, val pairs: Int, val overlap: Float, val cover: Float, val agree: Float, val middle: Float, val blocks: Int,
        val scale: Float, val turn: Float, val mirrored: Boolean, val wobble: Float, val spots: Int,
        val plain: Float, val worst: Float,
        /** Placement of a in b: x' = t0 x + t1 y + t2, y' = t3 x + t4 y + t5. For a mirrored match a is the mirrored picture. */
        val t: FloatArray,
    )

    /**
     * The same photo after editing? Measured (tools/photo) on 5,829 edited copies: 96 % found; of
     * 55,131 look-alike pairs of different photos 83 pass, nearly all of them buildings and landscapes
     * photographed twice from one spot. Slips, chats and documents are left out: there a single digit
     * matters.
     */
    fun isCopy(m: Match): Boolean =
        m.inliers >= 12 && m.spots >= 8 && m.blocks >= 10 && m.wobble <= 0.35f && m.agree >= 0.5f && m.overlap >= 0.75f && m.plain < 0.35f

    /**
     * Whether what the bigger of the two pictures shows around the common part is only plain bars: a
     * gallery screenshot, a white frame. Not so for the full photo of a crop, or a collage.
     */
    fun restIsPlain(a: Points, b: Points, m: Match): Boolean {
        val areaA = a.w.toFloat() * a.h * m.scale * m.scale
        val areaB = b.w.toFloat() * b.h
        val big = if (areaA > areaB) a else b
        val k = PhotoTrim.SIDE.toFloat() / max(big.w, big.h)
        val s = resize(big.gray(), max(8, (big.w * k).roundToInt()), max(8, (big.h * k).roundToInt()))
        val box = PhotoTrim.find(IntArray(s.w * s.h) { s.px[it].roundToInt().coerceIn(0, 255) }, s.w, s.h) ?: return false
        // everything that is not plain has to lie inside the smaller picture
        val t = m.t
        val det = t[0] * t[4] - t[1] * t[3]
        if (det == 0f) return false
        for (cx in intArrayOf(box[0], box[2])) for (cy in intArrayOf(box[1], box[3])) {
            var x = cx.toFloat() / s.w * big.w
            val y = cy.toFloat() / s.h * big.h
            val px: Float
            val py: Float
            if (big === a) {
                if (m.mirrored) x = big.w - x
                px = t[0] * x + t[1] * y + t[2]
                py = t[3] * x + t[4] * y + t[5]
            } else {
                val u = x - t[2]
                val v = y - t[5]
                px = (t[4] * u - t[1] * v) / det
                py = (t[0] * v - t[3] * u) / det
            }
            val small = if (big === a) b else a
            val near = 0.03f * max(small.w, small.h)
            if (px < -near || py < -near || px > small.w + near || py > small.h + near) return false
        }
        return true
    }

    /** A slip, chat or document as a whole: two of them never pass [isCopy], so they need not be compared. */
    fun isPage(p: Points): Boolean {
        val n = IntArray(258)
        for (v in p.luma) n[(v.toInt() and 0xFF) + 1]++
        return common(n) >= 0.55f
    }

    // ---------------------------------------------------------------- describe

    private class Pattern {
        /** x1,y1,x2,y2 for 256 comparisons, for each of [TURNS] directions. */
        val at = Array(TURNS) { ByteArray(256 * 4) }

        init {
            val r = Random(20261230L)
            val p = FloatArray(256 * 4)
            var i = 0
            while (i < p.size) {
                val v = (r.nextGaussian() * 6.0).toFloat()
                if (abs(v) <= 12f) p[i++] = v
            }
            for (t in 0 until TURNS) {
                val a = 2 * PI * t / TURNS
                val c = cos(a).toFloat()
                val s = sin(a).toFloat()
                for (k in 0 until 512) {
                    at[t][2 * k] = (p[2 * k] * c - p[2 * k + 1] * s).roundToInt().toByte()
                    at[t][2 * k + 1] = (p[2 * k] * s + p[2 * k + 1] * c).roundToInt().toByte()
                }
            }
        }
    }

    private const val TURNS = 60
    private val pattern by lazy { Pattern() }

    fun describe(g: Gray, most: Int = MAX_POINTS): Points {
        val x = FloatArray(most)
        val y = FloatArray(most)
        val lv = ByteArray(most)
        val an = FloatArray(most)
        val bits = LongArray(most * WORDS)
        var n = 0
        // a smaller scale has fewer pixels and gets fewer corners
        val share = FloatArray(LEVELS) { STEP.pow(-it) }
        val sum = share.sum()
        var img = g
        for (l in 0 until LEVELS) {
            if (l > 0) img = resize(g, max(1, (g.w / STEP.pow(l)).roundToInt()), max(1, (g.h / STEP.pow(l)).roundToInt()))
            if (img.w < 2 * EDGE + 8 || img.h < 2 * EDGE + 8) break
            val want = if (l == LEVELS - 1) most - n else min(most - n, (most * share[l] / sum).roundToInt())
            val smooth = blur(blur(img))
            val c = corners(img, want)
            val fx = g.w.toFloat() / img.w
            val fy = g.h.toFloat() / img.h
            for (k in c) {
                val cx = k % img.w
                val cy = k / img.w
                val a = direction(smooth, cx, cy)
                x[n] = (cx + 0.5f) * fx - 0.5f
                y[n] = (cy + 0.5f) * fy - 0.5f
                lv[n] = l.toByte()
                an[n] = a
                var t = (a / (2 * PI) * TURNS).roundToInt() % TURNS
                if (t < 0) t += TURNS
                val p = pattern.at[t]
                val w = smooth.w
                for (word in 0 until WORDS) {
                    var v = 0L
                    for (b in 0 until 64) {
                        val o = (word * 64 + b) * 4
                        val p1 = smooth.px[(cy + p[o + 1]) * w + cx + p[o]]
                        val p2 = smooth.px[(cy + p[o + 3]) * w + cx + p[o + 2]]
                        if (p1 < p2) v = v or (1L shl b)
                    }
                    bits[n * WORDS + word] = v
                }
                n++
            }
        }
        return Points(g.w, g.h, ByteArray(g.w * g.h) { g.px[it].roundToInt().coerceIn(0, 255).toByte() }, n, x, y, lv, an, bits)
    }

    /** The strongest corners, spread over the picture; positions as y * w + x. */
    private fun corners(g: Gray, want: Int): IntArray {
        val w = g.w
        val h = g.h
        if (want <= 0) return IntArray(0)
        val xx = FloatArray(w * h)
        val yy = FloatArray(w * h)
        val xy = FloatArray(w * h)
        val p = g.px
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            val i = y * w + x
            val dx = (p[i + 1] - p[i - 1]) * 2 + p[i + 1 - w] - p[i - 1 - w] + p[i + 1 + w] - p[i - 1 + w]
            val dy = (p[i + w] - p[i - w]) * 2 + p[i + w - 1] - p[i - w - 1] + p[i + w + 1] - p[i - w + 1]
            xx[i] = dx * dx
            yy[i] = dy * dy
            xy[i] = dx * dy
        }
        box(xx, w, h)
        box(yy, w, h)
        box(xy, w, h)
        // smaller eigenvalue: strong in both directions
        val r = FloatArray(w * h)
        for (i in r.indices) {
            val d = (xx[i] - yy[i]) / 2
            r[i] = (xx[i] + yy[i]) / 2 - sqrt(d * d + xy[i] * xy[i])
        }
        val cells = Array(CELLS * CELLS) { ArrayList<Int>() }
        for (y in EDGE until h - EDGE) for (x in EDGE until w - EDGE) {
            val i = y * w + x
            val v = r[i]
            if (v < 60f) continue
            if (v < r[i - 1] || v <= r[i + 1] || v < r[i - w] || v <= r[i + w] || v < r[i - w - 1] || v < r[i - w + 1] || v <= r[i + w - 1] || v <= r[i + w + 1]) continue
            cells[(y - EDGE) * CELLS / (h - 2 * EDGE) * CELLS + (x - EDGE) * CELLS / (w - 2 * EDGE)].add(i)
        }
        for (c in cells) c.sortByDescending { r[it] }
        val out = IntArray(want)
        var n = 0
        // every part of the picture takes its turn, so one busy corner does not get everything
        var round = 0
        val per = max(1, want / (CELLS * CELLS * 2))
        while (n < want) {
            val now = ArrayList<Int>()
            for (c in cells) for (k in round * per until min(c.size, (round + 1) * per)) now.add(c[k])
            if (now.isEmpty()) break
            now.sortByDescending { r[it] }
            for (i in now) if (n < want) out[n++] = i
            round++
        }
        return out.copyOf(n)
    }

    /** Where the bright side is, seen from the corner. */
    private fun direction(g: Gray, cx: Int, cy: Int): Float {
        var mx = 0f
        var my = 0f
        for (dy in -RADIUS..RADIUS) {
            val r = reach[dy + RADIUS]
            val o = (cy + dy) * g.w + cx
            for (dx in -r..r) {
                val v = g.px[o + dx]
                mx += dx * v
                my += dy * v
            }
        }
        return atan2(my, mx)
    }

    private const val RADIUS = 13
    private val reach = IntArray(2 * RADIUS + 1) { sqrt((RADIUS * RADIUS - (it - RADIUS) * (it - RADIUS)).toFloat() + 0.5f).toInt() }

    // ---------------------------------------------------------------- match

    /** The best way to lay [a] on [b], or null when there is none. [flipped] = [a] mirrored, tried when [a] does not fit. */
    fun match(a: Points, b: Points, flipped: (() -> Points)? = null): Match? {
        val m = place(a, b, false)
        if (flipped == null || (m != null && m.inliers >= 25)) return m
        val f = place(flipped(), b, true)
        return if (m == null || (f != null && f.inliers > m.inliers)) f else m
    }

    private fun place(a: Points, b: Points, mirrored: Boolean): Match? {
        if (a.n < 8 || b.n < 8) return null
        val best = IntArray(a.n)
        val dist = IntArray(a.n)
        val next = IntArray(a.n)
        val backDist = IntArray(b.n) { 999 }
        val back = IntArray(b.n) { -1 }
        for (i in 0 until a.n) {
            var d1 = 999
            var d2 = 999
            var at = -1
            val o = i * WORDS
            val a0 = a.bits[o]
            val a1 = a.bits[o + 1]
            val a2 = a.bits[o + 2]
            val a3 = a.bits[o + 3]
            for (j in 0 until b.n) {
                val q = j * WORDS
                val d = java.lang.Long.bitCount(a0 xor b.bits[q]) + java.lang.Long.bitCount(a1 xor b.bits[q + 1]) +
                    java.lang.Long.bitCount(a2 xor b.bits[q + 2]) + java.lang.Long.bitCount(a3 xor b.bits[q + 3])
                if (d < d1) {
                    // the same corner found on the next scale is no rival
                    if (at < 0 || hypot(b.x[at] - b.x[j], b.y[at] - b.y[j]) > 6f) d2 = d1
                    d1 = d
                    at = j
                } else if (d < d2 && hypot(b.x[at] - b.x[j], b.y[at] - b.y[j]) > 6f) {
                    d2 = d
                }
                if (d < backDist[j]) {
                    backDist[j] = d
                    back[j] = i
                }
            }
            best[i] = at
            dist[i] = d1
            next[i] = d2
        }
        val pairs = (0 until a.n).filter { i ->
            val j = best[i]
            j >= 0 && dist[i] <= 80 && dist[i] < 0.88f * next[i] && (back[j] == i || hypot(a.x[back[j]] - a.x[i], a.y[back[j]] - a.y[i]) < 6f)
        }.sortedBy { dist[it].toFloat() / next[it] }.toIntArray()
        if (pairs.size < 6) return null

        val n = pairs.size
        val ax = FloatArray(n) { a.x[pairs[it]] }
        val ay = FloatArray(n) { a.y[pairs[it]] }
        val bx = FloatArray(n) { b.x[best[pairs[it]]] }
        val by = FloatArray(n) { b.y[best[pairs[it]]] }
        // how far a corner may be off: more for those found on a small scale
        val tol = FloatArray(n) { 2.5f * STEP.pow(max(a.level[pairs[it]].toInt(), b.level[best[pairs[it]]].toInt())).coerceAtMost(3f) }
        val turn = FloatArray(n) { b.angle[best[pairs[it]]] - a.angle[pairs[it]] }
        val r = Random(7L)
        var top = 0
        val t = FloatArray(6)
        val keep = FloatArray(6)
        for (round in 0 until ROUNDS) {
            // the best pairs first, all of them later
            val pool = min(n, 8 + round * n / (ROUNDS / 2))
            val i = r.nextInt(pool)
            val j = r.nextInt(pool)
            if (i == j) continue
            val dx = ax[j] - ax[i]
            val dy = ay[j] - ay[i]
            val l = dx * dx + dy * dy
            if (l < 400f) continue
            val ex = bx[j] - bx[i]
            val ey = by[j] - by[i]
            val c = (dx * ex + dy * ey) / l
            val s = (dx * ey - dy * ex) / l
            val z = c * c + s * s
            if (z < 0.02f || z > 50f) continue
            // both corners must have been turned about as much as the placement says
            val an = atan2(s, c)
            if (apart(turn[i], an) > 0.6f || apart(turn[j], an) > 0.6f) continue
            t[0] = c; t[1] = -s; t[2] = bx[i] - c * ax[i] + s * ay[i]
            t[3] = s; t[4] = c; t[5] = by[i] - s * ax[i] - c * ay[i]
            var k = 0
            for (p in 0 until n) if (fits(t, ax[p], ay[p], bx[p], by[p], tol[p])) k++
            if (k > top) {
                top = k
                t.copyInto(keep)
            }
        }
        if (top < 6) return null
        // exact placement from all pairs that fit
        for (x in 0 until 4) {
            val on = (0 until n).filter { fits(keep, ax[it], ay[it], bx[it], by[it], tol[it]) }
            val f = fit(on, ax, ay, bx, by, on.size >= 15) ?: break
            val k = (0 until n).count { fits(f, ax[it], ay[it], bx[it], by[it], tol[it]) }
            if (k < top) break
            top = k
            f.copyInto(keep)
        }
        val det = keep[0] * keep[4] - keep[1] * keep[3]
        if (det < 0.01f || det > 100f) return null
        val scale = sqrt(det)
        val on = (0 until n).filter { fits(keep, ax[it], ay[it], bx[it], by[it], tol[it]) }
        // several corners at one spot count once
        val spots = HashSet<Long>()
        for (p in on) spots.add((ax[p] / 6).toLong() * 1000 + (ay[p] / 6).toLong())
        val fine = wobble(a, b, keep, scale, on.map { pairs[it] })
        return compare(a, b, keep, scale, spots.size, n, mirrored, fine)
    }

    private const val ROUNDS = 1500

    private fun apart(x: Float, y: Float): Float {
        var d = abs(x - y) % (2 * PI).toFloat()
        if (d > PI) d = (2 * PI).toFloat() - d
        return d
    }

    private fun fits(t: FloatArray, ax: Float, ay: Float, bx: Float, by: Float, tol: Float): Boolean {
        val dx = t[0] * ax + t[1] * ay + t[2] - bx
        val dy = t[3] * ax + t[4] * ay + t[5] - by
        return dx * dx + dy * dy <= tol * tol
    }

    /** Least squares; [free] = both directions may be stretched differently. */
    private fun fit(on: List<Int>, ax: FloatArray, ay: FloatArray, bx: FloatArray, by: FloatArray, free: Boolean): FloatArray? {
        val n = on.size
        if (n < 3) return null
        var mx = 0.0
        var my = 0.0
        var nx = 0.0
        var ny = 0.0
        for (i in on) {
            mx += ax[i]; my += ay[i]; nx += bx[i]; ny += by[i]
        }
        mx /= n; my /= n; nx /= n; ny /= n
        var sxx = 0.0
        var sxy = 0.0
        var syy = 0.0
        var ux = 0.0
        var uy = 0.0
        var vx = 0.0
        var vy = 0.0
        for (i in on) {
            val x = ax[i] - mx
            val y = ay[i] - my
            val u = bx[i] - nx
            val v = by[i] - ny
            sxx += x * x; sxy += x * y; syy += y * y
            ux += u * x; uy += u * y; vx += v * x; vy += v * y
        }
        val a: Double
        val b: Double
        val c: Double
        val d: Double
        val det = sxx * syy - sxy * sxy
        if (free && det > 1e-3 * (sxx + syy) * (sxx + syy)) {
            a = (ux * syy - uy * sxy) / det
            b = (uy * sxx - ux * sxy) / det
            c = (vx * syy - vy * sxy) / det
            d = (vy * sxx - vx * sxy) / det
        } else {
            val l = sxx + syy
            if (l <= 0) return null
            a = (ux + vy) / l
            c = (vx - uy) / l
            b = -c
            d = a
        }
        return floatArrayOf(a.toFloat(), b.toFloat(), (nx - a * mx - b * my).toFloat(), c.toFloat(), d.toFloat(), (ny - c * mx - d * my).toFloat())
    }

    // ---------------------------------------------------------------- wobble

    /**
     * Finds the exact place of up to [DETAILS] corners of [a] in [b] (to a fraction of a pixel) and how
     * far they are from one common placement. Moves [t] to that better placement.
     */
    private fun wobble(a: Points, b: Points, t: FloatArray, scale: Float, corners: List<Int>): Pair<Float, Int> {
        // steps of one pixel of the coarser picture
        val step = max(1f, 1f / scale)
        val la = (ln(step) / ln(2f)).roundToInt().coerceIn(0, 4)
        val lb = (ln(step * scale) / ln(2f)).roundToInt().coerceIn(0, 4)
        val ga = shrunk(a, la)
        val gb = shrunk(b, lb)
        val fa = ga.w.toFloat() / a.w
        val fb = gb.w.toFloat() / b.w
        val sx = ArrayList<Float>()
        val sy = ArrayList<Float>()
        val dx = ArrayList<Float>()
        val dy = ArrayList<Float>()
        val seen = HashSet<Int>()
        val pa = FloatArray(SPOT * SPOT)
        val pb = FloatArray((SPOT + 2 * FIND) * (SPOT + 2 * FIND))
        val fit = Array(2 * FIND + 1) { FloatArray(2 * FIND + 1) }
        // spread: corners are ordered by quality of the pair, one per small area
        val cell = max(a.w, a.h) / 14f
        for (i in corners) {
            if (sx.size >= DETAILS) break
            val x = a.x[i]
            val y = a.y[i]
            if (!seen.add((x / cell).toInt() * 100 + (y / cell).toInt())) continue
            val half = SPOT / 2
            var ok = true
            for (v in 0 until SPOT + 2 * FIND) for (u in 0 until SPOT + 2 * FIND) {
                val px = x + (u - half - FIND) * step
                val py = y + (v - half - FIND) * step
                val qx = t[0] * px + t[1] * py + t[2]
                val qy = t[3] * px + t[4] * py + t[5]
                if (qx < 0f || qy < 0f || qx > b.w - 1f || qy > b.h - 1f || px < 0f || py < 0f || px > a.w - 1f || py > a.h - 1f) {
                    ok = false
                    break
                }
                pb[v * (SPOT + 2 * FIND) + u] = sample(gb, (qx + 0.5f) * fb - 0.5f, (qy + 0.5f) * fb - 0.5f)
                if (u in FIND until FIND + SPOT && v in FIND until FIND + SPOT) pa[(v - FIND) * SPOT + u - FIND] = sample(ga, (px + 0.5f) * fa - 0.5f, (py + 0.5f) * fa - 0.5f)
            }
            if (!ok) continue
            var top = 0f
            var tu = 0
            var tv = 0
            for (v in 0..2 * FIND) for (u in 0..2 * FIND) {
                val c = alike(pa, pb, u, v)
                fit[v][u] = c
                if (c > top) {
                    top = c
                    tu = u
                    tv = v
                }
            }
            if (top < 0.8f || tu == 0 || tv == 0 || tu == 2 * FIND || tv == 2 * FIND) continue
            sx.add(x)
            sy.add(y)
            // the top of a parabola through the best place and its neighbours
            dx.add((tu - FIND + peak(fit[tv][tu - 1], top, fit[tv][tu + 1])) * step)
            dy.add((tv - FIND + peak(fit[tv - 1][tu], top, fit[tv + 1][tu])) * step)
        }
        val n = sx.size
        if (n < 6) return 9f to n
        val x0 = FloatArray(n) { sx[it] }
        val y0 = FloatArray(n) { sy[it] }
        val x1 = FloatArray(n) { sx[it] + dx[it] }
        val y1 = FloatArray(n) { sy[it] + dy[it] }
        var on = (0 until n).toList()
        var away = FloatArray(n)
        for (round in 0 until 3) {
            val f = fit(on, x0, y0, x1, y1, on.size >= 10) ?: return 9f to n
            away = FloatArray(n) { hypot(f[0] * x0[it] + f[1] * y0[it] + f[2] - x1[it], f[3] * x0[it] + f[4] * y0[it] + f[5] - y1[it]) / step }
            val order = away.sortedArray()
            val limit = max(0.3f, order[n * 3 / 4])
            on = (0 until n).filter { away[it] <= limit }
            if (round == 2) {
                val o = t.copyOf()
                // t after f
                t[0] = o[0] * f[0] + o[1] * f[3]; t[1] = o[0] * f[1] + o[1] * f[4]; t[2] = o[0] * f[2] + o[1] * f[5] + o[2]
                t[3] = o[3] * f[0] + o[4] * f[3]; t[4] = o[3] * f[1] + o[4] * f[4]; t[5] = o[3] * f[2] + o[4] * f[5] + o[5]
            }
        }
        away.sort()
        return away[n * 2 / 3] to n
    }

    private const val DETAILS = 90
    private const val SPOT = 13
    private const val FIND = 3

    private fun peak(l: Float, m: Float, r: Float): Float {
        val d = l - 2 * m + r
        return if (d >= -1e-6f) 0f else ((l - r) / (2 * d)).coerceIn(-0.5f, 0.5f)
    }

    /** Correlation of the spot with the part of [pb] at ([u], [v]); 1 = the same but for brightness and contrast. */
    private fun alike(pa: FloatArray, pb: FloatArray, u: Int, v: Int): Float {
        val w = SPOT + 2 * FIND
        var ma = 0f
        var mb = 0f
        var aa = 0f
        var bb = 0f
        var ab = 0f
        for (y in 0 until SPOT) for (x in 0 until SPOT) {
            val p = pa[y * SPOT + x]
            val q = pb[(y + v) * w + x + u]
            ma += p
            mb += q
            aa += p * p
            bb += q * q
            ab += p * q
        }
        val n = SPOT * SPOT
        ma /= n
        mb /= n
        val va = aa / n - ma * ma
        val vb = bb / n - mb * mb
        return if (va < 1f || vb < 1f) 0f else (ab / n - ma * mb) / sqrt(va * vb)
    }

    // ---------------------------------------------------------------- compare

    /** Lays [a] over [b] with [t] and compares block by block, at the sharpness of the less sharp one. */
    private fun compare(a: Points, b: Points, t: FloatArray, scale: Float, inliers: Int, pairs: Int, mirrored: Boolean, fine: Pair<Float, Int>): Match {
        val w = a.w
        val h = a.h
        // one step in pixels of a: at least about two pixels of the coarser picture, at most 28 blocks along a side
        val step = max(2f * max(1f, 1f / scale), max(w, h) / (28f * BLOCK) )
        val la = (ln(step) / ln(2f)).roundToInt().coerceIn(0, 4)
        val lb = (ln(step * scale) / ln(2f)).roundToInt().coerceIn(0, 4)
        val ga = shrunk(a, la)
        val gb = shrunk(b, lb)
        val fa = ga.w.toFloat() / w
        val fb = gb.w.toFloat() / b.w
        val nx = (w / step).toInt() / BLOCK
        val ny = (h / step).toInt() / BLOCK
        var inside = 0
        var total = 0
        var good = 0
        val all = ArrayList<Float>()
        val va = FloatArray(BLOCK * BLOCK)
        val vb = FloatArray(BLOCK * BLOCK)
        val shadeA = IntArray(258)
        val shadeB = IntArray(258)
        for (by in 0 until ny) for (bx in 0 until nx) {
            total++
            var out = false
            for (k in 0 until BLOCK * BLOCK) {
                val px = (bx * BLOCK + k % BLOCK + 0.5f) * step
                val py = (by * BLOCK + k / BLOCK + 0.5f) * step
                val qx = t[0] * px + t[1] * py + t[2]
                val qy = t[3] * px + t[4] * py + t[5]
                if (qx < 1f || qy < 1f || qx > b.w - 2f || qy > b.h - 2f) {
                    out = true
                    break
                }
                va[k] = sample(ga, (px + 0.5f) * fa - 0.5f, (py + 0.5f) * fa - 0.5f)
                vb[k] = sample(gb, (qx + 0.5f) * fb - 0.5f, (qy + 0.5f) * fb - 0.5f)
            }
            if (out) continue
            inside++
            for (k in va.indices) {
                shadeA[va[k].roundToInt() + 1]++
                shadeB[vb[k].roundToInt() + 1]++
            }
            var ma = 0f
            var mb = 0f
            for (k in va.indices) {
                ma += va[k]
                mb += vb[k]
            }
            ma /= va.size
            mb /= vb.size
            var aa = 0f
            var bb = 0f
            var ab = 0f
            for (k in va.indices) {
                val x = va[k] - ma
                val y = vb[k] - mb
                aa += x * x
                bb += y * y
                ab += x * y
            }
            aa /= va.size
            bb /= va.size
            ab /= va.size
            // nothing to see in either
            if (max(aa, bb) < 25f) continue
            // a little noise so that a flat block does not match by chance
            val s = ab / sqrt((aa + 2f) * (bb + 2f))
            all.add(s)
            if (s >= SAME) good++
        }
        all.sort()
        val areaA = w.toFloat() * h
        val areaB = b.w.toFloat() * b.h / (scale * scale)
        val both = areaA * inside / max(1, total)
        return Match(
            inliers, pairs, both / min(areaA, areaB), both / max(areaA, areaB), if (all.isEmpty()) 0f else good.toFloat() / all.size,
            if (all.isEmpty()) 0f else all[all.size / 2], all.size, scale, Math.toDegrees(atan2(t[3], t[0]).toDouble()).toFloat(), mirrored, fine.first, fine.second,
            min(common(shadeA), common(shadeB)), if (all.isEmpty()) 0f else all[0],
            t.copyOf(),
        )
    }

    private const val SAME = 0.75f

    /** Part of the most frequent shade (and its two neighbours). */
    private fun common(n: IntArray): Float {
        var top = 0
        for (v in 1..256) top = max(top, n[v - 1] + n[v] + n[v + 1])
        return top.toFloat() / max(1, n.sum())
    }

    private fun sample(g: Gray, x: Float, y: Float): Float {
        val cx = x.coerceIn(0f, g.w - 1.001f)
        val cy = y.coerceIn(0f, g.h - 1.001f)
        val x0 = cx.toInt()
        val y0 = cy.toInt()
        val fx = cx - x0
        val fy = cy - y0
        val i = y0 * g.w + x0
        val p = g.px
        return (p[i] * (1 - fx) + p[i + 1] * fx) * (1 - fy) + (p[i + g.w] * (1 - fx) + p[i + g.w + 1] * fx) * fy
    }

    // ---------------------------------------------------------------- pictures

    fun mirror(g: Gray): Gray {
        val o = FloatArray(g.w * g.h)
        for (y in 0 until g.h) for (x in 0 until g.w) o[y * g.w + x] = g.px[y * g.w + g.w - 1 - x]
        return Gray(g.w, g.h, o)
    }

    /** 3x3 binomial. */
    internal fun blur(g: Gray): Gray {
        val w = g.w
        val h = g.h
        val t = FloatArray(w * h)
        val o = FloatArray(w * h)
        for (y in 0 until h) {
            val r = y * w
            for (x in 0 until w) t[r + x] = (g.px[r + max(0, x - 1)] + 2 * g.px[r + x] + g.px[r + min(w - 1, x + 1)]) / 4
        }
        for (y in 0 until h) {
            val u = max(0, y - 1) * w
            val r = y * w
            val d = min(h - 1, y + 1) * w
            for (x in 0 until w) o[r + x] = (t[u + x] + 2 * t[r + x] + t[d + x]) / 4
        }
        return Gray(w, h, o)
    }

    private fun half(g: Gray): Gray {
        val w = g.w / 2
        val h = g.h / 2
        val o = FloatArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val i = 2 * y * g.w + 2 * x
            o[y * w + x] = (g.px[i] + g.px[i + 1] + g.px[i + g.w] + g.px[i + g.w + 1]) / 4
        }
        return Gray(w, h, o)
    }

    /** Smaller by less than half: bilinear after a light blur. */
    fun resize(g: Gray, w: Int, h: Int): Gray {
        var s = g
        while (s.w >= 2 * w && s.h >= 2 * h) s = half(s)
        if (s.w == w && s.h == h) return s
        if (s.w > w * 1.1f) s = blur(s)
        val o = FloatArray(w * h)
        val fx = s.w.toFloat() / w
        val fy = s.h.toFloat() / h
        for (y in 0 until h) for (x in 0 until w) o[y * w + x] = sample(s, (x + 0.5f) * fx - 0.5f, (y + 0.5f) * fy - 0.5f)
        return Gray(w, h, o)
    }

    /** 5x5 mean in place. */
    private fun box(p: FloatArray, w: Int, h: Int) {
        val t = FloatArray(w * h)
        for (y in 0 until h) {
            val r = y * w
            for (x in 2 until w - 2) t[r + x] = p[r + x - 2] + p[r + x - 1] + p[r + x] + p[r + x + 1] + p[r + x + 2]
        }
        for (y in 2 until h - 2) {
            val r = y * w
            for (x in 0 until w) p[r + x] = (t[r + x - 2 * w] + t[r + x - w] + t[r + x] + t[r + x + w] + t[r + x + 2 * w]) / 25
        }
    }
}
