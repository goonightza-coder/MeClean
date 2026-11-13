package com.meclean.app.scan

/** Disjoint-set forest with path compression and union by size. Not thread-safe. */
class UnionFind(val count: Int) {

    private val parent = IntArray(count) { it }
    private val sizes = IntArray(count) { 1 }

    fun find(x: Int): Int {
        var root = x
        while (parent[root] != root) root = parent[root]
        var cur = x
        while (parent[cur] != root) {
            val next = parent[cur]
            parent[cur] = root
            cur = next
        }
        return root
    }

    /** Returns true if two different sets were merged. */
    fun union(a: Int, b: Int): Boolean {
        var ra = find(a)
        var rb = find(b)
        if (ra == rb) return false
        if (sizes[ra] < sizes[rb]) {
            val t = ra
            ra = rb
            rb = t
        }
        parent[rb] = ra
        sizes[ra] += sizes[rb]
        return true
    }

    fun connected(a: Int, b: Int): Boolean = find(a) == find(b)

    fun componentSize(x: Int): Int = sizes[find(x)]
}
