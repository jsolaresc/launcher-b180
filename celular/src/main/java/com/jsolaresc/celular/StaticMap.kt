package com.jsolaresc.celular

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.tan

/**
 * Mapa oscuro armado con baldosas (CARTO / OpenStreetMap), con un punto o un recorrido.
 * Las baldosas se bajan solo con Wi-Fi y quedan guardadas: no gasta datos móviles.
 */
object StaticMap {
    /** [complete]: no faltó ninguna baldosa. */
    class Image(val bitmap: Bitmap, val complete: Boolean)

    private const val CACHE_MAX = 40L * 1024 * 1024
    private fun x(lon: Double, z: Int) = (lon + 180) / 360 * (1 shl z) * 256
    private fun y(lat: Double, z: Int): Double {
        val r = Math.toRadians(lat)
        return (1 - ln(tan(r) + 1 / cos(r)) / PI) / 2 * (1 shl z) * 256
    }

    fun point(ctx: Context, lat: Double, lon: Double, w: Int = 720, h: Int = 360): Image {
        val z = 17
        val (out, c, complete) = base(ctx, x(lon, z) - w / 2, y(lat, z) - h / 2, z, w, h)
        dot(c, w / 2f, h / 2f, Color.rgb(0, 173, 239))
        return Image(out, complete)
    }

    /** El recorrido entero, con el zoom más cercano en el que entra. */
    fun track(ctx: Context, pts: List<DoubleArray>, w: Int = 720, h: Int = 720): Image {
        val lats = pts.map { it[0] }
        val lons = pts.map { it[1] }
        var z = 17
        while (z > 3 && (x(lons.max(), z) - x(lons.min(), z) > w * 0.82 || y(lats.min(), z) - y(lats.max(), z) > h * 0.82)) z--
        val left = (x(lons.max(), z) + x(lons.min(), z)) / 2 - w / 2
        val top = (y(lats.max(), z) + y(lats.min(), z)) / 2 - h / 2
        val (out, c, complete) = base(ctx, left, top, z, w, h)
        val path = Path()
        pts.forEachIndexed { i, p ->
            val px = (x(p[1], z) - left).toFloat()
            val py = (y(p[0], z) - top).toFloat()
            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND
        }
        // Solo salida y llegada (viaje hecho sin el celular): no se inventa un recorrido.
        if (pts.size > 2) {
            line.color = Color.argb(90, 0, 173, 239); line.strokeWidth = 13f; c.drawPath(path, line)
            line.color = Color.rgb(0, 173, 239); line.strokeWidth = 6f; c.drawPath(path, line)
        }
        for ((p, color) in listOf(pts.first() to Color.rgb(142, 149, 159), pts.last() to Color.rgb(0, 173, 239))) {
            dot(c, (x(p[1], z) - left).toFloat(), (y(p[0], z) - top).toFloat(), color)
        }
        return Image(out, complete)
    }

    private fun dot(c: Canvas, x: Float, y: Float, color: Int) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = Color.argb(70, Color.red(color), Color.green(color), Color.blue(color)); c.drawCircle(x, y, 34f, p)
        p.color = Color.WHITE; c.drawCircle(x, y, 15f, p)
        p.color = color; c.drawCircle(x, y, 11f, p)
    }

    private fun base(ctx: Context, left: Double, top: Double, z: Int, w: Int, h: Int): Triple<Bitmap, Canvas, Boolean> {
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawColor(Color.rgb(14, 16, 20))
        val wifi = Fetcher.onWifi(ctx)
        var complete = true
        val key = if (BuildConfig.CARTO_KEY.isEmpty()) "" else "?key=" + BuildConfig.CARTO_KEY
        for (tx in (left / 256).toInt()..((left + w) / 256).toInt()) for (ty in (top / 256).toInt()..((top + h) / 256).toInt()) {
            val f = File(dir(ctx), "$z-$tx-$ty.png")
            if (!f.exists() && wifi) get("https://basemaps.cartocdn.com/dark_all/$z/$tx/$ty.png$key")?.let { f.writeBytes(it) }
            val tile = if (f.exists()) BitmapFactory.decodeFile(f.path) else null
            if (tile == null) {
                complete = false
                f.delete()
                continue
            }
            f.setLastModified(System.currentTimeMillis())
            c.drawBitmap(tile, (tx * 256 - left).toFloat(), (ty * 256 - top).toFloat(), null)
        }
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(160, 200, 205, 210); textSize = 16f }
        c.drawText("© OpenStreetMap · © CARTO", 10f, h - 10f, p)
        if (wifi) trim(ctx)
        return Triple(out, c, complete)
    }

    private fun dir(ctx: Context) = File(ctx.filesDir, "mapas").apply { mkdirs() }

    /** Al pasarse del tamaño, se van las que hace más que no se miran. */
    private fun trim(ctx: Context) {
        val files = dir(ctx).listFiles()?.sortedBy { it.lastModified() } ?: return
        var size = files.sumOf { it.length() }
        for (f in files) {
            if (size <= CACHE_MAX) break
            size -= f.length()
            f.delete()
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
}
