package com.meclean.app.face

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max

/** Decodes pictures the right way up (the models and the face boxes both need that). */
object FacePhoto {
    /** Upright software bitmap whose long side is at most [side]; null when it cannot be read. */
    fun load(resolver: ContentResolver, uri: Uri, side: Int): Bitmap? = try {
        if (Build.VERSION.SDK_INT >= 28) {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { d, info, _ ->
                d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                d.isMutableRequired = false
                val long = max(info.size.width, info.size.height)
                if (long > side) {
                    d.setTargetSize(
                        max(1, (info.size.width.toLong() * side / long).toInt()),
                        max(1, (info.size.height.toLong() * side / long).toInt()),
                    )
                }
            }
        } else {
            loadOld(resolver, uri, side)
        }
    } catch (e: Exception) {
        null
    } catch (e: OutOfMemoryError) {
        null
    }

    private fun loadOld(resolver: ContentResolver, uri: Uri, side: Int): Bitmap? {
        val o = BitmapFactory.Options()
        o.inJustDecodeBounds = true
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) } ?: return null
        val long = max(o.outWidth, o.outHeight)
        if (long <= 0) return null
        o.inJustDecodeBounds = false
        o.inSampleSize = 1
        while (long / (o.inSampleSize * 2) >= side) o.inSampleSize *= 2
        val b = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) } ?: return null
        val turn = try {
            resolver.openInputStream(uri)?.use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) } ?: 1
        } catch (e: Exception) {
            1
        }
        val m = Matrix()
        val k = side.toFloat() / max(b.width, b.height)
        if (k < 1f) m.setScale(k, k)
        when (turn) {
            2 -> m.postScale(-1f, 1f)
            3 -> m.postRotate(180f)
            4 -> m.postScale(1f, -1f)
            5 -> { m.postRotate(90f); m.postScale(-1f, 1f) }
            6 -> m.postRotate(90f)
            7 -> { m.postRotate(270f); m.postScale(-1f, 1f) }
            8 -> m.postRotate(270f)
        }
        if (m.isIdentity) return b
        val r = Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true)
        if (r !== b) b.recycle()
        return r
    }
}

/** The round face pictures: cut from the photo when first shown, kept as small app-private files. */
class FaceCrops(private val context: Context) {
    private val dir = File(context.filesDir, "faces")
    private val memory = object : LruCache<Long, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: Long, value: Bitmap): Int = value.byteCount
    }
    private val gate = Semaphore(2)

    /** Raised by [wipe]: a picture cut before must not be stored after it. */
    private var age = 0

    fun cached(face: Long): Bitmap? = memory.get(face)

    suspend fun load(f: FaceRow): Bitmap? = memory.get(f.id) ?: withContext(Dispatchers.IO) {
        gate.withPermit {
            memory.get(f.id)?.let { return@withPermit it }
            val born = synchronized(this@FaceCrops) { age }
            val file = File(dir, "${f.id}.jpg")
            val b = try {
                (if (file.length() > 0) BitmapFactory.decodeFile(file.path) else null) ?: cut(f)?.also { save(it, file, born) }
            } catch (e: OutOfMemoryError) {
                null
            }
            synchronized(this@FaceCrops) { if (b != null && born == age) memory.put(f.id, b) }
            b
        }
    }

    private fun cut(f: FaceRow): Bitmap? {
        val uri = Uri.withAppendedPath(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, f.photo.toString())
        val photo = FacePhoto.load(context.contentResolver, uri, 2048) ?: return null
        val w = (f.right - f.left) * photo.width
        val h = (f.bottom - f.top) * photo.height
        val side = max(w, h) * 1.55f
        val cx = (f.left + f.right) / 2 * photo.width
        val cy = (f.top + f.bottom) / 2 * photo.height - h * 0.04f
        val out = Bitmap.createBitmap(SIDE, SIDE, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawColor(Color.rgb(20, 60, 52))
        val k = SIDE / max(side, 1f)
        c.drawBitmap(
            photo, null,
            RectF((0 - cx) * k + SIDE / 2f, (0 - cy) * k + SIDE / 2f, (photo.width - cx) * k + SIDE / 2f, (photo.height - cy) * k + SIDE / 2f),
            Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG),
        )
        photo.recycle()
        return out
    }

    private fun save(b: Bitmap, file: File, born: Int) = synchronized(this) {
        if (born == age) try {
            dir.mkdirs()
            val tmp = File(dir, file.name + ".tmp")
            tmp.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 85, it) }
            tmp.renameTo(file)
        } catch (e: Exception) {
            // storage full: it is cut again next time
        }
    }

    /** Deletes the pictures of faces that no longer exist. */
    fun keepOnly(faces: Set<Long>) {
        for (f in dir.listFiles().orEmpty()) if (f.name.substringBefore('.').toLongOrNull() !in faces) f.delete()
    }

    @Synchronized
    fun wipe() {
        age++
        memory.evictAll()
        dir.deleteRecursively()
    }

    private companion object {
        const val SIDE = 224
    }
}
