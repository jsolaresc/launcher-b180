package com.jsolaresc.launcher

import android.content.Context
import android.location.Location
import android.os.SystemClock
import org.json.JSONObject
import org.osmdroid.util.GeoPoint
import java.util.concurrent.Executors

/**
 * Acerca la línea del mapa al recorrido de Google Maps. Con cada indicación nueva se fija si la línea
 * dobla donde dice Maps; si no, pide el recorrido desde después de ese giro y le agrega el tramo
 * hasta ahí. Así se corrige también cuando Maps recalcula, porque cambia la indicación.
 */
object RouteGuide {
    private val work = Executors.newSingleThreadExecutor()
    private var ctx: Context? = null

    @Volatile private var fix: Location? = null
    @Volatile private var fixAt = 0L
    @Volatile private var bearing: Double? = null

    private var step: NavText? = null
    private var target: TurnFinder.Target? = null
    private var asked = 0
    private var askedAt = 0L
    private var triedAt = 0L
    private var logged = ""
    /** Tramo que va delante del recorrido que se pidió. */
    private var pending: TurnFinder.Target? = null

    fun start(c: Context) {
        ctx = c.applicationContext
    }

    fun onFix(loc: Location) {
        fix = loc
        fixAt = SystemClock.elapsedRealtime()
        if (loc.hasBearing() && loc.hasSpeed() && loc.speed > 2f) bearing = loc.bearing.toDouble()
    }

    /** Indicación de Maps, desde el celular. [icon]: si vino con su flecha. */
    @Synchronized
    fun onNav(info: Nav.Info, icon: Boolean) {
        val s = NavText.parse(info.title, info.text)
        val old = step
        val line = "${s.maneuver} · ${s.street} · flecha ${if (icon) "de Maps" else s.turn?.let { "por el texto" } ?: "no"}"
        if (line != logged) {
            logged = line
            Diag.log("maps", line)
        }
        // Otra indicación, o la misma de nuevo más adelante (dos giros iguales seguidos).
        // Llegando al giro Maps deja de mandar los metros: sigue siendo la misma. "Redirigiendo..." no
        // dice nada nuevo: la línea queda hasta la próxima indicación.
        if (s.turn == null && s.meters == null) return
        val same = old != null && (old.street == s.street || TurnFinder.sameStreet(old.street, s.street)) && old.turn == s.turn
        step = if (same && s.meters == null) old else s
        if (!same || (s.meters ?: 0.0) > (old?.meters ?: 0.0) + 150) {
            target = null
            asked = 0
            triedAt = 0
        }
        check(null)
    }

    /** Maps todavía tiene una indicación más adelante: pasar cerca del destino no es llegar. */
    @Synchronized
    fun stillFar(): Boolean = (step?.meters ?: 0.0) > 200 && step?.turn != Turn.ARRIVE

    @Synchronized
    fun onNavEnd() {
        step = null
        target = null
        pending = null
        PhoneLink.showStep(null)
    }

    /** Te saliste de la línea: se rehace por la indicación actual; si no se puede ubicar, [plain]. */
    @Synchronized
    fun onOffRoute(plain: () -> Unit) {
        target = null
        asked = 0
        askedAt = 0
        triedAt = 0
        check(plain)
    }

    private fun check(plain: (() -> Unit)?) {
        val s = step
        val c = ctx
        val loc = fix
        val b = bearing
        val meters = s?.meters
        val turn = s?.turn
        val now = SystemClock.elapsedRealtime()
        // Muy cerca del giro ya no da el tiempo; muy lejos, la calle puede cambiar muchas veces.
        if (s == null || c == null || loc == null || b == null || meters == null || turn == null || !(turn.left || turn.right) ||
            meters < 40 || meters > 6000 || now - fixAt > 5000 || loc.accuracy > 40 || !Roads.available(c)
        ) {
            plain?.invoke()
            return
        }
        if (plain == null && now - triedAt < 2000) return
        triedAt = now
        work.execute {
            try {
                locate(c, s, loc, b, meters, turn, plain)
            } catch (e: Exception) {
                plain?.invoke()
            }
        }
    }

    private fun locate(c: Context, s: NavText, loc: Location, b: Double, meters: Double, turn: Turn, plain: (() -> Unit)?) {
        val known = synchronized(this) { target }
        val t = known ?: TurnFinder.find({ la, lo -> Roads.waysAt(c, la, lo) }, loc.latitude, loc.longitude, b, meters, s.street, turn)
        if (t == null) {
            plain?.invoke()
            return
        }
        val route = PhoneLink.route
        val agrees = route != null && TurnFinder.agrees(route.points.map { doubleArrayOf(it.latitude, it.longitude) }, loc.latitude, loc.longitude, t)
        synchronized(this) {
            // Mientras se buscaba llegó otra indicación.
            if (step?.street != s.street || step?.turn != s.turn) return
            target = t
            if (agrees) return
            // Sin recorrido: por ahora, el tramo hasta después del giro. Igual se pide el recorrido
            // entero, por si el celular sabe el destino y lo que se perdió fue el envío.
            if (route == null && known == null) PhoneLink.showStep(t.path.map { GeoPoint(it[0], it[1]) })
            val now = SystemClock.elapsedRealtime()
            if (asked >= 2 || (asked > 0 && now - askedAt < 15_000)) return
            asked++
            askedAt = now
            pending = t
            val sent = PhoneLink.sendAsync(
                JSONObject().put("t", "reroute").put("lat", t.exit[0]).put("lon", t.exit[1]).put("bearing", t.exitBearing)
            )
            if (sent) Diag.log("maps", if (route == null) "sin recorrido: se dibuja hasta el giro y se pide entero" else "la línea no va por ahí: se rehace (giro a ${t.meters.toInt()} m, Maps dice ${meters.toInt()})")
        }
    }

    /** El recorrido que llegó, con el tramo hasta el giro adelante si se pidió desde ahí. */
    @Synchronized
    fun join(points: List<GeoPoint>): List<GeoPoint> {
        val t = pending ?: return points
        val first = points.firstOrNull() ?: return points
        val near = TurnFinder.dist(t.exit, doubleArrayOf(first.latitude, first.longitude)) < 40
        if (SystemClock.elapsedRealtime() - askedAt > 30_000) pending = null
        if (!near || pending == null) return points
        pending = null
        return t.path.map { GeoPoint(it[0], it[1]) } + points
    }
}
