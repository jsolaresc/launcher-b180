package com.jsolaresc.launcher

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Destinos rápidos guardados en el estéreo: los 3 primeros a la vista, el resto en "Más". */
data class Place(val name: String, val lat: Double, val lon: Double, val routes: List<SavedRoute> = emptyList()) {
    val iconRes: Int
        get() {
            val n = name.lowercase()
            return when {
                "casa" in n || "home" in n -> R.drawable.ic_home
                "trabajo" in n || "oficina" in n || "laburo" in n -> R.drawable.ic_work
                else -> R.drawable.ic_pin
            }
        }
}

/**
 * Ruta guardada de un destino: los puntos por los que tiene que pasar ([lat, lon]). [from]: se ofrece
 * solo saliendo de ahí; null, siempre. Se cargan en la app del celular.
 */
data class SavedRoute(val name: String, val via: List<List<Double>>, val from: List<Double>?) {
    companion object {
        private fun pt(a: JSONArray) = listOf(a.getDouble(0), a.getDouble(1))
        private fun point(p: List<Double>) = JSONArray().put(p[0]).put(p[1])
        fun points(l: List<List<Double>>) = JSONArray().also { a -> l.forEach { a.put(point(it)) } }

        fun parse(a: JSONArray?) = if (a == null) emptyList() else (0 until a.length()).map { a.getJSONObject(it) }.map { o ->
            val via = o.getJSONArray("via")
            SavedRoute(o.getString("name"), (0 until via.length()).map { pt(via.getJSONArray(it)) }, o.optJSONArray("from")?.let(::pt))
        }

        fun json(l: List<SavedRoute>) = JSONArray().also { a ->
            l.forEach { r -> a.put(JSONObject().put("name", r.name).put("via", points(r.via)).apply { r.from?.let { put("from", point(it)) } }) }
        }
    }
}

object Places {
    const val MAX = 40
    const val VISIBLE = 3
    private const val PREFS = "places"
    private const val KEY = "list"

    fun load(ctx: Context): MutableList<Place> {
        val raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null) ?: return mutableListOf()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                Place(o.getString("name"), o.getDouble("lat"), o.getDouble("lon"), SavedRoute.parse(o.optJSONArray("routes")))
            }.toMutableList()
        } catch (e: Exception) {
            mutableListOf()
        }
    }

    /** Los que van en "Más", en orden alfabético. */
    fun more(list: List<Place>) = list.drop(VISIBLE).sortedBy { it.name.lowercase() }

    fun save(ctx: Context, list: List<Place>) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, toJson(list).toString()).apply()
        // La app del celular tiene la misma lista.
        PhoneLink.sendAsync(message(list))
    }

    private fun toJson(list: List<Place>) = JSONArray().also { arr ->
        list.take(MAX).forEach { arr.put(JSONObject().put("name", it.name).put("lat", it.lat).put("lon", it.lon).apply { if (it.routes.isNotEmpty()) put("routes", SavedRoute.json(it.routes)) }) }
    }

    fun message(list: List<Place>): JSONObject = JSONObject().put("t", "places").put("rutas", true).put("items", toJson(list))

    /** Lista editada en el celular. */
    fun fromPhone(ctx: Context, arr: JSONArray, withRoutes: Boolean) {
        val old = load(ctx)
        val list = (0 until arr.length()).mapNotNull {
            val o = arr.getJSONObject(it)
            val name = o.optString("name").trim()
            // Una app del celular vieja no manda las rutas: quedan las que había.
            val routes = if (withRoutes) SavedRoute.parse(o.optJSONArray("routes")) else old.firstOrNull { p -> p.name == name }?.routes.orEmpty()
            if (name.isEmpty()) null else Place(name, o.getDouble("lat"), o.getDouble("lon"), routes)
        }
        save(ctx, list)
        if (NavLaunch.osmand(ctx) != null) OsmAnd.syncFavorites(ctx, old, list)
        Diag.log("celular", "destinos rápidos editados desde el celular: ${list.size}")
    }
}
