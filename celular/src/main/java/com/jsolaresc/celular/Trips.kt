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
 * del celular mientras el GPS del estéreo engancha). Un archivo por viaje, solo en este celular.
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
    fun delete(ctx: Context, id: Long) = File(dir(ctx), "$id.json").delete()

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
        if (n > 0) Link.refresh()
    }

    fun km(v: Double) = String.format(Locale("es", "AR"), if (v < 100) "%.1f km" else "%,.0f km", v)
    fun time(min: Long) = if (min >= 60) "${min / 60} h ${min % 60} min" else "$min min"
    fun title(t: Trip) = if (t.from == null && t.to == null) "Viaje" else "${short(t.from)} a ${short(t.to)}"
    private fun short(s: String?) = s?.substringBefore(",") ?: "?"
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
            note("Los viajes se guardan solos mientras el celular está conectado al auto. El primero aparece al apagarlo.")
            return
        }
        val month = SimpleDateFormat("MMMM yyyy", Locale("es", "AR"))
        for ((name, trips) in all.groupBy { month.format(Date(it.id)) }) {
            note("${name.replaceFirstChar { it.uppercase() }} · ${if (trips.size == 1) "1 viaje" else "${trips.size} viajes"} · ${Trips.km(trips.sumOf { it.km })} · ${Trips.time(trips.sumOf { it.minutes })}")
            for (t in trips) row(
                Trips.title(t),
                DateUtils.formatDateTime(this, t.id, DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_WEEKDAY or DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_NO_YEAR) + " · ${Trips.time(t.minutes)}",
                Trips.km(t.km)
            ) { startActivity(Intent(this, TripActivity::class.java).putExtra("id", t.id)) }
        }
    }
}

class TripActivity : Page() {
    private val work = Executors.newSingleThreadExecutor()
    private var map: android.graphics.Bitmap? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setup("Viaje")
        val t = Trips.one(this, intent.getLongExtra("id", 0)) ?: return finish()
        work.execute {
            val b = try { StaticMap.track(t.pts) } catch (e: Exception) { null }
            runOnUiThread { map = b; if (!isFinishing) render() }
        }
    }

    override fun render() {
        val t = Trips.one(this, intent.getLongExtra("id", 0)) ?: return
        body.removeAllViews()
        body.addView(ImageView(this).apply {
            setImageBitmap(map)
            setBackgroundColor(getColor(R.color.card))
            scaleType = ImageView.ScaleType.CENTER_CROP
            contentDescription = "Recorrido del viaje"
        }, LinearLayout.LayoutParams(-1, px(320)))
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
