package com.jsolaresc.celular

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.app.Notification

/** "Dejaste el auto acá": notificación que abre Google Maps en ese punto. */
object Parking {
    private const val CHANNEL = "auto"

    fun mapsIntent(lat: Double, lon: Double): Intent =
        Intent(Intent.ACTION_VIEW, Uri.parse("geo:$lat,$lon?q=$lat,$lon(Auto)")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun walkIntent(lat: Double, lon: Double): Intent =
        Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=$lat,$lon&mode=w"))
            .setPackage("com.google.android.apps.maps").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun notify(ctx: Context) {
        val s = Store(ctx)
        if (s.parkAt == 0L) return
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Dónde dejé el auto", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(ctx, 1, mapsIntent(s.parkLat, s.parkLon), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_pin)
            .setContentTitle("Dejaste el auto acá")
            .setContentText("Tocá para verlo en el mapa")
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        try {
            nm.notify(2, n)
        } catch (e: SecurityException) {
        }
    }
}
