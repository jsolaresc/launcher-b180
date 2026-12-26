package com.jsolaresc.celular

import android.app.Notification
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Base64
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors

/**
 * Con acceso a notificaciones: lee la de navegación de Google Maps (giro, calle, tiempo) y la pasa
 * al estéreo. También es el que mantiene viva la conexión: Android lo deja andando siempre.
 */
class MapsListener : NotificationListenerService() {
    companion object {
        const val MAPS = "com.google.android.apps.maps"
        @Volatile var active = false
            private set
        private var instance: MapsListener? = null

        /** Vuelve a mandar la indicación actual de Maps. */
        fun resend() {
            val l = instance ?: return
            l.lastSent = ""
            l.lastIconHash = 0
            try { l.activeNotifications?.forEach { l.handle(it) } } catch (e: Exception) {}
        }

        /** Maps tiene una navegación en curso (su notificación está). */
        @Volatile var navigating = false
            private set
    }

    private var lastSent = ""
    private var lastIconHash = 0
    private var navKey: String? = null
    private val work = Executors.newSingleThreadExecutor()

    private var netCallback: android.net.ConnectivityManager.NetworkCallback? = null

    override fun onListenerConnected() {
        active = true
        instance = this
        Link.start(this)
        activeNotifications?.forEach { handle(it) }
        // Con Wi-Fi: bajar las portadas y letras que le faltan al auto.
        val cb = object : android.net.ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(n: android.net.Network, c: android.net.NetworkCapabilities) {
                if (c.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) Fetcher.maybeRun(this@MapsListener)
            }
        }
        try {
            getSystemService(android.net.ConnectivityManager::class.java).registerDefaultNetworkCallback(cb)
            netCallback = cb
        } catch (e: Exception) {
        }
    }

    override fun onListenerDisconnected() {
        active = false
        instance = null
        netCallback?.let { try { getSystemService(android.net.ConnectivityManager::class.java).unregisterNetworkCallback(it) } catch (e: Exception) {} }
        netCallback = null
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) = handle(sbn)

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (sbn.key == navKey) {
            navKey = null
            navigating = false
            lastSent = ""
            Link.send(JSONObject().put("t", "nav_end"))
            // Terminaste la navegación en Maps: se va también la línea del estéreo.
            if (Store(this).destName != null) {
                Store(this).clearDest()
                RouteSender.pending = false
                Link.send(JSONObject().put("t", "route_clear"))
            }
        }
    }

    private fun handle(sbn: StatusBarNotification) {
        if (sbn.packageName != MAPS) return
        val n = sbn.notification
        val ongoing = (n.flags and Notification.FLAG_ONGOING_EVENT) != 0
        if (!ongoing && n.category != Notification.CATEGORY_NAVIGATION) return
        val e = n.extras
        val title = e.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = e.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        val sub = e.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString().orEmpty()
        if (title.isBlank() && text.isBlank()) return
        navKey = sbn.key
        navigating = true
        // La flecha de Maps puede venir como imagen "de hardware", que no se puede leer: se copia.
        val icon = try {
            icon(n)?.let { if (it.config == Bitmap.Config.HARDWARE) it.copy(Bitmap.Config.ARGB_8888, false) else it }
        } catch (e: Exception) {
            null
        }
        val iconHash = try { icon?.let { it.width * 31 + it.height + it.getPixel(it.width / 2, it.height / 2) * 17 + it.getPixel(it.width / 3, it.height / 3) } ?: 0 } catch (e: Exception) { 0 }
        val sig = "$title|$text|$sub|$iconHash"
        if (sig == lastSent) return
        lastSent = sig
        val m = JSONObject().put("t", "nav").put("title", title).put("text", text).put("sub", sub)
        if (icon != null && iconHash != lastIconHash) {
            lastIconHash = iconHash
            try { m.put("icon", png(icon)) } catch (e: Exception) {}
        } else if (icon != null) {
            m.put("same_icon", true)
        }
        Link.send(m)
        Link.navSent++
    }

    /** La flecha de giro: Maps la pone como ícono chico (el de la barra de estado); a veces, grande. */
    private fun icon(n: Notification): Bitmap? = try {
        val d = (n.getLargeIcon() ?: n.smallIcon)?.loadDrawable(this)
        if (d != null) d.setTint(android.graphics.Color.WHITE)
        when {
            d == null -> null
            d is BitmapDrawable -> d.bitmap
            d.intrinsicWidth > 0 -> Bitmap.createBitmap(maxOf(d.intrinsicWidth, 96), maxOf(d.intrinsicHeight, 96), Bitmap.Config.ARGB_8888).also {
                val c = Canvas(it); d.setBounds(0, 0, c.width, c.height); d.draw(c)
            }
            else -> null
        }
    } catch (e: Exception) {
        null
    }

    private fun png(b: Bitmap): String {
        val s = if (b.width > 96) Bitmap.createScaledBitmap(b, 96, 96 * b.height / b.width, true) else b
        val out = ByteArrayOutputStream()
        s.compress(Bitmap.CompressFormat.PNG, 100, out)
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

}

