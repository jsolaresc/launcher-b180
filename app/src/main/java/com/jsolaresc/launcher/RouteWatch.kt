package com.jsolaresc.launcher

import android.location.Location
import org.json.JSONObject
import org.osmdroid.util.GeoPoint

/**
 * Sigue el recorrido con la posición del estéreo o la del celular: al llegar lo borra, y si te
 * saliste (por ejemplo, porque Maps te mandó por otro lado) le pide al celular uno nuevo, siguiendo
 * la indicación de Maps si se puede ubicar (ver [RouteGuide]).
 */
object RouteWatch {
    private var offRouteCount = 0
    private var lastReroute = 0L

    /** Llegaste: se borra la línea. Te saliste de la línea: se le pide al celular otro recorrido. */
    fun onFix(loc: Location, now: Long) {
        RouteGuide.onFix(loc)
        val here = GeoPoint(loc.latitude, loc.longitude)
        val route = PhoneLink.route
        if (route == null) {
            // El tramo hasta el giro queda hasta que llegue el siguiente, o si fuiste para otro lado.
            val step = PhoneLink.step ?: return
            if (loc.accuracy <= 40 && distanceToRoute(here, step) > 70) PhoneLink.showStep(null)
            return
        }
        if (here.distanceToAsDouble(route.dest) < 40 && !RouteGuide.stillFar()) {
            PhoneLink.clearRoute("llegaste")
            PhoneLink.sendAsync(JSONObject().put("t", "arrived"))
            return
        }
        if (loc.accuracy > 40 || !loc.hasSpeed() || loc.speed < 2f) return
        if (distanceToRoute(here, route.points) > 70) offRouteCount++ else offRouteCount = 0
        if (offRouteCount >= 3 && now - lastReroute > 30_000 && PhoneLink.connected) {
            lastReroute = now
            offRouteCount = 0
            Diag.log("celular", "fuera del recorrido: se pide otro")
            RouteGuide.onOffRoute {
                PhoneLink.sendAsync(
                    JSONObject().put("t", "reroute").put("lat", loc.latitude).put("lon", loc.longitude)
                        .put("bearing", if (loc.hasBearing()) loc.bearing.toDouble() else -1.0)
                )
            }
        }
    }

    private fun distanceToRoute(p: GeoPoint, pts: List<GeoPoint>): Double {
        // Aproximación plana local (alcanza para decenas de metros).
        val k = Math.cos(Math.toRadians(p.latitude))
        var best = Double.MAX_VALUE
        for (i in 0 until pts.size - 1) {
            val ax = (pts[i].longitude - p.longitude) * k; val ay = pts[i].latitude - p.latitude
            val bx = (pts[i + 1].longitude - p.longitude) * k; val by = pts[i + 1].latitude - p.latitude
            val dx = bx - ax; val dy = by - ay
            val len = dx * dx + dy * dy
            val t = if (len == 0.0) 0.0 else (-(ax * dx + ay * dy) / len).coerceIn(0.0, 1.0)
            val x = ax + t * dx; val y = ay + t * dy
            best = minOf(best, Math.sqrt(x * x + y * y))
        }
        return best * 111_320.0
    }
}
