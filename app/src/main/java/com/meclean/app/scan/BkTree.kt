package com.meclean.app.scan

import kotlin.math.max

/**
 * BK-tree over 64-bit hashes with the Hamming metric. Nodes live in parallel primitive arrays
 * (first-child / next-sibling links), so the tree is compact and allocation-free to query.
 * Inserts are not thread-safe; once built, concurrent queries are safe.
 */
class BkTree(initialCapacity: Int = 256) {

    private var hashes = LongArray(max(4, initialCapacity))
    private var values = IntArray(max(4, initialCapacity))
    private var edge = IntArray(max(4, initialCapacity))
    private var firstChild = IntArray(max(4, initialCapacity))
    private var nextSibling = IntArray(max(4, initialCapacity))

    var size: Int = 0
        private set

    fun insert(hash: Long, index: Int) {
        if (size == 0) {
            newNode(hash, index, 0)
            return
        }
        var node = 0
        while (true) {
            val d = hamming(hash, hashes[node])
            var child = firstChild[node]
            while (child != NONE && edge[child] != d) child = nextSibling[child]
            if (child == NONE) {
                val created = newNode(hash, index, d)
                nextSibling[created] = firstChild[node]
                firstChild[node] = created
                return
            }
            node = child
        }
    }

    /** Calls [action] for every stored entry within [maxDist] of [hash]. */
    fun forEachWithin(hash: Long, maxDist: Int, action: (index: Int, distance: Int) -> Unit) {
        if (size == 0 || maxDist < 0) return
        var stack = IntArray(64)
        var sp = 0
        stack[sp++] = 0
        while (sp > 0) {
            val node = stack[--sp]
            val d = hamming(hash, hashes[node])
            if (d <= maxDist) action(values[node], d)
            val lo = d - maxDist
            val hi = d + maxDist
            var child = firstChild[node]
            while (child != NONE) {
                val e = edge[child]
                if (e in lo..hi) {
                    if (sp == stack.size) stack = stack.copyOf(sp * 2)
                    stack[sp++] = child
                }
                child = nextSibling[child]
            }
        }
    }

    /** Indices of all entries within [maxDist] of [hash]. */
    fun query(hash: Long, maxDist: Int): IntArray {
        val out = ArrayList<Int>()
        forEachWithin(hash, maxDist) { index, _ -> out.add(index) }
        return out.toIntArray()
    }

    private fun newNode(hash: Long, value: Int, dist: Int): Int {
        if (size == hashes.size) grow()
        val i = size
        size = i + 1
        hashes[i] = hash
        values[i] = value
        edge[i] = dist
        firstChild[i] = NONE
        nextSibling[i] = NONE
        return i
    }

    private fun grow() {
        val cap = hashes.size * 2
        hashes = hashes.copyOf(cap)
        values = values.copyOf(cap)
        edge = edge.copyOf(cap)
        firstChild = firstChild.copyOf(cap)
        nextSibling = nextSibling.copyOf(cap)
    }

    private companion object {
        const val NONE = -1
    }
}
