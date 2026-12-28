package com.jsolaresc.celular

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import org.json.JSONObject

/**
 * Al conectarse con el auto, el celular le pasa su GPS (que ya está enganchado) mientras el del
 * estéreo busca satélites. Se apaga solo cuando el estéreo avisa que ya tiene posición, al
 * desconectarse, o a los 10 minutos.
 */
class GpsShare : Service(), LocationListener {
    companion object {
        private const val CHANNEL = "gps"
        @Volatile var running = false
            private set
        @Volatile var lastError: String? = null
            private set

        fun start(ctx: Context) {
            if (running) return
            try {
                ctx.startForegroundService(Intent(ctx, GpsShare::class.java))
                lastError = null
            } catch (e: Exception) {
                // Android puede no dejar arrancarlo en segundo plano.
                lastError = e.javaClass.simpleName
            }
        }

        fun stop(ctx: Context) {
            if (running) ctx.stopService(Intent(ctx, GpsShare::class.java))
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val timeout = Runnable { stopSelf() }
    private var lastSent = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    @SuppressLint("MissingPermission")
    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "GPS para el auto", NotificationManager.IMPORTANCE_MIN))
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_estrella)
            .setContentTitle("Pasándole el GPS al auto")
            .setOngoing(true)
            .build()
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(4, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            else startForeground(4, n)
        } catch (e: Exception) {
            lastError = e.javaClass.simpleName
            stopSelf()
            return
        }
        running = true
        val lm = getSystemService(LocationManager::class.java)
        try {
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, this)
            lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 3000L, 0f, this)
        } catch (e: Exception) {
            lastError = "sin permiso de ubicación"
        }
        // Lo último que tenga el celular, para arrancar ya.
        PhoneLocation.recent(this, 2 * 60_000L)?.let { onLocationChanged(it) }
        main.postDelayed(timeout, 10 * 60_000L)
        Link.refresh()
    }

    override fun onDestroy() {
        running = false
        main.removeCallbacks(timeout)
        try { getSystemService(LocationManager::class.java).removeUpdates(this) } catch (e: Exception) {}
        Link.refresh()
        super.onDestroy()
    }

    override fun onLocationChanged(loc: Location) {
        if (!Link.connected) { stopSelf(); return }
        val now = System.currentTimeMillis()
        // La de red solo si no hay de GPS reciente.
        if (loc.provider == LocationManager.NETWORK_PROVIDER && now - lastSent < 5000) return
        lastSent = now
        val m = JSONObject().put("t", "phone_pos").put("lat", loc.latitude).put("lon", loc.longitude)
            .put("acc", loc.accuracy.toDouble())
        if (loc.hasSpeed()) m.put("speed", loc.speed.toDouble())
        if (loc.hasBearing()) m.put("bearing", loc.bearing.toDouble())
        Link.send(m)
        if (loc.accuracy < 30) {
            Trips.onPoint(this, loc.latitude, loc.longitude)
            // Si el GPS del estéreo no engancha, el auto está donde está el celular.
            Store(this).setCarPos(loc.latitude, loc.longitude, now)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) {}
    override fun onProviderEnabled(provider: String) {}
    override fun onProviderDisabled(provider: String) {}
}
