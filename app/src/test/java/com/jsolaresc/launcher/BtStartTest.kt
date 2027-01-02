package com.jsolaresc.launcher

import com.jsolaresc.launcher.BtStart.Act
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BtStartTest {
    private val b = BtStart()
    private var now = 100_000L

    /** Una vuelta por segundo. Devuelve lo que se pidió hacer en total. */
    private fun run(seconds: Int, audio: Boolean = true, mode: Int? = 5, playing: Boolean = false, call: Boolean = false) =
        (1..seconds).map { now += 1000; b.step(now, audio, mode, playing, call) }.filter { it != Act.NONE }

    @Test fun `al prender pasa a Bluetooth y da Play`() {
        run(10, audio = false, mode = 0)
        assertEquals(Act.SOURCE, run(4, mode = 0).first())
        assertEquals(listOf(Act.PLAY), run(3))
        run(1, playing = true)
        assertFalse(b.busy)
        // Ya sonó: si la ponen en pausa, queda en pausa.
        assertTrue(run(60).isEmpty())
    }

    @Test fun `si ya sonaba en el celular solo cambia la fuente`() {
        assertEquals(setOf(Act.SOURCE), run(4, mode = 0, playing = true).toSet())
        assertTrue(run(10, playing = true).isEmpty())
    }

    @Test fun `no toca la radio ni el USB`() {
        for (m in listOf(TsCommon.MODE_RADIO, TsCommon.MODE_USB)) assertTrue(run(40, mode = m).isEmpty())
        assertTrue(run(40, mode = 0).isEmpty())
    }

    @Test fun `sin celular no hace nada`() {
        assertTrue(run(300, audio = false, mode = 0).isEmpty())
        assertFalse(b.busy)
    }

    @Test fun `no insiste para siempre`() {
        assertEquals(BtStart.MAX_PLAYS, run(120).size)
        assertFalse(b.busy)
    }

    @Test fun `espera a que termine la llamada`() {
        assertTrue(run(90, mode = 0, call = true).isEmpty())
        assertEquals(Act.SOURCE, run(4, mode = 0).first())
    }

    @Test fun `corte corto retoma solo si estaba sonando`() {
        run(5); run(3, playing = true)
        run(5, audio = false, mode = 0)
        assertEquals(Act.SOURCE, run(4, mode = 0).first())
        run(3, playing = true)
        // En pausa y se corta un momento: sigue en pausa.
        run(10)
        run(5, audio = false, mode = 0)
        assertTrue(run(40, mode = 0).isEmpty())
        // Se bajó y volvió: es otra llegada.
        run(60, audio = false, mode = 0)
        assertEquals(Act.SOURCE, run(4, mode = 0).first())
    }

    @Test fun `espera a que conteste el estéreo`() {
        assertTrue(run(10, mode = null).isEmpty())
        assertEquals(Act.SOURCE, run(2, mode = 0).first())
    }
}
