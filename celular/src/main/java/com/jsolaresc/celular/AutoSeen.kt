package com.jsolaresc.celular

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONObject

/**
 * Un celular vinculado antes de instalar nuestro Android Auto puede tener guardado al estéreo solo para
 * llamadas y música, y entonces no contesta cuando lo llama. Al abrirlo se le vuelve a preguntar al
 * estéreo qué ofrece, y el resultado va al reporte.
 */
object AutoSeen {
    private const val SERVICE = "4de17a00-52cb-11e6-bdf4-0800200c9a66"
    /** Lo que tarda el estéreo en empezar a ofrecerlo, y la consulta. */
    private const val START_MS = 5_000L
    private const val ANSWER_MS = 10_000L

    @SuppressLint("MissingPermission")
    fun refresh(ctx: Context) {
        val main = Handler(Looper.getMainLooper())
        val dev = try {
            BluetoothAdapter.getDefaultAdapter()?.getRemoteDevice(Store(ctx).stereoAddress ?: return)
        } catch (e: Exception) {
            null
        } ?: return
        fun seen(): String = try {
            val all = dev.uuids
            if (all == null) "no se sabe" else if (all.any { it.uuid.toString() == SERVICE }) "sí" else "no"
        } catch (e: SecurityException) {
            "sin permiso"
        }
        val before = seen()
        main.postDelayed({
            val asked = try { dev.fetchUuidsWithSdp() } catch (e: SecurityException) { false }
            main.postDelayed({
                Link.send(JSONObject().put("t", "auto_seen").put("before", before).put("after", if (asked) seen() else "no se pudo preguntar"))
            }, ANSWER_MS)
        }, START_MS)
    }
}
