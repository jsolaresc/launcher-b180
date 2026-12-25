package com.jsolaresc.launcher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors

/**
 * Portadas para lo que suena por Bluetooth: este estéreo (Android 10) no recibe la
 * portada del celular, así que se busca en el buscador público de iTunes (sin cuenta ni
 * clave) y se guarda en el estéreo para verla aunque no haya señal.
 *
 * Se guarda UNA portada por disco (artista + álbum): las canciones del mismo disco la
 * comparten. Si el celular no manda el álbum, se busca la canción, iTunes dice de qué
 * disco es y la canción queda anotada apuntando a esa portada.
 */
object Covers {
    private val executor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val memory = HashMap<String, Bitmap?>()
    private val pending = HashSet<String>()

    private fun norm(s: String?) = s.orEmpty().trim().lowercase()
        // "Álbum (Deluxe Edition)", "Remastered 2011", etc.: misma portada.
        .replace(Regex("\\s*[(\\[][^)\\]]*(deluxe|remaster|edition|version|versión|expanded|bonus)[^)\\]]*[)\\]]"), "")
        .trim()

    private fun albumKey(artist: String?, album: String) = "a|${norm(artist)}|${norm(album)}"
    private fun songKey(artist: String?, title: String) = "${norm(artist)}|${title.trim().lowercase()}"

    private fun dir(ctx: Context) = File(ctx.filesDir, "covers").apply { mkdirs() }
    private fun file(ctx: Context, key: String) = File(dir(ctx), Integer.toHexString(key.hashCode()) + ".jpg")

    /** Canción → disco (para cuando el celular no manda el álbum). */
    private fun index(ctx: Context) = ctx.getSharedPreferences("covers_index", Context.MODE_PRIVATE)

    private fun usableAlbum(album: String?, title: String?) =
        album?.takeIf { it.isNotBlank() && !it.equals(title, ignoreCase = true) }

    /** La clave de la portada para lo que suena, si ya se sabe de qué disco es. */
    private fun knownKey(ctx: Context, artist: String?, title: String, album: String?): String? {
        usableAlbum(album, title)?.let { return albumKey(artist, it) }
        val sk = songKey(artist, title)
        return index(ctx).getString(sk, null) ?: songs(ctx)[sk]
    }

    /**
     * Canción → disco que vino en portadas.zip (covers/songs.tsv). Sirve cuando el celular no
     * manda el álbum y no hay internet; incluye los singles (su "disco" es el single).
     */
    private var songsMap: HashMap<String, String>? = null

    private fun songsFile(ctx: Context) = File(dir(ctx), "songs.tsv")

    private fun songs(ctx: Context): HashMap<String, String> {
        songsMap?.let { return it }
        val m = HashMap<String, String>()
        try {
            songsFile(ctx).takeIf { it.exists() }?.forEachLine(Charsets.UTF_8) { l ->
                val i = l.indexOf('\t')
                if (i > 0) m[l.substring(0, i)] = l.substring(i + 1)
            }
        } catch (e: Exception) {
        }
        songsMap = m
        return m
    }

    private fun load(ctx: Context, key: String): Bitmap? {
        if (memory.containsKey(key)) return memory[key]
        val f = file(ctx, key)
        if (!f.exists()) return null
        val bmp = BitmapFactory.decodeFile(f.path)
        memory[key] = bmp
        return bmp
    }

    /** Portada ya conocida (memoria o disco), o null. */
    fun cached(ctx: Context, artist: String?, title: String?, album: String?): Bitmap? {
        if (title.isNullOrBlank()) return null
        val known = knownKey(ctx, artist, title, album)
        known?.let { k -> load(ctx, k)?.let { return it } }
        // Portadas guardadas por canción en versiones anteriores.
        return load(ctx, songKey(artist, title)).also {
            // Para el reporte: qué manda el celular cuando no hay portada (una vez por canción).
            if (it == null) Missing.add(ctx, artist, title, album)
            if (it == null && missingLogged.add(songKey(artist, title)) && missingLogged.size < 200) {
                val f = known?.let { k -> Integer.toHexString(k.hashCode()) } ?: "-"
                Diag.log("portadas", "sin portada: artista «$artist» · disco «$album» · tema «$title» · archivo $f")
            }
        }
    }

