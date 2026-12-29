package com.jsolaresc.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Manzanas de ~100 m: las calles van al norte y las que cruzan, de oeste a este. */
class TurnFinderTest {
    private val step = 0.0009
    private fun lat(row: Int) = -34.6 + row * step
    private fun lon(col: Int) = -58.4 + col * step

    private fun way(id: Long, name: String, oneway: Boolean, pts: List<Pair<Int, Int>>) =
        Roads.Way(id, name, null, 6, oneway, pts.flatMap { listOf(lat(it.first), lon(it.second)) }.toDoubleArray())

    private val ways = (0..10).map { c -> way(c.toLong(), if (c == 5) "Azcuénaga" else "Norte $c", false, (0..10).map { it to c }) } +
        (0..10).map { r -> way(100L + r, if (r == 8) "Avenida Manuel Belgrano" else "Cruce $r", false, (0..10).map { r to it }) }

    private fun find(street: String, turn: Turn, meters: Double, list: List<Roads.Way> = ways) =
        TurnFinder.find({ _, _ -> list }, lat(0) + step / 2, lon(5), 0.0, meters, street, turn)

    @Test fun ubicaElGiro() {
        val t = find("Av. Belgrano", Turn.LEFT, 750.0)!!
        assertEquals(lat(8), t.node[0], 1e-6)
        assertEquals(lon(5), t.node[1], 1e-6)
        assertTrue(t.exit[1] < lon(5))
        assertEquals(270.0, t.exitBearing, 2.0)
        assertTrue(find("Av. Belgrano", Turn.RIGHT, 750.0)!!.exit[1] > lon(5))
        assertNull(find("Av. Rivadavia", Turn.LEFT, 750.0))
        // Con ese nombre, pero lejos de donde dice Maps.
        assertNull(find("Av. Belgrano", Turn.LEFT, 100.0))
    }

    @Test fun respetaLaMano() {
        val list = ways.filter { it.id != 108L } + way(108, "Avenida Belgrano", true, (0..10).map { 8 to it })
        assertNull(find("Av. Belgrano", Turn.LEFT, 750.0, list))
        assertNotNull(find("Av. Belgrano", Turn.RIGHT, 750.0, list))
    }

    @Test fun comparaLaLinea() {
        val t = find("Av. Belgrano", Turn.LEFT, 750.0)!!
        fun line(vararg p: Pair<Int, Int>) = p.map { doubleArrayOf(lat(it.first), lon(it.second)) }
        val y = lat(0) + step / 2
        assertTrue(TurnFinder.agrees(line(0 to 5, 8 to 5, 8 to 0), y, lon(5), t))
        assertFalse("sigue derecho", TurnFinder.agrees(line(0 to 5, 10 to 5), y, lon(5), t))
        assertFalse("dobla antes", TurnFinder.agrees(line(0 to 5, 4 to 5, 4 to 0), y, lon(5), t))
        assertFalse("dobla para el otro lado", TurnFinder.agrees(line(0 to 5, 8 to 5, 8 to 10), y, lon(5), t))
    }

    @Test fun nombres() {
        assertTrue(TurnFinder.sameStreet("Av. Gral. Paz", "Avenida General Paz"))
        assertTrue(TurnFinder.sameStreet("Av. Calchaquí/RP36", "Avenida Calchaquí"))
        assertFalse(TurnFinder.sameStreet("Av. San Martín", "San Juan"))
        assertFalse(TurnFinder.sameStreet("Av. de Mayo", null))
    }
}
