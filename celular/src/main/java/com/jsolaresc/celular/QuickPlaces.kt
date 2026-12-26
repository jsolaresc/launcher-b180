package com.jsolaresc.celular

import android.content.Context
import android.os.Bundle
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * Destinos rápidos del estéreo, editables desde el celular. Sin conexión los cambios quedan
 * guardados y se mandan al conectar, sin pisar lo que se haya tocado en el estéreo mientras tanto.
 */
object QuickPlaces {
    const val VISIBLE = 3
    const val MAX = 40

    data class Item(val name: String, val lat: Double, val lon: Double)

    private fun p(ctx: Context) = ctx.getSharedPreferences("destinos", Context.MODE_PRIVATE)

    private fun parse(a: JSONArray) = (0 until a.length()).map { a.getJSONObject(it) }.map { Item(it.getString("name"), it.getDouble("lat"), it.getDouble("lon")) }
    private fun json(l: List<Item>) = JSONArray().also { a -> l.forEach { a.put(JSONObject().put("name", it.name).put("lat", it.lat).put("lon", it.lon)) } }
    private fun read(ctx: Context, key: String) = p(ctx).getString(key, null)?.let { try { parse(JSONArray(it)) } catch (e: Exception) { null } }

    /** null: el estéreo todavía no mandó su lista. */
    fun list(ctx: Context): List<Item>? = read(ctx, "mine") ?: read(ctx, "base")
    fun pending(ctx: Context) = p(ctx).contains("mine")

    fun edit(ctx: Context, l: List<Item>) {
        p(ctx).edit().putString("mine", json(l.take(MAX)).toString()).apply()
        push(ctx)
        Link.refresh()
    }

    private fun push(ctx: Context) {
        val mine = read(ctx, "mine") ?: return
        // Queda pendiente hasta que el estéreo conteste con su lista ya cambiada.
        if (Link.connected) Link.send(JSONObject().put("t", "places_set").put("items", json(mine)))
    }

    /** Lista que manda el estéreo (al conectar y cada vez que cambia). */
    fun onStereo(ctx: Context, a: JSONArray) {
        val theirs = parse(a)
        val base = read(ctx, "base")
        val mine = read(ctx, "mine")
        val e = p(ctx).edit().putString("base", json(theirs).toString())
        if (mine == null || same(mine, theirs)) {
            e.remove("mine").apply()
        } else {
            val merged = merge(base ?: theirs, mine, theirs)
            if (same(merged, theirs)) e.remove("mine").apply()
            else {
                e.putString("mine", json(merged).toString()).apply()
                push(ctx)
            }
        }
        Link.refresh()
    }

    private fun near(a: Double, b: Double) = Math.abs(a - b) < 1e-6
    private fun eq(a: Item, b: Item) = a.name == b.name && near(a.lat, b.lat) && near(a.lon, b.lon)
    private fun same(a: List<Item>, b: List<Item>) = a.size == b.size && a.indices.all { eq(a[it], b[it]) }

    /** Lo del celular, más lo agregado en el estéreo, menos lo borrado en el estéreo. */
    fun merge(base: List<Item>, mine: List<Item>, theirs: List<Item>): List<Item> {
        fun List<Item>.has(i: Item) = any { eq(it, i) }
        val kept = mine.filterNot { base.has(it) && !theirs.has(it) }
        val added = theirs.filterNot { base.has(it) || mine.has(it) }
        return (kept + added).take(MAX)
    }
}

class PlacesActivity : Page() {
    private val work = Executors.newSingleThreadExecutor()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setup("Destinos rápidos")
    }

    override fun render() {
        body.removeAllViews()
        val l = QuickPlaces.list(this)
        if (l == null) {
            note("Conectá el celular al auto una vez para traer los destinos del estéreo.")
            return
        }
        note(
            when {
                QuickPlaces.pending(this) && !Link.connected -> "Los cambios se mandan al conectar con el auto."
                else -> "Los ${QuickPlaces.VISIBLE} primeros están a la vista en el estéreo; el resto, en «Más»."
            }
        )
        l.forEachIndexed { i, it -> row(it.name, null, if (i < QuickPlaces.VISIBLE) "${i + 1}" else null) { options(i) } }
        if (l.size < QuickPlaces.MAX) button("Agregar", true) { add() }
    }

    private fun change(f: (MutableList<QuickPlaces.Item>) -> Unit) {
        val l = (QuickPlaces.list(this) ?: return).toMutableList()
        f(l)
        QuickPlaces.edit(this, l)
        render()
    }

    private fun options(i: Int) {
        val l = QuickPlaces.list(this) ?: return
        val it = l.getOrNull(i) ?: return
        val acts = ArrayList<Pair<String, () -> Unit>>()
        acts.add("Navegar" to { try { startActivity(Navigate.intent(it.lat, it.lon)) } catch (e: Exception) {} })
        acts.add("Cambiar nombre" to { Ui.askText(this, "Nombre", it.name, "") { n -> if (n.isNotEmpty()) change { m -> m[i] = it.copy(name = n) } } })
        if (i > 0) acts.add("Subir" to { change { m -> m.add(i - 1, m.removeAt(i)) } })
        if (i > 1) acts.add("Poner primero" to { change { m -> m.add(0, m.removeAt(i)) } })
        if (i < l.size - 1) acts.add("Bajar" to { change { m -> m.add(i + 1, m.removeAt(i)) } })
        acts.add("Borrar" to {
            Ui.dialog(this).setTitle("¿Borrar ${it.name}?").setPositiveButton("Borrar") { _, _ -> change { m -> m.removeAt(i) } }
                .setNegativeButton("Cancelar", null).show()
        })
        Ui.dialog(this).setTitle(it.name).setItems(acts.map { a -> a.first }.toTypedArray()) { _, w -> acts[w].second() }.show()
    }

    private fun add() {
        val here = PhoneLocation.recent(this)
        val opts = listOfNotNull("Buscar una dirección", if (here != null) "Donde estoy ahora" else null)
        if (opts.size == 1) return search()
        Ui.dialog(this).setItems(opts.toTypedArray()) { _, w ->
            if (w == 0) search() else name("", here!!.latitude, here.longitude)
        }.show()
    }

    private fun search() = Ui.askText(this, "Dirección o link de Maps", "", "Av. Directorio 1200, CABA") { q ->
        if (q.isEmpty()) return@askText
        Toast.makeText(this, "Buscando…", Toast.LENGTH_SHORT).show()
        work.execute {
            val place = try { Route.resolve(applicationContext, q) } catch (e: Exception) { null }
            val found = place?.let { Parking.address(applicationContext, it.lat, it.lon) }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                if (place == null) Toast.makeText(this, "No encontré esa dirección", Toast.LENGTH_LONG).show()
                else name(found ?: q, place.lat, place.lon)
            }
        }
    }

    /** [found]: la dirección que se encontró, para controlar que sea esa. */
    private fun name(found: String, lat: Double, lon: Double) =
        Ui.askText(this, if (found.isEmpty()) "Nombre" else "Nombre para $found", "", "Casa, Trabajo…") { n ->
            val label = n.ifEmpty { found.substringBefore(",") }
            if (label.isNotEmpty()) change { it.add(QuickPlaces.Item(label, lat, lon)) }
        }

    override fun onDestroy() {
        work.shutdown()
        super.onDestroy()
    }
}