    private val missingLogged = HashSet<String>()

    /**
     * Portada que bajó el celular (por su Wi-Fi) para un tema que sonó sin portada.
     * [disc]: el disco que encontró (si el estéreo no lo sabía).
     */
    fun store(ctx: Context, artist: String?, title: String, album: String?, disc: String?, bytes: ByteArray): Boolean {
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return false
        val albumName = usableAlbum(album, title) ?: disc
        val key = if (albumName != null) albumKey(artist, albumName) else songKey(artist, title)
        if (usableAlbum(album, title) == null) index(ctx).edit().putString(songKey(artist, title), key).apply()
        val f = file(ctx, key)
        if (!f.exists()) {
            f.writeBytes(bytes)
            names(ctx).edit().putString(f.name, listOfNotNull(artist, albumName ?: title).joinToString(" — ")).apply()
        }
        main.post { memory[key] = bmp }
        return true
    }

    /** Cuántas portadas hay guardadas (para el reporte). */
    fun count(ctx: Context) = dir(ctx).list()?.count { it.endsWith(".jpg") } ?: 0

    /** Busca en internet si no la tiene; avisa con onFound (en el hilo principal). */
    fun lookup(ctx: Context, artist: String?, title: String?, album: String?, online: Boolean, onFound: () -> Unit) {
        if (title.isNullOrBlank() || !online) return
        val known = knownKey(ctx, artist, title, album)
        if (known != null && (memory[known] != null || file(ctx, known).exists())) return
        val task = known ?: songKey(artist, title)
        if (memory.containsKey(task) && memory[task] == null) return // ya se buscó y no hubo
        if (!pending.add(task)) return
        val app = ctx.applicationContext
        val albumName = usableAlbum(album, title)
        executor.execute {
            var key: String? = null
            var bmp: Bitmap? = null
            try {
                // Con el álbum: el disco cuyo nombre coincide (no el primero que da iTunes, que a
                // veces es otro de la misma banda). Si no aparece, la canción, que trae su disco.
                val result = if (albumName != null) {
                    bestAlbum(artist, albumName) ?: search(listOfNotNull(artist, title).joinToString(" "), "song")
                } else search(listOfNotNull(artist, title).joinToString(" "), "song")
                if (result != null) {
                    val disc = albumName ?: result.optString("collectionName").takeIf { it.isNotBlank() }
                    key = if (disc != null) albumKey(artist, disc) else songKey(artist, title)
                    if (albumName == null) index(app).edit().putString(songKey(artist, title), key).apply()
                    val f = file(app, key)
                    if (f.exists()) {
                        bmp = BitmapFactory.decodeFile(f.path) // otra canción del mismo disco ya la bajó
                    } else {
                        val art = result.optString("artworkUrl100")
                        if (art.isNotBlank()) {
                            val bytes = (URL(art.replace("100x100bb", "300x300bb")).openConnection() as HttpURLConnection).run {
                                connectTimeout = 6000
                                readTimeout = 8000
                                inputStream.use { it.readBytes() }
                            }
                            bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                            if (bmp != null) {
                                f.writeBytes(bytes)
                                names(app).edit().putString(f.name, listOfNotNull(artist, disc ?: title).joinToString(" — ")).apply()
                            }
                        }
                    }
                }
            } catch (e: Exception) {
            }
            main.post {
                pending.remove(task)
                memory[key ?: task] = bmp
                if (bmp != null) onFound()
            }
        }
    }

