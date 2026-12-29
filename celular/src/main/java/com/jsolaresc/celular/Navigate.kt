package com.jsolaresc.celular

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings

/**
 * Abre la navegación de Google Maps. Android no deja que una app en segundo plano abra pantallas:
 * con el permiso "Mostrar sobre otras apps" se abre sola; sin él, queda una notificación para tocar.
 */
object Navigate {
    private const val CHANNEL = "navegar"

    /** Con [via] (ruta guardada), Maps navega pasando por esos puntos. */
    fun intent(lat: Double, lon: Double, via: List<SavedRoute.Pt> = emptyList()): Intent =
        Intent(
            Intent.ACTION_VIEW,
            Uri.parse(
                if (via.isEmpty()) "google.navigation:q=$lat,$lon"
                else "https://www.google.com/maps/dir/?api=1&destination=$lat,$lon&travelmode=driving&dir_action=navigate&waypoints=" +
                    Uri.encode(via.joinToString("|") { "${it.lat},${it.lon}" })
            )
        )
            .setPackage(MapsListener.MAPS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun open(ctx: Context, name: String, lat: Double, lon: Double, via: List<SavedRoute.Pt> = emptyList()) {
        // Se intenta abrir directo; algunos celulares (Xiaomi) lo bloquean sin avisar aunque esté el
        // permiso, así que la notificación queda siempre como respaldo.
        if (Settings.canDrawOverlays(ctx)) {
            try {
                ctx.startActivity(intent(lat, lon, via))
            } catch (e: Exception) {
            }
        }
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Navegar desde el auto", NotificationManager.IMPORTANCE_HIGH))
        val pi = PendingIntent.getActivity(ctx, 3, intent(lat, lon, via), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_estrella)
            .setContentTitle("Navegar a $name")
            .setContentText("Tocá para abrir Google Maps")
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_NAVIGATION)
            .build()
        try {
            nm.notify(3, n)
        } catch (e: SecurityException) {
        }
    }
}
