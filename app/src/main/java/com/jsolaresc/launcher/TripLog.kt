package com.jsolaresc.launcher

import android.content.Context
import android.location.Location
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Historial de viajes del estéreo: fecha, duración, km, desde y hasta. Se arma solo, con el GPS y
 * sin celular. Al conectarse, las dos apps se pasan sus viajes: el celular completa las direcciones
 * (el estéreo no tiene internet) y cada una suma los que no tenía.
 *
 * El estéreo se apaga de golpe con el auto: el viaje abierto se guarda cada 30 s y se cierra solo
 * cuando pasaron [GAP] sin moverse, aunque sea en el próximo arranque.
 *
 * El recorrido de cada viaje va en un archivo ([Track]) con la fecha de salida como nombre; al del
 * viaje abierto solo se le agrega lo nuevo.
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
    /** Un punto del recorrido cada tantos metros. */
    private const val STEP_M = 15f

    /** Cambió la lista (en cualquier hilo). */
    var onChange: (() -> Unit)? = null

    private fun list(ctx: Context) = ctx.getSharedPreferences("trips", Context.MODE_PRIVATE)
    /** Aparte: se escribe cada 30 s y no hace falta reescribir toda la lista. */
    private fun open(ctx: Context) = ctx.getSharedPreferences("trip_open", Context.MODE_PRIVATE)

    private class Open(var startAt: Long, var endAt: Long, var m: Double, val lat: Double, val lon: Double, var lat2: Double, var lon2: Double) {
        /** El recorrido hasta ahora ([Track]), su último punto y cuánto ya está en el archivo. */
        val route = StringBuilder()
        var rLat = 0
        var rLon = 0
        var written = 0

        fun point(la: Double, lo: Double) {
            Track.append(route, rLat, rLon, Track.e5(la), Track.e5(lo))
            rLat = Track.e5(la)
            rLon = Track.e5(lo)
        }

        fun points() = Track.decode(route.toString()) + doubleArrayOf(lat2, lon2)
    }

    private fun dir(ctx: Context) = File(ctx.filesDir, "recorridos").apply { mkdirs() }
    private fun routeFile(ctx: Context, start: Long) = File(dir(ctx), "$start.txt")
    private fun openRoute(ctx: Context) = File(dir(ctx), "abierto.txt")

    private fun openPoints(ctx: Context) = try { Track.decode(openRoute(ctx).readText()) } catch (e: Exception) { emptyList() }

    private fun writeRoute(ctx: Context, start: Long, pts: List<DoubleArray>) {
        if (pts.size < 3) return
        try { routeFile(ctx, start).writeText(Track.encode(Track.simplify(pts))) } catch (e: Exception) { }
    }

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
            if (o.getDouble("m") / 1000 >= MIN_KM) {
                val pts = openPoints(ctx)
                if (pts.isNotEmpty()) writeRoute(ctx, o.getLong("s"), pts + doubleArrayOf(o.getDouble("lat2"), o.getDouble("lon2")))
                store(
                    ctx, read(ctx) + Entry(o.getLong("s"), o.getLong("e"), o.getDouble("m") / 1000, o.getDouble("lat"), o.getDouble("lon"), o.getDouble("lat2"), o.getDouble("lon2"), null, null)
                )
            }
            openRoute(ctx).delete()
            return
        }
        val shift = mono() - RealTime.now()
        cur = Open(o.getLong("s") + shift, o.getLong("e") + shift, o.getDouble("m"), o.getDouble("lat"), o.getDouble("lon"), o.getDouble("lat2"), o.getDouble("lon2")).also { t ->
            openPoints(ctx).ifEmpty { listOf(doubleArrayOf(t.lat, t.lon)) }.forEach { t.point(it[0], it[1]) }
            // Se reescribe entero la próxima vez: el final pudo quedar cortado.
            openRoute(ctx).delete()
        }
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
        val t = cur ?: Open(now, now, 0.0, from.latitude, from.longitude, 0.0, 0.0).also {
            cur = it
            openRoute(ctx).delete()
            it.point(from.latitude, from.longitude)
        }
        t.m += meters
        t.endAt = now
        t.lat2 = loc.latitude
        t.lon2 = loc.longitude
        val d = FloatArray(1)
        Location.distanceBetween(t.rLat / 1e5, t.rLon / 1e5, t.lat2, t.lon2, d)
        if (d[0] >= STEP_M) t.point(t.lat2, t.lon2)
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
        if (t.written < t.route.length) try {
            openRoute(ctx).appendText(t.route.substring(t.written))
            t.written = t.route.length
        } catch (e: Exception) {
        }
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
        openRoute(ctx).delete()
        if (t.m / 1000 < MIN_KM) return
        val e = entry(t)
        writeRoute(ctx, e.start, t.points())
        store(ctx, read(ctx) + e)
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
        val kept = l.sortedByDescending { it.start }.take(MAX)
        kept.forEach { out.put(it.json()) }
        list(ctx).edit().putString("list", out.toString()).apply()
        // Los recorridos de los viajes que ya no están.
        val ids = kept.mapTo(HashSet()) { it.start }
        dir(ctx).listFiles()?.forEach { f -> f.nameWithoutExtension.toLongOrNull()?.let { if (it !in ids) f.delete() } }
        onChange?.invoke()
    }

    /** El recorrido para dibujar: al menos salida y llegada. */
    @Synchronized
    fun route(ctx: Context, t: Entry): List<DoubleArray> {
        load(ctx)
        cur?.let { if (same(t, entry(it).start, entry(it).end)) return it.points() }
        val pts = try { Track.decode(routeFile(ctx, t.start).readText()) } catch (e: Exception) { emptyList() }
        return if (pts.size > 2) pts else listOf(doubleArrayOf(t.fromLat, t.fromLon), doubleArrayOf(t.toLat, t.toLon))
    }

    // ---------- Con el celular ----------

    /** "r": este lado tiene el recorrido; el otro lo pide si le falta. */
    fun message(ctx: Context): JSONObject = JSONObject().put("t", "trips").put("items", JSONArray().also { a ->
        all(ctx).take(SEND).forEach { a.put(it.json().put("r", if (routeFile(ctx, it.start).exists()) 1 else 0)) }
    })

    fun routeMessage(ctx: Context, start: Long): JSONObject? {
        val t = all(ctx).firstOrNull { it.start == start } ?: return null
        val p = try { routeFile(ctx, start).readText() } catch (e: Exception) { return null }
        return t.json().put("t", "trip_route").put("p", p)
    }

    /** El recorrido que tenía el celular (un viaje que este estéreo no contó). */
    @Synchronized
    fun onRoute(ctx: Context, m: JSONObject) {
        val t = read(ctx).firstOrNull { same(it, m.getLong("s"), m.getLong("e")) } ?: return
        if (!routeFile(ctx, t.start).exists()) writeRoute(ctx, t.start, Track.decode(m.getString("p")))
    }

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
        val ask = JSONArray()
        val items = m.optJSONArray("items") ?: return
        for (i in 0 until items.length()) {
            val o = items.getJSONObject(i)
            if (o.optInt("r") != 1) continue
            val t = mine.firstOrNull { same(it, o.getLong("s"), o.getLong("e")) } ?: continue
            if (!routeFile(ctx, t.start).exists()) ask.put(o.getLong("s"))
        }
        if (ask.length() > 0) PhoneLink.background { PhoneLink.send(JSONObject().put("t", "trip_get").put("ids", ask)) }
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