    /**
     * Precarga de una vez: cada renglón es "Artista" (todos sus discos) o "Artista; Álbum".
     * Baja las portadas que falten. progress(hechos, total, bajadas) en el hilo principal;
     * done(bajadas, sinConexion) al final.
     */
    fun preload(
        ctx: Context, lines: List<String>,
        progress: (Int, Int, Int) -> Unit, done: (Int, Boolean) -> Unit
    ) {
        val app = ctx.applicationContext
        executor.execute {
            var saved = 0
            var failed = 0
            lines.forEachIndexed { i, raw ->
                val artist = raw.substringBefore(";").trim()
                val album = raw.substringAfter(";", "").trim().takeIf { it.isNotEmpty() }
                try {
                    val results: List<JSONObject> = if (album != null) {
                        listOfNotNull(bestAlbum(artist, album))
                    } else searchAll(artist)
                    for (r in results) {
                        val disc = r.optString("collectionName").takeIf { it.isNotBlank() } ?: continue
                        // Con el nombre que manda el celular (el del renglón) y con el de iTunes.
                        val keys = linkedSetOf(albumKey(artist, album ?: disc), albumKey(r.optString("artistName"), disc))
                        val files = keys.map { file(app, it) }
                        if (files.all { it.exists() }) continue
                        val art = r.optString("artworkUrl100").takeIf { it.isNotBlank() } ?: continue
                        val bytes = (URL(art.replace("100x100bb", "300x300bb")).openConnection() as HttpURLConnection).run {
                            connectTimeout = 6000
                            readTimeout = 8000
                            inputStream.use { it.readBytes() }
                        }
                        if (BitmapFactory.decodeByteArray(bytes, 0, bytes.size) == null) continue
                        files.forEach {
                            if (!it.exists()) it.writeBytes(bytes)
                            names(app).edit().putString(it.name, "$artist — $disc").apply()
                        }
                        saved++
                    }
                } catch (e: java.io.IOException) {
                    failed++
                } catch (e: Exception) {
                }
                main.post { progress(i + 1, lines.size, saved) }
            }
            val offline = failed == lines.size && lines.isNotEmpty()
            Diag.log("portadas", "precarga: ${lines.size} renglones, $saved portadas nuevas${if (offline) ", sin conexión" else ""}")
            main.post { done(saved, offline) }
        }
    }

    /** Todos los discos de un artista (los que iTunes lista con ese artista). */
    private fun searchAll(artist: String): List<JSONObject> {
        val q = URLEncoder.encode(artist, "UTF-8")
        val conn = URL("https://itunes.apple.com/search?term=$q&entity=album&attribute=artistTerm&limit=60&country=AR")
            .openConnection() as HttpURLConnection
        conn.connectTimeout = 6000
        conn.readTimeout = 10000
        if (conn.responseCode != 200) return emptyList()
        val arr = JSONObject(conn.inputStream.bufferedReader().use { it.readText() }).optJSONArray("results") ?: return emptyList()
        val want = norm(artist)
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
            .filter { norm(it.optString("artistName")).let { a -> a == want || a.contains(want) } }
    }

