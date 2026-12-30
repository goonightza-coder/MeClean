package com.meclean.app.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.lifecycle.AndroidViewModel
import com.meclean.app.MeCleanApp
import com.meclean.app.data.PeopleService
import com.meclean.app.face.FaceRow
import com.meclean.app.face.PeoplePhase

/** Thin link between the "คนในรูป" screens and PeopleRepository (which outlives the screens). */
class PeopleViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as MeCleanApp
    private val repo = app.people

    val enabled = repo.enabled
    val data = repo.data
    val progress = repo.progress
    val sorting = repo.sorting

    /** The faces "who is it?" is about, handed from one screen to the next. */
    var chosen: List<FaceRow> = emptyList()
    val crops get() = repo.crops
    val leftUnsorted get() = repo.leftUnsorted

    fun refresh() = repo.refresh()

    /** Must be called while the app is on screen. */
    fun start(onlyNew: Boolean = false) {
        repo.start(onlyNew)
        PeopleService.start(app)
    }

    /** A few new photos, or people left unsorted, are done without asking; the user turned this on. */
    fun startIfFewNew() {
        val waiting = repo.data.value.waiting
        val new = waiting - repo.data.value.outdated // many to read again must not keep these waiting
        val phase = repo.progress.value.phase
        if (repo.enabled.value && (waiting in 1..200 || new in 1..200 || (waiting == 0 && repo.leftUnsorted)) && phase != PeoplePhase.STOPPED && phase != PeoplePhase.ERROR && !repo.isRunning) start(onlyNew = waiting > 200)
    }

    fun stop() = repo.stop()
    fun rename(person: Long, name: String) = repo.rename(person, name)
    fun merge(from: Long, into: Long) = repo.merge(from, into)
    fun different(a: Long, b: Long) = repo.different(a, b)
    fun skip(a: Long, b: Long) = repo.skip(a, b)
    fun notThisPerson(person: Long, photos: Set<Long>) = repo.notThisPerson(person, photos)
    fun assign(faces: List<FaceRow>, person: Long?, name: String = "") = repo.assign(faces, person, name)
    fun confirm(person: Long, yes: List<FaceRow>, no: List<FaceRow>) = repo.confirm(person, yes, no)

    fun wipe() = repo.wipe()

    /** Android's share sheet with the chosen photos. */
    fun share(context: Context, photos: Collection<Long>) {
        val known = repo.data.value.photos
        val uris = photos.mapNotNull { known[it]?.uri }.map { Uri.parse(it) }
        if (uris.isEmpty()) return
        if (uris.size > MAX_SHARE) {
            Toast.makeText(context, "แชร์ได้ครั้งละไม่เกิน $MAX_SHARE รูป", Toast.LENGTH_LONG).show()
            return
        }
        try {
            val i = Intent(Intent.ACTION_SEND_MULTIPLE)
                .setType("image/*")
                .putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            i.clipData = android.content.ClipData.newRawUri(null, uris[0]).also { c ->
                for (u in uris.drop(1)) c.addItem(android.content.ClipData.Item(u))
            }
            context.startActivity(Intent.createChooser(i, "แชร์ ${uris.size} รูป"))
        } catch (e: Exception) {
            Toast.makeText(context, "เปิดหน้าแชร์ไม่สำเร็จ", Toast.LENGTH_SHORT).show()
        }
    }

    private companion object {
        const val MAX_SHARE = 100
    }
}
