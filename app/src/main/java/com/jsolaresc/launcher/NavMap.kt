package com.jsolaresc.launcher

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Point
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.widget.TextView
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.MapTileProviderBasic
import org.osmdroid.views.overlay.TilesOverlay
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import org.osmdroid.tileprovider.tilesource.XYTileSource
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.CopyrightOverlay
import org.osmdroid.views.overlay.Overlay
import java.io.File

/**
 * Mapa propio: posición y rumbo por GPS, velocidad y seguimiento.
 * Usa teselas oscuras de CARTO (datos de OpenStreetMap). Lo que ya se vio queda
 * guardado en el estéreo, así que esas zonas se ven también sin señal.
 */
/** Posición que manda el celular mientras el GPS del estéreo engancha. */
const val PHONE_PROVIDER = "celular"

class NavMap(private val activity: Activity, root: View) : LocationListener {

    companion object {
        private val BUENOS_AIRES = GeoPoint(-34.6037, -58.3816)
        /** Se ven dos o tres cuadras adelante; usa las teselas del nivel 16, las del mapa guardado. */
        private const val FOLLOW_ZOOM = 16.4
        /** Hasta dónde se recuerda el zoom elegido con los dedos. */
        private const val FOLLOW_MIN = 14.0
        private const val FOLLOW_MAX = 18.5
        /** La flecha va más abajo del centro: se ve más de lo que viene. */
        private const val FOLLOW_OFFSET = 0.17f
        /** 1/1/2025: un GPS que informa algo anterior tiene la falla de la vuelta de semana. */
        private const val GPS_MIN_VALID = 1_735_689_600_000L
        private const val GPS_ROLLOVER = 1024L * 7 * 24 * 3600 * 1000

        /** Oscuro en dos capas: calles sin nombres + nombres en alta resolución (se leen mucho mejor). */
        val DARK_TILES = CartoTiles("CartoDarkBase", "dark_nolabels")
        val DARK_LABELS = CartoTiles("CartoDarkLabels2x", "dark_only_labels", retina = true)
        /** Claro sin nombres (cuando los dibuja el launcher). */
        val LIGHT_BASE = CartoTiles("CartoLightBase", "rastertiles/voyager_nolabels")

        /** Más contraste para el oscuro: el original es muy tenue en la pantalla del estéreo. */
        private fun contrast(scale: Float, offset: Float, saturation: Float): ColorMatrixColorFilter {
            val m = ColorMatrix()
            m.setSaturation(saturation)
            m.postConcat(
                ColorMatrix(
                    floatArrayOf(
                        scale, 0f, 0f, 0f, offset,
                        0f, scale, 0f, 0f, offset,
                        0f, 0f, scale, 0f, offset,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            )
            return ColorMatrixColorFilter(m)
        }
        val LIGHT_TILES = CartoTiles("CartoVoyager2", "rastertiles/voyager")

        /** Teselas, contraste y nombres de calles: igual en el mapa del inicio y en el de un viaje. */
        fun dress(map: MapView, ctx: Context) {
            val app = ctx.applicationContext
            val night = Theme.isNight(ctx)
            // Con calles-amba cargado, los nombres los dibuja el launcher (derechos y grandes):
            // las teselas van sin nombres. Sin ese archivo, se usan los nombres de CARTO.
            val ownLabels = Roads.available(ctx)
            val tiles = when {
                night -> DARK_TILES
                ownLabels -> LIGHT_BASE
                else -> LIGHT_TILES
            }
            // Proveedor propio para poder no guardar lo recorrido (opción en Ajustes).
            map.tileProvider = MapTileProviderBasic(app, tiles, TileCache(app))
            map.setTileSource(tiles)
            if (night) {
                map.overlayManager.tilesOverlay.setColorFilter(contrast(1.8f, -8f, 0.6f))
                // Mientras carga, fondo oscuro (el gris de osmdroid, con más contraste, quedaba blanco).
                map.overlayManager.tilesOverlay.loadingBackgroundColor = Color.rgb(12, 12, 12)
                map.overlayManager.tilesOverlay.loadingLineColor = Color.rgb(12, 12, 12)
            }
            if (ownLabels) {
                map.overlays.add(0, StreetLabels(app, night))
            } else if (night) {
                val labels = TilesOverlay(
                    MapTileProviderBasic(app, DARK_LABELS, TileCache(app)),
                    app
                )
                labels.loadingBackgroundColor = Color.TRANSPARENT
                labels.loadingLineColor = Color.TRANSPARENT
                labels.setColorFilter(contrast(1.6f, 0f, 1f))
                map.overlays.add(0, labels)
            }
        }

        /** Debe llamarse antes de inflar el layout que contiene el MapView. */
        fun configure(ctx: Context) {
            val base = File(ctx.filesDir, "osmdroid")
            Configuration.getInstance().apply {
                userAgentValue = ctx.packageName
                osmdroidBasePath = base
                osmdroidTileCache = File(base, "tiles")
                // Hasta ~1,5 GB de mapa guardado (AMBA en los dos temas entra);
                // al pasarse, borra lo más viejo. El estéreo tiene ~8 GB libres.
                tileFileSystemCacheMaxBytes = 1536L * 1024 * 1024
                tileFileSystemCacheTrimBytes = 1300L * 1024 * 1024
                cacheMapTileCount = 12
                tileDownloadThreads = 2
            }
        }
    }

    private val map: MapView = root.findViewById(R.id.map)
    private val statusText: TextView = root.findViewById(R.id.map_status)
    private val recenter: View = root.findViewById(R.id.btn_recenter)
    private val locationManager = activity.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private val me = MeOverlay(activity)

    /** Calle por la que vas: se muestra debajo de la flecha. */
    var street: String?
        get() = me.street
        set(value) {
            if (value != me.street) {
                me.street = value
                map.invalidate()
            }
        }

    private var follow = true
    private val zoomPrefs = activity.getSharedPreferences("map_zoom", Context.MODE_PRIVATE)

    /** Zoom con el que sigue al auto: el último que elegiste con dos dedos. */
    private var followZoom = zoomPrefs.getFloat("follow", FOLLOW_ZOOM.toFloat()).toDouble()

    private fun saveFollowZoom() {
        val z = map.zoomLevelDouble.coerceIn(FOLLOW_MIN, FOLLOW_MAX)
        if (z == followZoom) return
        followZoom = z
        zoomPrefs.edit().putFloat("follow", z.toFloat()).apply()
    }

    /** Dónde queda la flecha en la pantalla; al elegir un lugar, el centro es el de la mira. */
    private fun placeCenter(following: Boolean) {
        val at = map.projection.currentCenter
        map.setMapCenterOffset(0, if (following) (map.height * FOLLOW_OFFSET).toInt() else 0)
        map.controller.setCenter(GeoPoint(at.latitude, at.longitude))
    }
    var lastFix: Location? = null
        private set
    private var running = false
    private var gpsStatus: String? = null
    private var gpsPrimed = false

    /** Cada ubicación nueva (para velocidad, máxima, distancias y clima). */
    var onLocation: ((Location) -> Unit)? = null

    /** Sin internet: el mapa usa lo guardado y se avisa. */
    var offline = false
        set(value) {
            field = value
            renderStatus()
        }

    /** Centro del mapa, para guardar un lugar. */
    val center: GeoPoint get() = map.mapCenter as GeoPoint

    /** Recorrido que manda el celular (línea azul con borde, debajo de la flecha). */
    private var routeLine: org.osmdroid.views.overlay.Polyline? = null
    private var routeCasing: org.osmdroid.views.overlay.Polyline? = null

    fun setRoute(points: List<GeoPoint>?) {
        routeLine?.let { map.overlays.remove(it) }
        routeCasing?.let { map.overlays.remove(it) }
        routeDone?.let { map.overlays.remove(it) }
        routeLine = null
        routeCasing = null
        routeDone = null
        routePoints = emptyList()
        if (points != null && points.size >= 2) {
            val d = activity.resources.displayMetrics.density
            val casing = org.osmdroid.views.overlay.Polyline(map).apply {
                setPoints(points)
                // Borde: el color del diseño, más oscuro.
                val a = activity.getColor(R.color.accent)
                outlinePaint.color = Color.rgb(Color.red(a) * 45 / 100, Color.green(a) * 45 / 100, Color.blue(a) * 45 / 100)
                outlinePaint.strokeWidth = 10f * d
                outlinePaint.strokeCap = Paint.Cap.ROUND
                outlinePaint.strokeJoin = Paint.Join.ROUND
                outlinePaint.isAntiAlias = true
                setOnClickListener { _, _, _ -> false }
            }
            val line = org.osmdroid.views.overlay.Polyline(map).apply {
                setPoints(points)
                outlinePaint.color = activity.getColor(R.color.accent)
                outlinePaint.strokeWidth = 6.5f * d
                outlinePaint.strokeCap = Paint.Cap.ROUND
                outlinePaint.strokeJoin = Paint.Join.ROUND
                outlinePaint.isAntiAlias = true
                setOnClickListener { _, _, _ -> false }
            }
            // Lo ya recorrido va en gris, debajo de lo que falta (como Maps).
            val done = org.osmdroid.views.overlay.Polyline(map).apply {
                setPoints(listOf(points[0], points[0]))
                outlinePaint.color = Color.argb(200, 120, 124, 130)
                outlinePaint.strokeWidth = 6.5f * d
                outlinePaint.strokeCap = Paint.Cap.ROUND
                outlinePaint.strokeJoin = Paint.Join.ROUND
                outlinePaint.isAntiAlias = true
                setOnClickListener { _, _, _ -> false }
            }
            val at = map.overlays.indexOf(me).coerceAtLeast(0)
            map.overlays.add(at, line)
            map.overlays.add(at, casing)
            map.overlays.add(at, done)
            routeLine = line
            routeCasing = casing
            routeDone = done
            routePoints = points
            routeIndex = 0
            lastFix?.let { routeProgress(it) }
        }
        map.invalidate()
    }

    private var routeDone: org.osmdroid.views.overlay.Polyline? = null
    private var routePoints: List<GeoPoint> = emptyList()
    private var routeIndex = 0

    /** Avanza el recorrido: lo que quedó atrás pasa a gris y la línea azul arranca donde estás. */
    private fun routeProgress(loc: Location) {
        val pts = routePoints
        val line = routeLine ?: return
        if (pts.size < 2) return
        val here = GeoPoint(loc.latitude, loc.longitude)
        // Busca el tramo más cercano desde donde se iba (no hacia atrás), en los próximos ~200 puntos.
        var best = routeIndex
        var bestD = Double.MAX_VALUE
        for (i in routeIndex until minOf(pts.size - 1, routeIndex + 200)) {
            val d = here.distanceToAsDouble(pts[i])
            if (d < bestD) { bestD = d; best = i }
        }
        if (bestD > 60) return // fuera del recorrido: se deja como está (se pide otro)
        routeIndex = best
        val remaining = listOf(here) + pts.subList(minOf(best + 1, pts.size - 1), pts.size)
        val done = pts.subList(0, best + 1) + here
        line.setPoints(remaining)
        routeCasing?.setPoints(remaining)
        routeDone?.setPoints(done)
    }

    private var picking = false

    /** Mientras se elige un lugar, el mapa no sigue al auto. */
    fun setPicking(picking: Boolean) {
        this.picking = picking
        if (picking) {
            follow = false
            recenter.visibility = View.GONE
            placeCenter(false)
        } else {
            follow = true
            placeCenter(true)
            map.controller.setZoom(followZoom)
            lastFix?.let { map.controller.setCenter(GeoPoint(it.latitude, it.longitude)) }
        }
    }

    init {
        dress(map, activity)
        map.setMultiTouchControls(true)
        map.zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
        map.isTilesScaledToDpi = true
        map.minZoomLevel = 4.0
        map.maxZoomLevel = 19.0
        map.controller.setZoom(followZoom)
        map.controller.setCenter(BUENOS_AIRES)
        // El alto cambia al pasar a pantalla completa.
        map.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top != oldBottom - oldTop) map.post { placeCenter(!picking) }
        }

        val copyright = CopyrightOverlay(activity)
        copyright.setTextColor(Color.parseColor("#8A93A0"))
        copyright.setTextSize(9)
        map.overlays.add(copyright)
        map.overlays.add(me)

        // Con dos dedos se acerca o se aleja y sigue al auto. Si movés el mapa con un dedo, deja de
        // seguirte hasta que toques "centrar".
        map.setOnTouchListener { _, event -> onTouch(event) }
        recenter.setOnClickListener {
            follow = true
            recenter.visibility = View.GONE
            val at = lastFix?.let { GeoPoint(it.latitude, it.longitude) }
            if (at == null) map.controller.setZoom(followZoom)
            else map.controller.animateTo(at, followZoom, 600L, -(me.bearing ?: 0f))
        }
    }