    /**
     * portadas.zip del pendrive: imágenes ya nombradas como las guarda el launcher
     * (covers/<clave>.jpg). Se copian sin conexión; devuelve cuántas nuevas.
     */
    fun importZip(ctx: Context, zip: File): Int {
        val dir = dir(ctx)
        var added = 0
        // alias.tsv: "otra.jpg<TAB>original.jpg". La misma portada con otro nombre de artista
        // (por ejemplo "A, B" y "A & B"): en el zip va una sola vez y acá se copia.
        val aliases = ArrayList<Pair<String, String>>()
        java.util.zip.ZipInputStream(zip.inputStream().buffered()).use { zin ->
            while (true) {
                val e = zin.nextEntry ?: break
                val name = e.name.substringAfterLast('/')
                if (name == "songs.tsv") {
                    val m = HashMap(songs(ctx))
                    val before = m.size
                    String(zin.readBytes(), Charsets.UTF_8).lines().forEach { l ->
                        val i = l.indexOf('\t')
                        if (i > 0) m.putIfAbsent(l.substring(0, i), l.substring(i + 1))
                    }
                    if (m.size != before) {
                        songsFile(ctx).bufferedWriter(Charsets.UTF_8).use { w ->
                            m.forEach { (k, v) -> w.write(k); w.write("\t"); w.write(v); w.write("\n") }
                        }
                        songsMap = m
                    }
                    Diag.log("portadas", "lista de temas: ${m.size - before} nuevos (${m.size} en total)")
                    continue
                }
                if (name == "alias.tsv") {
                    String(zin.readBytes(), Charsets.UTF_8).lines().forEach { l ->
                        val parts = l.split('\t')
                        if (parts.size == 2) aliases.add(parts[0] to parts[1])
                    }
                    continue
                }
                if (name == "names.tsv") {
                    val ed = names(ctx).edit()
                    String(zin.readBytes(), Charsets.UTF_8).lines().forEach { l ->
                        val parts = l.split('\t')
                        if (parts.size == 2) ed.putString(parts[0], parts[1])
                    }
                    ed.apply()
                    continue
                }
                if (e.isDirectory || !name.matches(Regex("[0-9a-f]{1,8}\\.jpg"))) continue
                val out = File(dir, name)
                if (out.exists()) continue
                out.outputStream().use { zin.copyTo(it) }
                added++
            }
        }
        val valid = Regex("[0-9a-f]{1,8}\\.jpg")
        for ((alias, original) in aliases) {
            if (!alias.matches(valid) || !original.matches(valid)) continue
            val out = File(dir, alias)
            val src = File(dir, original)
            if (out.exists() || !src.exists()) continue
            try {
                src.copyTo(out)
                added++
            } catch (e: Exception) {
            }
        }
        // Lo que antes no se encontró se vuelve a mirar (ahora puede estar en disco).
        main.post { memory.entries.removeAll { it.value == null } }
        Diag.log("portadas", "portadas.zip: $added nuevas")
        return added
    }

    /** Nombre legible de cada portada guardada (para Administrar espacio). */
    fun names(ctx: Context) = ctx.getSharedPreferences("covers_names", Context.MODE_PRIVATE)

    fun folder(ctx: Context) = dir(ctx)

    /** Se borró una portada (Administrar espacio): que se pueda volver a buscar. */
    fun forgetAll() = main.post { memory.clear(); songsMap = null }

    /** El disco del artista cuyo nombre coincide con el que manda el celular. */
    private fun bestAlbum(artist: String?, album: String): JSONObject? {
        val q = URLEncoder.encode(listOfNotNull(artist, album).joinToString(" "), "UTF-8")
        val conn = URL("https://itunes.apple.com/search?term=$q&entity=album&limit=15&country=AR")
            .openConnection() as HttpURLConnection
        conn.connectTimeout = 6000
        conn.readTimeout = 8000
        if (conn.responseCode != 200) return null
        val arr = JSONObject(conn.inputStream.bufferedReader().use { it.readText() }).optJSONArray("results") ?: return null
        val want = norm(album)
        val wantArtist = norm(artist)
        val items = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
        fun artistOk(o: JSONObject) = wantArtist.isEmpty() || norm(o.optString("artistName")).let { it.contains(wantArtist) || wantArtist.contains(it) }
        return items.firstOrNull { artistOk(it) && norm(it.optString("collectionName")) == want }
            ?: items.firstOrNull { artistOk(it) && norm(it.optString("collectionName")).let { c -> c.startsWith(want) || want.startsWith(c) } }
    }

    private fun search(term: String, entity: String): JSONObject? {
        val q = URLEncoder.encode(term, "UTF-8")
        val conn = URL("https://itunes.apple.com/search?term=$q&entity=$entity&limit=1&country=AR")
            .openConnection() as HttpURLConnection
        conn.connectTimeout = 6000
        conn.readTimeout = 8000
        if (conn.responseCode != 200) return null
        val results = JSONObject(conn.inputStream.bufferedReader().use { it.readText() }).optJSONArray("results")
        return results?.optJSONObject(0)
    }
}
