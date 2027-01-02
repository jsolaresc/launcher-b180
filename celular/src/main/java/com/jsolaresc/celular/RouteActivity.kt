package com.jsolaresc.celular

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Armar una ruta guardada en el mapa: se tocan o se nombran las calles, en orden, y después se
 * arrastran los puntos (o la línea) para corregirla.
 */
class RouteActivity : Activity(), StreetMap.Listener {
    private lateinit var dest: QuickPlaces.Item
    private var old: SavedRoute? = null
    private var from: StreetMap.Mark? = null

    private var net: StreetNet? = null
    private var stops: List<StreetNet.Stop> = emptyList()
    private val undo = ArrayList<List<StreetNet.Stop>>()
    private var drawn: StreetNet.Drawn? = null
    private var changed = false

    private var saving = false
    private var name = ""
    private var always = true
    private var pins: StreetNet.Pins? = null

    private lateinit var title: TextView
    private lateinit var origin: TextView
    private lateinit var map: StreetMap
    private lateinit var panel: LinearLayout
    private val work = Executors.newSingleThreadExecutor()
    private val last = AtomicInteger()

    private fun px(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val l = QuickPlaces.list(this).orEmpty()
        dest = l.firstOrNull { it.name == intent.getStringExtra(NAME) && it.lat == intent.getDoubleExtra(LAT, 0.0) && it.lon == intent.getDoubleExtra(LON, 0.0) } ?: return finish()
        old = dest.routes.firstOrNull { it.name == intent.getStringExtra(ROUTE) }
        old?.let { always = it.from == null }
        val saved = old?.from?.let { f ->
            val p = l.firstOrNull { StreetNet.dist(it.lat, it.lon, f.lat, f.lon) < 100 }
            StreetMap.Mark(f.lat, f.lon, p?.name ?: old!!.name.removePrefix("Desde "))
        }
        from = saved ?: l.firstOrNull { it != dest }?.let { StreetMap.Mark(it.lat, it.lon, it.name) } ?: PhoneLocation.recent(this)?.let { StreetMap.Mark(it.latitude, it.longitude, HERE) }

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(getColor(R.color.ground)) }
        title = TextView(this).apply {
            textSize = 28f
            letterSpacing = 0.06f
            typeface = Typeface.create("sans-serif-thin", Typeface.NORMAL)
            setTextColor(getColor(R.color.chrome))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(px(20), px(28), px(20), 0)
        }
        origin = TextView(this).apply {
            textSize = 14f
            setTextColor(getColor(R.color.accent))
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(20), 0, px(20), 0)
            setOnClickListener { chooseOrigin() }
        }
        map = StreetMap(this).apply { listener = this@RouteActivity; contentDescription = "Mapa para elegir calles" }
        panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(20), px(6), px(20), px(20)) }
        root.addView(title)
        root.addView(origin, LinearLayout.LayoutParams(-1, px(44)))
        root.addView(map, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(panel)
        setContentView(root)
        ends()
        load()
        render()
    }

    private fun ends() {
        map.ends(from, StreetMap.Mark(dest.lat, dest.lon, dest.name))
        map.fit()
    }

    // ---- Mapa de calles

    private var status: String? = null
    private var waiting = false

    private fun load() {
        if (Streets.ready(this)) return open()
        if (!Fetcher.onWifi(this)) {
            waiting = true
            status = "Falta bajar el mapa de calles. Son 21 MB, una sola vez y solo con Wi-Fi."
            return
        }
        waiting = false
        status = "Bajando el mapa de calles…"
        work.execute {
            val ok = Streets.download(applicationContext) { p -> ui { status = "Bajando el mapa de calles… $p %"; render() } }
            ui { if (ok) open() else { status = "No se pudo bajar el mapa de calles. Hace falta Wi-Fi."; render() } }
        }
    }

    private var paused = false
    override fun onPause() { paused = true; super.onPause() }

    /** Vuelve de conectar el Wi-Fi: sigue solo. */
    override fun onResume() {
        super.onResume()
        if (paused && waiting && Fetcher.onWifi(this)) { load(); render() }
        paused = false
    }

    private fun open() {
        status = "Abriendo el mapa…"
        render()
        work.execute {
            val n = Streets.open(applicationContext)
            // Una ruta ya guardada se abre con sus puntos.
            val via = old?.via.orEmpty().mapNotNull { n?.snap(it.lat, it.lon, 80.0) }
            ui {
                net = n
                map.net = n
                status = if (n == null) "No se pudo abrir el mapa de calles." else if (far(n, dest.lat, dest.lon)) "Por ahora el mapa llega solo al AMBA." else null
                stops = via.map { StreetNet.Stop(it, false) }
                render()
                if (stops.isNotEmpty()) redraw(fit = true)
            }
        }
    }

    private fun far(n: StreetNet, lat: Double, lon: Double) = n.snap(lat, lon, NEAR) == null
    private fun ui(f: () -> Unit) = runOnUiThread { if (!isFinishing && !isDestroyed) f() }

    // ---- Cambios

    private fun change(l: List<StreetNet.Stop>, fit: Boolean = false) {
        undo.add(stops)
        stops = l
        changed = true
        redraw(settle = true, fit = fit)
        render()
    }

    /** Rehace la línea aparte; si mientras tanto hubo otro cambio, vale solo el último. */
    private fun redraw(settle: Boolean = false, fit: Boolean = false, then: (() -> Unit)? = null) {
        val n = net ?: return
        val o = from
        val job = last.incrementAndGet()
        val l = stops
        map.show(l.map { it.at }, drawn.takeIf { l.isNotEmpty() })
        if (l.isEmpty()) drawn = null
        work.execute {
            if (job != last.get()) return@execute
            val a = o?.let { n.snap(it.lat, it.lon, NEAR) }
            val b = n.snap(dest.lat, dest.lon, NEAR)
            var used = l
            var d: StreetNet.Drawn? = null
            if (l.isNotEmpty() && a != null && b != null) {
                val whole = listOf(StreetNet.Stop(a, false)) + l + StreetNet.Stop(b, false)
                val put = if (settle) n.settle(whole) else whole
                d = n.route(put.map { it.at })
                used = put.subList(1, put.size - 1).mapIndexed { i, s -> StreetNet.Stop(d?.stops?.get(i + 1) ?: s.at, s.street) }
            }
            ui {
                if (job != last.get()) return@ui
                stops = used
                drawn = d
                map.show(used.map { it.at }, d)
                if (fit && used.any { !map.visible(it.at.lat, it.at.lon) }) map.fit()
                if (d == null && l.isNotEmpty() && o != null) toast("No encontré cómo pasar por ahí")
                render()
                then?.invoke()
            }
        }
    }

    private fun path(): List<StreetNet.At> {
        val n = net ?: return emptyList()
        val a = from?.let { n.snap(it.lat, it.lon, NEAR) }
        val b = n.snap(dest.lat, dest.lon, NEAR)
        return if (a == null || b == null) emptyList() else listOf(a) + stops.map { it.at } + b
    }

    private fun full() = (stops.size >= MAX_STOPS).also { if (it) toast("Hasta $MAX_STOPS calles por ruta") }

    override fun onTap(lat: Double, lon: Double, within: Double, maxKind: Int) {
        val n = net ?: return
        if (status != null || full()) return
        val at = n.snap(lat, lon, within, maxKind) ?: return
        val i = path().let { if (it.size < 2) stops.size else n.detour(at.lat, at.lon, it).second }
        change(stops.toMutableList().apply { add(i, StreetNet.Stop(at, true)) })
    }

    override fun onStop(index: Int) {
        val s = stops.getOrNull(index) ?: return
        Ui.dialog(this).setTitle("${index + 1} · ${label(s)}").setPositiveButton("Quitar") { _, _ -> remove(index) }.setNegativeButton("Cancelar", null).show()
    }

    private var before: List<StreetNet.Stop>? = null

    override fun onDrag(index: Int, lat: Double, lon: Double, fresh: Boolean, done: Boolean) {
        val n = net ?: return
        if (before == null) before = stops
        // Suelto lejos de toda calle: queda en el último lugar bueno.
        val at = n.snap(lat, lon, 400.0) ?: if (fresh) return else stops.getOrNull(index)?.at ?: return
        stops = stops.toMutableList().apply {
            val s = StreetNet.Stop(at, false)
            if (fresh) add(index.coerceIn(0, size), s) else if (index < size) set(index, s)
        }
        if (done) {
            undo.add(before!!)
            before = null
            changed = true
        }
        redraw()
        if (done) render()
    }

    private fun remove(i: Int) = change(stops.filterIndexed { k, _ -> k != i })

    private fun chooseOrigin() {
        val here = PhoneLocation.recent(this)
        val l = QuickPlaces.list(this).orEmpty().filter { it != dest }.map { StreetMap.Mark(it.lat, it.lon, it.name) } +
            listOfNotNull(here?.let { StreetMap.Mark(it.latitude, it.longitude, HERE) })
        if (l.isEmpty()) return toast("Agregá otro destino para usarlo de salida")
        Ui.dialog(this).setTitle("¿Desde dónde?").setItems(l.map { it.name }.toTypedArray()) { _, w ->
            from = l[w]
            ends()
            render()
            redraw(fit = true)
        }.show()
    }

    /** Una calle, o varias juntas: «Catamarca, Salcedo, Av. Jujuy». */
    private fun askStreet() = Ui.askText(this, "Calles, en orden", "", "Av. Rivadavia, Av. La Plata…") { q ->
        val wanted = q.split(Regex("[,>/;\\n]+")).map { it.trim() }.filter { it.isNotEmpty() }
        val n = net ?: return@askText
        if (wanted.isEmpty() || full()) return@askText
        val base = path()
        if (base.size < 2) return@askText toast("Elegí primero desde dónde salís")
        val now = stops
        work.execute {
            if (wanted.size == 1) {
                val hits = n.search(wanted[0], base)
                ui {
                    fun add(h: StreetNet.Hit) = change(now.toMutableList().apply { add(h.gap.coerceIn(0, size), StreetNet.Stop(h.at, true)) }, fit = true)
                    when (hits.size) {
                        0 -> toast("No encontré esa calle")
                        1 -> add(hits[0])
                        else -> Ui.dialog(this).setTitle("¿Cuál?").setItems(hits.map { h -> h.name + (h.near?.let { " · cerca de $it" } ?: "") }.toTypedArray()) { _, w -> add(hits[w]) }.show()
                    }
                }
            } else {
                // Cada una se busca con las anteriores ya puestas: así se sabe cuál de las que se llaman igual es.
                var l = listOf(StreetNet.Stop(base.first(), false)) + now + StreetNet.Stop(base.last(), false)
                val missing = ArrayList<String>()
                for (w in wanted.take(MAX_STOPS - now.size)) {
                    val h = n.search(w, l.map { it.at }, 1).firstOrNull()
                    if (h == null) missing.add(w)
                    else l = n.settle(l.toMutableList().apply { add(size - 1, StreetNet.Stop(h.at, true)) })
                }
                ui {
                    if (l.size - 2 > now.size) change(l.subList(1, l.size - 1), fit = true)
                    if (missing.isNotEmpty()) toast("No encontré ${missing.joinToString(", ")}")
                }
            }
        }
    }

    // ---- Pantalla

    private fun label(s: StreetNet.Stop) = net?.name(s.at.edge) ?: "Calle sin nombre"
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    private fun button(s: String, primary: Boolean, action: () -> Unit) = TextView(this).apply {
        text = s
        textSize = 12f
        letterSpacing = 0.12f
        isAllCaps = true
        gravity = Gravity.CENTER
        setTextColor(if (primary) 0xFF000000.toInt() else getColor(R.color.text))
        setBackgroundResource(if (primary) R.drawable.bg_btn_primary else R.drawable.bg_btn)
        setOnClickListener { action() }
    }

    private fun note(s: String, color: Int = R.color.muted) = TextView(this).apply { text = s; textSize = 13f; setTextColor(getColor(color)); setPadding(0, px(6), 0, px(6)) }
    private fun rule() = View(this).apply { setBackgroundColor(getColor(R.color.line)) }
    private fun wide(top: Int = 12) = LinearLayout.LayoutParams(-1, px(48)).apply { topMargin = px(top) }

    private fun render() {
        title.text = if (saving) "Guardar ruta" else "Ruta a ${dest.name}"
        origin.text = "Desde ${from?.name ?: "…"}"
        origin.isEnabled = !saving
        origin.setTextColor(getColor(if (saving) R.color.muted else R.color.accent))
        map.editable = !saving
        panel.removeAllViews()
        if (saving) renderSave() else renderEdit()
    }

    private fun renderEdit() {
        status?.let { s ->
            panel.addView(note(s))
            if (net == null && !s.endsWith("…") && !s.endsWith("%")) panel.addView(button("Reintentar", true) { load(); render() }, wide())
            if (net == null) return
        }
        if (stops.isEmpty()) {
            panel.addView(TextView(this).apply { text = "Tocá las calles por donde querés pasar"; textSize = 16f; setTextColor(getColor(R.color.text)); setPadding(0, px(10), 0, 0) })
            panel.addView(note("En orden, desde la salida. También podés escribirlas."))
            panel.addView(button("Escribir las calles", false) { askStreet() }, wide(8))
            return
        }
        val rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        stops.forEachIndexed { i, s ->
            val r = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            r.addView(TextView(this).apply { text = "${i + 1}"; textSize = 14f; setTextColor(getColor(R.color.accent)) }, LinearLayout.LayoutParams(px(28), -2))
            r.addView(TextView(this).apply { text = label(s); textSize = 16f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; setTextColor(getColor(R.color.text)) }, LinearLayout.LayoutParams(0, -2, 1f))
            r.addView(TextView(this).apply {
                text = "✕"; textSize = 16f; gravity = Gravity.CENTER; setTextColor(getColor(R.color.muted)); contentDescription = "Quitar ${label(s)}"
                setOnClickListener { remove(i) }
            }, LinearLayout.LayoutParams(px(48), px(48)))
            rows.addView(r, LinearLayout.LayoutParams(-1, px(46)))
            rows.addView(rule(), LinearLayout.LayoutParams(-1, 1))
        }
        val scroll = ScrollView(this).apply { addView(rows); isVerticalScrollBarEnabled = false }
        // Tres renglones y medio a la vista: se nota que hay más.
        panel.addView(scroll, LinearLayout.LayoutParams(-1, if (stops.size > 3) px(162) else -2))
        if (stops.size > 3) scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        panel.addView(note("Arrastrá un punto o la línea para corregirla" + (drawn?.let { " · ${km(it.meters)} km" } ?: "")))
        panel.addView(button("Escribir otra calle", false) { askStreet() }, wide(4))
        val two = LinearLayout(this)
        two.addView(button("Deshacer", false) { back() }.apply { alpha = if (undo.isEmpty()) 0.4f else 1f }, LinearLayout.LayoutParams(0, px(48), 1f).apply { marginEnd = px(12) })
        two.addView(button("Listo", true) { finishEdit() }, LinearLayout.LayoutParams(0, px(48), 2f))
        panel.addView(two, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(12) })
    }

    private fun km(m: Double) = String.format(java.util.Locale("es", "AR"), "%.1f", m / 1000)

    private fun back() {
        if (undo.isEmpty()) return
        stops = undo.removeAt(undo.size - 1)
        redraw()
        render()
    }

    private fun finishEdit() {
        val n = net ?: return
        // Por si el último cambio todavía se está calculando.
        redraw {
            val d = drawn ?: return@redraw toast("Falta la línea de la ruta")
            work.execute {
                val p = n.pins(d, SavedRoute.MAX_VIA)
                ui {
                    pins = p
                    saving = true
                    if (name.isEmpty()) name = old?.name ?: ""
                    render()
                    map.post { map.fit() }
                }
            }
        }
    }

    /** Nombre propuesto, sin pisar otra ruta. */
    private fun suggested(): String {
        val base = if (always) "Ruta guardada" else "Desde ${from?.name}"
        val taken = dest.routes.filter { it != old }.map { it.name }
        return generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base $it" }.first { it !in taken }
    }

    private fun renderSave() {
        val d = drawn ?: return
        panel.addView(TextView(this).apply {
            text = "${km(d.meters)} km"
            textSize = 30f
            typeface = Typeface.create("sans-serif-thin", Typeface.NORMAL)
            setTextColor(getColor(R.color.text))
            setPadding(0, px(8), 0, px(4))
        })
        pins?.loose?.let { panel.addView(note("Cerca de $it, Google Maps podría ir por otra calle. Miralo antes de guardar.", R.color.warn)) }
        fun row(t: String, detail: String?, end: String?, color: Int, f: () -> Unit) { panel.addView(Ui.row(this, t, detail, end, color, f)); panel.addView(rule(), LinearLayout.LayoutParams(-1, 1)) }
        row("Nombre", name.ifEmpty { suggested() }, "Cambiar", R.color.accent) { Ui.askText(this, "Nombre de la ruta", name.ifEmpty { suggested() }, "") { name = it; render() } }
        // Desde un lugar que no es un destino guardado no hay cómo saber cuándo ofrecerla.
        if (from?.name != HERE) {
            row("Ofrecerla siempre", null, if (always) "✓" else null, R.color.accent) { always = true; render() }
            row("Solo saliendo de ${from?.name}", null, if (always) null else "✓", R.color.accent) { always = false; render() }
        } else always = true
        panel.addView(button("Ver el tiempo en Google Maps", false) { preview() }, wide(16))
        panel.addView(button("Guardar", true) { save() }, wide())
    }

    private fun via() = pins?.at.orEmpty().map { SavedRoute.Pt(Math.round(it.lat * 1e6) / 1e6, Math.round(it.lon * 1e6) / 1e6) }

    private fun preview() {
        val a = from ?: return
        val u = "https://www.google.com/maps/dir/?api=1&origin=${a.lat},${a.lon}&destination=${dest.lat},${dest.lon}&travelmode=driving&waypoints=" +
            Uri.encode(via().joinToString("|") { "${it.lat},${it.lon}" })
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u))) } catch (e: Exception) { toast("No encontré Google Maps") }
    }

    private fun save() {
        val label = name.ifEmpty { suggested() }
        // La lista pudo cambiar desde el estéreo mientras tanto.
        val l = QuickPlaces.list(this).orEmpty().toMutableList()
        val i = l.indexOfFirst { it.name == dest.name && it.lat == dest.lat && it.lon == dest.lon }
        if (i < 0) return toast("Ese destino ya no está")
        if (dest.routes.any { it != old && it.name == label }) return toast("Ya hay una ruta que se llama así")
        val r = SavedRoute(label, via(), if (always) null else from?.let { SavedRoute.Pt(it.lat, it.lon) })
        val now = l[i].routes
        val at = now.indexOfFirst { it.name == old?.name }
        l[i] = l[i].copy(routes = if (at < 0) now + r else now.toMutableList().apply { set(at, r) })
        QuickPlaces.edit(this, l)
        toast(if (Link.connected) "Ruta guardada" else "Guardada. Va al estéreo cuando se conecte")
        finish()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (saving) {
            saving = false
            render()
            return
        }
        if (!changed || stops.isEmpty()) return finish()
        Ui.dialog(this).setTitle("¿Descartar los cambios?").setPositiveButton("Descartar") { _, _ -> finish() }.setNegativeButton("Seguir", null).show()
    }

    override fun onDestroy() {
        work.shutdown()
        if (::map.isInitialized) map.close()
        if (isFinishing) Streets.close()
        super.onDestroy()
    }

    companion object {
        private const val NAME = "name"
        private const val LAT = "lat"
        private const val LON = "lon"
        private const val ROUTE = "route"
        private const val HERE = "donde estoy"
        private const val NEAR = 400.0
        private const val MAX_STOPS = 20

        fun intent(ctx: Context, dest: QuickPlaces.Item, route: SavedRoute? = null): Intent = Intent(ctx, RouteActivity::class.java)
            .putExtra(NAME, dest.name).putExtra(LAT, dest.lat).putExtra(LON, dest.lon).putExtra(ROUTE, route?.name)
    }
}
