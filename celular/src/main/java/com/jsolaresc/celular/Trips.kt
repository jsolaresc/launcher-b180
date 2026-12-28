package com.jsolaresc.celular

import android.content.Context
import android.content.Intent
import android.location.Location
import android.os.Bundle
import android.text.format.DateUtils
import android.widget.ImageView
import android.widget.LinearLayout
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Historial de viajes: se arma con las posiciones que manda el auto mientras está conectado (y las
 * del celular mientras el GPS del estéreo engancha). Un archivo por viaje. El estéreo lleva el suyo:
 * al conectar se completan entre los dos (acá se suman los que se hicieron sin el celular, y allá van
 * las direcciones y lo que se borró).
 */
object Trips {
    data class Trip(val id: Long, val end: Long, val km: Double, val pts: List<DoubleArray>, val from: String?, val to: String?) {
        val minutes get() = ((end - id) / 60_000L).coerceAtLeast(1)
    }

    /** Más que esto sin moverse es otro viaje. */
    private const val GAP = 10 * 60_000L
    private const val MIN_KM = 0.3

    private val work = Executors.newSingleThreadExecutor()
    private var cur: JSONObject? = null
    private var loaded = false
    private var savedAt = 0L

    private fun dir(ctx: Context) = File(ctx.filesDir, "viajes").apply { mkdirs() }
    private fun curFile(ctx: Context) = File(ctx.filesDir, "viaje-actual.json")

