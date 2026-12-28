package com.jsolaresc.launcher

import android.content.Context
import android.location.Location
import android.provider.Settings
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Kilómetros por GPS: el viaje actual (desde que se prendió el estéreo), el día y el total
 * (para el aviso de service). Los tiempos son de reloj monótono: la fecha del estéreo salta.
 */
object Trip {
    data class Totals(val meters: Double, val movingSec: Long, val maxKmh: Int) {
        val km get() = meters / 1000.0
        val avgKmh get() = if (movingSec > 30) (meters / movingSec * 3.6).toInt() else 0
    }

    private fun p(ctx: Context) = ctx.getSharedPreferences("trip", Context.MODE_PRIVATE)
    private var prev: Location? = null
    private var lastSave = 0L

    // En memoria; se guardan cada 30 s.
    private var loaded = false
    private var tripM = 0.0
    private var tripS = 0.0
    private var tripMax = 0
    private var dayKey = ""
    private var dayM = 0.0
    private var dayS = 0.0
    private var totalM = 0.0

    private fun bootCount(ctx: Context) = try {
        Settings.Global.getInt(ctx.contentResolver, Settings.Global.BOOT_COUNT)
    } catch (e: Exception) {
        -1
    }

    private fun today() = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(RealTime.date())

    private fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        val sp = p(ctx)
        totalM = sp.getFloat("total_m", 0f).toDouble()
        // Viaje nuevo cada vez que arranca el estéreo.
        if (sp.getInt("boot", -2) == bootCount(ctx)) {
            tripM = sp.getFloat("trip_m", 0f).toDouble()
            tripS = sp.getFloat("trip_s", 0f).toDouble()
            tripMax = sp.getInt("trip_max", 0)
        }
        dayKey = sp.getString("day", "") ?: ""
        dayM = sp.getFloat("day_m", 0f).toDouble()
        dayS = sp.getFloat("day_s", 0f).toDouble()
    }

    /** Después de restaurar una copia: se vuelve a leer de disco. */
    fun reload() {
        loaded = false
        prev = null
    }

    fun save(ctx: Context) {
        if (!loaded) return
        TripLog.save(ctx)
        p(ctx).edit()
            .putFloat("total_m", totalM.toFloat())
            .putInt("boot", bootCount(ctx))
            .putFloat("trip_m", tripM.toFloat()).putFloat("trip_s", tripS.toFloat()).putInt("trip_max", tripMax)
            .putString("day", dayKey).putFloat("day_m", dayM.toFloat()).putFloat("day_s", dayS.toFloat())
            .apply()
    }

    /** Cada posición GPS. Descarta saltos, posiciones malas y el temblor del GPS parado. */
    fun onFix(ctx: Context, loc: Location) {
        load(ctx)
        if (loc.provider != android.location.LocationManager.GPS_PROVIDER || loc.accuracy > 25f) return
        val last = prev
        prev = loc
        if (last == null) return
        val dt = (loc.elapsedRealtimeNanos - last.elapsedRealtimeNanos) / 1e9
        if (dt <= 0 || dt > 10) return
        val d = last.distanceTo(loc).toDouble()
        if (d / dt > 70) return // más de 250 km/h: salto del GPS
        val speed = if (loc.hasSpeed()) loc.speed.toDouble() else d / dt
        if (speed < 1.2 && d < 6) return // parado
        val now = today()
        if (now != dayKey) {
            dayKey = now
            dayM = 0.0
            dayS = 0.0
        }
        tripM += d; dayM += d; totalM += d
        tripS += dt; dayS += dt
        tripMax = maxOf(tripMax, (speed * 3.6).toInt())
        TripLog.onMove(ctx, last, loc, d)
        val t = android.os.SystemClock.elapsedRealtime()
        if (t - lastSave > 30_000) {
            lastSave = t
            save(ctx)
        }
    }

    fun trip(ctx: Context): Totals {
        load(ctx); return Totals(tripM, tripS.toLong(), tripMax)
    }

    fun day(ctx: Context): Totals {
        load(ctx); return if (dayKey == today()) Totals(dayM, dayS.toLong(), 0) else Totals(0.0, 0, 0)
    }

    fun totalKm(ctx: Context): Double {
        load(ctx); return totalM / 1000.0
    }

    // ---------- Service ----------

    const val EVERY_MIN = 5_000
    const val EVERY_MAX = 30_000

    fun serviceEveryKm(ctx: Context) = p(ctx).getInt("service_every_km", 10_000)

    /** Km recorridos desde el último service (contados por el launcher). */
    fun kmSinceService(ctx: Context) = totalKm(ctx) - p(ctx).getFloat("service_at_km", 0f)

    /** Lo que falta; negativo si ya se pasó. */
    fun kmToService(ctx: Context) = serviceEveryKm(ctx) - kmSinceService(ctx)

    /** Cada cuánto y cuánto falta (lo que dice el tablero o el taller). */
    fun setService(ctx: Context, every: Int, left: Double) = setServiceAt(ctx, every, totalKm(ctx) - (every - left))

    /** [at]: en qué km del total contado se hizo el último. */
    private fun setServiceAt(ctx: Context, every: Int, at: Double) = p(ctx).edit()
        .putInt("service_every_km", every.coerceIn(1_000, 50_000)).putFloat("service_at_km", at.toFloat())
        .putInt("service_warned_boot", -1).apply()

    /** Editado en el celular; se le confirma con el mismo número en [carStats]. */
    fun setServiceFromPhone(ctx: Context, every: Int, at: Double, id: Long) {
        setServiceAt(ctx, every, at)
        p(ctx).edit().putLong("service_ack", id).apply()
    }

    fun serviceDone(ctx: Context) = setServiceAt(ctx, serviceEveryKm(ctx), totalKm(ctx))

    /** Hay que avisar del service (una vez por encendido). */
    fun shouldWarnService(ctx: Context): Boolean {
        if (kmSinceService(ctx) < serviceEveryKm(ctx)) return false
        val boot = bootCount(ctx)
        if (p(ctx).getInt("service_warned_boot", -2) == boot) return false
        p(ctx).edit().putInt("service_warned_boot", boot).apply()
        return true
    }

    /** Para la app del celular: km del service, total, hoy y este viaje. */
    fun carStats(ctx: Context): org.json.JSONObject = org.json.JSONObject().put("t", "car")
        .put("total", totalKm(ctx)).put("since", kmSinceService(ctx)).put("every", serviceEveryKm(ctx))
        .put("day", day(ctx).km).put("trip", trip(ctx).km).put("at", RealTime.now())
        .put("ack", p(ctx).getLong("service_ack", 0L))

    fun format(t: Totals): String {
        val min = t.movingSec / 60
        val time = if (min >= 60) "${min / 60} h ${min % 60} min" else "$min min"
        val km = String.format(Locale("es", "AR"), "%.1f km", t.km)
        val parts = mutableListOf(km, time)
        if (t.avgKmh > 0) parts.add("promedio ${t.avgKmh} km/h")
        if (t.maxKmh > 0) parts.add("máxima ${t.maxKmh} km/h")
        return parts.joinToString(" · ")
    }
}
