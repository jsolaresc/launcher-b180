package com.jsolaresc.launcher

/**
 * Hace sonar el Bluetooth apenas engancha el celular. Al prender, el estéreo queda sin ninguna fuente
 * (modo 0) y el sonido recién sale al abrir su pantalla de música, que pasa a modo 5 y da Play. Acá se
 * hace lo mismo sin abrirla. Si ya está en radio o USB no se toca nada.
 *
 * Es solo la decisión, una por vuelta; SoundWatch la ejecuta.
 */
class BtStart {
    enum class Act { NONE, SOURCE, PLAY }

    companion object {
        /** El enganche sigue un momento después de que figura conectado. */
        const val SETTLE = 1_500L
        /** Pasado esto desde que conectó, se respeta lo que esté puesto. */
        const val WINDOW = 30_000L
        /** Entre un Play y otro: el celular tarda en arrancar la app de música. */
        const val PLAY_EVERY = 4_000L
        const val MAX_PLAYS = 4
        /** Un corte más corto no es una llegada: solo se retoma si estaba sonando. */
        const val AWAY = 45_000L
        /** Al cortarse, la pausa figura un momento antes que la desconexión. */
        const val JUST_NOW = 6_000L
    }

    private var seenAt = 0L
    private var goneAt = 0L
    private var done = false
    private var playedAt = 0L
    private var plays = 0
    private var playAt = 0L

    /** Hay algo por resolver: conviene mirar más seguido. */
    val busy get() = seenAt != 0L && !done

    /**
     * @param audio el celular tiene el audio Bluetooth conectado
     * @param mode fuente del estéreo, o null si todavía no contesta
     */
    fun step(now: Long, audio: Boolean, mode: Int?, playing: Boolean, inCall: Boolean): Act {
        if (!audio) {
            if (goneAt == 0L) goneAt = now
            if ((playedAt != 0L && goneAt - playedAt <= JUST_NOW) || now - goneAt > AWAY) done = false
            seenAt = 0
            return Act.NONE
        }
        goneAt = 0
        if (seenAt == 0L) {
            seenAt = now
            plays = 0
            playAt = 0
        }
        if (done) {
            if (playing && mode == TsCommon.MODE_BT) playedAt = now
            return Act.NONE
        }
        // Con una llamada en curso el reloj no corre: la música arranca al cortar.
        if (inCall) {
            seenAt = now
            return Act.NONE
        }
        val t = now - seenAt
        if (t < SETTLE) return Act.NONE
        if (t > WINDOW || mode == TsCommon.MODE_RADIO || mode == TsCommon.MODE_USB) {
            done = true
            playedAt = 0
            return Act.NONE
        }
        if (mode == null) return Act.NONE
        if (mode != TsCommon.MODE_BT) return Act.SOURCE
        if (playing) {
            done = true
            playedAt = now
            return Act.NONE
        }
        if (plays >= MAX_PLAYS || (playAt != 0L && now - playAt < PLAY_EVERY)) return Act.NONE
        plays++
        playAt = now
        return Act.PLAY
    }
}