    private fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        cur = try { JSONObject(curFile(ctx).readText()) } catch (e: Exception) { null }
    }

    fun onPoint(ctx: Context, lat: Double, lon: Double, now: Long = System.currentTimeMillis()) = run(ctx) { app ->
        load(app)
        if (lat == 0.0 && lon == 0.0) return@run
        cur?.let { if (now - it.getLong("end") > GAP) close(app) }
        val t = cur ?: JSONObject().put("start", now).put("end", now).put("m", 0.0).put("pts", JSONArray().put(pt(lat, lon))).also { cur = it }
        val pts = t.getJSONArray("pts")
        val last = pts.getJSONArray(pts.length() - 1)
        val d = FloatArray(1)
        Location.distanceBetween(last.getDouble(0), last.getDouble(1), lat, lon, d)
        if (d[0] < 20) {
            // Todavía parado en el lugar de salida: el viaje empieza cuando se mueve.
            if (pts.length() == 1) t.put("start", now).put("end", now)
            return@run
        }
        pts.put(pt(lat, lon))
        t.put("m", t.getDouble("m") + d[0]).put("end", now)
        if (now - savedAt > 30_000) {
            savedAt = now
            curFile(app).writeText(t.toString())
        }
    }

    /** Km totales que cuenta el estéreo: más exactos que sumar puntos cada 5 s. */
    fun onTotal(ctx: Context, km: Double) = run(ctx) { app ->
        load(app)
        val t = cur ?: return@run
        if (!t.has("km0")) t.put("km0", km)
        t.put("km1", km)
    }

    /** Se apagó el auto. */
    fun finish(ctx: Context) = run(ctx) { app -> load(app); close(app); Link.refresh() }

    /** Quedó uno abierto (el celular se apagó o Android cerró la app). */
    fun closeStale(ctx: Context) = run(ctx) { app ->
        load(app)
        val t = cur ?: return@run
        if (!Link.connected && System.currentTimeMillis() - t.getLong("end") > GAP) {
            close(app)
            Link.refresh()
        }
    }

    private fun run(ctx: Context, f: (Context) -> Unit) {
        val app = ctx.applicationContext
        work.execute { try { f(app) } catch (e: Exception) {} }
    }

    private fun pt(lat: Double, lon: Double) = JSONArray().put(Math.round(lat * 1e5) / 1e5).put(Math.round(lon * 1e5) / 1e5)

    private fun close(ctx: Context) {
        val t = cur ?: return
        cur = null
        curFile(ctx).delete()
        val km = maxOf(t.getDouble("m") / 1000, t.optDouble("km1", 0.0) - t.optDouble("km0", 0.0))
        val pts = t.getJSONArray("pts")
        if (km < MIN_KM || pts.length() < 2) return
        val o = JSONObject().put("start", t.getLong("start")).put("end", t.getLong("end")).put("km", km).put("pts", pts)
        names(ctx, o)
        File(dir(ctx), "${t.getLong("start")}.json").writeText(o.toString())
    }

    /** Desde y hasta, con el buscador de direcciones de Android (necesita internet). */
    private fun names(ctx: Context, o: JSONObject): Boolean {
        val pts = o.getJSONArray("pts")
        var changed = false
        for ((k, p) in listOf("from" to pts.getJSONArray(0), "to" to pts.getJSONArray(pts.length() - 1))) {
            if (o.has(k)) continue
            Parking.address(ctx, p.getDouble(0), p.getDouble(1))?.let { o.put(k, it); changed = true }
        }
        return changed
    }

    private fun read(f: File): Trip? = try {
        val o = JSONObject(f.readText())
        val a = o.getJSONArray("pts")
        Trip(
            o.getLong("start"), o.getLong("end"), o.getDouble("km"),
            (0 until a.length()).map { i -> a.getJSONArray(i).let { doubleArrayOf(it.getDouble(0), it.getDouble(1)) } },
            o.optString("from").ifBlank { null }, o.optString("to").ifBlank { null }
        )
    } catch (e: Exception) {
        null
    }

    private var cache: Pair<Long, List<Trip>>? = null

    fun all(ctx: Context): List<Trip> {
        val files = dir(ctx).listFiles() ?: emptyArray()
        val sig = files.sumOf { it.lastModified() + it.name.hashCode() } + files.size
        cache?.let { if (it.first == sig) return it.second }
        return files.mapNotNull { read(it) }.sortedByDescending { it.id }.also { cache = sig to it }
    }

    fun one(ctx: Context, id: Long) = read(File(dir(ctx), "$id.json"))

    fun delete(ctx: Context, id: Long) {
        one(ctx, id)?.let { t ->
            val d = JSONArray().put(JSONArray().put(t.id).put(t.end))
            deleted(ctx).let { old -> for (i in 0 until minOf(old.length(), 99)) d.put(old.getJSONArray(i)) }
            p(ctx).edit().putString("borrados", d.toString()).apply()
        }
        File(dir(ctx), "$id.json").delete()
        run(ctx) { send(it) }
    }

    // ---------- Con el estéreo ----------

    private fun p(ctx: Context) = ctx.getSharedPreferences("viajes", Context.MODE_PRIVATE)

    /** Los borrados acá (desde, hasta): el estéreo los saca y no vuelven. */
    private fun deleted(ctx: Context) = try { JSONArray(p(ctx).getString("borrados", null) ?: "[]") } catch (e: Exception) { JSONArray() }

    /**
     * Los viajes que contó el estéreo: se suman los que se hicieron sin este celular. El recorrido se
     * pide aparte: el de esos, y el de los que acá quedaron a medias (el celular se conectó más tarde).
     */
    fun onStereo(ctx: Context, items: JSONArray) = run(ctx) { app ->
        load(app)
        val mine = all(app)
        val skip = busy(app)
        val ask = JSONArray()
        var n = 0
        for (i in 0 until items.length()) {
            val o = items.getJSONObject(i)
            val s = o.getLong("s")
            val e = o.getLong("e")
            if (skip.any { s < it.second && it.first < e }) continue
            val same = mine.filter { s < it.end && it.id < e }
            if (same.isEmpty()) {
                val t = JSONObject().put("start", s).put("end", e).put("km", o.getDouble("km"))
                    .put("pts", JSONArray().put(o.getJSONArray("a")).put(o.getJSONArray("b")))
                File(dir(app), "$s.json").writeText(t.toString())
                n++
            }
            if (o.optInt("r") == 1 && (same.all { it.pts.size < 3 } || o.getDouble("km") > same.sumOf { it.km } * 1.1 + 0.3)) ask.put(s)
        }
        send(app)
        if (ask.length() > 0) Link.send(JSONObject().put("t", "trip_get").put("ids", ask))
        if (n > 0) {
            Link.refresh()
            fillNames(app)
        }
    }

    /** Lo que no se toca con lo que manda el estéreo: el viaje en curso y los borrados. */
    private fun busy(ctx: Context): List<Pair<Long, Long>> {
        val del = deleted(ctx)
        return listOfNotNull(cur?.let { it.getLong("start") to it.getLong("end") }) +
            (0 until del.length()).map { i -> del.getJSONArray(i).let { it.getLong(0) to it.getLong(1) } }
    }

    /** Un viaje del estéreo con su recorrido: reemplaza a lo que había acá de ese rato. */
    fun onRoute(ctx: Context, m: JSONObject) = run(ctx) { app ->
        load(app)
        val s = m.getLong("s")
        val e = m.getLong("e")
        val pts = Track.decode(m.getString("p"))
        if (pts.size < 3 || busy(app).any { s < it.second && it.first < e }) return@run
        val o = JSONObject().put("start", s).put("end", e).put("km", m.getDouble("km"))
            .put("pts", JSONArray().also { a -> pts.forEach { a.put(pt(it[0], it[1])) } })
        val old = all(app).filter { s < it.end && it.id < e }.sortedBy { it.id }
        fun near(a: DoubleArray, b: DoubleArray) = FloatArray(1).also { Location.distanceBetween(a[0], a[1], b[0], b[1], it) }[0] < 300
        old.firstOrNull()?.let { t -> if (t.from != null && near(t.pts.first(), pts.first())) o.put("from", t.from) }
        old.lastOrNull()?.let { t -> if (t.to != null && near(t.pts.last(), pts.last())) o.put("to", t.to) }
        File(dir(app), "$s.json").writeText(o.toString())
        old.forEach { if (it.id != s) File(dir(app), "${it.id}.json").delete() }
        Link.refresh()
        fillNames(app)
    }

    /** Los recorridos que le faltan al estéreo. */
    fun sendRoutes(ctx: Context, ids: JSONArray) = run(ctx) { app ->
        for (i in 0 until ids.length()) {
            val t = one(app, ids.getLong(i)) ?: continue
            Link.send(
                JSONObject().put("t", "trip_route").put("s", t.id).put("e", t.end).put("km", t.km)
                    .put("p", Track.encode(Track.simplify(t.pts)))
            )
        }
    }

    /** Con Wi-Fi: deja bajado el mapa de los últimos viajes, para verlos después sin gastar datos. */
    fun prepareMaps(ctx: Context) = run(ctx) { app ->
        for (t in all(app).take(20)) if (Fetcher.onWifi(app)) StaticMap.track(app, t.pts)
    }

    private fun send(ctx: Context) {
        if (!Link.connected) return
        val a = JSONArray()
        for (t in all(ctx).take(100)) a.put(
            JSONObject().put("s", t.id).put("e", t.end).put("km", Math.round(t.km * 100) / 100.0)
                .put("a", pt(t.pts.first()[0], t.pts.first()[1])).put("b", pt(t.pts.last()[0], t.pts.last()[1]))
                .put("from", t.from.orEmpty()).put("to", t.to.orEmpty()).put("r", if (t.pts.size > 2) 1 else 0)
        )
        Link.send(JSONObject().put("t", "trips_set").put("items", a).put("del", deleted(ctx)))
    }

    /** Los viajes que terminaron sin internet: se completa la dirección. */
    fun fillNames(ctx: Context) = run(ctx) { app ->
        var n = 0
        for (f in dir(app).listFiles()?.sortedByDescending { it.name } ?: emptyList()) {
            if (n >= 20) break
            val o = JSONObject(f.readText())
            if (o.has("from") && o.has("to")) continue
            if (!names(app, o)) break
            f.writeText(o.toString())
            n++
        }
        if (n > 0) {
            Link.refresh()
            send(app)
        }
    }

    fun km(v: Double) = String.format(Locale("es", "AR"), if (v < 100) "%.1f km" else "%,.0f km", v)
    fun time(min: Long) = if (min >= 60) "${min / 60} h ${min % 60} min" else "$min min"
    /** El destino rápido si queda ahí («Casa»); si no, la dirección. */
    fun title(ctx: Context, t: Trip): String {
        val places = QuickPlaces.list(ctx).orEmpty()
        fun name(p: DoubleArray, address: String?): String? {
            val d = FloatArray(1)
            return places.firstOrNull { Location.distanceBetween(it.lat, it.lon, p[0], p[1], d); d[0] < 300 }?.name ?: address?.substringBefore(",")
        }
        val a = name(t.pts.first(), t.from)
        val b = name(t.pts.last(), t.to)
        return if (a == null && b == null) "Viaje" else "${a ?: "?"} a ${b ?: "?"}"
    }

    fun whenText(ctx: Context, t: Trip): String =
        DateUtils.formatDateTime(ctx, t.id, DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_WEEKDAY or DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_NO_YEAR) + " · ${time(t.minutes)}"
}

