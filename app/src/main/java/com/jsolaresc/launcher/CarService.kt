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
    private var lastStatsSent = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    @SuppressLint("MissingPermission")
    override fun onCreate() {
        super.onCreate()
        // Android lo reabre solo: si el launcher se viene cerrando, no se suma otro cierre.
        if (Rescue.needed(this)) {
            stopSelf()
            return
        }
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
        SoundWatch.start(this)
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
        SoundWatch.stop()
        Trip.save(this)
        super.onDestroy()
    }

    override fun onLocationChanged(loc: Location) {
        Trip.onFix(this, loc)
        // El GPS del estéreo ya enganchó: el celular puede dejar de mandar su posición.
        if (PhoneLink.connected && !PhoneLink.gpsOkSent && loc.accuracy < 30) {
            PhoneLink.gpsOkSent = PhoneLink.sendAsync(JSONObject().put("t", "gps_ok"))
        }
        val now = SystemClock.elapsedRealtime()
        val moving = loc.hasSpeed() && loc.speed > 1.5f
        // Al celular: cada 5 s andando (recorrido del viaje), cada minuto parado.
        if (PhoneLink.connected && now - lastPosSent > (if (moving) 5_000 else 60_000)) {
            lastPosSent = now
            PhoneLink.sendAsync(
                JSONObject().put("t", "pos").put("lat", loc.latitude).put("lon", loc.longitude)
                    .put("acc", loc.accuracy.toDouble()).put("at", RealTime.now())
            )
            // Km para la app del celular (service, hoy): así quedan al día al bajarse.
            if (now - lastStatsSent > 15_000) {
                lastStatsSent = now
                PhoneLink.sendAsync(Trip.carStats(this))
            }
        }
        RouteWatch.onFix(loc, now)
    }

    @Deprecated("Deprecated in Java")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    override fun onProviderEnabled(provider: String) {}
    override fun onProviderDisabled(provider: String) {}
}
