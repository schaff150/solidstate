package io.github.schaff150.solidstate

import kotlin.math.ceil

/** Cutting an album into LP sides. Ported from the Vinyl Player server (ytm.py split_sides). */
object Sides {
    /** A long LP side, in seconds; longer albums get more sides. */
    const val SIDE_MAX = 24 * 60

    /**
     * Cut a running order into vinyl sides without reordering it. Returns the side number (0, 1, ...)
     * of every track. An LP has an even number of sides, at least two once there are two songs, and
     * the cut points keep the longest side as short as possible, so the sides come out balanced.
     */
    fun split(durs: List<Double>, sideMax: Int = SIDE_MAX): List<Int> {
        val n = durs.size
        if (n == 0) return emptyList()
        if (n == 1) return listOf(0)
        val total = durs.sum()
        var k = maxOf(2, ceil(total / sideMax).toInt())
        k += k % 2
        k = minOf(k, n)

        // minimise the longest side: binary search the limit, greedy check
        fun fits(limit: Double): Boolean {
            var sides = 1
            var acc = 0.0
            for (d in durs) {
                if (acc + d > limit) { sides++; acc = d } else acc += d
            }
            return sides <= k
        }
        var lo = durs.max()
        var hi = total
        repeat(40) {
            val mid = (lo + hi) / 2
            if (fits(mid)) hi = mid else lo = mid
        }
        val limit = hi
        val out = ArrayList<Int>(n)
        var side = 0
        var acc = 0.0
        for ((i, d) in durs.withIndex()) {
            val leftTracks = n - i
            val leftSides = k - side
            if (out.isNotEmpty() && (acc + d > limit || leftTracks < leftSides)) { side++; acc = 0.0 }
            out.add(side)
            acc += d
        }
        return out
    }

    fun letter(i: Int): String = if (i < 16) "ABCDEFGHIJKLMNOP"[i].toString() else "S${i + 1}"

    /** Records open on the deck for their era (the page maps hifi/sys/mod to Seventies/Eighties/Modern). */
    fun deckFor(year: Int?): String = when {
        year == null || year <= 0 -> "mod"
        year < 1980 -> "hifi"
        year < 1995 -> "sys"
        else -> "mod"
    }
}
