package com.jsolaresc.launcher

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * Letras de canciones, de LRCLIB (base libre de letras con tiempos, sin cuenta ni clave).
 * Se guardan en el estéreo como las portadas: una vez con conexión y después quedan.
 * Si la letra trae tiempos, el modo grande la va siguiendo ("sing along").
 */
object Lyrics {
    class Line(val time: Long, val text: String)

    /** synced: cada renglón con su tiempo (ms); si no, texto plano (time = -1). */
    class Song(val lines: List<Line>, val synced: Boolean)

    private val executor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val memory = HashMap<String, Song?>()
    private val pending = HashSet<String>()

    private fun norm(s: String?) = s.orEmpty().trim().lowercase()
        .replace(Regex("\\s*[(\\[][^)\\]]*(remaster|version|versión|live|en vivo|edit|mono|stereo)[^)\\]]*[)\\]]"), "")
        .replace(Regex("\\s+-\\s+(remaster|remastered|live|en vivo).*$"), "")
        .trim()

    fun key(artist: String?, title: String) = "l|${norm(artist)}|${norm(title)}"

    fun dir(ctx: Context) = File(ctx.filesDir, "lyrics").apply { mkdirs() }
    private fun file(ctx: Context, key: String) = File(dir(ctx), Integer.toHexString(key.hashCode()) + ".lrc")

    /** Nombre legible de cada archivo (para Administrar espacio). */
    fun names(ctx: Context) = ctx.getSharedPreferences("lyrics_names", Context.MODE_PRIVATE)

    fun cached(ctx: Context, artist: String?, title: String?): Song? {
        if (title.isNullOrBlank()) return null
        val k = key(artist, title)
        if (memory.containsKey(k)) return memory[k]
        val f = file(ctx, k)
        if (!f.exists()) return null
        val song = try {
            parse(f.readText())
        } catch (e: Exception) {
            null
        }
        memory[k] = song
        return song
    }

    /** Letra que bajó el celular. */
    fun store(ctx: Context, artist: String?, title: String, text: String) {
        val k = key(artist, title)
        val f = file(ctx, k)
        if (f.exists()) return
        f.writeText(text)
        names(ctx).edit().putString(f.name, listOfNotNull(artist, title).joinToString(" — ")).apply()
        main.post { memory.remove(k) }
    }

    /** ¿Ya se buscó y no hay? (para no mostrar "buscando" para siempre). */
    fun knownMissing(artist: String?, title: String?): Boolean {
        if (title.isNullOrBlank()) return true
        val k = key(artist, title)
        return memory.containsKey(k) && memory[k] == null
    }

    fun lookup(ctx: Context, artist: String?, title: String?, album: String?, durationMs: Long, online: Boolean, onDone: () -> Unit) {
        if (title.isNullOrBlank() || !online) return
        val k = key(artist, title)
        if (memory.containsKey(k) || file(ctx, k).exists() || !pending.add(k)) return
        val app = ctx.applicationContext
        executor.execute {
            var text: String? = null
            try {
                text = fetch(artist, title, album, durationMs)
                if (text != null) {
                    file(app, k).writeText(text)
                    names(app).edit().putString(file(app, k).name, listOfNotNull(artist, title).joinToString(" — ")).apply()
                }
            } catch (e: Exception) {
            }
            val song = text?.let { parse(it) }
            main.post {
                pending.remove(k)
                memory[k] = song
                onDone()
            }
        }
    }

