package com.jsolaresc.launcher

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Copia de seguridad de los ajustes en el pendrive (b180-ajustes.json): tema, estilo, barra,
 * destinos, radios, alertas, zonas guardadas, km del service y viajes. No guarda portadas, letras ni mapas.
 */
object Backup {
    const val FILE = "b180-ajustes.json"
    private val PREFS = listOf("settings", "alerts", "stations", "offline_areas", "trip", "trips", "places")

    fun export(ctx: Context): String {
        Trip.save(ctx)
        val root = JSONObject().put("app", "launcher-b180").put("version", BuildConfig.VERSION_NAME).put("fecha", RealTime.now())
        val files = JSONObject()
        for (name in PREFS) {
            val o = JSONObject()
            for ((k, v) in ctx.getSharedPreferences(name, Context.MODE_PRIVATE).all) {
                val e = when (v) {
                    is Boolean -> JSONObject().put("b", v)
                    is Int -> JSONObject().put("i", v)
                    is Long -> JSONObject().put("l", v)
                    is Float -> JSONObject().put("f", v.toDouble())
                    is String -> JSONObject().put("s", v)
                    is Set<*> -> JSONObject().put("set", JSONArray(v.map { it.toString() }))
                    else -> null
                } ?: continue
                o.put(k, e)
            }
            files.put(name, o)
        }
        return root.put("prefs", files).toString(1)
    }

    fun save(ctx: Context, roots: List<File>): String? {
        val text = export(ctx)
        for (r in roots) {
            try {
                val f = File(r, FILE)
                f.writeText(text)
                return f.path
            } catch (e: Exception) {
            }
        }
        return null
    }

    /** Reemplaza los ajustes por los del archivo. */
    fun restore(ctx: Context, file: File) {
        val root = JSONObject(file.readText())
        require(root.optString("app") == "launcher-b180") { "no es una copia del launcher" }
        val files = root.getJSONObject("prefs")
        for (name in PREFS) {
            val o = files.optJSONObject(name) ?: continue
            val ed = ctx.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear()
            for (k in o.keys()) {
                val e = o.getJSONObject(k)
                when {
                    e.has("b") -> ed.putBoolean(k, e.getBoolean("b"))
                    e.has("i") -> ed.putInt(k, e.getInt("i"))
                    e.has("l") -> ed.putLong(k, e.getLong("l"))
                    e.has("f") -> ed.putFloat(k, e.getDouble("f").toFloat())
                    e.has("s") -> ed.putString(k, e.getString("s"))
                    e.has("set") -> ed.putStringSet(k, (0 until e.getJSONArray("set").length()).map { e.getJSONArray("set").getString(it) }.toSet())
                }
            }
            ed.commit()
        }
        Trip.reload()
        TripLog.reload()
    }
}
