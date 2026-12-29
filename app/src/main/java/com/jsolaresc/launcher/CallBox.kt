package com.jsolaresc.launcher

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.graphics.Rect
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * El cartel de llamada del fabricante (com.ts.MainUI, com.ts.bt.BtCallMsgbox) es una ventana del
 * sistema: tapa todo y no tiene opción para apagarlo. Lo que sí trae es achicarse a un cuadradito
 * con la duración al tocar el nombre. Este servicio de accesibilidad hace ese toque, una vez por
 * llamada y solo si la tarjeta del launcher está a la vista con sus botones. No toca el audio ni
 * la llamada. Tocando el cuadradito, el cartel vuelve.
 */
class CallBox : AccessibilityService() {

    override fun onServiceConnected() {
        live = this
        Diag.log("llamada", "achicar cartel del estéreo: activado")
        main.post { schedule() }
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        if (live === this) live = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (live === this) live = null
        super.onDestroy()
    }

    // Se mira la pantalla solo durante una llamada (tick); los eventos no hacen falta.
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    companion object {
        private const val TS = "com.ts.MainUI"
        private const val GIVE_UP_MS = 60_000L
        /** Grande mide 660 px de ancho; achicado, 93. */
        private const val SMALL_PX = 200

        @Volatile
        private var live: CallBox? = null
        private val main = Handler(Looper.getMainLooper())
        // Leer otra ventana espera a su app: nunca en el hilo de la pantalla.
        private val worker by lazy { Handler(HandlerThread("cartel").apply { start() }.looper) }

        // Solo desde el hilo principal.
        private var inCall = false
        private var allowed = false
        private var done = false
        private var clicked = false
        private var since = 0L
        private var running = false

        /** Dónde quedó el cuadradito, para que la tarjeta no quede abajo; null si no hay. */
        var small: Rect? = null
            private set
        var onSmall: (() -> Unit)? = null

        fun enabled(ctx: Context): Boolean {
            val me = ComponentName(ctx, CallBox::class.java)
            val on = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
            return on.split(':').any { ComponentName.unflattenFromString(it) == me }
        }

        /** [allow]: la tarjeta del launcher está a la vista y alcanza para manejar la llamada. */
        fun update(call: Boolean, allow: Boolean) {
            if (!call) {
                done = false
                clicked = false
                small = null
            }
            if (allow && !allowed) since = android.os.SystemClock.uptimeMillis()
            inCall = call
            allowed = call && allow
            schedule()
        }

        private fun schedule() {
            if (running || !allowed || done || live == null) return
            running = true
            worker.post(look)
        }

        private val look = Runnable {
            val found = try { live?.let { find(it) } } catch (e: Exception) { null }
            main.post { decide(found) }
        }

        /** Ventana del cartel: dónde está y, si está grande, la parte que lo achica. */
        private class Box(val bounds: Rect, val shrink: AccessibilityNodeInfo?)

        private fun find(s: CallBox): Box? {
            for (w in s.windows) {
                val root = w.root ?: continue
                if (root.packageName != TS) continue
                val name = root.findAccessibilityNodeInfosByViewId("$TS:id/bt_call_lv").firstOrNull { it.isVisibleToUser }
                val time = root.findAccessibilityNodeInfosByViewId("$TS:id/bt_calling_calltime").firstOrNull { it.isVisibleToUser }
                if (name == null && time == null) continue
                return Box(Rect().also { w.getBoundsInScreen(it) }, name)
            }
            return null
        }

        private fun decide(box: Box?) {
            running = false
            if (!allowed || done) return
            // Android tarda un momento en informar la medida nueva de la ventana.
            if (box != null && box.shrink == null && box.bounds.width() < SMALL_PX) {
                done = true
                small = box.bounds
                Diag.log("llamada", "cartel del estéreo achicado en ${box.bounds.toShortString()}")
                onSmall?.invoke()
                return
            }
            if (box?.shrink != null) {
                if (!clicked) Diag.log("llamada", "cartel del estéreo en ${box.bounds.toShortString()}")
                clicked = true
                worker.post { try { box.shrink.performAction(AccessibilityNodeInfo.ACTION_CLICK) } catch (e: Exception) { } }
            }
            val waited = android.os.SystemClock.uptimeMillis() - since
            if (waited > GIVE_UP_MS) {
                done = true
                Diag.log("llamada", if (clicked) "el cartel del estéreo no se achicó" else "no apareció el cartel del estéreo")
                return
            }
            running = true
            worker.postDelayed(look, if (waited < 15_000) 300 else 1000)
        }
    }
}
