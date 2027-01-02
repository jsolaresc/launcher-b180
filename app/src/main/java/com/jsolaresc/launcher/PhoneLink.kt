package com.jsolaresc.launcher

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothServerSocket
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.Base64
import org.json.JSONObject
import org.osmdroid.util.GeoPoint
import java.io.BufferedReader
import java.io.Closeable
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Conexión con la app del celular ("B180 Celular") por Bluetooth, al lado de la música.
 * El estéreo espera; el celular se conecta. Una línea JSON por mensaje.
 *
 * Del celular: "nav" (la indicación de Google Maps: título, texto, línea de abajo, flecha; va al
 * mismo cartel verde que la navegación del estéreo),
 * "nav_end", "route" (línea del recorrido, destino y duración) y "route_clear".
 * Al celular: "pos" (dónde está el auto, para "dónde lo dejé") y "reroute" (te saliste de la línea).
 * En los dos sentidos: "places" / "places_set" (destinos rápidos) y "trips" / "trips_set" (historial
 * de viajes; ver [TripLog]), más "trip_get" / "trip_route" (el recorrido de uno). El celular también edita el service ("service_set"). Además el celular manda la hora
 * ("time"), las versiones nuevas en pedazos ("apk_offer", "auto_offer", "apk"; ver [PhoneApk]) y las
 * llamadas ("call"); el estéreo le manda los reportes ("report").
 */
object PhoneLink {
    const val NAV_KEY = "celular"
    val UUID_LINK: UUID = UUID.fromString("6f5b1a80-b180-4c0a-9d1e-5a1d0c0b1801")

    data class Route(val points: List<GeoPoint>, val dest: GeoPoint, val name: String, val durationSec: Int)

    /** Última flecha que mandó Maps. */
    private var mapsArrow: android.graphics.Bitmap? = null

    @Volatile var connected = false
        private set
    var route: Route? = null
        private set
    var phoneName: String? = null
        private set

    /** Posición del celular (mientras el GPS del estéreo engancha), en el hilo principal. */
    var onPhoneFix: ((android.location.Location) -> Unit)? = null
    @Volatile var gpsOkSent = false

    /** Llamada en el celular; null si no hay. */
    data class Call(val name: String, val app: String, val ringing: Boolean, val canAnswer: Boolean, val canEnd: Boolean)
    var call: Call? = null
        private set

    /** Se editaron los destinos rápidos desde el celular (en el hilo principal). */
    val placesListeners = mutableListOf<() -> Unit>()

    /** Para no frenar la pantalla ni la lectura con mandadas largas. */
    private val sender = Executors.newSingleThreadExecutor()

    fun sendAsync(m: JSONObject): Boolean {
        if (!connected) return false
        sender.execute { send(m) }
        return true
    }

    /** Tarea que manda varios mensajes seguidos (reportes). */
    fun background(task: () -> Unit) = sender.execute { try { task() } catch (e: Exception) { Diag.log("celular", "error: ${e.message}") } }

    /** Cambió algo (en el hilo principal). */
    val listeners = mutableListOf<() -> Unit>()

    private val main = Handler(Looper.getMainLooper())
    private var thread: Thread? = null
    @Volatile private var server: BluetoothServerSocket? = null
    @Volatile private var socket: Closeable? = null
    @Volatile private var out: OutputStream? = null
    @Volatile private var running = false

    private fun changed() = main.post { listeners.toList().forEach { it() } }

    private var appContext: android.content.Context? = null
    private var received = 0

    fun start(ctx: android.content.Context) {
        appContext = ctx.applicationContext
        RouteGuide.start(ctx)
        if (running) return
        running = true
        thread = Thread({ loop() }, "phone-link").apply { isDaemon = true; start() }
    }

    fun stop() {
        running = false
        try { server?.close() } catch (e: Exception) {}
        try { socket?.close() } catch (e: Exception) {}
    }

    @Suppress("MissingPermission")
    private fun loop() {
        while (running) {
            val adapter = BluetoothAdapter.getDefaultAdapter()
            if (BuildConfig.DEBUG && adapter?.isEnabled != true) {
                // Emulador (sin Bluetooth): las dos apps de prueba se hablan por la red interna.
                debugSession()
                continue
            }
            if (adapter == null || !adapter.isEnabled) {
                Thread.sleep(20_000)
                continue
            }
            try {
                val srv = adapter.listenUsingRfcommWithServiceRecord("Launcher B180", UUID_LINK)
                server = srv
                val s = srv.accept()
                try { srv.close() } catch (e: Exception) {}
                server = null
                rememberAddress(s.remoteDevice?.address)
                handle(s.inputStream, s.outputStream, try { s.remoteDevice?.name } catch (e: Exception) { null }, s)
            } catch (e: Exception) {
                if (running) Thread.sleep(5_000)
            }
        }
    }

