package com.jsolaresc.celular

import android.content.Context

/** Lo que la app recuerda: el estéreo elegido, dónde quedó el auto y el destino actual. */
class Store(ctx: Context) {
    private val p = ctx.applicationContext.getSharedPreferences("celular", Context.MODE_PRIVATE)

    var stereoAddress: String?
        get() = p.getString("stereo", null)
        set(v) = p.edit().putString("stereo", v).apply()
    var stereoName: String?
        get() = p.getString("stereo_name", null)
        set(v) = p.edit().putString("stereo_name", v).apply()

    /** Última posición que mandó el auto (mientras está conectado). */
    fun setCarPos(lat: Double, lon: Double, at: Long) =
        p.edit().putFloat("car_lat", lat.toFloat()).putFloat("car_lon", lon.toFloat()).putLong("car_at", at).apply()
    val carLat get() = p.getFloat("car_lat", 0f).toDouble()
    val carLon get() = p.getFloat("car_lon", 0f).toDouble()
    val carAt get() = p.getLong("car_at", 0L)

    /** Dónde quedó estacionado (la última posición al desconectarse). */
    fun park(lat: Double, lon: Double, at: Long) =
        p.edit().putFloat("park_lat", lat.toFloat()).putFloat("park_lon", lon.toFloat()).putLong("park_at", at).remove("park_addr").apply()
    val parkLat get() = p.getFloat("park_lat", 0f).toDouble()
    val parkLon get() = p.getFloat("park_lon", 0f).toDouble()
    val parkAt get() = p.getLong("park_at", 0L)

    var parkAddress: String?
        get() = p.getString("park_addr", null)
        set(v) = p.edit().putString("park_addr", v).apply()

    fun setDest(name: String, lat: Double, lon: Double) =
        p.edit().putLong("dest_at", System.currentTimeMillis()).putString("dest_name", name).putFloat("dest_lat", lat.toFloat()).putFloat("dest_lon", lon.toFloat()).apply()
    fun clearDest() = p.edit().remove("dest_name").remove("dest_lat").remove("dest_lon").apply()
    val destName get() = p.getString("dest_name", null)
    val destAt get() = p.getLong("dest_at", 0L)
    val destLat get() = p.getFloat("dest_lat", 0f).toDouble()
    val destLon get() = p.getFloat("dest_lon", 0f).toDouble()

    var openMapsOnShare: Boolean
        get() = p.getBoolean("open_maps", true)
        set(v) = p.edit().putBoolean("open_maps", v).apply()
}
