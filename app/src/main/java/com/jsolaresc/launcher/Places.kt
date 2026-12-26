package com.jsolaresc.launcher

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Destinos rápidos guardados en el estéreo: los 3 primeros a la vista, el resto en "Más". */
data class Place(val name: String, val lat: Double, val lon: Double) {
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
                Place(o.getString("name"), o.getDouble("lat"), o.getDouble("lon"))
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
        list.take(MAX).forEach { arr.put(JSONObject().put("name", it.name).put("lat", it.lat).put("lon", it.lon)) }
    }

    fun message(list: List<Place>): JSONObject = JSONObject().put("t", "places").put("items", toJson(list))

    /** Lista editada en el celular. */
    fun fromPhone(ctx: Context, arr: JSONArray) {
        val list = (0 until arr.length()).mapNotNull {
            val o = arr.getJSONObject(it)
            val name = o.optString("name").trim()
            if (name.isEmpty()) null else Place(name, o.getDouble("lat"), o.getDouble("lon"))
        }
        val old = load(ctx)
        save(ctx, list)
        if (NavLaunch.osmand(ctx) != null) OsmAnd.syncFavorites(ctx, old, list)
        Diag.log("celular", "destinos rápidos editados desde el celular: ${list.size}")
    }
}