    private fun rememberAddress(mac: String?) {
        val p = appContext?.getSharedPreferences("phone_link", android.content.Context.MODE_PRIVATE) ?: return
        if (mac != null && mac != p.getString("mac", null)) p.edit().putString("mac", mac).apply()
    }

    /** Bluetooth del último celular con la app Mercedes: es al que llama Android Auto. No sale del estéreo. */
    fun address(ctx: android.content.Context): String? =
        ctx.getSharedPreferences("phone_link", android.content.Context.MODE_PRIVATE).getString("mac", null)

    private fun debugSession() {
        try {
            java.net.ServerSocket(18180, 1, java.net.InetAddress.getByName("127.0.0.1")).use { srv ->
                val s = srv.accept()
                handle(s.getInputStream(), s.getOutputStream(), "Emulador", s)
            }
        } catch (e: Exception) {
            Thread.sleep(3_000)
        }
    }

    private fun handle(input: InputStream, output: OutputStream, name: String?, s: Closeable) {
        socket = s
        out = output
        connected = true
        gpsOkSent = false
        phoneName = name
        Diag.log("celular", "conectado: ${phoneName ?: "?"}")
        changed()
        send(JSONObject().put("t", "hello").put("v", BuildConfig.VERSION_NAME).put("vc", BuildConfig.VERSION_CODE)
            .put("auto", appContext?.let { PhoneApk.Auto.clean(it); PhoneApk.Auto.installed(it) } ?: 0))
        appContext?.let { ctx ->
            send(Trip.carStats(ctx))
            send(Places.message(Places.load(ctx)))
            send(TripLog.message(ctx))
            background { Report.sendPending(ctx) }
        }
        // Temas sin portada: el celular los baja con su Wi-Fi y los trae la próxima vez.
        appContext?.let { ctx ->
            val items = Missing.list(ctx).take(300)
            if (items.isNotEmpty()) {
                val arr = org.json.JSONArray()
                items.forEach { arr.put(JSONObject().put("a", it.artist ?: "").put("t", it.title).put("al", it.album ?: "")) }
                send(JSONObject().put("t", "missing").put("items", arr))
            }
        }
        try {
            val reader = BufferedReader(InputStreamReader(input, Charsets.UTF_8))
            while (running) {
                val line = reader.readLine() ?: break
                try {
                    onMessage(JSONObject(line))
                } catch (e: Exception) {
                }
            }
        } catch (e: Exception) {
        }
        try { s.close() } catch (e: Exception) {}
        socket = null
        out = null
        connected = false
        mapsArrow = null
        // Sin celular no hay indicaciones; la línea queda hasta llegar (puede ser solo un corte).
        main.post { Nav.remove(NAV_KEY); RouteGuide.onNavEnd(); call = null }
        Diag.log("celular", "desconectado")
        changed()
    }

