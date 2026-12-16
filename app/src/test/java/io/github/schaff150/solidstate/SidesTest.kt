package io.github.schaff150.solidstate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SidesTest {
    private fun sideLengths(durs: List<Double>): List<Double> {
        val sides = Sides.split(durs)
        return sides.distinct().map { s -> durs.filterIndexed { i, _ -> sides[i] == s }.sum() }
    }

    @Test fun emptyAndSingle() {
        assertEquals(emptyList<Int>(), Sides.split(emptyList()))
        assertEquals(listOf(0), Sides.split(listOf(200.0)))
    }

    @Test fun anOrdinaryLpGetsTwoBalancedSides() {
        val durs = listOf(210.0, 185.0, 240.0, 200.0, 260.0, 190.0, 230.0, 215.0, 205.0, 250.0)   // 36 min
        val sides = Sides.split(durs)
        assertEquals(listOf(0, 1), sides.distinct())
        assertEquals(sides, sides.sorted())                       // the running order is kept
        val (a, b) = sideLengths(durs)
        assertTrue("sides ${a.toInt()} s and ${b.toInt()} s should be close", Math.abs(a - b) < 300)
    }

    @Test fun aLongAlbumGetsAnEvenNumberOfSides() {
        val durs = List(31) { 180.0 + (it % 5) * 30 }             // about 2 hours, like a deluxe set
        val lengths = sideLengths(durs)
        assertEquals(0, lengths.size % 2)
        assertTrue("no side over 24 minutes plus one song", lengths.all { it <= Sides.SIDE_MAX + 300 })
    }

    @Test fun twoSongsAreASideEach() = assertEquals(listOf(0, 1), Sides.split(listOf(600.0, 620.0)))

    @Test fun lettersAndDecks() {
        assertEquals("A", Sides.letter(0)); assertEquals("D", Sides.letter(3))
        assertEquals("hifi", Sides.deckFor(1975)); assertEquals("sys", Sides.deckFor(1987))
        assertEquals("mod", Sides.deckFor(2014)); assertEquals("mod", Sides.deckFor(null))
    }
}
