package com.jsolaresc.celular

import android.content.Context
import android.location.Geocoder
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/** Lugar compartido desde Google Maps → coordenadas; y el recorrido en auto (OSRM). */
object Route {
    data class Place(val name: String, val lat: Double, val lon: Double)
    data class Path(val polyline: String, val durationSec: Int)

    private val URL_RE = Regex("https?://\\S+")
    private val PLACE_RE = Regex("!3d(-?\\d+\\.\\d+)!4d(-?\\d+\\.\\d+)")
    private val AT_RE = Regex("@(-?\\d+\\.\\d+),(-?\\d+\\.\\d+)")
    private val Q_RE = Regex("[?&](?:q|query|ll|destination|daddr)=(-?\\d+\\.\\d+)(?:,|%2C)\\s*(-?\\d+\\.\\d+)")

    /** Texto compartido por Maps: "Nombre\nDirección\nhttps://maps.app.goo.gl/…" (o solo el link). */
    fun resolve(ctx: Context, shared: String): Place? {
        val link = URL_RE.find(shared)?.value
        val name = shared.replace(URL_RE, "").lines().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: "Destino"
        if (link != null) {
            var url: String = link
            for (i in 0 until 6) {
                coords(url)?.let { return Place(name, it.first, it.second) }
                val conn = URL(url).openConnection() as HttpURLConnection
                conn.instanceFollowRedirects = false
                conn.connectTimeout = 8000
                conn.readTimeout = 8000
                conn.setRequestProperty("User-Agent", "Mozilla/5.0")
                val next = conn.getHeaderField("Location")
                if (next == null) {
                    // Sin más redirecciones: a veces las coordenadas están en la página.
                    val body = try { conn.inputStream.bufferedReader().use { it.readText().take(400_000) } } catch (e: Exception) { "" }
                    coords(body)?.let { return Place(name, it.first, it.second) }
                    break
                }
                url = if (next.startsWith("http")) next else URL(URL(url), next).toString()
            }
            // Dirección en el link (?q=Av.+…): con el geocodificador del celular.
            Regex("[?&]q=([^&]+)").find(url)?.groupValues?.get(1)?.let { q ->
                geocode(ctx, java.net.URLDecoder.decode(q, "UTF-8"))?.let { return Place(name, it.first, it.second) }
            }
        }
        val text = shared.replace(URL_RE, " ").trim()
        return geocode(ctx, text)?.let { Place(name, it.first, it.second) }
    }

    private fun coords(s: String): Pair<Double, Double>? {
        val m = PLACE_RE.find(s) ?: Q_RE.find(s) ?: AT_RE.find(s) ?: return null
        val lat = m.groupValues[1].toDouble()
        val lon = m.groupValues[2].toDouble()
        return if (lat in -90.0..90.0 && lon in -180.0..180.0) lat to lon else null
    }

    /** Coordenadas de una dirección, con el geocodificador del celular. */
    fun find(ctx: Context, q: String) = geocode(ctx, q)?.let { SavedRoute.Pt(it.first, it.second) }

    @Suppress("DEPRECATION")
    private fun geocode(ctx: Context, q: String): Pair<Double, Double>? = try {
        if (q.isBlank()) null
        else Geocoder(ctx, Locale("es", "AR")).getFromLocationName(q, 1)?.firstOrNull()?.let { it.latitude to it.longitude }
    } catch (e: Exception) {
        null
    }

    /** Recorrido en auto con OSRM (servidor público, sin cuenta), pasando por [via]. */
    fun drive(fromLat: Double, fromLon: Double, toLat: Double, toLon: Double, bearing: Double = -1.0, via: List<SavedRoute.Pt> = emptyList()): Path? {
        val b = if (bearing >= 0) "&bearings=${bearing.toInt()},45;" + ";".repeat(via.size) else ""
        val mid = via.joinToString("") { String.format(Locale.US, "%.6f,%.6f;", it.lon, it.lat) }
        val u = String.format(
            Locale.US, "https://router.project-osrm.org/route/v1/driving/%.6f,%.6f;%s%.6f,%.6f?overview=full&geometries=polyline%s",
            fromLon, fromLat, mid, toLon, toLat, b
        )
        return try {
            val conn = URL(u).openConnection() as HttpURLConnection
            conn.connectTimeout = 10000
            conn.readTimeout = 15000
            conn.setRequestProperty("User-Agent", "B180-celular (github.com/jsolaresc/launcher-b180)")
            // Ninguna calle va para ese lado justo ahí: sin el rumbo.
            if (conn.responseCode == 400 && bearing >= 0) return drive(fromLat, fromLon, toLat, toLon, -1.0, via)
            if (conn.responseCode != 200) return null
            val r = JSONObject(conn.inputStream.bufferedReader().use { it.readText() }).getJSONArray("routes").getJSONObject(0)
            Path(r.getString("geometry"), r.getDouble("duration").toInt())
        } catch (e: Exception) {
            null
        }
    }
}
