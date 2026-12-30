import com.meclean.app.scan.CopyMatch
import com.meclean.app.scan.PerceptualHash
import com.meclean.app.scan.Ssim
import com.meclean.app.scan.hamming
import java.io.DataInputStream
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.Future

/**
 * MeasureCopyKt pack.bin pairs.txt out.txt
 * pack: int count, then per picture int w, int h, w*h luma bytes. pairs: "a b" per line.
 * out: a b inliers pairs overlap cover agree middle blocks scale turn mirrored wobble hash (1 = found by the hashes at 90 %) spots plain worst copy (1 = the app says yes) bare
 */
fun main(args: Array<String>) {
    val pics = DataInputStream(File(args[0]).inputStream().buffered(1 shl 20)).use { d ->
        List(d.readInt()) { val w = d.readInt(); val h = d.readInt(); val b = ByteArray(w * h); d.readFully(b); Triple(w, h, b) }
    }
    fun gray(i: Int) = pics[i].let { (w, h, b) -> CopyMatch.Gray(w, h, FloatArray(b.size) { b[it].toInt().and(255).toFloat() }) }
    val lines = File(args[1]).readLines().map { l -> l.split(' ').map { it.toInt() } }
    val used = lines.flatten().distinct()
    val pool = Executors.newFixedThreadPool(Runtime.getRuntime().availableProcessors())
    var t = System.nanoTime()
    val pts = arrayOfNulls<CopyMatch.Points>(pics.size)
    used.map { i -> pool.submit { pts[i] = CopyMatch.describe(gray(i)) } }.forEach(Future<*>::get)
    val cpu = Runtime.getRuntime().availableProcessors()
    println("describe ${"%.1f".format((System.nanoTime() - t) / 1e6 * cpu / used.size)} ms/picture, ${used.size} pictures, ${"%.0f".format(used.map { pts[it]!!.n }.average())} points")
    t = System.nanoTime()
    val sigs = pics.indices.map { i -> pool.submit<com.meclean.app.scan.ImageSignature> {
        val g = gray(i); val k = PerceptualHash.WORK_SIDE.toFloat() / maxOf(g.w, g.h)
        val r = if (k < 1) CopyMatch.resize(g, (g.w * k).toInt(), (g.h * k).toInt()) else g
        PerceptualHash.fromGray(IntArray(r.px.size) { r.px[it].toInt() }, r.w, r.h)
    } }.map { it.get() }
    fun hash(a: Int, b: Int) = (0 until 8).any { k -> hamming(sigs[a].pHashVariants[k], sigs[b].pHash) <= 6 && hamming(sigs[a].dHashVariants[k], sigs[b].dHash) <= 8 &&
        Ssim.compute(PerceptualHash.transformGray(sigs[a].gray32, 32, k), sigs[b].gray32) >= 0.683f }
    t = System.nanoTime()
    val res = lines.map { (a, b) -> pool.submit<String> {
        val m = CopyMatch.match(pts[a]!!, pts[b]!!) { CopyMatch.describe(CopyMatch.mirror(pts[a]!!.gray())) }
        val h = if (hash(a, b)) 1 else 0
        if (m == null) "$a $b 0 0 0 0 0 0 0 1 0 0 9 $h 0 0 0 0 0" else "$a $b ${m.inliers} ${m.pairs} ${m.overlap} ${m.cover} ${m.agree} ${m.middle} ${m.blocks} ${m.scale} ${m.turn} ${if (m.mirrored) 1 else 0} ${m.wobble} $h ${m.spots} ${m.plain} ${m.worst} ${if (CopyMatch.isCopy(m)) 1 else 0} ${if (CopyMatch.restIsPlain(pts[a]!!, pts[b]!!, m)) 1 else 0}"
    } }.map { it.get() }
    println("match ${"%.1f".format((System.nanoTime() - t) / 1e6 * cpu / lines.size)} ms/pair, ${lines.size} pairs")
    File(args[2]).writeText(res.joinToString("\n"))
    pool.shutdown()
}
