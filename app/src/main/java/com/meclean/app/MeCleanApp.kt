package com.meclean.app

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.VideoFrameDecoder
import com.meclean.app.ai.TfliteImageEmbedder
import com.meclean.app.data.Reminder
import com.meclean.app.data.ScanRepository
import com.meclean.app.data.SettingsStore
import com.meclean.app.face.PeopleRepository
import com.meclean.app.model.Category
import com.meclean.app.model.CategoryScanner
import com.meclean.app.model.ImageEmbedder
import com.meclean.app.model.ImageScanner
import com.meclean.app.scan.DocumentEngine
import com.meclean.app.scan.DuplicateEngine
import com.meclean.app.scan.FolderScanner
import com.meclean.app.scan.VideoEngine
import com.meclean.app.trash.FileTrash
import com.meclean.app.trash.TrashManager
import com.meclean.app.trash.TrashStore

/** Tiny manual service locator (no DI library, keeps the APK small). */
class MeCleanApp : Application(), ImageLoaderFactory {
    val settings: SettingsStore by lazy { SettingsStore(this) }
    val embedder: ImageEmbedder by lazy { TfliteImageEmbedder(this) }
    val trash: TrashStore by lazy { TrashManager(this) }
    val fileTrash: FileTrash by lazy { FileTrash(this) }
    val scanRepo: ScanRepository by lazy { ScanRepository(this) }
    val people: PeopleRepository by lazy { PeopleRepository(this) }

    fun newScanner(): ImageScanner = DuplicateEngine(this, embedder) { TfliteImageEmbedder(this, "photo_copy.tflite") }

    /** Scanner for VIDEO / FILE / FOLDER (IMAGE uses [newScanner]). */
    fun categoryScanner(c: Category): CategoryScanner = when (c) {
        Category.VIDEO -> VideoEngine(this)
        Category.FILE -> DocumentEngine(this)
        Category.FOLDER -> FolderScanner(this)
        Category.IMAGE -> throw IllegalArgumentException("IMAGE uses newScanner()")
    }

    override fun onCreate() {
        super.onCreate()
        try {
            com.meclean.app.data.CrashLog.install(this)
        } catch (e: Exception) {
        }
        // the weekly reminder is gone: drop the alarm of an older version
        try {
            Reminder.cancelOld(this)
        } catch (e: Exception) {
        }
    }

    /** Coil loader that can also show a frame of a video as its thumbnail. */
    override fun newImageLoader(): ImageLoader =
        ImageLoader.Builder(this)
            .components { add(VideoFrameDecoder.Factory()) }
            .crossfade(true)
            .build()
}