    private fun onMessage(m: JSONObject) {
        when (m.optString("t")) {
            "nav" -> {
                val icon = m.optString("icon").takeIf { it.isNotEmpty() }?.let {
                    try {
                        val b = Base64.decode(it, Base64.DEFAULT)
                        BitmapFactory.decodeByteArray(b, 0, b.size)
                    } catch (e: Exception) {
                        null
                    }
                }
                // Si la flecha es la misma de antes, el celular no la repite.
                val arrow = icon ?: if (m.optBoolean("same_icon")) mapsArrow else null
                mapsArrow = arrow
                // Mismo cartel que la navegación del estéreo (Nav), con la flecha de Maps.
                main.post {
                    val info = Nav.Info(NAV_KEY, m.optString("title").ifBlank { null }, m.optString("text").ifBlank { null }, m.optString("sub").ifBlank { null }, arrow, tintIcon = true)
                    Nav.update(info)
                    RouteGuide.onNav(info, arrow != null)
                }
            }
            "nav_end" -> main.post { Nav.remove(NAV_KEY); RouteGuide.onNavEnd() }
            "route" -> {
                val pts = RouteGuide.join(decodePolyline(m.optString("pts")))
                val d = m.optJSONArray("dest")
                if (pts.size >= 2 && d != null) {
                    route = Route(pts, GeoPoint(d.getDouble(0), d.getDouble(1)), m.optString("name"), m.optInt("dur"))
                    Diag.log("celular", "recorrido a ${m.optString("name")}: ${pts.size} puntos")
                    changed()
                }
            }
            "route_clear" -> clearRoute(m.optString("why").ifEmpty { "lo pidió el celular" })
            "space_get" -> appContext?.let { RemoteSpace.sendSummary(it) }
            "space_delete" -> appContext?.let { ctx ->
                val arr = m.optJSONArray("ids") ?: return@let
                RemoteSpace.delete(ctx, (0 until arr.length()).map { arr.getString(it) })
            }
            "service_done" -> appContext?.let { ctx ->
                Trip.serviceDone(ctx)
                Diag.log("viaje", "service marcado desde el celular")
                send(Trip.carStats(ctx))
            }
            "service_set" -> appContext?.let { ctx ->
                Trip.setServiceFromPhone(ctx, m.getInt("every"), m.getDouble("at"), m.getLong("id"))
                Diag.log("viaje", "service editado desde el celular")
                send(Trip.carStats(ctx))
                changed()
            }
            "trips_set" -> appContext?.let { TripLog.fromPhone(it, m) }
            // El recorrido va aparte y solo si la otra punta no lo tiene: la lista queda corta.
            "trip_get" -> appContext?.let { ctx ->
                val ids = m.getJSONArray("ids")
                background { for (i in 0 until ids.length()) TripLog.routeMessage(ctx, ids.getLong(i))?.let { send(it) } }
            }
            "trip_route" -> appContext?.let { TripLog.onRoute(it, m) }
            "time" -> {
                val before = RealTime.now()
                RealTime.setFromPhone(m.getLong("ms"))
                Diag.log("hora", "la pasó el celular (corrige ${(RealTime.now() - before) / 1000} s)")
                changed()
            }
            "places_set" -> appContext?.let { ctx ->
                val items = m.optJSONArray("items") ?: return@let
                main.post {
                    Places.fromPhone(ctx, items, m.optBoolean("rutas"))
                    placesListeners.toList().forEach { it() }
                }
            }
            "report_get" -> appContext?.let { ctx ->
                background { Report.sendText(ctx, Report.build(ctx, Report.usbRoots()), "pedido") }
            }
            "report_ok" -> appContext?.let { Report.received(it, m.getLong("id")) }
            "apk_offer" -> appContext?.let { PhoneApk.Launcher.onOffer(it, m) }
            "auto_offer" -> appContext?.let { PhoneApk.Auto.onOffer(it, m) }
            "apk" -> appContext?.let { PhoneApk.chunk(it, m) }
            "auto_seen" -> Diag.log("android auto", "el celular reconoce al estéreo para Android Auto: antes ${m.optString("before")}, ahora ${m.optString("after")}")
            "audio" -> SoundWatch.onPhoneAudio(m)
            "call" -> main.post {
                call = if (m.optString("state") == "end") null
                else Call(m.optString("name").ifBlank { "Llamada" }, m.optString("app"), m.optString("state") == "ringing", m.optBoolean("answer"), m.optBoolean("end"))
                changed()
            }
            "car_get" -> appContext?.let { send(Trip.carStats(it)) }
            "phone_pos" -> {
                val loc = android.location.Location("celular").apply {
                    latitude = m.getDouble("lat"); longitude = m.getDouble("lon")
                    accuracy = m.optDouble("acc", 20.0).toFloat()
                    if (m.has("speed")) speed = m.getDouble("speed").toFloat()
                    if (m.has("bearing")) bearing = m.getDouble("bearing").toFloat()
                    time = RealTime.now()
                    elapsedRealtimeNanos = android.os.SystemClock.elapsedRealtimeNanos()
                }
                main.post { onPhoneFix?.invoke(loc) }
            }
            "media" -> appContext?.let { ctx ->
                val a = m.optString("a").ifBlank { null }
                val t = m.optString("t_title")
                if (t.isBlank()) return@let
                var got = false
                m.optString("jpg").takeIf { it.isNotEmpty() }?.let {
                    got = Covers.store(ctx, a, t, m.optString("al").ifBlank { null }, m.optString("disc").ifBlank { null }, Base64.decode(it, Base64.DEFAULT))
                }
                m.optString("lrc").takeIf { it.isNotBlank() }?.let { Lyrics.store(ctx, a, t, it) }
                if (got || m.optBoolean("done")) Missing.remove(ctx, a, t)
                received++
                if (received % 20 == 1) Diag.log("celular", "portadas/letras recibidas del celular: $received")
            }
        }
    }

    /** Solo para las capturas (modo demo). */
    fun demoRoute(points: List<GeoPoint>) {
        route = Route(points, points.last(), "Destino", 720)
        changed()
    }

    /** Navegando sin destino conocido: el tramo hasta el próximo giro. */
    var step: List<GeoPoint>? = null
        private set

    fun showStep(points: List<GeoPoint>?) {
        if (points == null && step == null) return
        step = points
        changed()
    }

    fun clearRoute(why: String) {
        if (route == null) return
        Diag.log("celular", "se borra el recorrido: $why")
        route = null
        changed()
    }

    fun send(m: JSONObject): Boolean {
        val o = out ?: return false
        return try {
            synchronized(this) {
                o.write((m.toString() + "\n").toByteArray(Charsets.UTF_8))
                o.flush()
            }
            true
        } catch (e: Exception) {
            false
        }
    }

    /** Polyline de Google/OSRM (precisión 5). */
    fun decodePolyline(s: String): List<GeoPoint> = Track.decode(s).map { GeoPoint(it[0], it[1]) }
}