class TripsActivity : Page() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setup("Viajes")
        Trips.closeStale(this)
        Trips.fillNames(this)
    }

    override fun render() {
        body.removeAllViews()
        val all = Trips.all(this)
        if (all.isEmpty()) {
            note("Los viajes se guardan solos. Aparecen al conectar el celular con el auto.")
            return
        }
        val month = SimpleDateFormat("MMMM yyyy", Locale("es", "AR"))
        for ((name, trips) in all.groupBy { month.format(Date(it.id)) }) {
            note("${name.replaceFirstChar { it.uppercase() }} · ${if (trips.size == 1) "1 viaje" else "${trips.size} viajes"} · ${Trips.km(trips.sumOf { it.km })} · ${Trips.time(trips.sumOf { it.minutes })}")
            for (t in trips) row(
                Trips.title(this, t),
                Trips.whenText(this, t),
                Trips.km(t.km)
            ) { startActivity(Intent(this, TripActivity::class.java).putExtra("id", t.id)) }
        }
    }
}

class TripActivity : Page() {
    private val work = Executors.newSingleThreadExecutor()
    private var map: StaticMap.Image? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setup("Viaje")
        val t = Trips.one(this, intent.getLongExtra("id", 0)) ?: return finish()
        work.execute {
            val b = try { StaticMap.track(this, t.pts) } catch (e: Exception) { null }
            runOnUiThread { map = b; if (!isFinishing) render() }
        }
    }

    override fun render() {
        val t = Trips.one(this, intent.getLongExtra("id", 0)) ?: return
        body.removeAllViews()
        body.addView(ImageView(this).apply {
            setImageBitmap(map?.bitmap)
            setBackgroundColor(getColor(R.color.card))
            scaleType = ImageView.ScaleType.CENTER_CROP
            contentDescription = "Recorrido del viaje"
        }, LinearLayout.LayoutParams(-1, px(320)))
        if (map?.complete == false) note("El mapa se baja con Wi-Fi.")
        val f = DateUtils.FORMAT_SHOW_TIME
        row("Salida", t.from, DateUtils.formatDateTime(this, t.id, f))
        row("Llegada", t.to, DateUtils.formatDateTime(this, t.end, f))
        row("Distancia", null, Trips.km(t.km))
        row("Tiempo", null, Trips.time(t.minutes))
        row("Velocidad promedio", null, "${(t.km / (t.minutes / 60.0)).toInt()} km/h")
        button("Borrar viaje") {
            Ui.dialog(this).setTitle("¿Borrar este viaje?").setPositiveButton("Borrar") { _, _ -> Trips.delete(this, t.id); finish() }
                .setNegativeButton("Cancelar", null).show()
        }
    }

    override fun onDestroy() {
        work.shutdown()
        super.onDestroy()
    }
}
