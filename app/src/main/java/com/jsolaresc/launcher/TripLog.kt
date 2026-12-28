package com.jsolaresc.launcher

import android.content.Context
import android.location.Location
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject

/**
 * Historial de viajes del estéreo: fecha, duración, km, desde y hasta. Se arma solo, con el GPS y
 * sin celular. Al conectarse, las dos apps se pasan sus viajes: el celular completa las direcciones
 * (el estéreo no tiene internet) y cada una suma los que no tenía.
 *
 * El estéreo se apaga de golpe con el auto: el viaje abierto se guarda cada 30 s y se cierra solo
 * cuando pasaron [GAP] sin moverse, aunque sea en el próximo arranque.
 */
object TripLog {
    data class Entry(
        val start: Long, val end: Long, val km: Double,
        val fromLat: Double, val fromLon: Double, val toLat: Double, val toLon: Double,
        val from: String?, val to: String?
    ) {
        val minutes get() = ((end - start) / 60_000L).coerceAtLeast(1)

        fun json(): JSONObject = JSONObject().put("s", start).put("e", end).put("km", Math.round(km * 100) / 100.0)
            .put("a", JSONArray().put(r5(fromLat)).put(r5(fromLon))).put("b", JSONArray().put(r5(toLat)).put(r5(toLon)))
            .apply { from?.let { put("from", it) }; to?.let { put("to", it) } }
    }

    /** Más que esto sin moverse es otro viaje (igual que en la app del celular). */
    const val GAP = 10 * 60_000L
    private const val MIN_KM = 0.3
    private const val MAX = 200
    private const val SEND = 100

    /** Cambió la lista (en cualquier hilo). */
    var onChange: (() -> Unit)? = null

    private fun list(ctx: Context) = ctx.getSharedPreferences("trips", Context.MODE_PRIVATE)
    /** Aparte: se escribe cada 30 s y no hace falta reescribir toda la lista. */
    private fun open(ctx: Context) = ctx.getSharedPreferences("trip_open", Context.MODE_PRIVATE)

    private class Open(var startAt: Long, var endAt: Long, var m: Double, val lat: Double, val lon: Double, var lat2: Double, var lon2: Double)

    // Los tiempos del viaje abierto son del reloj monótono: la fecha del estéreo se corrige en marcha.
    private var cur: Open? = null
    private var loaded = false
    private var savedAt = 0L

    private fun r5(v: Double) = Math.round(v * 1e5) / 1e5
    private fun mono() = SystemClock.elapsedRealtime()

