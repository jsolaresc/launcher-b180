package com.jsolaresc.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NavTextTest {
    @Test fun parteLaIndicacion() {
        for ((title, text) in listOf(
            "850 m" to "Gira a la izquierda en Av. Belgrano",
            "850 m · Gira a la izquierda en Av. Belgrano" to "",
            "850 m" to "Gira a la izquierda hacia Av. Belgrano"
        )) {
            val s = NavText.parse(title, text)
            assertEquals("850 m", s.distance)
            assertEquals("Av. Belgrano", s.street)
            assertEquals("Gira a la izquierda", s.maneuver)
            assertEquals(850.0, s.meters!!, 0.0)
            assertEquals(Turn.LEFT, s.turn)
        }
        assertEquals(1200.0, NavText.parse("1,2 km", "Gira a la derecha en Calle 898").meters!!, 0.0)
        assertNull(NavText.parse("Recalculando…", "").meters)
    }

    @Test fun entiendeElGiro() {
        mapOf(
            "Gira a la izquierda" to Turn.LEFT,
            "Doblá a la derecha" to Turn.RIGHT,
            "Gira levemente a la derecha" to Turn.SLIGHT_RIGHT,
            "Mantente a la izquierda" to Turn.SLIGHT_LEFT,
            "Usa el carril derecho para tomar la salida" to Turn.SLIGHT_RIGHT,
            "Giro cerrado a la izquierda" to Turn.SHARP_LEFT,
            "Gira a la izquierda para continuar" to Turn.LEFT,
            "Haz un cambio de sentido" to Turn.UTURN,
            "En la rotonda, toma la segunda salida" to Turn.ROUNDABOUT,
            "Continúa recto" to Turn.STRAIGHT,
            "Tu destino está a la derecha" to Turn.ARRIVE,
            "Turn left" to Turn.LEFT
        ).forEach { (text, turn) -> assertEquals(text, turn, NavText.turnOf(text)) }
        assertNull(NavText.turnOf("Recalculando…"))
    }
}
