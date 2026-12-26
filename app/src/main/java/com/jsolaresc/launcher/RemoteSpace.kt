package com.jsolaresc.launcher

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Environment
import android.os.StatFs
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/**
 * Almacenamiento del estéreo visto desde el celular. Portadas y letras van agrupadas por
 * artista (son miles: por Bluetooth se manda el resumen, no archivo por archivo).
 * Las apps se muestran pero no se borran desde el celular: desinstalar pide confirmar en el estéreo.
 */
object RemoteSpace {
    private val worker = Executors.newSingleThreadExecutor()
    private const val SEP = " — "
    private const val UNNAMED = "Sin nombre"

    fun sendSummary(ctx: Context) = worker.execute {
        try { PhoneLink.send(summary(ctx.applicationContext)) } catch (e: Exception) { Diag.log("espacio", "resumen: ${e.message}") }
    }

    fun delete(ctx: Context, ids: List<String>) = worker.execute {
        val app = ctx.applicationContext
        var freed = 0L
        for (id in ids) try { freed += deleteOne(app, id) } catch (e: Exception) {}
        Diag.log("espacio", "desde el celular: ${ids.size} borrados (${freed / 1024} KB)")
        try { PhoneLink.send(summary(app).put("freed", freed)) } catch (e: Exception) {}
    }

    private fun sizeOf(f: File): Long = try {
        if (f.isFile) f.length() else f.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    } catch (e: Exception) {
        0L
    }

    private fun artist(name: String?) = name?.substringBefore(SEP)?.trim()?.ifBlank { null } ?: UNNAMED

    private fun item(id: String, n: String, s: Long, c: Int = 1, del: Boolean = true) =
        JSONObject().put("id", id).put("n", n).put("s", s).put("c", c).put("del", del)

    private fun group(id: String, name: String, items: List<JSONObject>): JSONObject {
        val arr = JSONArray()
        items.sortedByDescending { it.getLong("s") }.forEach { arr.put(it) }
        return JSONObject().put("id", id).put("n", name).put("s", items.sumOf { it.getLong("s") })
            .put("c", items.sumOf { it.getInt("c") }).put("items", arr)
    }

    /** Archivos por artista: (archivos, bytes). */
    private fun byArtist(files: Array<File>, names: android.content.SharedPreferences): Map<String, Pair<Int, Long>> {
        val all = names.all
        val out = HashMap<String, Pair<Int, Long>>()
        for (f in files) {
            if (!f.isFile) continue
            val a = artist(all[f.name] as? String)
            val (c, s) = out[a] ?: (0 to 0L)
            out[a] = (c + 1) to (s + f.length())
        }
        return out
    }

    fun summary(ctx: Context): JSONObject {
        val groups = JSONArray()
        val coverFiles = (Covers.folder(ctx).listFiles() ?: emptyArray()).filter { it.name.endsWith(".jpg") }.toTypedArray()
        groups.put(group("covers", "Portadas", byArtist(coverFiles, Covers.names(ctx)).map { (a, v) -> item("covers|$a", a, v.second, v.first) }))
        groups.put(group("lyrics", "Letras", byArtist(Lyrics.dir(ctx).listFiles() ?: emptyArray(), Lyrics.names(ctx)).map { (a, v) -> item("lyrics|$a", a, v.second, v.first) }))

        val data = ArrayList<JSONObject>()
        val known = mapOf("osmdroid" to "Mapa sin conexión", Roads.FILE to "Calles", "cameras.json" to "Cámaras")
        for (f in ctx.filesDir.listFiles() ?: emptyArray()) {
            if (f.name == "covers" || f.name == "lyrics") continue
            val s = sizeOf(f)
            if (s >= 64 * 1024) data.add(item("file|${f.name}", known[f.name] ?: f.name, s))
        }
        sizeOf(ctx.cacheDir).takeIf { it >= 64 * 1024 }?.let { data.add(item("cache", "Caché", it)) }
        ctx.getExternalFilesDirs(null).filterNotNull().forEach { d ->
            sizeOf(d).takeIf { it >= 64 * 1024 }?.let { data.add(item("ext|${d.path}", "Mapa importado", it)) }
        }
        groups.put(group("launcher", "Launcher", data))

        @Suppress("DEPRECATION")
        val dl = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        groups.put(group("downloads", "Descargas", (dl.listFiles() ?: emptyArray()).map { item("dl|${it.name}", it.name, sizeOf(it)) }))

        val pm = ctx.packageManager
        val apps = pm.getInstalledApplications(0).filter {
            !(it.flags and ApplicationInfo.FLAG_SYSTEM != 0 && it.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP == 0)
        }.map { item("app|${it.packageName}", pm.getApplicationLabel(it).toString(), File(it.sourceDir).length(), del = false) }
        groups.put(group("apps", "Apps", apps))

        val st = StatFs(ctx.filesDir.path)
        return JSONObject().put("t", "space").put("free", st.availableBytes).put("total", st.totalBytes)
            .put("at", RealTime.now()).put("groups", groups)
    }

    private fun deleteOne(ctx: Context, id: String): Long {
        val kind = id.substringBefore("|")
        val arg = id.substringAfter("|", "")
        return when (kind) {
            "covers" -> deleteArtist(Covers.folder(ctx), Covers.names(ctx), arg) { Covers.forgetAll() }
            "lyrics" -> deleteArtist(Lyrics.dir(ctx), Lyrics.names(ctx), arg) { Lyrics.forget(it) }
            "file" -> {
                if (arg.isBlank() || arg.contains("/") || arg == "covers" || arg == "lyrics") return 0
                val f = File(ctx.filesDir, arg)
                val s = sizeOf(f)
                if (f.deleteRecursively()) { if (arg == Roads.FILE) Roads.reset(); s } else 0
            }
            "cache" -> sizeOf(ctx.cacheDir).also { ctx.cacheDir.listFiles()?.forEach { it.deleteRecursively() } }
            "ext" -> {
                val d = ctx.getExternalFilesDirs(null).filterNotNull().firstOrNull { it.path == arg } ?: return 0
                sizeOf(d).also { d.listFiles()?.forEach { it.deleteRecursively() } }
            }
            "dl" -> {
                if (arg.isBlank() || arg.contains("/")) return 0
                @Suppress("DEPRECATION")
                val f = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), arg)
                val s = sizeOf(f)
                if (f.deleteRecursively()) s else 0
            }
            else -> 0
        }
    }

    private fun deleteArtist(dir: File, names: android.content.SharedPreferences, a: String, forget: (String) -> Unit): Long {
        val all = names.all
        val ed = names.edit()
        var freed = 0L
        for (f in dir.listFiles() ?: emptyArray()) {
            if (!f.isFile || artist(all[f.name] as? String) != a) continue
            val s = f.length()
            if (f.delete()) {
                freed += s
                ed.remove(f.name)
                forget(f.name)
            }
        }
        ed.apply()
        return freed
    }
}