    private fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        val o = try { JSONObject(open(ctx).getString("t", null) ?: return) } catch (e: Exception) { return }
        val idle = RealTime.now() - o.getLong("e")
        if (idle !in -60_000..GAP) {
            // Quedó del encendido anterior: va con las fechas que se guardaron en marcha.
            open(ctx).edit().clear().apply()
            if (o.getDouble("m") / 1000 >= MIN_KM) store(
                ctx, read(ctx) + Entry(o.getLong("s"), o.getLong("e"), o.getDouble("m") / 1000, o.getDouble("lat"), o.getDouble("lon"), o.getDouble("lat2"), o.getDouble("lon2"), null, null)
            )
            return
        }
        val shift = mono() - RealTime.now()
        cur = Open(o.getLong("s") + shift, o.getLong("e") + shift, o.getDouble("m"), o.getDouble("lat"), o.getDouble("lon"), o.getDouble("lat2"), o.getDouble("lon2"))
    }

    @Synchronized
    fun reload() {
        loaded = false
        cur = null
    }

    /** El auto se movió [meters] y está en [loc]; [from]: la posición anterior. */
    @Synchronized
    fun onMove(ctx: Context, from: Location, loc: Location, meters: Double) {
        load(ctx)
        closeIfOld(ctx)
        val now = mono()
        val t = cur ?: Open(now, now, 0.0, from.latitude, from.longitude, 0.0, 0.0).also { cur = it }
        t.m += meters
        t.endAt = now
        t.lat2 = loc.latitude
        t.lon2 = loc.longitude
        if (now - savedAt > 30_000) save(ctx)
    }

    @Synchronized
    fun save(ctx: Context) {
        val t = cur ?: return
        savedAt = mono()
        val shift = RealTime.now() - savedAt
        open(ctx).edit().putString(
            "t", JSONObject().put("s", t.startAt + shift).put("e", t.endAt + shift).put("m", t.m)
                .put("lat", t.lat).put("lon", t.lon).put("lat2", t.lat2).put("lon2", t.lon2).toString()
        ).apply()
    }

    private fun entry(t: Open): Entry {
        val shift = RealTime.now() - mono()
        return Entry(t.startAt + shift, t.endAt + shift, t.m / 1000, t.lat, t.lon, t.lat2, t.lon2, null, null)
    }

    /** Cierra el viaje abierto si hace rato que no se mueve. */
    private fun closeIfOld(ctx: Context) {
        val t = cur ?: return
        val idle = mono() - t.endAt
        if (idle <= GAP) return
        cur = null
        open(ctx).edit().clear().apply()
        if (t.m / 1000 < MIN_KM) return
        store(ctx, read(ctx) + entry(t))
    }

    /** El que está en curso (si ya se movió algo). */
    @Synchronized
    fun current(ctx: Context): Entry? {
        load(ctx)
        closeIfOld(ctx)
        return cur?.takeIf { it.m / 1000 >= MIN_KM }?.let { entry(it) }
    }

    /** Los terminados, del más nuevo al más viejo. */
    @Synchronized
    fun all(ctx: Context): List<Entry> {
        load(ctx)
        closeIfOld(ctx)
        return read(ctx)
    }

    private fun parse(a: JSONArray) = (0 until a.length()).mapNotNull {
        try {
            val o = a.getJSONObject(it)
            val p = o.getJSONArray("a")
            val q = o.getJSONArray("b")
            Entry(
                o.getLong("s"), o.getLong("e"), o.getDouble("km"), p.getDouble(0), p.getDouble(1), q.getDouble(0), q.getDouble(1),
                o.optString("from").ifBlank { null }, o.optString("to").ifBlank { null }
            )
        } catch (e: Exception) {
            null
        }
    }

    private fun read(ctx: Context): List<Entry> = try {
        parse(JSONArray(list(ctx).getString("list", null) ?: "[]"))
    } catch (e: Exception) {
        emptyList()
    }

    private fun store(ctx: Context, l: List<Entry>) {
        val out = JSONArray()
        l.sortedByDescending { it.start }.take(MAX).forEach { out.put(it.json()) }
        list(ctx).edit().putString("list", out.toString()).apply()
        onChange?.invoke()
    }

    // ---------- Con el celular ----------

    fun message(ctx: Context): JSONObject = JSONObject().put("t", "trips")
        .put("items", JSONArray().also { a -> all(ctx).take(SEND).forEach { a.put(it.json()) } })

    /** Se pisan en el tiempo: es el mismo viaje, visto por las dos apps. */
    private fun same(a: Entry, s: Long, e: Long) = a.start < e && s < a.end

    private fun near(lat: Double, lon: Double, lat2: Double, lon2: Double): Boolean {
        val d = FloatArray(1)
        Location.distanceBetween(lat, lon, lat2, lon2, d)
        return d[0] < 300
    }

    /** Los viajes del celular: direcciones para los de acá, los que faltan y los que se borraron allá. */
    @Synchronized
    fun fromPhone(ctx: Context, m: JSONObject) {
        load(ctx)
        val mine = read(ctx).toMutableList()
        val before = mine.toList()
        m.optJSONArray("del")?.let { d ->
            for (i in 0 until d.length()) d.getJSONArray(i).let { r -> mine.removeAll { same(it, r.getLong(0), r.getLong(1)) } }
        }
        val now = current(ctx)
        for (t in parse(m.optJSONArray("items") ?: JSONArray())) {
            if (now != null && same(now, t.start, t.end)) continue
            val i = mine.indexOfFirst { same(it, t.start, t.end) }
            if (i < 0) {
                mine.add(t)
                continue
            }
            // El celular pudo conectarse con el viaje empezado: la dirección vale solo si es el mismo lugar.
            val o = mine[i]
            mine[i] = o.copy(
                from = t.from?.takeIf { near(o.fromLat, o.fromLon, t.fromLat, t.fromLon) } ?: o.from,
                to = t.to?.takeIf { near(o.toLat, o.toLon, t.toLat, t.toLon) } ?: o.to
            )
        }
        if (mine != before) store(ctx, mine)
    }

    // ---------- Para mostrar ----------

    /** Un destino rápido si queda ahí; si no, la dirección del celular; si no, la calle del mapa sin conexión. */
    private fun place(ctx: Context, places: List<Place>, lat: Double, lon: Double, address: String?): String =
        places.firstOrNull { near(it.lat, it.lon, lat, lon) }?.name
            ?: address?.substringBefore(",")
            ?: try { Roads.best(ctx, lat, lon, null)?.name } catch (e: Exception) { null }
            ?: "?"

    fun title(ctx: Context, places: List<Place>, t: Entry): String {
        val a = place(ctx, places, t.fromLat, t.fromLon, t.from)
        val b = place(ctx, places, t.toLat, t.toLon, t.to)
        return if (a == "?" && b == "?") ctx.getString(R.string.trip_unnamed) else ctx.getString(R.string.trip_from_to, a, b)
    }
}
