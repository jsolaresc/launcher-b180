package com.jsolaresc.launcher

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONObject

/**
 * Temas que sonaron sin portada (sin internet en ese momento). Cuando el estéreo tiene internet
 * (por ejemplo, el hotspot del celular) se buscan solos la portada y la letra. Hasta 3 intentos.
 */
object Missing {
    private const val MAX = 300
    private fun p(ctx: Context) = ctx.getSharedPreferences("pendientes", Context.MODE_PRIVATE)
    private val seen = HashSet<String>()
    private val main = Handler(Looper.getMainLooper())
    private var lastRun = 0L

    fun add(ctx: Context, artist: String?, title: String?, album: String?) {
        if (title.isNullOrBlank()) return
        val k = (artist.orEmpty() + "|" + title).lowercase()
        if (!seen.add(k)) return
        val sp = p(ctx)
        if (sp.contains(k) || sp.all.size >= MAX) return
        sp.edit().putString(k, JSONObject().put("a", artist.orEmpty()).put("t", title).put("al", album.orEmpty()).put("n", 0).toString()).apply()
    }

    fun count(ctx: Context) = p(ctx).all.size

    data class Item(val artist: String?, val title: String, val album: String?)

    fun list(ctx: Context): List<Item> = p(ctx).all.values.mapNotNull {
        try {
            val o = JSONObject(it as String)
            Item(o.optString("a").ifBlank { null }, o.getString("t"), o.optString("al").ifBlank { null })
        } catch (e: Exception) {
            null
        }
    }

    fun remove(ctx: Context, artist: String?, title: String) {
        p(ctx).edit().remove((artist.orEmpty() + "|" + title).lowercase()).apply()
    }

    /** Para llevar en el pendrive: "artista<TAB>tema<TAB>disco" por renglón (se lo pasás a Claude). */
    fun exportText(ctx: Context): String =
        list(ctx).joinToString("\n") { listOf(it.artist.orEmpty(), it.title, it.album.orEmpty()).joinToString("\t") }

    /** Con internet: busca de a uno, cada 4 s, hasta 15 por vez. Como mucho cada 10 minutos. */
    fun process(ctx: Context) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastRun < 10 * 60_000L) return
        lastRun = now
        val app = ctx.applicationContext
        val sp = p(app)
        val ed = sp.edit()
        val batch = ArrayList<JSONObject>()
        for ((k, v) in sp.all) {
            val o = try { JSONObject(v as String) } catch (e: Exception) { ed.remove(k); continue }
            val a = o.optString("a").ifBlank { null }
            val t = o.optString("t")
            val al = o.optString("al").ifBlank { null }
            // Ya está (se bajó, o vino en un zip): se saca de la lista.
            if (Covers.cached(app, a, t, al) != null && (Lyrics.cached(app, a, t) != null || o.optInt("n") > 0)) {
                ed.remove(k); continue
            }
            if (o.optInt("n") >= 3) {
                ed.remove(k); continue
            }
            ed.putString(k, o.put("n", o.optInt("n") + 1).toString())
            if (batch.size < 15) batch.add(o)
        }
        ed.apply()
        if (batch.isNotEmpty()) Diag.log("portadas", "con internet: busco ${batch.size} portadas/letras que faltaban")
        batch.forEachIndexed { i, o ->
            main.postDelayed({
                val a = o.optString("a").ifBlank { null }
                val t = o.optString("t")
                val al = o.optString("al").ifBlank { null }
                Covers.lookup(app, a, t, al, true) {}
                Lyrics.lookup(app, a, t, al, 0L, true) {}
            }, i * 4000L)
        }
    }
}
