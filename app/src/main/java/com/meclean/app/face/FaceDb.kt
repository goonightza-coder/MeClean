package com.meclean.app.face

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** A face as stored. Box values are parts (0..1) of the upright picture. */
class FaceRow(
    val id: Long,
    val photo: Long,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val quality: Float,
    val clear: Boolean,
    /** 0 = unsure. */
    val cluster: Long,
    /** The user has seen it with this person and named, joined or judged them: never moved again. */
    val held: Boolean = false,
    /** For a face that is nobody's: the person it looks most like (0 = none) and how much. */
    val guess: Long = 0,
    val likely: Float = 0f,
    /** Faces that are nobody's but probably one person share this number; 0 = alone. */
    val pile: Int = 0,
    /** See [FaceNets.Reading.clarity]. */
    val clarity: Float = PeopleClusterer.CLEAR,
)

class PersonRow(
    val id: Long,
    val name: String?,
    /** Named or judged by the user: two such people are never joined without asking. */
    val fixed: Boolean,
    /** "คนที่ N", given when the person is first shown. 0 = not shown yet. */
    val number: Int,
)

class QuestionRow(val a: Long, val b: Long, val score: Float)

/** Everything the face feature knows. App-private, not backed up, removed by [wipe]. */
class FaceDb(context: Context) : SQLiteOpenHelper(context.applicationContext, NAME, null, 4) {
    init {
        setWriteAheadLoggingEnabled(true)
    }

    override fun onConfigure(db: SQLiteDatabase) {
        // deleted face data is overwritten, not just unlinked
        db.rawQuery("PRAGMA secure_delete=ON", null).use { it.moveToFirst() }
    }

