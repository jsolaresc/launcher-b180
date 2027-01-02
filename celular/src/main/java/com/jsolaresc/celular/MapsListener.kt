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

    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    /** Maps terminó de verdad (no volvió a navegar en un rato): se va también la línea del estéreo. */
    private val finish = Runnable {
        val s = Store(this)
        if (navigating) return@Runnable
        s.navAt = 0
        if (s.destName == null) return@Runnable
        s.clearDest()
        RouteSender.pending = false
        Link.send(JSONObject().put("t", "route_clear").put("why", "terminó la navegación en Maps"))
        Link.refresh()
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
        Calls.removed(sbn)
        if (sbn.key == navKey) {
            navKey = null
            navigating = false
            lastSent = ""
            Link.send(JSONObject().put("t", "nav_end"))
            // Maps también saca su notificación al cambiar de destino, al recalcular con otra ruta o en
            // una parada: se espera a ver si sigue. Al salir o en una ruta con paradas, un rato más.
            val s = Store(this)
            val slow = s.destSaved || System.currentTimeMillis() - s.destAt < 2 * 60_000L
            main.removeCallbacks(finish)
            main.postDelayed(finish, if (slow) 180_000L else 20_000L)
        }
    }

    private fun handle(sbn: StatusBarNotification) {
        if (sbn.packageName != MAPS) {
            try { Calls.posted(this, sbn) } catch (e: Exception) {}
            return
        }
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
        main.removeCallbacks(finish)
        // La flecha de Maps puede venir como imagen "de hardware", que no se puede leer: se copia.
        val icon = try {
            icon(n)?.let { if (it.config == Bitmap.Config.HARDWARE) it.copy(Bitmap.Config.ARGB_8888, false) else it }
        } catch (e: Exception) {
            null
        }
        // Con la imagen entera: mirando pocos puntos, dos flechas distintas parecían la misma.
        val iconHash = try {
            icon?.let { b -> IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }.contentHashCode() } ?: 0
        } catch (e: Exception) { 0 }
        val sig = "$title|$text|$sub|$iconHash"
        if (sig == lastSent) return
        lastSent = sig
        Store(this).navAt = System.currentTimeMillis()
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
    private fun audio(ctx: android.content.Context): JSONObject {
        val am = ctx.getSystemService(android.media.AudioManager::class.java)
        val a2dp = try {
            android.bluetooth.BluetoothAdapter.getDefaultAdapter()?.getProfileConnectionState(android.bluetooth.BluetoothProfile.A2DP) ?: -1
        } catch (e: SecurityException) { -1 }
        return JSONObject().put("t", "audio").put("playing", am.isMusicActive).put("a2dp", a2dp)
            .put("vol", am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC))
            .put("max", am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC))
    }

    /** Del estéreo: "te saliste del recorrido" → otro recorrido desde donde está el auto. */
    fun handle(ctx: android.content.Context, m: JSONObject) {
        val store = Store(ctx)
        when (m.optString("t")) {
            // Recién conectado: el recorrido se manda con la primera posición del auto.
            "hello" -> {
                // Las versiones viejas del launcher solo mandan el nombre ("0.1.105").
                store.stereoVersion = m.optInt("vc", m.optString("v").substringAfterLast('.').toIntOrNull() ?: 0)
                // Las que no lo mandan tampoco saben recibir Android Auto: -1.
                Updates.setStereoAuto(ctx, m.optInt("auto", -1))
                Updates.sendOffer(ctx)
                Updates.checkOnWifi(ctx)
                Calls.resend()
                // El estéreo recién prendido no tiene la indicación ni la flecha.
                MapsListener.resend()
                // Un recorrido viejo no se vuelve a mandar: solo si Maps está navegando o es de hace
                // menos de media hora. Si no, se borra.
                val fresh = MapsListener.navigating || System.currentTimeMillis() - maxOf(store.destAt, store.navAt) < 30 * 60_000L
                if (store.destName != null && !fresh) store.clearDest()
                RouteSender.pending = store.destName != null && fresh
                Fetcher.flush(ctx)
                Service.push(ctx)
                Link.send(JSONObject().put("t", "space_get"))
            }
            "missing" -> m.optJSONArray("items")?.let { Fetcher.enqueue(ctx, it) }
            // Destino rápido tocado en el estéreo: recorrido a la pantalla del auto y Google Maps acá.
            "navigate" -> {
                val name = m.optString("name", "Destino")
                val lat = m.getDouble("lat")
                val lon = m.getDouble("lon")
                val via = SavedRoute.points(m.optJSONArray("via"))
                store.setDest(name, lat, lon, via)
                RouteSender.newDestination(ctx)
                Navigate.open(ctx, name, lat, lon, via)
                Link.refresh()
            }
            "pos" -> {
                val lat = m.getDouble("lat")
                val lon = m.getDouble("lon")
                Trips.onPoint(ctx, lat, lon)
                ParkExtras.onCarAt(ctx, lat, lon)
                RouteSender.passed(store, lat, lon)
                if (RouteSender.pending) {
                    RouteSender.pending = false
                    RouteSender.send(ctx, lat, lon, -1.0)
                }
            }
            "places" -> QuickPlaces.onStereo(ctx, m.getJSONArray("items"), m.optBoolean("rutas"))
            "report" -> Reports.onPart(ctx, m)
            "apk_want" -> Updates.onWant(ctx, m)
            "apk_done" -> Updates.onDone(ctx, m.getInt("v"), m.optString("k") == Updates.AUTO)
            "apk_full" -> Updates.onFull(m.optString("k") == Updates.AUTO)
            "auto_open" -> AutoSeen.refresh(ctx)
            "auto_have" -> Updates.onAutoInstalled(ctx, m.getInt("v"))
            "call_do" -> Calls.act(ctx, m.getString("do"))
            // El estéreo no oye la música: qué ve este celular.
            "audio_get" -> Link.send(audio(ctx))
            "arrived" -> store.clearDest()
            "car" -> {
                store.carStats = m.toString()
                Trips.onTotal(ctx, m.optDouble("total", 0.0))
                Service.onCar(ctx, m)
                CarWidget.update(ctx)
                Link.refresh()
            }
            "trips" -> m.optJSONArray("items")?.let { Trips.onStereo(ctx, it) }
            "trip_get" -> Trips.sendRoutes(ctx, m.getJSONArray("ids"))
            "trip_route" -> Trips.onRoute(ctx, m)
            "space" -> { store.space = m.toString(); Link.refresh() }
            "gps_ok" -> GpsShare.stop(ctx)
            // Botón de actualizar del estéreo: si Maps navega, recorrido e indicación de nuevo;
            // si no, se borra lo que haya quedado.
            "sync" -> {
                // Recién actualizada la app, el lector de notificaciones puede no haber enganchado todavía.
                val navigating = MapsListener.navigating || (!MapsListener.active && System.currentTimeMillis() - store.navAt < 5 * 60_000L)
                if (navigating && store.destName != null) {
                    if (!RouteSender.sendFromBest(ctx)) RouteSender.pending = true
                } else {
                    store.clearDest()
                    RouteSender.pending = false
                    Link.send(JSONObject().put("t", "route_clear").put("why", "botón de actualizar, sin navegación con destino"))
                    if (!navigating) Link.send(JSONObject().put("t", "nav_end"))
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
            "reroute" -> RouteSender.reroute(ctx, m.getDouble("lat"), m.getDouble("lon"), m.optDouble("bearing", -1.0))
        }
    }
}

/** Calcula el recorrido al destino guardado y lo manda al estéreo. */
object RouteSender {
    private val work = Executors.newSingleThreadExecutor()

    /** Hay un destino que todavía no se mandó (se manda con la próxima posición del auto). */
    @Volatile var pending = false

    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    @Volatile private var request = 0
    @Volatile private var failed = 0

    /** Destino nuevo: si el auto está conectado y se sabe dónde está, ya; si no, cuando se conecte. */
    fun newDestination(ctx: android.content.Context) {
        failed = 0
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

    private fun meters(aLat: Double, aLon: Double, bLat: Double, bLon: Double) =
        FloatArray(1).also { android.location.Location.distanceBetween(aLat, aLon, bLat, bLon, it) }[0]

    /** Ruta guardada: el auto pasó por un punto (a menos de 150 m), así que ese y los anteriores ya no van. */
    fun passed(s: Store, lat: Double, lon: Double) {
        val via = s.destVia
        val i = via.indexOfLast { meters(lat, lon, it.lat, it.lon) < 150 }
        if (i >= 0) s.destVia = via.drop(i + 1)
    }

    /**
     * Otro recorrido desde un punto que puede estar adelante del auto (después del próximo giro):
     * los puntos de la ruta guardada que quedan entre el auto y ahí no se repiten.
     */
    fun reroute(ctx: android.content.Context, lat: Double, lon: Double, bearing: Double) {
        val s = Store(ctx)
        var via = s.destVia
        while (via.isNotEmpty() && System.currentTimeMillis() - s.carAt < 60_000L) {
            val v = via[0]
            val around = meters(s.carLat, s.carLon, v.lat, v.lon) + meters(v.lat, v.lon, lat, lon)
            if (around > meters(s.carLat, s.carLon, lat, lon) * 1.1f + 50) break
            via = via.drop(1)
        }
        send(ctx, lat, lon, bearing, via)
    }

    fun send(ctx: android.content.Context, fromLat: Double, fromLon: Double, bearing: Double, via: List<SavedRoute.Pt> = Store(ctx).destVia) {
        val store = Store(ctx)
        val name = store.destName ?: return
        if (fromLat == 0.0 && fromLon == 0.0) return
        val toLat = store.destLat
        val toLon = store.destLon
        val n = ++request
        work.execute {
            // Un pedido más nuevo reemplaza a este.
            if (n != request) return@execute
            val p = Route.drive(fromLat, fromLon, toLat, toLon, bearing, via)
            if (p == null) {
                // Sin señal o el servidor no contestó: se vuelve a pedir desde donde esté el auto.
                if (failed++ < 6) main.postDelayed({ if (n == request && Store(ctx).destName != null && !sendFromBest(ctx)) pending = true }, 10_000L * failed)
                return@execute
            }
            failed = 0
            Link.send(
                JSONObject().put("t", "route").put("name", name).put("pts", p.polyline).put("dur", p.durationSec)
                    .put("dest", org.json.JSONArray().put(toLat).put(toLon))
            )
        }
    }
}
