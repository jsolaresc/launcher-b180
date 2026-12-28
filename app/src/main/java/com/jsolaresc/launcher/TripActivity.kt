package com.jsolaresc.launcher

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.CopyrightOverlay
import org.osmdroid.views.overlay.Overlay
import org.osmdroid.views.overlay.Polyline
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/** Un viaje: los datos a la izquierda y el recorrido en el mapa guardado. No usa internet. */
class TripActivity : Activity() {

    companion object {
        const val START = "start"
        const val TITLE = "title"
        /** Lo más cerca que hay guardado del mapa sin conexión. */
        private const val MAX_ZOOM = 16.0
    }

    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val esAr = Locale("es", "AR")
    private lateinit var map: MapView
    private lateinit var data: LinearLayout
    private var d = 1f
    private fun px(v: Int) = (v * d).toInt()

    override fun attachBaseContext(base: Context) = super.attachBaseContext(Theme.wrap(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        d = resources.displayMetrics.density
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundResource(R.drawable.bg_ground)
        root.setPadding(px(8), px(6), px(12), px(10))

        val bar = LinearLayout(this)
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.addView(ImageButton(this).apply {
            setImageResource(R.drawable.ic_back)
            setBackgroundResource(R.drawable.bg_round_button)
            contentDescription = getString(R.string.back)
            setPadding(px(8), px(8), px(8), px(8))
            scaleType = ImageView.ScaleType.FIT_CENTER
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(px(36), px(36)))
        bar.addView(text(intent.getStringExtra(TITLE) ?: getString(R.string.trip_unnamed), 16f, R.color.text).apply { setPadding(px(4), 0, 0, 0) }, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(bar)

        val content = LinearLayout(this)
        data = LinearLayout(this)
        data.orientation = LinearLayout.VERTICAL
        data.setPadding(px(10), px(4), px(10), 0)
        content.addView(data, LinearLayout.LayoutParams(px(190), -1))

        NavMap.configure(this)
        map = MapView(this)
        NavMap.dress(map, this)
        // En las capturas (versión de prueba) se baja el mapa la primera vez.
        map.setUseDataConnection(BuildConfig.DEBUG && intent.getBooleanExtra("demo", false))
        map.setMultiTouchControls(true)
        map.zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
        map.isTilesScaledToDpi = true
        map.minZoomLevel = 8.0
        map.maxZoomLevel = MAX_ZOOM + 1
        val frame = FrameLayout(this)
        frame.setBackgroundResource(R.drawable.bg_card)
        frame.setPadding(1, 1, 1, 1)
        frame.addView(map, FrameLayout.LayoutParams(-1, -1))
        content.addView(frame, LinearLayout.LayoutParams(0, -1, 1f).apply { marginStart = px(10) })
        root.addView(content, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = px(8) })
        setContentView(root)

        val start = intent.getLongExtra(START, 0)
        worker.execute {
            // El que está en curso cambia de salida unos milisegundos cada vez que se lo pide.
            val t = TripLog.all(this).firstOrNull { it.start == start } ?: TripLog.current(this)
            val pts = t?.let { TripLog.route(this, it) }.orEmpty()
            main.post {
                if (isFinishing || isDestroyed) return@post
                if (t == null) return@post finish()
                fill(t, pts.size > 2)
                draw(pts.map { GeoPoint(it[0], it[1]) })
            }
        }
    }

    private fun text(s: String, size: Float, color: Int) = TextView(this).apply {
        text = s
        textSize = size
        setTextColor(getColor(color))
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
    }

    private fun fill(t: TripLog.Entry, hasRoute: Boolean) {
        val hour = SimpleDateFormat("HH:mm", esAr)
        val day = SimpleDateFormat("EEEE d 'de' MMMM", esAr).format(Date(t.start)).replaceFirstChar { it.uppercase() }
        data.addView(text(getString(R.string.service_km, String.format(esAr, if (t.km < 100) "%.1f" else "%,.0f", t.km)), 30f, R.color.text).apply {
            typeface = android.graphics.Typeface.create("sans-serif-light", 0)
        })
        data.addView(text(day, 11f, R.color.muted).apply { setPadding(0, 0, 0, px(8)) })
        fun row(label: Int, value: String) {
            val r = LinearLayout(this)
            r.gravity = Gravity.CENTER_VERTICAL
            r.addView(text(getString(label), 12f, R.color.muted), LinearLayout.LayoutParams(0, -2, 1f))
            r.addView(text(value, 14f, R.color.text))
            data.addView(r, LinearLayout.LayoutParams(-1, px(34)))
        }
        row(R.string.trip_start, hour.format(Date(t.start)))
        row(R.string.trip_end, hour.format(Date(t.end)))
        row(R.string.trip_time, if (t.minutes >= 60) "${t.minutes / 60} h ${t.minutes % 60} min" else "${t.minutes} min")
        row(R.string.trip_speed, getString(R.string.trip_kmh, (t.km / (t.minutes / 60.0)).toInt()))
        if (!hasRoute) data.addView(text(getString(R.string.trip_no_route), 11f, R.color.muted).apply { setPadding(0, px(8), 0, 0) })
    }

    private fun draw(pts: List<GeoPoint>) {
        val accent = getColor(R.color.accent)
        // Sin recorrido se marcan solo la salida y la llegada: no se inventa una recta.
        if (pts.size > 2) for ((width, color) in listOf(
            8f to Color.rgb(Color.red(accent) * 45 / 100, Color.green(accent) * 45 / 100, Color.blue(accent) * 45 / 100),
            4.5f to accent
        )) map.overlays.add(Polyline(map).apply {
            setPoints(pts)
            outlinePaint.color = color
            outlinePaint.strokeWidth = width * d
            outlinePaint.strokeCap = Paint.Cap.ROUND
            outlinePaint.strokeJoin = Paint.Join.ROUND
            outlinePaint.isAntiAlias = true
            setOnClickListener { _, _, _ -> false }
        })
        map.overlays.add(Ends(pts.first(), pts.last(), accent))
        map.overlays.add(CopyrightOverlay(this).apply {
            setTextColor(Color.parseColor("#8A93A0"))
            setTextSize(9)
        })
        val box = BoundingBox.fromGeoPoints(pts)
        map.post { map.zoomToBoundingBox(box, false, px(34), MAX_ZOOM, null) }
    }

    /** Salida en gris y llegada en el color del diseño, como en la app del celular. */
    private inner class Ends(private val a: GeoPoint, private val b: GeoPoint, private val accent: Int) : Overlay() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val p = android.graphics.Point()

        override fun draw(canvas: android.graphics.Canvas, mapView: MapView, shadow: Boolean) {
            if (shadow) return
            for ((g, color) in listOf(a to Color.rgb(142, 149, 159), b to accent)) {
                mapView.projection.toPixels(g, p)
                paint.color = Color.WHITE
                canvas.drawCircle(p.x.toFloat(), p.y.toFloat(), 7f * d, paint)
                paint.color = color
                canvas.drawCircle(p.x.toFloat(), p.y.toFloat(), 5f * d, paint)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        map.onResume()
    }

    override fun onPause() {
        map.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        worker.shutdown()
        map.onDetach()
        super.onDestroy()
    }
}