    override fun onCreate(db: SQLiteDatabase) {
        // reader = the [FaceNets.READER] its faces were read with
        // gone = when the photo was first missing from the gallery (0 = it is there)
        db.execSQL("CREATE TABLE photo(id INTEGER PRIMARY KEY NOT NULL, modified INTEGER NOT NULL, size INTEGER NOT NULL, gone INTEGER NOT NULL DEFAULT 0, reader INTEGER NOT NULL DEFAULT 1)")
        // photos that could not be opened, and how often that was tried
        db.execSQL("CREATE TABLE failed(id INTEGER PRIMARY KEY NOT NULL, modified INTEGER NOT NULL, size INTEGER NOT NULL, tries INTEGER NOT NULL)")
        // a person who was joined to another: later answers about the old one go to the new one
        db.execSQL("CREATE TABLE moved(old INTEGER PRIMARY KEY NOT NULL, new INTEGER NOT NULL)")
        db.execSQL(
            "CREATE TABLE face(id INTEGER PRIMARY KEY AUTOINCREMENT, photo INTEGER NOT NULL, l REAL, t REAL, r REAL, b REAL, " +
                "quality REAL NOT NULL, clear INTEGER NOT NULL, emb BLOB NOT NULL, cluster INTEGER NOT NULL DEFAULT 0, held INTEGER NOT NULL DEFAULT 0, " +
                "guess INTEGER NOT NULL DEFAULT 0, likely REAL NOT NULL DEFAULT 0, pile INTEGER NOT NULL DEFAULT 0, clarity REAL NOT NULL DEFAULT 10.8)"
        )
        db.execSQL("CREATE INDEX face_photo ON face(photo)")
        db.execSQL("CREATE TABLE cluster(id INTEGER PRIMARY KEY AUTOINCREMENT, person INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE person(id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT, fixed INTEGER NOT NULL DEFAULT 0, number INTEGER NOT NULL DEFAULT 0)")
        db.execSQL("CREATE TABLE apart(a INTEGER NOT NULL, b INTEGER NOT NULL, PRIMARY KEY(a, b))")
        db.execSQL("CREATE TABLE question(a INTEGER NOT NULL, b INTEGER NOT NULL, score REAL NOT NULL, PRIMARY KEY(a, b))")
        db.execSQL(REFUSED)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE face ADD COLUMN held INTEGER NOT NULL DEFAULT 0")
            // everyone the user named or judged in 1.7 stays exactly as they are
            db.execSQL(
                "UPDATE face SET held=1 WHERE cluster IN (SELECT id FROM cluster WHERE person IN " +
                    "(SELECT id FROM person WHERE fixed=1 UNION SELECT a FROM apart UNION SELECT b FROM apart))"
            )
        }
        if (oldVersion < 3) {
            db.execSQL("ALTER TABLE face ADD COLUMN guess INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE face ADD COLUMN likely REAL NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE face ADD COLUMN pile INTEGER NOT NULL DEFAULT 0")
            db.execSQL(REFUSED)
            // "not this person" used to make a person of one face; now the face only remembers it,
            // so it can be found for somebody else
            val single = "SELECT c.person FROM face f JOIN cluster c ON c.id=f.cluster JOIN person p ON p.id=c.person " +
                "WHERE p.fixed=0 AND p.name IS NULL AND p.number=0 GROUP BY c.person HAVING COUNT(*)=1"
            for ((me, other) in listOf("a" to "b", "b" to "a")) db.execSQL(
                "INSERT OR IGNORE INTO refused(face, person) SELECT f.id, x.$other FROM apart x JOIN cluster c ON c.person=x.$me JOIN face f ON f.cluster=c.id WHERE x.$me IN ($single)"
            )
            db.execSQL("UPDATE face SET cluster=0, held=0 WHERE id IN (SELECT face FROM refused)")
        }
        if (oldVersion < 4) {
            db.execSQL("ALTER TABLE face ADD COLUMN clarity REAL NOT NULL DEFAULT 10.8")
            db.execSQL("ALTER TABLE photo ADD COLUMN reader INTEGER NOT NULL DEFAULT 1")
        }
    }

    /**
     * photo id -> (modified, size) it was read at; also photos that failed too often to try again. Not
     * those read by an older [FaceNets.READER]: their faces are used, but they are to be read again.
     */
    fun photos(): HashMap<Long, Pair<Long, Long>> {
        val out = HashMap<Long, Pair<Long, Long>>()
        readableDatabase.rawQuery("SELECT id, modified, size FROM photo WHERE reader>=${FaceNets.READER} UNION ALL SELECT id, modified, size FROM failed WHERE tries>=$MAX_TRIES", null).use { c ->
            while (c.moveToNext()) out[c.getLong(0)] = c.getLong(1) to c.getLong(2)
        }
        return out
    }

    /** Photos whose faces are known, but from an older [FaceNets.READER]. */
    fun outdated(): HashSet<Long> {
        val out = HashSet<Long>()
        readableDatabase.rawQuery("SELECT id FROM photo WHERE reader<${FaceNets.READER}", null).use { c -> while (c.moveToNext()) out.add(c.getLong(0)) }
        return out
    }

    /** The photo could not be opened now: what is known about it stays, and it is tried again later. */
    fun putFailed(photo: Long, modified: Long, size: Long) = tx { db ->
        var tries = 0
        db.rawQuery("SELECT tries FROM failed WHERE id=$photo AND modified=$modified AND size=$size", null).use { if (it.moveToFirst()) tries = it.getInt(0) }
        db.execSQL("INSERT OR REPLACE INTO failed(id, modified, size, tries) VALUES($photo, $modified, $size, ${tries + 1})")
    }

    fun faces(): List<FaceRow> {
        val out = ArrayList<FaceRow>()
        readableDatabase.rawQuery("SELECT id, photo, l, t, r, b, quality, clear, cluster, held, guess, likely, pile, clarity FROM face ORDER BY id", null).use { c ->
            while (c.moveToNext()) out.add(
                FaceRow(
                    c.getLong(0), c.getLong(1), c.getFloat(2), c.getFloat(3), c.getFloat(4), c.getFloat(5),
                    c.getFloat(6), c.getInt(7) != 0, c.getLong(8), c.getInt(9) != 0,
                    c.getLong(10), c.getFloat(11), c.getInt(12), c.getFloat(13),
                )
            )
        }
        return out
    }

    private fun unpack(blob: ByteArray): FloatArray? {
        val b = ByteBuffer.wrap(blob).order(ByteOrder.LITTLE_ENDIAN)
        return if (b.remaining() == FaceNets.DIM * 4) FloatArray(FaceNets.DIM) { b.float } else null
    }

    /** Face id -> embedding, read in pages (one row per face would not fit one cursor window anyway). */
    fun embeddings(): HashMap<Long, FloatArray> {
        val out = HashMap<Long, FloatArray>()
        var last = 0L
        while (true) {
            var n = 0
            readableDatabase.rawQuery("SELECT id, emb FROM face WHERE id > ? ORDER BY id LIMIT 1000", arrayOf(last.toString())).use { c ->
                while (c.moveToNext()) {
                    n++
                    last = c.getLong(0)
                    unpack(c.getBlob(1))?.let { out[last] = it }
                }
            }
            if (n == 0) return out
        }
    }

    /** cluster id -> person id. */
    fun clusters(): HashMap<Long, Long> {
        val out = HashMap<Long, Long>()
        readableDatabase.rawQuery("SELECT id, person FROM cluster", null).use { c -> while (c.moveToNext()) out[c.getLong(0)] = c.getLong(1) }
        return out
    }

    fun persons(): List<PersonRow> {
        val out = ArrayList<PersonRow>()
        readableDatabase.rawQuery("SELECT id, name, fixed, number FROM person ORDER BY id", null).use { c ->
            while (c.moveToNext()) out.add(PersonRow(c.getLong(0), if (c.isNull(1)) null else c.getString(1), c.getInt(2) != 0, c.getInt(3)))
        }
        return out
    }

    fun apart(): List<Pair<Long, Long>> {
        val out = ArrayList<Pair<Long, Long>>()
        readableDatabase.rawQuery("SELECT a, b FROM apart", null).use { c -> while (c.moveToNext()) out.add(c.getLong(0) to c.getLong(1)) }
        return out
    }

    /** Face -> the persons the user said it is not. */
    fun refused(): Map<Long, List<Long>> {
        val out = HashMap<Long, ArrayList<Long>>()
        readableDatabase.rawQuery("SELECT face, person FROM refused", null).use { c ->
            while (c.moveToNext()) out.getOrPut(c.getLong(0)) { ArrayList() }.add(c.getLong(1))
        }
        return out
    }

    /** "Not this person": the face leaves, and is nobody's until the next sort. */
    fun refuse(db: SQLiteDatabase, face: Long, person: Long) {
        db.execSQL("INSERT OR IGNORE INTO refused(face, person) VALUES($face, $person)")
        db.execSQL("UPDATE face SET cluster=0, held=0, guess=0, likely=0, pile=0 WHERE id=$face")
    }

    /** What the sorting thinks about a face that is nobody's; see [FaceRow.guess]. */
    fun setGuess(db: SQLiteDatabase, face: Long, person: Long, likely: Float, pile: Int) =
        db.execSQL("UPDATE face SET guess=?, likely=?, pile=? WHERE id=?", arrayOf<Any?>(person, likely, pile, face))

    fun questions(): List<QuestionRow> {
        val out = ArrayList<QuestionRow>()
        readableDatabase.rawQuery("SELECT a, b, score FROM question ORDER BY score DESC", null).use { c ->
            while (c.moveToNext()) out.add(QuestionRow(c.getLong(0), c.getLong(1), c.getFloat(2)))
        }
        return out
    }

    class NewFace(val box: FaceBox, val width: Int, val height: Int, val quality: Float, val clear: Boolean, val emb: FloatArray, val clarity: Float)

    /**
     * Replaces what is known about [photo]; an empty list remembers "no faces in it". A face that was
     * already there (the photo was edited or looked at again) stays with its person, so nothing the
     * user said about it is lost. In an unchanged photo it is known by its place, else by its looks, and
     * keeps its id: the user may be looking at a screen full of these faces right now.
     */
    fun putPhoto(photo: Long, modified: Long, size: Long, faces: List<NewFace>) = tx { db ->
        var unchanged = false
        var sameReader = true
        db.rawQuery("SELECT modified, size, reader FROM photo WHERE id=$photo", null).use {
            if (it.moveToFirst()) {
                unchanged = it.getLong(0) == modified && it.getLong(1) == size
                sameReader = it.getInt(2) == FaceNets.READER
            }
        }
        class Before(val box: FloatArray, val id: Long, val emb: FloatArray, val cluster: Long, val held: Int, val guess: Long, val likely: Float, val pile: Int)
        val before = ArrayList<Before>()
        db.rawQuery("SELECT emb, cluster, held, id, guess, likely, pile, l, t, r, b FROM face WHERE photo=$photo", null).use { c ->
            while (c.moveToNext()) unpack(c.getBlob(0))?.let { before.add(Before(FloatArray(4) { i -> c.getFloat(7 + i) }, c.getLong(3), it, c.getLong(1), c.getInt(2), c.getLong(4), c.getFloat(5), c.getInt(6))) }
        }
        fun place(f: NewFace) = floatArrayOf(f.box.left / f.width, f.box.top / f.height, f.box.right / f.width, f.box.bottom / f.height)
        val known = arrayOfNulls<Before>(faces.size)
        fun byPlace() {
            for ((i, f) in faces.withIndex()) if (known[i] == null) {
                val at = place(f)
                val old = before.maxByOrNull { overlap(it.box, at) } ?: break
                if (overlap(old.box, at) < SAME_PLACE || (!unchanged && PeopleClusterer.dot(old.emb, f.emb) < SAME_THERE)) continue
                known[i] = old
                before.remove(old)
            }
        }
        fun byLooks() {
            val alike = if (sameReader) SAME_FACE else SAME_FACE_OLD
            for ((i, f) in faces.withIndex()) if (known[i] == null) {
                val old = before.maxByOrNull { PeopleClusterer.dot(it.emb, f.emb) } ?: break
                if (PeopleClusterer.dot(old.emb, f.emb) < alike) continue
                known[i] = old
                before.remove(old)
            }
        }
        // the surer way first: after mirroring or cutting, somebody else's face may be in the old place
        if (unchanged) { byPlace(); byLooks() } else { byLooks(); byPlace() }
        // the same photo, but a face the user has judged was not found this time: it stays as it was
        val stay = if (!unchanged || before.isEmpty()) emptyList() else {
            val judged = HashSet<Long>()
            db.rawQuery("SELECT face FROM refused WHERE face IN (${before.joinToString(",") { it.id.toString() }})", null).use { while (it.moveToNext()) judged.add(it.getLong(0)) }
            before.filter { it.held != 0 || it.id in judged }.map { it.id }
        }
        db.execSQL("DELETE FROM face WHERE photo=$photo AND id NOT IN (${stay.joinToString(",")})")
        db.delete("failed", "id=?", arrayOf(photo.toString()))
        db.insertWithOnConflict("photo", null, ContentValues().apply {
            put("id", photo)
            put("modified", modified)
            put("size", size)
            put("reader", FaceNets.READER)
        }, SQLiteDatabase.CONFLICT_REPLACE)
        for ((i, f) in faces.withIndex()) {
            val old = known[i]
            val at = place(f)
            val id = db.insertOrThrow("face", null, ContentValues().apply {
                if (old != null && unchanged) put("id", old.id) // in a changed photo the picture kept of it would be wrong
                put("photo", photo)
                put("l", at[0])
                put("t", at[1])
                put("r", at[2])
                put("b", at[3])
                put("quality", f.quality)
                put("clear", if (f.clear) 1 else 0)
                put("clarity", f.clarity)
                if (old != null) {
                    put("cluster", old.cluster)
                    put("held", old.held)
                    put("guess", old.guess)
                    put("likely", old.likely)
                    put("pile", old.pile)
                }
                put("emb", ByteBuffer.allocate(f.emb.size * 4).order(ByteOrder.LITTLE_ENDIAN).also { b -> f.emb.forEach { b.putFloat(it) } }.array())
            })
            if (old != null && old.id != id) db.execSQL("UPDATE refused SET face=$id WHERE face=${old.id}")
        }
    }

    /** Shared part of two boxes (left, top, right, bottom) of all that they cover: 1 = the same. */
    private fun overlap(a: FloatArray, b: FloatArray): Float {
        val w = minOf(a[2], b[2]) - maxOf(a[0], b[0])
        val h = minOf(a[3], b[3]) - maxOf(a[1], b[1])
        if (w <= 0f || h <= 0f) return 0f
        return w * h / ((a[2] - a[0]) * (a[3] - a[1]) + (b[2] - b[0]) * (b[3] - b[1]) - w * h)
    }

    /**
     * [alive] = every photo in the gallery. What is known about a missing photo is kept [KEEP_MS]
     * longer, because it may come back from the trash (30 days) or on a memory card.
     */
    fun noteMissing(alive: Set<Long>, now: Long) = tx { db ->
        val missing = ArrayList<Long>()
        val back = ArrayList<Long>()
        db.rawQuery("SELECT id, gone FROM photo", null).use { c ->
            while (c.moveToNext()) {
                val here = c.getLong(0) in alive
                if (!here && c.getLong(1) == 0L) missing.add(c.getLong(0))
                if (here && c.getLong(1) != 0L) back.add(c.getLong(0))
            }
        }
        for (part in missing.chunked(500)) db.execSQL("UPDATE photo SET gone=$now WHERE id IN (${part.joinToString(",")})")
        for (part in back.chunked(500)) db.execSQL("UPDATE photo SET gone=0 WHERE id IN (${part.joinToString(",")})")
        db.execSQL("DELETE FROM face WHERE photo IN (SELECT id FROM photo WHERE gone>0 AND gone<${now - KEEP_MS})")
        db.execSQL("DELETE FROM photo WHERE gone>0 AND gone<${now - KEEP_MS}")
    }

    /** Photo -> the day its file was last changed: stands in for the day it was taken. */
    fun changedDays(): HashMap<Long, Int> {
        val out = HashMap<Long, Int>()
        readableDatabase.rawQuery("SELECT id, modified FROM photo", null).use { c ->
            while (c.moveToNext()) out[c.getLong(0)] = (c.getLong(1) / 86_400L).toInt()
        }
        return out
    }

    /** The person [id] is part of now. */
    fun resolve(db: SQLiteDatabase, id: Long): Long =
        db.rawQuery("SELECT new FROM moved WHERE old=$id", null).use { if (it.moveToFirst()) it.getLong(0) else id }

    fun newPerson(db: SQLiteDatabase, fixed: Boolean): Long =
        db.insertOrThrow("person", null, ContentValues().apply { put("fixed", if (fixed) 1 else 0) })

    fun newCluster(db: SQLiteDatabase, person: Long): Long =
        db.insertOrThrow("cluster", null, ContentValues().apply { put("person", person) })

    fun setCluster(db: SQLiteDatabase, faces: Collection<Long>, cluster: Long) {
        for (part in faces.chunked(500)) db.execSQL("UPDATE face SET cluster=$cluster WHERE id IN (${part.joinToString(",")})")
    }

    /** From now on the faces [person] has are kept together (see [FaceRow.held]). */
    fun hold(db: SQLiteDatabase, person: Long) =
        db.execSQL("UPDATE face SET held=1 WHERE cluster IN (SELECT id FROM cluster WHERE person=$person)")

    fun setApart(db: SQLiteDatabase, a: Long, b: Long) {
        if (a == b) return
        db.execSQL("INSERT OR IGNORE INTO apart(a, b) VALUES(${minOf(a, b)}, ${maxOf(a, b)})")
        db.execSQL("DELETE FROM question WHERE a=${minOf(a, b)} AND b=${maxOf(a, b)}")
    }

    /** Person [from] becomes [into]: groups, "not the same" answers and open questions move along. */
    fun mergePersons(db: SQLiteDatabase, from: Long, into: Long, keepNumber: Boolean = false) {
        if (from == into) return
        db.execSQL("UPDATE cluster SET person=$into WHERE person=$from")
        val others = ArrayList<Long>()
        db.rawQuery("SELECT a, b FROM apart WHERE a=$from OR b=$from", null).use { c ->
            while (c.moveToNext()) others.add(if (c.getLong(0) == from) c.getLong(1) else c.getLong(0))
        }
        db.execSQL("DELETE FROM apart WHERE a=$from OR b=$from")
        for (o in others) setApart(db, into, o)
        db.execSQL("INSERT OR IGNORE INTO refused(face, person) SELECT face, $into FROM refused WHERE person=$from")
        db.execSQL("DELETE FROM refused WHERE person=$from")
        if (!keepNumber) db.execSQL("UPDATE face SET guess=$into WHERE guess=$from") // the sorting writes them all anyway
        val asked = ArrayList<Pair<Long, Float>>()
        db.rawQuery("SELECT a, b, score FROM question WHERE a=$from OR b=$from", null).use { c ->
            while (c.moveToNext()) asked.add((if (c.getLong(0) == from) c.getLong(1) else c.getLong(0)) to c.getFloat(2))
        }
        db.execSQL("DELETE FROM question WHERE a=$from OR b=$from")
        for ((o, s) in asked) if (o != into) putQuestion(db, into, o, s)
        // the number people know stays: [into]'s own with [keepNumber], else the lower one of the two
        db.execSQL(
            "UPDATE person SET number=(SELECT IFNULL(MIN(number), 0) FROM person WHERE id IN ($from, $into) AND number>0) WHERE id=$into" +
                if (keepNumber) " AND number=0" else ""
        )
        db.execSQL("DELETE FROM person WHERE id=$from")
        db.execSQL("UPDATE moved SET new=$into WHERE new=$from")
        db.execSQL("INSERT OR REPLACE INTO moved(old, new) VALUES($from, $into)")
    }

    fun putQuestion(db: SQLiteDatabase, a: Long, b: Long, score: Float) {
        db.execSQL(
            "INSERT OR IGNORE INTO question(a, b, score) SELECT ${minOf(a, b)}, ${maxOf(a, b)}, $score " +
                "WHERE NOT EXISTS (SELECT 1 FROM apart WHERE a=${minOf(a, b)} AND b=${maxOf(a, b)})"
        )
    }

    /** Groups without faces and people without groups (never a named one) disappear. */
    fun tidy(db: SQLiteDatabase) {
        db.execSQL("DELETE FROM cluster WHERE id NOT IN (SELECT DISTINCT cluster FROM face)")
        db.execSQL("DELETE FROM person WHERE name IS NULL AND id NOT IN (SELECT person FROM cluster)")
        db.execSQL("DELETE FROM apart WHERE a NOT IN (SELECT id FROM person) OR b NOT IN (SELECT id FROM person)")
        db.execSQL("DELETE FROM refused WHERE face NOT IN (SELECT id FROM face) OR person NOT IN (SELECT id FROM person)")
        // the user changed his mind: joined the two, or gave the face to that person after all
        db.execSQL("DELETE FROM refused WHERE EXISTS (SELECT 1 FROM face f JOIN cluster c ON c.id=f.cluster WHERE f.id=refused.face AND c.person=refused.person)")
        db.execSQL("DELETE FROM question WHERE a NOT IN (SELECT person FROM cluster) OR b NOT IN (SELECT person FROM cluster)")
    }

    fun <T> tx(block: (SQLiteDatabase) -> T): T {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val r = block(db)
            db.setTransactionSuccessful()
            return r
        } finally {
            db.endTransaction()
        }
    }

    companion object {
        private const val NAME = "people.db"
        private const val MAX_TRIES = 3

        /** Faces the user took out: this face is not this person. */
        private const val REFUSED = "CREATE TABLE refused(face INTEGER NOT NULL, person INTEGER NOT NULL, PRIMARY KEY(face, person))"

        /** The same face in the same photo, read twice. Different people of one photo are far below. */
        private const val SAME_FACE = 0.8f

        /** ... once by an older [FaceNets.READER]: unclear faces look less like themselves then. */
        private const val SAME_FACE_OLD = 0.65f

        /** Two readings of one place: boxes that share this much, and in an edited photo look at least so alike. */
        private const val SAME_PLACE = 0.4f
        private const val SAME_THERE = 0.4f
        private const val KEEP_MS = 35L * 24 * 3600 * 1000

        /** Deletes the file and its journals. Every [FaceDb] must be closed before. */
        fun wipe(context: Context) {
            context.deleteDatabase(NAME)
        }
    }
}