/**
 * Mensajes del estéreo. Los atiende la conexión misma (no el lector de notificaciones), así funcionan
 * aunque Android todavía no haya vuelto a enganchar el lector después de actualizar la app.
 */
object CarMessages {
    /** Del estéreo: "te saliste del recorrido" → otro recorrido desde donde está el auto. */
    fun handle(ctx: android.content.Context, m: JSONObject) {
        val store = Store(ctx)
        when (m.optString("t")) {
            // Recién conectado: el recorrido se manda con la primera posición del auto.
            "hello" -> {
                // Un recorrido viejo no se vuelve a mandar: solo si Maps está navegando o es de hace
                // menos de media hora. Si no, se borra.
                val fresh = MapsListener.navigating || System.currentTimeMillis() - store.destAt < 30 * 60_000L
                if (store.destName != null && !fresh) store.clearDest()
                RouteSender.pending = store.destName != null && fresh
                Fetcher.flush(ctx)
                Link.send(JSONObject().put("t", "space_get"))
            }
            "missing" -> m.optJSONArray("items")?.let { Fetcher.enqueue(ctx, it) }
            // Destino rápido tocado en el estéreo: recorrido a la pantalla del auto y Google Maps acá.
            "navigate" -> {
                val name = m.optString("name", "Destino")
                val lat = m.getDouble("lat")
                val lon = m.getDouble("lon")
                store.setDest(name, lat, lon)
                if (!RouteSender.sendFromBest(ctx)) RouteSender.pending = true
                Navigate.open(ctx, name, lat, lon)
                Link.refresh()
            }
            "pos" -> if (RouteSender.pending) {
                RouteSender.pending = false
                RouteSender.send(ctx, m.getDouble("lat"), m.getDouble("lon"), -1.0)
            }
            "arrived" -> store.clearDest()
            "car" -> { store.carStats = m.toString(); Link.refresh() }
            "space" -> { store.space = m.toString(); Link.refresh() }
            "gps_ok" -> GpsShare.stop(ctx)
            // Botón de actualizar del estéreo: si Maps navega, recorrido e indicación de nuevo;
            // si no, se borra lo que haya quedado.
            "sync" -> {
                if (MapsListener.navigating && store.destName != null) {
                    if (!RouteSender.sendFromBest(ctx)) RouteSender.pending = true
                } else {
                    store.clearDest()
                    RouteSender.pending = false
                    Link.send(JSONObject().put("t", "route_clear"))
                    if (!MapsListener.navigating) Link.send(JSONObject().put("t", "nav_end"))
                }
                MapsListener.resend()
                Link.refresh()
            }
            // Terminaste el recorrido desde el estéreo.
            "route_clear" -> {
                store.clearDest()
                RouteSender.pending = false
                Link.refresh()
            }
            "reroute" -> RouteSender.send(ctx, m.getDouble("lat"), m.getDouble("lon"), m.optDouble("bearing", -1.0))
        }
    }
}

/** Calcula el recorrido al destino guardado y lo manda al estéreo. */
object RouteSender {
    private val work = Executors.newSingleThreadExecutor()

    /** Hay un destino que todavía no se mandó (se manda con la próxima posición del auto). */
    @Volatile var pending = false

    /** Destino nuevo: si el auto está conectado y se sabe dónde está, ya; si no, cuando se conecte. */
    fun newDestination(ctx: android.content.Context) {
        if (!sendFromBest(ctx)) pending = true
    }

    /**
     * Desde dónde calcular: la posición del auto si es reciente; si el estéreo no tiene GPS (por
     * ejemplo, recién arranca o está bajo techo), la del celular, que va en el auto.
     */
    fun sendFromBest(ctx: android.content.Context): Boolean {
        val s = Store(ctx)
        if (System.currentTimeMillis() - s.carAt < 3 * 60_000L) {
            send(ctx, s.carLat, s.carLon, -1.0); return true
        }
        val here = PhoneLocation.recent(ctx) ?: return false
        send(ctx, here.latitude, here.longitude, -1.0)
        return true
    }

    fun send(ctx: android.content.Context, fromLat: Double, fromLon: Double, bearing: Double) {
        val store = Store(ctx)
        val name = store.destName ?: return
        if (fromLat == 0.0 && fromLon == 0.0) return
        val toLat = store.destLat
        val toLon = store.destLon
        work.execute {
            val p = Route.drive(fromLat, fromLon, toLat, toLon, bearing) ?: return@execute
            Link.send(
                JSONObject().put("t", "route").put("name", name).put("pts", p.polyline).put("dur", p.durationSec)
                    .put("dest", org.json.JSONArray().put(toLat).put(toLon))
            )
        }
    }
}
