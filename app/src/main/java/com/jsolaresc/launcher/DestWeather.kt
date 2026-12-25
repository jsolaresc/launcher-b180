package com.jsolaresc.launcher

import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/** Cómo va a estar el tiempo en el destino a la hora de llegada (Open-Meteo, por hora). */
object DestWeather {
    data class Forecast(val name: String, val lat: Double, val lon: Double, val arriveAt: Long, val temp: Int, val rainChance: Int, val iconRes: Int)

    var current: Forecast? = null
        private set
    var onChange: (() -> Unit)? = null

    private val executor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    /** Solo para las capturas. */
    fun demo(name: String, arriveAt: Long) {
        current = Forecast(name, 0.0, 0.0, arriveAt, 24, 30, R.drawable.ic_cloud)
        onChange?.invoke()
    }

    fun clear() {
        if (current == null) return
        current = null
        onChange?.invoke()
    }

    /** [arriveAt]: hora real (RealTime) estimada de llegada. */
    fun fetch(name: String, lat: Double, lon: Double, arriveAt: Long) {
        executor.execute {
            try {
                val url = String.format(
                    Locale.US,
                    "https://api.open-meteo.com/v1/forecast?latitude=%.3f&longitude=%.3f&hourly=temperature_2m,weather_code,precipitation_probability&forecast_days=2&timezone=UTC",
                    lat, lon
                )
                val conn = URL(url).openConnection() as HttpURLConnection
                conn.connectTimeout = 6000
                conn.readTimeout = 8000
                if (conn.responseCode != 200) return@execute
                val h = JSONObject(conn.inputStream.bufferedReader().use { it.readText() }).getJSONObject("hourly")
                val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:00", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
                val want = fmt.format(Date(arriveAt + 30 * 60_000L)) // hora más cercana
                val times = h.getJSONArray("time")
                var i = (0 until times.length()).firstOrNull { times.getString(it) == want } ?: return@execute
                val code = h.getJSONArray("weather_code").optInt(i, 3)
                val rain = h.getJSONArray("precipitation_probability").optInt(i, 0)
                val temp = h.getJSONArray("temperature_2m").optDouble(i, 0.0).roundToInt()
                val icon = when {
                    rain >= 50 || code in 51..67 || code in 80..82 || code in 95..99 -> R.drawable.ic_rain
                    code == 0 || code == 1 -> R.drawable.ic_sun
                    else -> R.drawable.ic_cloud
                }
                main.post {
                    current = Forecast(name, lat, lon, arriveAt, temp, rain, icon)
                    onChange?.invoke()
                }
            } catch (e: Exception) {
            }
        }
    }
}
