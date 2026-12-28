package com.jsolaresc.celular

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.location.Geocoder
import android.net.Uri
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors

/** Ubicación del auto: dónde quedó al apagarlo, con un mapa chico y una notificación. */
object Parking {
    private const val CHANNEL = "auto"
    private val work = Executors.newSingleThreadExecutor()

    fun mapsIntent(lat: Double, lon: Double): Intent =
        Intent(Intent.ACTION_VIEW, Uri.parse("geo:$lat,$lon?q=$lat,$lon(Auto)")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun walkIntent(lat: Double, lon: Double): Intent =
        Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=$lat,$lon&mode=w"))
            .setPackage("com.google.android.apps.maps").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun mapFile(ctx: Context) = File(ctx.filesDir, "ubicacion-auto.png")

    /** Se guardó una ubicación nueva: dirección, mapa chico y notificación. */
    fun parked(ctx: Context) {
        val app = ctx.applicationContext
        val s = Store(app)
        work.execute {
            val addr = address(app, s.parkLat, s.parkLon)
            if (addr != null) s.parkAddress = addr
            renderMap(app, s.parkLat, s.parkLon)
            Link.refresh()
            CarWidget.update(app)
            notify(app)
        }
    }

    /** Lo que faltó al estacionar: la dirección (sin señal, en una cochera) y el mapa chico (sin Wi-Fi). */
    fun fillMap(ctx: Context) {
        val app = ctx.applicationContext
        val s = Store(app)
        if (s.parkAt == 0L) return
        val map = !mapFile(app).exists() && Fetcher.onWifi(app)
        if (!map && s.parkAddress != null) return
        work.execute {
            if (s.parkAddress == null) address(app, s.parkLat, s.parkLon)?.let { s.parkAddress = it }
            if (map) renderMap(app, s.parkLat, s.parkLon)
            Link.refresh()
        }
    }

    @Suppress("DEPRECATION")
    fun address(ctx: Context, lat: Double, lon: Double): String? = try {
        Geocoder(ctx, Locale("es", "AR")).getFromLocation(lat, lon, 1)?.firstOrNull()?.let { a ->
            listOfNotNull(a.thoroughfare?.let { t -> a.subThoroughfare?.let { "$t $it" } ?: t }, a.subLocality ?: a.locality)
                .joinToString(", ").ifBlank { a.getAddressLine(0) }
        }
    } catch (e: Exception) {
        null
    }

    private fun renderMap(ctx: Context, lat: Double, lon: Double) {
        try {
            val map = StaticMap.point(ctx, lat, lon)
            // Sin Wi-Fi puede faltar el mapa: mejor nada que el de antes o uno a medias.
            if (!map.complete) mapFile(ctx).delete()
            else mapFile(ctx).outputStream().use { map.bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } catch (e: Exception) {
        }
    }

    fun notify(ctx: Context) {
        val s = Store(ctx)
        if (s.parkAt == 0L) return
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Ubicación del auto", NotificationManager.IMPORTANCE_LOW))
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val map = PendingIntent.getActivity(ctx, 1, mapsIntent(s.parkLat, s.parkLon), flags)
        val walk = PendingIntent.getActivity(ctx, 5, walkIntent(s.parkLat, s.parkLon), flags)
        val time = java.text.SimpleDateFormat("HH:mm", Locale.US).format(java.util.Date(s.parkAt))
        val b = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_estrella)
            .setContentTitle("Ubicación del auto")
            .setContentText(listOfNotNull(s.parkAddress, ParkExtras.note(ctx), "Estacionado a las $time").joinToString(" · "))
            .setContentIntent(map)
            .addAction(Notification.Action.Builder(null, "Ver en el mapa", map).build())
            .addAction(Notification.Action.Builder(null, "Cómo llegar", walk).build())
            .setAutoCancel(true)
        mapFile(ctx).takeIf { it.exists() }?.let { f ->
            BitmapFactory.decodeFile(f.path)?.let { b.setStyle(Notification.BigPictureStyle().bigPicture(it)) }
        }
        try {
            nm.notify(2, b.build())
        } catch (e: SecurityException) {
        }
    }
}
