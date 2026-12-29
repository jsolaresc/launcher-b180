package com.jsolaresc.celular

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** El mismo calles-amba del estéreo, para armar rutas. Se baja una sola vez y solo con Wi-Fi. */
object Streets {
    private const val SOURCE = "https://github.com/jsolaresc/launcher-b180/releases/download/mapa-amba/calles-amba.sqlite"
    private const val MIN_SIZE = 5_000_000L

    // Fuera de la copia de seguridad de Google: es grande y se puede volver a bajar.
    private fun file(ctx: Context) = File(ctx.noBackupFilesDir, "calles.db")
    fun ready(ctx: Context) = file(ctx).length() > MIN_SIZE

    @Volatile private var net: StreetNet? = null

    /** Con [progress] de 0 a 100. false: sin Wi-Fi o se cortó. Bloquea. */
    fun download(ctx: Context, progress: (Int) -> Unit): Boolean {
        if (!Fetcher.onWifi(ctx)) return false
        val tmp = File(ctx.noBackupFilesDir, "calles.tmp")
        return try {
            val c = URL(SOURCE).openConnection() as HttpURLConnection
            c.connectTimeout = 10000; c.readTimeout = 15000
            c.setRequestProperty("User-Agent", "Mercedes-celular (github.com/jsolaresc/launcher-b180)")
            if (c.responseCode != 200) return false
            val total = c.contentLengthLong
            var got = 0L
            var shown = -1
            c.inputStream.use { i ->
                tmp.outputStream().use { o ->
                    val b = ByteArray(1 shl 16)
                    while (true) {
                        val n = i.read(b)
                        if (n < 0) break
                        o.write(b, 0, n)
                        got += n
                        val p = if (total > 0) (got * 100 / total).toInt() else 0
                        if (p != shown) {
                            shown = p
                            progress(p)
                            // Se fue el Wi-Fi: no sigue con datos móviles.
                            if (!Fetcher.onWifi(ctx)) return false
                        }
                    }
                }
            }
            got > MIN_SIZE && (total <= 0 || got == total) && tmp.renameTo(file(ctx))
        } catch (e: Exception) {
            false
        } finally {
            tmp.delete()
        }
    }

    /** Bloquea un par de segundos la primera vez. null: no está o no se puede leer. */
    @Synchronized
    fun open(ctx: Context): StreetNet? {
        net?.let { return it }
        if (!ready(ctx)) return null
        return try {
            val b = StreetNet.Builder()
            SQLiteDatabase.openDatabase(file(ctx).path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                // 8: Metrobus y calles internas, por donde no se puede pasar.
                db.rawQuery("SELECT name, kind, oneway, pts FROM ways WHERE kind < 8", null).use { c ->
                    while (c.moveToNext()) {
                        val i = ByteBuffer.wrap(c.getBlob(3)).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer()
                        b.add(if (c.isNull(0)) null else c.getString(0), c.getInt(1), c.getInt(2) == 1, IntArray(i.remaining()).also { a -> i.get(a) })
                    }
                }
            }
            b.build().also { net = it }
        } catch (e: Exception) {
            file(ctx).delete()
            null
        }
    }

    /** Ocupa unos 60 MB: se suelta al cerrar el mapa. */
    fun close() { net = null }
}
