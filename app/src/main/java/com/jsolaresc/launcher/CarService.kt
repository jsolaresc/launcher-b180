package com.jsolaresc.launcher

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.IBinder
import android.os.SystemClock
import org.json.JSONObject
import org.osmdroid.util.GeoPoint

/**
 * Sigue andando aunque esté OsmAnd o Android Auto adelante: cuenta los km (viaje, día y service),
 * mantiene la conexión con la app del celular y le pasa dónde está el auto.
 */
class CarService : Service(), LocationListener {

    companion object {
        private const val CHANNEL = "auto"

        fun start(ctx: Context) {
            try {
                ctx.startForegroundService(Intent(ctx, CarService::class.java))
            } catch (e: Exception) {
                Diag.log("servicio", "no arrancó: ${e.message}")
            }
        }
    }

    private var lastPosSent = 0L
    private var offRouteCount = 0
    private var lastReroute = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    @SuppressLint("MissingPermission")
    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.service_channel), NotificationManager.IMPORTANCE_MIN))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_car)
            .setContentTitle(getString(R.string.service_title))
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        startForeground(7, n)
        PhoneLink.start(this)
        try {
            (getSystemService(LOCATION_SERVICE) as LocationManager)
                .requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, this)
        } catch (e: Exception) {
            Diag.log("servicio", "sin GPS: ${e.message}")
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_STICKY

    override fun onDestroy() {
        try {
            (getSystemService(LOCATION_SERVICE) as LocationManager).removeUpdates(this)
        } catch (e: Exception) {
        }
        Trip.save(this)
        super.onDestroy()
    }

    override fun onLocationChanged(loc: Location) {
        Trip.onFix(this, loc)
        // El GPS del estéreo ya enganchó: el celular puede dejar de mandar su posición.
        if (PhoneLink.connected && !PhoneLink.gpsOkSent && loc.accuracy < 30) {
            PhoneLink.gpsOkSent = PhoneLink.send(JSONObject().put("t", "gps_ok"))
        }
        val now = SystemClock.elapsedRealtime()
        val moving = loc.hasSpeed() && loc.speed > 1.5f
        // Al celular: cada 15 s andando, cada minuto parado (para "dónde dejé el auto").
        if (PhoneLink.connected && now - lastPosSent > (if (moving) 15_000 else 60_000)) {
            lastPosSent = now
            PhoneLink.send(
                JSONObject().put("t", "pos").put("lat", loc.latitude).put("lon", loc.longitude)
                    .put("acc", loc.accuracy.toDouble()).put("at", RealTime.now())
            )
        }
        checkRoute(loc, now)
    }

    /** Llegaste: se borra la línea. Te saliste de la línea: se le pide al celular otro recorrido. */
    private fun checkRoute(loc: Location, now: Long) {
        val route = PhoneLink.route ?: return
        val here = GeoPoint(loc.latitude, loc.longitude)
        if (here.distanceToAsDouble(route.dest) < 40) {
            PhoneLink.clearRoute()
            PhoneLink.send(JSONObject().put("t", "arrived"))
            return
        }
        if (loc.accuracy > 30 || !loc.hasSpeed() || loc.speed < 2f) return
        if (distanceToRoute(here, route.points) > 70) offRouteCount++ else offRouteCount = 0
        if (offRouteCount >= 4 && now - lastReroute > 30_000 && PhoneLink.connected) {
            lastReroute = now
            offRouteCount = 0
            PhoneLink.send(
                JSONObject().put("t", "reroute").put("lat", loc.latitude).put("lon", loc.longitude)
                    .put("bearing", if (loc.hasBearing()) loc.bearing.toDouble() else -1.0)
            )
            Diag.log("celular", "fuera del recorrido: se pide otro")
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

    @Deprecated("Deprecated in Java")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    override fun onProviderEnabled(provider: String) {}
    override fun onProviderDisabled(provider: String) {}
}
