// Just enough of Android for scan/PerceptualHash.kt to compile on a desktop; nothing of it is called.
package android.graphics
class Bitmap { enum class Config { ARGB_8888 }
    val width = 0; val height = 0; fun recycle() {}; fun hasAlpha() = false; fun eraseColor(c: Int) {}
    fun getPixels(p: IntArray, o: Int, s: Int, x: Int, y: Int, w: Int, h: Int) {}
    companion object { fun createScaledBitmap(b: Bitmap, w: Int, h: Int, f: Boolean) = b; fun createBitmap(w: Int, h: Int, c: Config) = Bitmap(); fun createBitmap(b: Bitmap, x: Int, y: Int, w: Int, h: Int) = b } }
object BitmapFactory { class Options { var inJustDecodeBounds = false; var outWidth = 0; var outHeight = 0; var inSampleSize = 1; var inPreferredConfig = Bitmap.Config.ARGB_8888 }
    fun decodeStream(i: java.io.InputStream, r: Any?, o: Options): Bitmap? = null }
object Color { fun rgb(r: Int, g: Int, b: Int) = 0 }
class Canvas(b: Bitmap) { fun drawBitmap(b: Bitmap, x: Float, y: Float, p: Any?) {} }
