package com.jsolaresc.celular

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.location.Location
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.net.Uri
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Lo que se anota al estacionar: foto, nota (piso, cochera) y hasta qué hora está pago. Se borra
 * solo cuando el auto se mueve de ese lugar.
 */
object ParkExtras {
    private const val PHOTO = "estacionamiento.jpg"
    private const val SOON = 10 * 60_000L

    private fun p(ctx: Context) = ctx.getSharedPreferences("estacionado", Context.MODE_PRIVATE)
    fun photo(ctx: Context) = File(FilesProvider.folder(ctx, FilesProvider.PHOTOS), PHOTO)
    fun photoUri(ctx: Context): Uri = FilesProvider.uri(ctx, FilesProvider.PHOTOS, PHOTO)
    fun hasPhoto(ctx: Context) = photo(ctx).length() > 0
    fun note(ctx: Context): String? = p(ctx).getString("note", null)
    fun until(ctx: Context) = p(ctx).getLong("until", 0L)

    fun setNote(ctx: Context, s: String) {
        mark(ctx)
        p(ctx).edit().apply { if (s.isBlank()) remove("note") else putString("note", s) }.apply()
        CarWidget.update(ctx)
    }

    fun setUntil(ctx: Context, at: Long) {
        mark(ctx)
        p(ctx).edit().putLong("until", at).apply()
        schedule(ctx)
    }

    /** Conectado al auto y anotado antes de subirse: es del estacionamiento anterior. */
    fun old(ctx: Context) = Link.connected && p(ctx).getLong("at", 0L) < Link.connectedAt

    /** Recuerda en qué lugar se anotó. */
    fun mark(ctx: Context) {
        val s = Store(ctx)
        val live = Link.connected && s.carAt != 0L
        // Lo del estacionamiento anterior no se mezcla con lo que se anota ahora.
        if (old(ctx)) { p(ctx).edit().clear().apply(); photo(ctx).takeIf { it.lastModified() < Link.connectedAt }?.delete() }
        p(ctx).edit().putLong("at", System.currentTimeMillis()).putFloat("lat", (if (live) s.carLat else s.parkLat).toFloat()).putFloat("lon", (if (live) s.carLon else s.parkLon).toFloat()).apply()
    }

    /** Posición del auto en marcha: si ya se fue de ahí, lo anotado no sirve más. */
    fun onCarAt(ctx: Context, lat: Double, lon: Double) {
        if (!p(ctx).contains("lat")) return
        val d = FloatArray(1)
        Location.distanceBetween(p(ctx).getFloat("lat", 0f).toDouble(), p(ctx).getFloat("lon", 0f).toDouble(), lat, lon, d)
        if (d[0] < 150) return
        p(ctx).edit().clear().apply()
        photo(ctx).delete()
        schedule(ctx)
        Link.refresh()
    }

    fun clock(at: Long): String = SimpleDateFormat("HH:mm", Locale.US).format(Date(at))

    /** Dos avisos: 10 minutos antes y al vencer. Sin hora puesta, los cancela. */
    fun schedule(ctx: Context) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        val at = until(ctx)
        val now = System.currentTimeMillis()
        for ((code, t) in listOf(1 to at - SOON, 2 to at)) {
            val pi = PendingIntent.getBroadcast(ctx, 20 + code, Intent(ctx, ParkAlarm::class.java).putExtra("n", code), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            am.cancel(pi)
            if (at == 0L || t <= now) continue
            try {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi)
            } catch (e: SecurityException) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi)
            }
        }
    }
}

class ParkAlarm : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val at = ParkExtras.until(ctx)
        if (at == 0L) return
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("medido", "Estacionamiento medido", NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM), AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
            enableVibration(true)
        })
        val s = Store(ctx)
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(ctx, 23, Intent(ctx, MainActivity::class.java), flags)
        val b = Notification.Builder(ctx, "medido").setSmallIcon(R.drawable.ic_estrella)
            .setContentTitle(if (intent.getIntExtra("n", 2) == 1) "El estacionamiento vence a las ${ParkExtras.clock(at)}" else "Venció el estacionamiento")
            .setContentText(listOfNotNull(s.parkAddress, ParkExtras.note(ctx)).joinToString(" · "))
            .setCategory(Notification.CATEGORY_ALARM)
            .setContentIntent(open).setAutoCancel(true)
        if (s.parkAt != 0L) b.addAction(
            Notification.Action.Builder(null, "Cómo llegar", PendingIntent.getActivity(ctx, 5, Parking.walkIntent(s.parkLat, s.parkLon), flags)).build()
        )
        nm.notify(20, b.build())
    }
}
