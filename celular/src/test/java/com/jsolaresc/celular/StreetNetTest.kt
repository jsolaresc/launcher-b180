package com.jsolaresc.celular

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Un barrio inventado de 11×11 cuadras de ~100 m, con una avenida de dos manos separadas. */
class StreetNetTest {
    private val step = 1000 // millonésimas de grado
    private fun line(name: String, kind: Int, oneway: Boolean, a: Pair<Int, Int>, b: Pair<Int, Int>, off: Int = 0): StreetNet.Builder.() -> Unit = {
        val n = maxOf(Math.abs(b.first - a.first), Math.abs(b.second - a.second))
        add(name, kind, oneway, IntArray((n + 1) * 2) { i ->
            val k = i / 2
            if (i % 2 == 0) (a.first + (b.first - a.first) / n * k) * step + off else (a.second + (b.second - a.second) / n * k) * step
        })
    }

    private val net = StreetNet.Builder().apply {
        for (i in 0..10) if (i != 5) line("Calle Este $i", 6, false, i to 0, i to 10)()
        for (i in 0..10) line(if (i == 7) "Avenida Ñandú" else "Calle Norte $i", if (i == 7) 4 else 6, false, 0 to i, 10 to i)()
        // La avenida del medio: hacia el este por el sur y hacia el oeste por el norte.
        line("Avenida Media", 4, true, 5 to 0, 5 to 10)()
        line("Avenida Media", 4, true, 5 to 10, 5 to 0, 200)()
        for (i in 0..10) add("Calle Norte $i", 6, false, intArrayOf(5 * step, i * step, 5 * step + 200, i * step))
    }.build()

    private fun at(lat: Double, lon: Double) = net.snap(lat * step / 1e6, lon * step / 1e6, 80.0)!!
    private fun names(d: StreetNet.Drawn) = net.streets(d).map { it.first }

    @Test fun sigueLaCalleElegida() {
        val d = net.route(listOf(at(0.0, 0.5), at(8.0, 4.5), at(0.0, 9.5)))!!
        assertTrue(names(d).toString(), "Calle Este 8" in names(d))
        // 8 al norte, 9 al este y 8 al sur.
        assertEquals(2500.0, d.meters, 300.0)
        assertEquals(3, d.stops.size)
    }

    @Test fun usaLaManoQueCorresponde() {
        // El punto quedó sobre la mano que va al oeste, pero se viaja al este.
        val wrong = at(5.2, 4.5)
        assertTrue(net.oneway(wrong.edge))
        val d = net.route(listOf(at(5.0, 0.5), wrong, at(5.0, 9.5)))!!
        assertEquals(5.0 * step / 1e6, d.stops[1].lat, 1e-7)
        assertTrue(d.meters < 1100)
    }

    @Test fun buscaPorNombre() {
        val path = listOf(at(0.0, 0.5), at(10.0, 9.5))
        assertEquals("Av. Ñandú", net.search("av ñandu", path).first().name)
        assertEquals("Av. Media", net.search("media", path).first().name)
        assertTrue(net.search("no existe", path).isEmpty())
        assertTrue(net.search("  ", path).isEmpty())
    }

    @Test fun correLaParadaAlTramoQueSeRecorre() {
        // Este 2, después Norte 7: el lugar tocado en Este 2 está más allá de la esquina.
        val s = listOf(StreetNet.Stop(at(0.0, 1.5), false), StreetNet.Stop(at(2.0, 9.5), true), StreetNet.Stop(at(8.5, 7.0), true), StreetNet.Stop(at(10.0, 7.5), false))
        val out = net.settle(s)
        assertTrue(out[1].at.lon < 7.0 * step / 1e6)
        assertEquals("Calle Este 2", net.name(out[1].at.edge))
        // Arrastrado a mano: no se toca.
        val fixed = net.settle(s.map { StreetNet.Stop(it.at, false) })
        assertEquals(s[1].at.edge, fixed[1].at.edge)
    }

    @Test fun puntosParaMaps() {
        val stops = listOf(at(0.0, 0.5), at(8.0, 4.5), at(0.0, 9.5))
        val d = net.route(stops)!!
        val p = net.pins(d, 9)
        assertTrue(p.at.isNotEmpty() && p.at.size <= 9)
        assertNull(p.loose)
        // Van en el orden del recorrido.
        assertTrue(p.at.zipWithNext().all { (a, b) -> a.lon <= b.lon + 1e-6 })
        assertTrue(net.pins(net.route(listOf(at(0.0, 0.5)) + (1..9).map { at(it.toDouble(), it - 0.5) } + at(10.0, 9.5))!!, 4).at.size <= 4)
    }

    @Test fun sinPegarLaVuelta() {
        val d = net.route(listOf(at(0.0, 0.5), at(3.5, 0.0), at(0.0, 9.5)))!!
        for ((a, b) in d.steps.toList().zipWithNext()) assertTrue(a != b xor 1)
    }

    @Test fun lejosNoEngancha() {
        assertNull(net.snap(1.0, 1.0, 100.0))
        assertNotNull(net.snap(0.0, 0.0, 100.0))
    }
}
