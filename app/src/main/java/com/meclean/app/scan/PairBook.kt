package com.meclean.app.scan

/**
 * What comparing two pictures said, for hundreds of thousands of pairs: plain arrays instead of
 * objects (24 bytes a pair). [mark] stands for the state of both files; a note with another mark is
 * void. Pure Kotlin, thread-safe.
 */
internal class PairBook {
    private var keys = LongArray(1024)
    private var marks = LongArray(1024)
    private var notes = LongArray(1024)
    var size = 0
        private set

    /** The note for a pair, or 0. */
    @Synchronized
    fun get(key: Long, mark: Long): Long {
        val i = find(key)
        return if (keys[i] == key && marks[i] == mark) notes[i] else 0L
    }

    /** Adds the bits of [note]; a note with another mark is replaced. */
    @Synchronized
    fun add(key: Long, mark: Long, note: Long) {
        if (key == 0L) return
        if (size * 3 >= keys.size * 2) grow()
        val i = find(key)
        if (keys[i] != key) {
            keys[i] = key
            size++
        }
        notes[i] = if (marks[i] == mark) notes[i] or note else note
        marks[i] = mark
    }

    /** Calls [action] with key, mark and note of every pair; nothing may be added meanwhile. */
    @Synchronized
    fun forEach(action: (Long, Long, Long) -> Unit) {
        for (i in keys.indices) if (keys[i] != 0L) action(keys[i], marks[i], notes[i])
    }

    @Synchronized
    fun clear() {
        keys = LongArray(1024)
        marks = LongArray(1024)
        notes = LongArray(1024)
        size = 0
    }

    private fun find(key: Long): Int {
        val m = keys.size - 1
        var h = key * -7046029254386353131L
        h = h xor (h ushr 32)
        var i = h.toInt() and m
        while (keys[i] != 0L && keys[i] != key) i = (i + 1) and m
        return i
    }

    private fun grow() {
        val k = keys
        val m = marks
        val n = notes
        keys = LongArray(k.size * 2)
        marks = LongArray(k.size * 2)
        notes = LongArray(k.size * 2)
        for (j in k.indices) if (k[j] != 0L) {
            val i = find(k[j])
            keys[i] = k[j]
            marks[i] = m[j]
            notes[i] = n[j]
        }
    }

    companion object {
        /** One number for two media ids (0 = they do not fit, never remembered). MediaStore counts from 1. */
        fun key(a: Long, b: Long): Long {
            val x = minOf(a, b)
            val y = maxOf(a, b)
            return if (x <= 0 || y > Int.MAX_VALUE) 0L else (x shl 32) or y
        }
    }
}