    /** LRC con tiempos si hay; si no, la letra plana. null si no está. */
    private fun fetch(artist: String?, title: String, album: String?, durationMs: Long): String? {
        val enc = { s: String -> URLEncoder.encode(s, "UTF-8") }
        val params = StringBuilder("track_name=${enc(title)}&artist_name=${enc(artist.orEmpty())}")
        album?.takeIf { it.isNotBlank() }?.let { params.append("&album_name=${enc(it)}") }
        if (durationMs > 0) params.append("&duration=${durationMs / 1000}")
        get("https://lrclib.net/api/get?$params")?.let { o -> pick(JSONObject(o))?.let { return it } }
        // Sin coincidencia exacta: búsqueda, y el resultado de duración más parecida.
        val list = get("https://lrclib.net/api/search?track_name=${enc(title)}&artist_name=${enc(artist.orEmpty())}") ?: return null
        val arr = JSONArray(list)
        val items = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
        val best = items.sortedWith(compareBy<JSONObject>({ if (it.optString("syncedLyrics").isNullOrBlank()) 1 else 0 }, {
            if (durationMs > 0) abs(it.optDouble("duration", 0.0) * 1000 - durationMs) else 0.0
        })).firstOrNull() ?: return null
        return pick(best)
    }

    private fun pick(o: JSONObject): String? {
        if (o.optBoolean("instrumental")) return null
        val synced = o.optString("syncedLyrics").takeIf { it.isNotBlank() && it != "null" }
        if (synced != null) return synced
        return o.optString("plainLyrics").takeIf { it.isNotBlank() && it != "null" }
    }

    private fun get(address: String): String? {
        val c = URL(address).openConnection() as HttpURLConnection
        c.connectTimeout = 6000
        c.readTimeout = 10000
        c.setRequestProperty("User-Agent", "launcher-b180 (https://github.com/jsolaresc/launcher-b180)")
        if (c.responseCode != 200) return null
        return c.inputStream.bufferedReader().use { it.readText() }
    }

    private val tag = Regex("\\[(\\d{1,2}):(\\d{2})(?:[.:](\\d{1,3}))?]")

    fun parse(text: String): Song {
        val timed = ArrayList<Line>()
        val plain = ArrayList<Line>()
        for (raw in text.lines()) {
            val matches = tag.findAll(raw).toList()
            val words = raw.replace(tag, "").trim()
            if (matches.isEmpty()) {
                if (!raw.trim().matches(Regex("^\\[[a-z]+:.*]$"))) plain.add(Line(-1, raw.trim()))
                continue
            }
            for (m in matches) {
                val min = m.groupValues[1].toLong()
                val sec = m.groupValues[2].toLong()
                val frac = m.groupValues[3]
                val ms = when (frac.length) {
                    0 -> 0L
                    1 -> frac.toLong() * 100
                    2 -> frac.toLong() * 10
                    else -> frac.take(3).toLong()
                }
                timed.add(Line(min * 60_000 + sec * 1000 + ms, words))
            }
        }
        if (timed.size >= 3) return Song(timed.sortedBy { it.time }, true)
        return Song(plain.dropWhile { it.text.isEmpty() }.dropLastWhile { it.text.isEmpty() }, false)
    }

    /** letras.zip del pendrive: lyrics/<clave>.lrc (+ names.tsv). Devuelve cuántas nuevas. */
    fun importZip(ctx: Context, zip: File): Int {
        val dir = dir(ctx)
        var added = 0
        val names = names(ctx).edit()
        java.util.zip.ZipInputStream(zip.inputStream().buffered()).use { zin ->
            while (true) {
                val e = zin.nextEntry ?: break
                val name = e.name.substringAfterLast('/')
                if (name == "names.tsv") {
                    String(zin.readBytes(), Charsets.UTF_8).lines().forEach { l ->
                        val parts = l.split('\t')
                        if (parts.size == 2) names.putString(parts[0], parts[1])
                    }
                    continue
                }
                if (e.isDirectory || !name.matches(Regex("[0-9a-f]{1,8}\\.lrc"))) continue
                val out = File(dir, name)
                if (out.exists()) continue
                out.outputStream().use { zin.copyTo(it) }
                added++
            }
        }
        names.apply()
        main.post { memory.entries.removeAll { it.value == null } }
        Diag.log("letras", "letras.zip: $added nuevas")
        return added
    }

    fun forget(name: String) {
        main.post { memory.clear() }
    }
}