    private val slop = android.view.ViewConfiguration.get(activity).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    /** Pellizco en curso siguiendo al auto: separación de los dedos y zoom al empezar. */
    private var pinchSpan = 0f
    private var pinchZoom = 0.0
    /** El gesto ya fue un pellizco: lo que quede de él no mueve el mapa. */
    private var pinched = false
    /** En este gesto se dejó de seguir al auto. */
    private var dragged = false

    private fun span(e: MotionEvent) = Math.hypot((e.getX(0) - e.getX(1)).toDouble(), (e.getY(0) - e.getY(1)).toDouble()).toFloat()

    /** true: lo atiende el launcher; false: el mapa, como siempre. */
    private fun onTouch(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pinched = false
                dragged = false
                downX = e.x
                downY = e.y
            }
            MotionEvent.ACTION_POINTER_DOWN -> if ((follow || dragged) && e.pointerCount == 2) {
                // El primer dedo se corrió antes de apoyar el segundo: igual es un pellizco.
                if (dragged) {
                    dragged = false
                    follow = true
                    recenter.visibility = View.GONE
                    me.point?.let { map.controller.setCenter(it) }
                }
                pinched = true
                pinchSpan = span(e)
                pinchZoom = map.zoomLevelDouble
            }
            MotionEvent.ACTION_MOVE -> when {
                pinched -> if (e.pointerCount >= 2 && pinchSpan > 0f) {
                    val z = pinchZoom + Math.log((span(e) / pinchSpan).toDouble().coerceAtLeast(0.01)) / Math.log(2.0)
                    map.controller.setZoom(z.coerceIn(map.minZoomLevel, map.maxZoomLevel))
                }
                follow && Math.hypot((e.x - downX).toDouble(), (e.y - downY).toDouble()) > slop -> {
                    // El doble toque también acerca: se guarda el zoom que tenía.
                    saveFollowZoom()
                    follow = false
                    dragged = true
                    recenter.visibility = View.VISIBLE
                }
            }
            // Al sacar o sumar un dedo, los que quedan son otros: hay que medir de nuevo.
            MotionEvent.ACTION_POINTER_UP -> if (pinched) pinchSpan = 0f
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (pinched) saveFollowZoom()
        }
        return pinched
    }

    fun hasPermission() =
        activity.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    fun start() {
        map.onResume()
        if (!hasPermission()) {
            showStatus(activity.getString(R.string.gps_no_permission))
            return
        }
        if (running) return
        running = true
        val gpsOn = try {
            locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)
        } catch (e: Exception) {
            false
        }
        primeGps()
        try {
            locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, this)
        } catch (e: Exception) {
        }
        // Mientras el GPS no engancha, la ubicación por WiFi/red (si el estéreo la tiene) ubica el mapa.
        try {
            if (locationManager.allProviders.contains(LocationManager.NETWORK_PROVIDER)) {
                locationManager.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 5000L, 0f, this)
            }
        } catch (e: Exception) {
        }
        try {
            locationManager.registerGnssStatusCallback(gnssCallback)
        } catch (e: Exception) {
        }
        val last = try {
            locationManager.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                ?: locationManager.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
        } catch (e: Exception) {
            null
        }
        // Sin ubicación del sistema (pasa al apagar el estéreo): la última que guardó el launcher.
        val start = last ?: savedPosition()
        if (start != null) onLocationChanged(start)
        if (!gpsOn) showStatus(activity.getString(R.string.gps_off))
        else if (start == null) showStatus(activity.getString(R.string.gps_searching))
        else showStatus(staleText(null))
    }

    fun stop() {
        map.onPause()
        if (running) {
            try {
                locationManager.removeUpdates(this)
                locationManager.unregisterGnssStatusCallback(gnssCallback)
            } catch (e: Exception) {
            }
        }
        running = false
    }

    private fun showStatus(text: String?) {
        gpsStatus = text
        renderStatus()
    }

    private fun renderStatus() {
        // Sin conexión no se avisa en el mapa: ya lo muestra el ícono de WiFi del dock.
        val text = gpsStatus
        statusText.text = text
        statusText.visibility = if (text == null) View.GONE else View.VISIBLE
    }

    /**
     * Arranque en frío más rápido: pide al sistema que le pase la hora y los datos de ayuda
     * (XTRA/EPO) al chip GPS. Si el estéreo no los soporta, no pasa nada. Una vez por arranque.
     */
    private fun primeGps() {
        if (gpsPrimed) return
        gpsPrimed = true
        for (cmd in listOf("force_time_injection", "force_xtra_injection")) {
            try {
                locationManager.sendExtraCommand(LocationManager.GPS_PROVIDER, cmd, null)
            } catch (e: Exception) {
            }
        }
    }

    /** Satélites a la vista y usados: se muestra mientras busca, para saber que avanza. */
    private val gnssCallback = object : android.location.GnssStatus.Callback() {
        override fun onSatelliteStatusChanged(status: android.location.GnssStatus) {
            if (android.os.SystemClock.elapsedRealtime() - lastGpsAt < 5000) return
            var used = 0
            val cn0 = ArrayList<Float>()
            for (i in 0 until status.satelliteCount) {
                if (status.usedInFix(i)) used++
                cn0.add(status.getCn0DbHz(i))
            }
            // Señal de los 4 mejores satélites: menos de ~25 dB suele ser antena tapada o mal ubicada.
            val best = cn0.sortedDescending().take(4)
            val signal = if (best.isEmpty()) 0 else best.average().toInt()
            val sats = activity.getString(R.string.gps_searching_sats, used, status.satelliteCount, signal)
            Diag.gnss = "$used usados de ${status.satelliteCount} · $signal dB (sin posición)"
            val text = when {
                lastFix?.provider == LocationManager.NETWORK_PROVIDER -> activity.getString(R.string.gps_approx)
                lastFix?.provider == PHONE_PROVIDER -> activity.getString(R.string.gps_phone)
                lastFix != null -> staleText(activity.getString(R.string.gps_sats_short, used, status.satelliteCount, signal))
                else -> sats
            }
            activity.runOnUiThread { showStatus(text) }
        }
    }

    /**
     * Momento del último dato GPS, en reloj de "tiempo desde que prendió" (no la hora del
     * estéreo, que salta a 2007 y vuelve: con ese reloj la calle quedaba trabada).
     */
    private var lastGpsAt = 0L
    private var prevGps: Location? = null

    // ---------- Última posición conocida ----------

    private val posPrefs = activity.getSharedPreferences("last_position", Context.MODE_PRIVATE)
    private var savedAt = 0L

    /** Momento real (no el reloj del estéreo) de la posición que se muestra. */
    private var positionAt = 0L

    private fun savePosition(l: Location) {
        val now = RealTime.now()
        if (now - savedAt < 20_000) return
        savedAt = now
        posPrefs.edit()
            .putString("lat", l.latitude.toString())
            .putString("lon", l.longitude.toString())
            .putLong("at", now)
            .apply()
    }

    private fun savedPosition(): Location? {
        val lat = posPrefs.getString("lat", null)?.toDoubleOrNull() ?: return null
        val lon = posPrefs.getString("lon", null)?.toDoubleOrNull() ?: return null
        return Location("saved").apply {
            latitude = lat
            longitude = lon
            time = posPrefs.getLong("at", 0L)
        }
    }

    /** ¿La flecha muestra una posición vieja (sin GPS ahora)? */
    private fun stale(): Boolean = when (lastFix?.provider) {
        LocationManager.NETWORK_PROVIDER -> false
        LocationManager.GPS_PROVIDER -> android.os.SystemClock.elapsedRealtime() - lastGpsAt > 15_000
        else -> true
    }

    /** "Última posición · hace 25 min" (+ satélites si se sabe). */
    private fun staleText(sats: String?): String {
        val mins = if (positionAt > 0) ((RealTime.now() - positionAt) / 60_000L).coerceAtLeast(0) else -1
        val ago = when {
            mins < 0 -> activity.getString(R.string.gps_last_pos)
            mins < 1 -> activity.getString(R.string.gps_last_pos_now)
            mins < 60 -> activity.getString(R.string.gps_last_pos_min, mins)
            mins < 48 * 60 -> activity.getString(R.string.gps_last_pos_h, mins / 60)
            else -> activity.getString(R.string.gps_last_pos)
        }
        return if (sats == null) ago else "$ago · $sats"
    }

    /** Cada segundo: si el GPS dejó de dar posición, la flecha pasa a gris. */
    fun checkStale() {
        if (lastFix == null) return
        val s = stale()
        if (s != me.stale) {
            me.stale = s
            map.invalidate()
        }
    }

    /** ¿El GPS del estéreo tiene posición propia y reciente? (entonces no hace falta la del celular) */
    fun hasOwnGps() = lastGpsAt != 0L && android.os.SystemClock.elapsedRealtime() - lastGpsAt < 5000

    override fun onLocationChanged(location: Location) {
        val isGps = location.provider == LocationManager.GPS_PROVIDER
        // Falla de "vuelta de semana" del GPS: este chip informa la fecha 1024 semanas
        // (~19,6 años) atrás, por eso el estéreo mostraba "domingo 18 mar" de 2007.
        if (isGps) while (location.time < GPS_MIN_VALID) location.time += GPS_ROLLOVER
        // La de red solo sirve mientras el GPS no tiene posición reciente.
        if (!isGps && android.os.SystemClock.elapsedRealtime() - lastGpsAt < 10_000) return
        if (isGps && android.os.SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos < 60_000_000_000L) {
            if (lastGpsAt == 0L) Diag.log("gps", "primera posición GPS (precisión ${location.accuracy.toInt()} m)")
            lastGpsAt = android.os.SystemClock.elapsedRealtime()
            // Algunos GPS no informan velocidad: se calcula con la posición anterior.
            val prev = prevGps
            if (!location.hasSpeed() && prev != null) {
                val dt = (location.time - prev.time) / 1000f
                if (dt in 0.5f..5f) location.speed = prev.distanceTo(location) / dt
            }
            prevGps = location
        }
        lastFix = location
        routeProgress(location)
        val fresh = isGps && lastGpsAt != 0L && android.os.SystemClock.elapsedRealtime() - lastGpsAt < 1000
        if (fresh) {
            positionAt = RealTime.now()
            savePosition(location)
        } else if (positionAt == 0L) {
            // Posición vieja: su hora (la del GPS ya corregida, o la guardada).
            positionAt = if (location.provider == "saved") location.time else location.time.takeIf { it > GPS_MIN_VALID } ?: 0L
        }
        val phone = location.provider == PHONE_PROVIDER
        me.stale = !fresh && !phone && location.provider != LocationManager.NETWORK_PROVIDER
        me.point = GeoPoint(location.latitude, location.longitude)
        // El rumbo del GPS solo es confiable en movimiento.
        if (location.hasBearing() && location.hasSpeed() && location.speed > 1.5f) me.bearing = location.bearing

        if (isGps && lastGpsAt != 0L) showStatus(null)
        else if (phone) showStatus(activity.getString(R.string.gps_phone))
        else if (!isGps) showStatus(activity.getString(R.string.gps_approx))

        if (follow) {
            // Rumbo arriba: la flecha queda fija apuntando hacia arriba y gira el mapa.
            val b = me.bearing
            if (b != null && location.hasSpeed() && location.speed > 1.5f) {
                map.controller.animateTo(me.point, null, 900L, -b)
            } else {
                map.controller.setCenter(me.point)
            }
        }
        map.invalidate()
        onLocation?.invoke(location)
    }

    override fun onProviderEnabled(provider: String) {
        if (provider == LocationManager.GPS_PROVIDER) showStatus(activity.getString(R.string.gps_searching))
    }

    override fun onProviderDisabled(provider: String) {
        if (provider == LocationManager.GPS_PROVIDER) showStatus(activity.getString(R.string.gps_off))
    }

    @Deprecated("Deprecated in Java")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {
    }

    /** Punto azul con flecha de rumbo, dibujado a mano (más liviano que un ícono). */
    private class MeOverlay(ctx: Context) : Overlay() {
        var point: GeoPoint? = null
        var bearing: Float? = null
        var street: String? = null
        /** Sin GPS ahora: la flecha en gris (es la última posición conocida). */
        var stale = false

        private val grey = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#8A9099") }
        private val greyHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#338A9099") }

        private val pill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ctx.getColor(R.color.floating) }
        private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ctx.getColor(R.color.text)
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
        }

        private val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#408AB4F8") }
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#1A73E8") }
        private val arrow = Path()
        private val screen = Point()

        override fun draw(canvas: Canvas, mapView: MapView, shadow: Boolean) {
            if (shadow) return
            val p = point ?: return
            mapView.projection.toPixels(p, screen)
            val d = mapView.resources.displayMetrics.density
            val x = screen.x.toFloat()
            val y = screen.y.toFloat()

            canvas.drawCircle(x, y, 22f * d, if (stale) greyHalo else halo)

            // Nombre de la calle, en una píldora debajo de la flecha (derecha aunque gire el mapa).
            street?.let { name ->
                canvas.save()
                canvas.rotate(-mapView.mapOrientation, x, y)
                label.textSize = 11f * d
                val text = if (name.length > 32) name.take(31) + "…" else name
                val w = label.measureText(text) / 2 + 9f * d
                val top = y + 25f * d
                canvas.drawRoundRect(x - w, top, x + w, top + 20f * d, 10f * d, 10f * d, pill)
                canvas.drawText(text, x, top + 14f * d, label)
                canvas.restore()
            }
            canvas.drawCircle(x, y, 11f * d, ring)

            val b = bearing
            if (b == null) {
                canvas.drawCircle(x, y, 8f * d, if (stale) grey else dot)
                return
            }
            canvas.save()
            canvas.rotate(b, x, y)
            arrow.reset()
            arrow.moveTo(x, y - 9f * d)
            arrow.lineTo(x + 7f * d, y + 7f * d)
            arrow.lineTo(x, y + 3.5f * d)
            arrow.lineTo(x - 7f * d, y + 7f * d)
            arrow.close()
            canvas.drawPath(arrow, if (stale) grey else dot)
            canvas.restore()
        }
    }
}
