package com.meclean.app

import android.app.Application
import com.meclean.app.ai.TfliteImageEmbedder
import com.meclean.app.data.ScanRepository
import com.meclean.app.data.SettingsStore
import com.meclean.app.model.ImageEmbedder
import com.meclean.app.model.ImageScanner
import com.meclean.app.scan.DuplicateEngine
import com.meclean.app.trash.TrashManager
import com.meclean.app.trash.TrashStore

/** Tiny manual service locator (no DI library, keeps the APK small). */
class MeCleanApp : Application() {
    val settings: SettingsStore by lazy { SettingsStore(this) }
    val embedder: ImageEmbedder by lazy { TfliteImageEmbedder(this) }
    val trash: TrashStore by lazy { TrashManager(this) }
    val scanRepo: ScanRepository by lazy { ScanRepository(this) }

    fun newScanner(): ImageScanner = DuplicateEngine(this, embedder)
}
