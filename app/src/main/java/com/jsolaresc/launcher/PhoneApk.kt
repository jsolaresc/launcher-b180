package com.jsolaresc.launcher

import android.content.Context
import android.util.Base64
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest

/**
 * Versión nueva que trae el celular: la baja con su Wi-Fi y la pasa por Bluetooth en pedazos. Si se
 * corta, sigue desde donde quedó. Se instala con el instalador de Android, que además comprueba que
 * esté firmada con la misma clave. Hay dos: el launcher y Android Auto.
 */
sealed class PhoneApk(private val folder: String, private val pkg: String, private val label: String, private val main: String, private val extra: String?) {
    /** Número de la instalada (0: no está). */
    abstract fun installed(ctx: Context): Int

    object Launcher : PhoneApk("apk-celular", BuildConfig.APPLICATION_ID, "del launcher", "nueva", "anterior") {
        override fun installed(ctx: Context) = BuildConfig.VERSION_CODE
    }

    object Auto : PhoneApk("apk-auto", Dock.OWN_AUTO, "de Android Auto", "auto", null) {
        override fun installed(ctx: Context) = try {
            @Suppress("DEPRECATION")
            ctx.packageManager.getPackageInfo(Dock.OWN_AUTO, 0).versionCode
        } catch (e: Exception) {
            0
        }
    }

    companion object {
        fun chunk(ctx: Context, m: JSONObject) = (if (m.getString("k") == "auto") Auto else Launcher).onChunk(ctx, m)

        fun sha(f: File): String {
            val d = MessageDigest.getInstance("SHA-256")
            f.inputStream().use { i ->
                val b = ByteArray(1 shl 16)
                while (true) {
                    val n = i.read(b)
                    if (n < 0) break
                    d.update(b, 0, n)
                }
            }
            return d.digest().joinToString("") { "%02x".format(it) }
        }
    }

    data class Ready(val code: Int, val name: String, val file: File, val previous: File?, val previousName: String?)

    private class Part(val kind: String, val size: Long, val sha: String)

    private var code = 0
    private var parts: List<Part> = emptyList()
    private var failures = 0

    /** Llegó completa (en el hilo principal). */
    var onReady: (() -> Unit)? = null

    private fun dir(ctx: Context) = File(ctx.filesDir, folder).apply { mkdirs() }
    private fun file(ctx: Context, kind: String) = File(dir(ctx), "$kind.apk")
    private fun meta(ctx: Context) = File(dir(ctx), "oferta.json")
    private fun done(ctx: Context) = File(dir(ctx), "completa")

    @Synchronized
    fun onOffer(ctx: Context, m: JSONObject) {
        val v = m.getInt("v")
        if (v <= installed(ctx)) {
            dir(ctx).deleteRecursively()
            return
        }
        val old = try { JSONObject(meta(ctx).readText()) } catch (e: Exception) { null }
        if (old == null || old.optString("files") != m.optString("files") || old.optInt("v") != v) {
            dir(ctx).deleteRecursively()
            meta(ctx).writeText(m.toString())
        }
        if (done(ctx).exists()) {
            // Ya está: que el celular lo sepa y siga con lo que falte.
            if (ready(ctx) != null) sendDone(v)
            return
        }
        val arr = m.getJSONArray("files")
        code = v
        failures = 0
        parts = (0 until arr.length()).map { arr.getJSONObject(it) }
            .filter { it.getString("k") in listOf(main, extra) && it.getLong("size") in 1..40_000_000L }
            .map { Part(it.getString("k"), it.getLong("size"), it.getString("sha")) }
        if (parts.none { it.kind == main }) return
        // Lo que falta recibir, más lugar para que Android lo instale.
        val need = parts.sumOf { it.size - file(ctx, it.kind).length() } + parts.sumOf { it.size } * 2
        if (dir(ctx).usableSpace < need) {
            Diag.log("update", "no hay lugar para la versión $label")
            parts = emptyList()
            PhoneLink.sendAsync(JSONObject().put("t", "apk_full").put("k", main))
            return
        }
        Diag.log("update", "el celular trae la versión $label ${m.optString("name")}")
        next(ctx)
    }

    /** Pide lo que falta, o termina. */
    private fun next(ctx: Context) {
        for (p in parts) {
            val f = file(ctx, p.kind)
            if (f.length() > p.size) f.delete()
            if (f.length() == p.size) {
                if (sha(f) == p.sha) continue
                f.delete()
                if (++failures > 2) {
                    Diag.log("update", "la versión $label llega dañada")
                    parts = emptyList()
                    return
                }
            }
            PhoneLink.sendAsync(JSONObject().put("t", "apk_want").put("v", code).put("k", p.kind).put("from", f.length()))
            return
        }
        parts = emptyList()
        done(ctx).writeText("ok")
        if (ready(ctx) == null) {
            Diag.log("update", "lo que trajo el celular no es una versión nueva $label")
            dir(ctx).deleteRecursively()
            return
        }
        Diag.log("update", "versión $label $code recibida del celular")
        sendDone(code)
        android.os.Handler(android.os.Looper.getMainLooper()).post { onReady?.invoke() }
    }

    private fun sendDone(v: Int) = PhoneLink.sendAsync(JSONObject().put("t", "apk_done").put("v", v).put("k", main))

    /** Ya instalada: se borra la copia, que ocupa lugar. */
    @Synchronized
    fun clean(ctx: Context) {
        val v = try { JSONObject(meta(ctx).readText()).getInt("v") } catch (e: Exception) { return }
        if (v <= installed(ctx)) dir(ctx).deleteRecursively()
    }

    @Synchronized
    fun onChunk(ctx: Context, m: JSONObject) {
        if (m.getInt("v") != code) return
        val p = parts.firstOrNull { it.kind == m.getString("k") } ?: return
        val f = file(ctx, p.kind)
        val off = m.getLong("off")
        if (off != f.length()) return // pedazo repetido o de un pedido viejo
        val data = Base64.decode(m.getString("d"), Base64.DEFAULT)
        if (off + data.size > p.size) return
        RandomAccessFile(f, "rw").use { it.seek(off); it.write(data) }
        if (f.length() == p.size) next(ctx)
    }

    /** La que está completa y es más nueva que la instalada. */
    fun ready(ctx: Context): Ready? {
        if (!done(ctx).exists()) return null
        return try {
            val f = file(ctx, main)
            val info = ctx.packageManager.getPackageArchiveInfo(f.path, 0) ?: return null
            @Suppress("DEPRECATION")
            if (info.packageName != pkg || info.versionCode <= installed(ctx)) return null
            val prev = extra?.let { file(ctx, it) }?.takeIf { it.exists() }
            @Suppress("DEPRECATION")
            Ready(info.versionCode, info.versionName ?: "?", f, prev, prev?.let { Rollback.nameOf(ctx, it) })
        } catch (e: Exception) {
            null
        }
    }
}
