package com.jsolaresc.celular

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors

/**
 * Portadas y letras que le faltan al estéreo: el auto manda la lista, el celular las baja SOLO con
 * Wi-Fi (nunca con datos móviles) y las lleva la próxima vez que se conecta.
 */
object Fetcher {
    private val work = Executors.newSingleThreadExecutor()
    @Volatile private var running = false
    private var lastRun = 0L

    private fun queueFile(ctx: Context) = File(ctx.filesDir, "faltan.json")
    private fun outbox(ctx: Context) = File(ctx.filesDir, "para-el-auto").apply { mkdirs() }

    fun queued(ctx: Context) = try { JSONArray(queueFile(ctx).readText()).length() } catch (e: Exception) { 0 }
    fun ready(ctx: Context) = outbox(ctx).list()?.size ?: 0

    /** Lista que mandó el auto: se suma a la cola (sin repetir). */
    fun enqueue(ctx: Context, items: JSONArray) {
        work.execute {
            val q = try { JSONArray(queueFile(ctx).readText()) } catch (e: Exception) { JSONArray() }
            val seen = HashSet<String>()
            for (i in 0 until q.length()) seen.add(key(q.getJSONObject(i)))
            outbox(ctx).listFiles()?.forEach { f -> try { seen.add(key(JSONObject(f.readText()))) } catch (e: Exception) {} }
            for (i in 0 until items.length()) {
                val o = items.getJSONObject(i)
                if (seen.add(key(o))) q.put(o)
            }
            queueFile(ctx).writeText(q.toString())
        }
        maybeRun(ctx, force = true)
    }

    private fun key(o: JSONObject) = (o.optString("a") + "|" + (o.optString("t_title").ifEmpty { o.optString("t") })).lowercase()

    fun onWifi(ctx: Context): Boolean = try {
        wifi(ctx)
    } catch (e: Exception) {
        false
    }

    private fun wifi(ctx: Context): Boolean {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) &&
            !caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
    }

    /** Con Wi-Fi: baja lo que esté en cola (como mucho cada 15 minutos, salvo que llegue lista nueva). */
    fun maybeRun(ctx: Context, force: Boolean = false) {
        val app = ctx.applicationContext
        Updates.checkOnWifi(app)
        val now = System.currentTimeMillis()
        if (running || (!force && now - lastRun < 15 * 60_000L)) return
        work.execute {
            if (!onWifi(app)) return@execute
            // Solo cuenta como "ya corrió" si de verdad había Wi-Fi.
            lastRun = System.currentTimeMillis()
            Parking.fillMap(app)
            Trips.prepareMaps(app)
            running = true
            Link.refresh()
            try {
                var q = try { JSONArray(queueFile(app).readText()) } catch (e: Exception) { JSONArray() }
                var n = 0
                while (q.length() > 0 && n < 120 && onWifi(app)) {
                    val o = q.getJSONObject(0)
                    val msg = fetch(o.optString("a"), o.optString("t"), o.optString("al"))
                    File(outbox(app), "${System.nanoTime()}.json").writeText(msg.toString())
                    val rest = JSONArray()
                    for (i in 1 until q.length()) rest.put(q.get(i))
                    q = rest
                    queueFile(app).writeText(q.toString())
                    n++
                    Thread.sleep(1500)
                }
            } catch (e: Exception) {
            }
            running = false
            Link.refresh()
        }
    }

    val isRunning get() = running

    /** Conectado al auto: le pasa todo lo que hay listo. */
    fun flush(ctx: Context) {
        val app = ctx.applicationContext
        work.execute {
            for (f in outbox(app).listFiles()?.sortedBy { it.name } ?: emptyList()) {
                if (!Link.connected) break
                if (Link.sendNow(f.readText())) f.delete() else break
                Thread.sleep(250)
            }
        }
    }

    private fun fetch(artist: String, title: String, album: String): JSONObject {
        val m = JSONObject().put("t", "media").put("a", artist).put("t_title", title).put("al", album).put("done", true)
        try {
            val r = if (album.isNotBlank()) bestAlbum(artist, album) ?: song(artist, title) else song(artist, title)
            if (r != null) {
                val art = r.optString("artworkUrl100")
                if (art.isNotBlank()) {
                    val bytes = get(art.replace("100x100bb", "300x300bb"))
                    if (bytes != null) m.put("jpg", Base64.encodeToString(bytes, Base64.NO_WRAP))
                }
                m.put("disc", r.optString("collectionName"))
            }
        } catch (e: Exception) {
        }
        try {
            lyrics(artist, title, album)?.let { m.put("lrc", it) }
        } catch (e: Exception) {
        }
        return m
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun norm(s: String) = s.trim().lowercase()

    private fun json(url: String): String? = get(url)?.toString(Charsets.UTF_8)

    private fun get(url: String): ByteArray? = try {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 8000
        c.readTimeout = 10000
        c.setRequestProperty("User-Agent", "Mercedes-celular (github.com/jsolaresc/launcher-b180)")
        if (c.responseCode == 200) c.inputStream.use { it.readBytes() } else null
    } catch (e: Exception) {
        null
    }

    private fun artistOk(o: JSONObject, artist: String): Boolean {
        val want = norm(artist.split(",", "&", " y ").first())
        val got = norm(o.optString("artistName"))
        return want.isEmpty() || got.contains(want) || want.contains(got)
    }

    private fun bestAlbum(artist: String, album: String): JSONObject? {
        val s = json("https://itunes.apple.com/search?term=${enc("$artist $album")}&entity=album&limit=15&country=AR") ?: return null
        val arr = JSONObject(s).optJSONArray("results") ?: return null
        val list = (0 until arr.length()).map { arr.getJSONObject(it) }.filter { artistOk(it, artist) }
        val a = norm(album)
        return list.firstOrNull { norm(it.optString("collectionName")) == a } ?: list.firstOrNull { norm(it.optString("collectionName")).startsWith(a) }
    }

    private fun song(artist: String, title: String): JSONObject? {
        val s = json("https://itunes.apple.com/search?term=${enc("$artist $title")}&entity=song&limit=5&country=AR") ?: return null
        val arr = JSONObject(s).optJSONArray("results") ?: return null
        return (0 until arr.length()).map { arr.getJSONObject(it) }.firstOrNull { artistOk(it, artist) }
    }

    private fun lyrics(artist: String, title: String, album: String): String? {
        val first = artist.split(",", "&").first().trim()
        var url = "https://lrclib.net/api/get?track_name=${enc(title)}&artist_name=${enc(first)}"
        if (album.isNotBlank()) url += "&album_name=${enc(album)}"
        json(url)?.let { o -> JSONObject(o).let { (it.optString("syncedLyrics").ifBlank { it.optString("plainLyrics") }).ifBlank { null } }?.let { return it } }
        val s = json("https://lrclib.net/api/search?track_name=${enc(title)}&artist_name=${enc(first)}") ?: return null
        val arr = JSONArray(s)
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val t = o.optString("syncedLyrics").ifBlank { o.optString("plainLyrics") }
            if (t.isNotBlank()) return t
        }
        return null
    }
}
