package com.jsolaresc.celular

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.location.Geocoder
import android.net.Uri
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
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
            notify(app)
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

    /** Mapa oscuro de 3×2 baldosas (CARTO / OpenStreetMap) con el punto del auto en el centro. */
    private fun renderMap(ctx: Context, lat: Double, lon: Double) {
        try {
            val z = 17
            val n = 1 shl z
            val xf = (lon + 180) / 360 * n
            val latR = Math.toRadians(lat)
            val yf = (1 - Math.log(Math.tan(latR) + 1 / Math.cos(latR)) / Math.PI) / 2 * n
            val w = 720
            val h = 360
            val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(out)
            c.drawColor(Color.rgb(14, 16, 20))
            val px = xf * 256
            val py = yf * 256
            val left = px - w / 2
            val top = py - h / 2
            for (tx in (left / 256).toInt()..((left + w) / 256).toInt()) for (ty in (top / 256).toInt()..((top + h) / 256).toInt()) {
                val key = if (BuildConfig.CARTO_KEY.isEmpty()) "" else "?key=" + BuildConfig.CARTO_KEY
                val bytes = get("https://basemaps.cartocdn.com/dark_all/$z/$tx/$ty.png$key") ?: continue
                val tile = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: continue
                c.drawBitmap(tile, (tx * 256 - left).toFloat(), (ty * 256 - top).toFloat(), null)
            }
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.color = Color.argb(70, 0, 173, 239); c.drawCircle(w / 2f, h / 2f, 34f, p)
            p.color = Color.WHITE; c.drawCircle(w / 2f, h / 2f, 15f, p)
            p.color = Color.rgb(0, 173, 239); c.drawCircle(w / 2f, h / 2f, 11f, p)
            p.color = Color.argb(160, 200, 205, 210); p.textSize = 16f
            c.drawText("© OpenStreetMap · © CARTO", 10f, h - 10f, p)
            mapFile(ctx).outputStream().use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } catch (e: Exception) {
        }
    }

    private fun get(url: String): ByteArray? = try {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 8000; c.readTimeout = 8000
        c.setRequestProperty("User-Agent", "Mercedes-celular (github.com/jsolaresc/launcher-b180)")
        if (c.responseCode == 200) c.inputStream.use { it.readBytes() } else null
    } catch (e: Exception) {
        null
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
            .setSmallIcon(R.drawable.ic_pin)
            .setContentTitle("Ubicación del auto")
            .setContentText(listOfNotNull(s.parkAddress, "Estacionado a las $time").joinToString(" · "))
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
