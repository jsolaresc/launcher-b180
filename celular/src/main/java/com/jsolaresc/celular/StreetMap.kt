package com.jsolaresc.celular

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sinh
import kotlin.math.atan
import kotlin.math.tan

/**
 * Mapa para armar rutas: dibuja las calles guardadas (sin internet), la ruta y sus puntos. Un toque
 * elige una calle; los puntos numerados y los del medio de cada tramo se arrastran.
 */
class StreetMap(ctx: Context) : View(ctx) {
    class Mark(val lat: Double, val lon: Double, val name: String)

    interface Listener {
        fun onTap(lat: Double, lon: Double, within: Double, maxKind: Int)
        fun onStop(index: Int)
        /** [fresh]: punto nuevo, a insertar en [index]; después sigue como uno más. */
        fun onDrag(index: Int, lat: Double, lon: Double, fresh: Boolean, done: Boolean)
    }

    var listener: Listener? = null
    var editable = true
    var net: StreetNet? = null
        set(v) { field = v; redraw() }

    private val d = resources.displayMetrics.density
    private var start: Mark? = null
    private var end: Mark? = null
    private var stops: List<StreetNet.At> = emptyList()
    private var line = DoubleArray(0)
    private var lineStop = IntArray(0)

    // Cámara: centro en coordenadas de mundo (0 a 1) y zoom.
    private var cx = wx(-58.44)
    private var cy = wy(-34.61)
    private var zoom = 12.0
    private var fitted = false

    private fun wx(lon: Double) = (lon + 180) / 360
    private fun wy(lat: Double) = Math.toRadians(lat).let { (1 - ln(tan(it) + 1 / cos(it)) / PI) / 2 }
    private fun size(z: Double) = 256.0 * d * 2.0.pow(z)
    private fun sx(lon: Double) = ((wx(lon) - cx) * size(zoom) + width / 2.0).toFloat()
    private fun sy(lat: Double) = ((wy(lat) - cy) * size(zoom) + height / 2.0).toFloat()
    private fun lonAt(x: Float) = (cx + (x - width / 2.0) / size(zoom)) * 360 - 180
    private fun latAt(y: Float) = Math.toDegrees(atan(sinh(PI * (1 - 2 * (cy + (y - height / 2.0) / size(zoom))))))
    private fun metersPerPx() = 40_075_016.0 * cos(Math.toRadians(latAt(height / 2f))) / size(zoom)

    fun ends(a: Mark?, b: Mark?) { start = a; end = b; invalidate() }

    fun show(stops: List<StreetNet.At>, r: StreetNet.Drawn?) {
        this.stops = stops
        line = r?.line ?: DoubleArray(0)
        lineStop = r?.lineStop ?: IntArray(0)
        invalidate()
    }

    /** Encuadra la salida, la llegada y toda la ruta. */
    fun fit() {
        if (width == 0 || height == 0) { fitted = false; return }
        val lats = listOfNotNull(start?.lat, end?.lat) + stops.map { it.lat } + line.filterIndexed { i, _ -> i % 2 == 0 }
        val lons = listOfNotNull(start?.lon, end?.lon) + stops.map { it.lon } + line.filterIndexed { i, _ -> i % 2 == 1 }
        if (lats.isEmpty()) return
        val x0 = wx(lons.min()); val x1 = wx(lons.max()); val y0 = wy(lats.max()); val y1 = wy(lats.min())
        cx = (x0 + x1) / 2; cy = (y0 + y1) / 2
        val room = minOf((width - 90 * d) / maxOf(x1 - x0, 1e-9), (height - 90 * d) / maxOf(y1 - y0, 1e-9))
        zoom = (ln(room / (256.0 * d)) / ln(2.0)).coerceIn(MIN_ZOOM, 15.5)
        fitted = true
        redraw()
    }

    fun visible(lat: Double, lon: Double) = sx(lon) in 0f..width.toFloat() && sy(lat) in 0f..height.toFloat()

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        if (!fitted) fit() else redraw()
    }

    // ---- Calles: se dibujan aparte, en una imagen más grande que la pantalla, para que mover sea fluido.

    private class Base(val bmp: Bitmap, val cx: Double, val cy: Double, val zoom: Double)
    private var base: Base? = null
    private val painter = Executors.newSingleThreadExecutor()
    @Volatile private var wanted = 0

    private fun redraw() {
        invalidate()
        val n = net ?: return
        if (width == 0 || height == 0 || painter.isShutdown) return
        val job = ++wanted
        val x = cx; val y = cy; val z = zoom
        val w = (width * MARGIN).toInt(); val h = (height * MARGIN).toInt()
        painter.execute {
            if (job != wanted) return@execute
            val b = paint(n, x, y, z, w, h) { job != wanted } ?: return@execute
            post { base = Base(b, x, y, z); invalidate() }
        }
    }

    private fun maxKind(z: Double) = when { z < 11 -> 3; z < 12.7 -> 4; z < 13.8 -> 5; else -> 7 }

    private fun paint(n: StreetNet, x: Double, y: Double, z: Double, w: Int, h: Int, stale: () -> Boolean): Bitmap? {
        val s = size(z)
        val left = x - w / 2.0 / s; val top = y - h / 2.0 / s
        fun lon(px: Double) = (left + px / s) * 360 - 180
        fun lat(py: Double) = Math.toDegrees(atan(sinh(PI * (1 - 2 * (top + py / s)))))
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565)
        val c = Canvas(out)
        c.drawColor(GROUND)
        val most = maxKind(z)
        val byKind = Array(8) { ArrayList<Int>() }
        val seen = java.util.BitSet(n.edges)
        n.each(lat(h.toDouble()), lon(0.0), lat(0.0), lon(w.toDouble())) { e ->
            if (n.kind(e) <= most && !seen.get(e)) { seen.set(e); byKind[n.kind(e)].add(e) }
        }
        val grow = 1.28.pow(z - 14).coerceIn(0.45, 2.6).toFloat() * d
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
        val path = Path()
        for (k in 7 downTo 1) {
            p.color = COLOR[k]; p.strokeWidth = WIDTH[k] * grow
            var parts = 0
            for (e in byKind[k]) {
                var px = 0f; var py = 0f
                for (i in n.first(e)..n.last(e)) {
                    val qx = ((wx(n.lon(i)) - left) * s).toFloat(); val qy = ((wy(n.lat(i)) - top) * s).toFloat()
                    if (i == n.first(e)) path.moveTo(qx, qy)
                    else if (i == n.last(e) || abs(qx - px) + abs(qy - py) > 2 * d) path.lineTo(qx, qy) else continue
                    px = qx; py = qy
                }
                if (++parts % 400 == 0) { if (stale()) { out.recycle(); return null }; c.drawPath(path, p); path.rewind() }
            }
            c.drawPath(path, p); path.rewind()
        }
        labels(c, n, byKind, left, top, s, z)
        return out
    }

    private fun labels(c: Canvas, n: StreetNet, byKind: Array<ArrayList<Int>>, left: Double, top: Double, s: Double, z: Double) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.create("sans-serif", Typeface.NORMAL) }
        val used = ArrayList<RectF>()
        val placed = HashMap<String, ArrayList<FloatArray>>()
        val most = if (z < 11) 1 else if (z < 13) 4 else if (z < 14.3) 5 else 7
        for (k in 1..most) {
            if (k == 2) continue
            p.textSize = (if (k <= 4) 12.5f else 11f) * d
            for (e in byKind[k]) {
                val name = n.name(e) ?: continue
                val a = n.first(e); val b = n.last(e)
                val ax = ((wx(n.lon(a)) - left) * s).toFloat(); val ay = ((wy(n.lat(a)) - top) * s).toFloat()
                val bx = ((wx(n.lon(b)) - left) * s).toFloat(); val by = ((wy(n.lat(b)) - top) * s).toFloat()
                val x = (ax + bx) / 2; val y = (ay + by) / 2
                if (hypot(bx - ax, by - ay) < 8 * d && z > 13) continue
                val spots = placed.getOrPut(name) { ArrayList() }
                if (spots.any { hypot(it[0] - x, it[1] - y) < 230 * d }) continue
                var ang = Math.toDegrees(atan2((by - ay).toDouble(), (bx - ax).toDouble()))
                if (ang > 90) ang -= 180.0 else if (ang < -90) ang += 180.0
                val tw = p.measureText(name) / 2 + 4 * d; val th = p.textSize / 2 + 3 * d
                val r = Math.toRadians(ang)
                val hw = (abs(cos(r)) * tw + abs(sin(r)) * th).toFloat(); val hh = (abs(sin(r)) * tw + abs(cos(r)) * th).toFloat()
                val box = RectF(x - hw, y - hh, x + hw, y + hh)
                if (box.left < 0 || box.top < 0 || box.right > c.width || box.bottom > c.height || used.any { RectF.intersects(it, box) }) continue
                used.add(box); spots.add(floatArrayOf(x, y))
                c.save(); c.rotate(ang.toFloat(), x, y)
                p.style = Paint.Style.STROKE; p.strokeWidth = 3.5f * d; p.color = GROUND; c.drawText(name, x, y + p.textSize * 0.35f, p)
                p.style = Paint.Style.FILL; p.color = if (k <= 4) LABEL else LABEL_DIM; c.drawText(name, x, y + p.textSize * 0.35f, p)
                c.restore()
            }
        }
    }

    // ---- Ruta y puntos

    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; color = Color.argb(80, 0, 173, 239); strokeWidth = 12 * d }
    private val stroke = Paint(glow).apply { color = ACCENT; strokeWidth = 5 * d }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); textSize = 14 * d }
    private val route = Path()
    private val src = Paint(Paint.FILTER_BITMAP_FLAG)
    private val dst = RectF()

    override fun onDraw(c: Canvas) {
        c.drawColor(GROUND)
        base?.let { b ->
            val k = size(zoom) / size(b.zoom)
            val x = ((b.cx - cx) * size(zoom) + width / 2.0).toFloat(); val y = ((b.cy - cy) * size(zoom) + height / 2.0).toFloat()
            val w = (b.bmp.width * k / 2).toFloat(); val h = (b.bmp.height * k / 2).toFloat()
            dst.set(x - w, y - h, x + w, y + h)
            c.drawBitmap(b.bmp, null, dst, src)
        }
        if (line.size >= 4) {
            route.rewind()
            for (i in line.indices step 2) if (i == 0) route.moveTo(sx(line[1]), sy(line[0])) else route.lineTo(sx(line[i + 1]), sy(line[i]))
            c.drawPath(route, glow); c.drawPath(route, stroke)
        }
        if (editable) for (h in handles()) { dot(c, h[0], h[1], 6 * d, Color.WHITE); dot(c, h[0], h[1], 4 * d, ACCENT) }
        start?.let { mark(c, it, Color.rgb(142, 149, 159)) }
        end?.let { mark(c, it, ACCENT) }
        label.textAlign = Paint.Align.CENTER
        stops.forEachIndexed { i, s ->
            val x = sx(s.lon); val y = sy(s.lat)
            val r = (if (i == dragging) 17 else 12) * d
            dot(c, x, y, r + 2 * d, Color.argb(120, 0, 0, 0)); dot(c, x, y, r, Color.WHITE)
            label.style = Paint.Style.FILL; label.color = Color.BLACK
            c.drawText("${i + 1}", x, y + label.textSize * 0.36f, label)
        }
    }

    private fun dot(c: Canvas, x: Float, y: Float, r: Float, color: Int) { fill.color = color; c.drawCircle(x, y, r, fill) }

    private fun mark(c: Canvas, m: Mark, color: Int) {
        val x = sx(m.lon); val y = sy(m.lat)
        dot(c, x, y, 11 * d, Color.WHITE); dot(c, x, y, 7 * d, color)
        val right = x + 16 * d + label.measureText(m.name) < width
        label.textAlign = if (right) Paint.Align.LEFT else Paint.Align.RIGHT
        val tx = if (right) x + 16 * d else x - 16 * d
        label.style = Paint.Style.STROKE; label.strokeWidth = 4 * d; label.color = GROUND; c.drawText(m.name, tx, y + 5 * d, label)
        label.style = Paint.Style.FILL; label.color = Color.WHITE; c.drawText(m.name, tx, y + 5 * d, label)
    }

    /** Medio de cada tramo, si entra sin tapar los números: x, y y entre qué paradas está. */
    private fun handles(): List<FloatArray> {
        if (lineStop.size < 2 || dragging >= 0) return emptyList()
        return lineStop.toList().zipWithNext().mapIndexedNotNull { k, (a, b) ->
            var total = 0f
            val xs = FloatArray(b - a + 1) { sx(line[(a + it) * 2 + 1]) }
            val ys = FloatArray(b - a + 1) { sy(line[(a + it) * 2]) }
            for (i in 1 until xs.size) total += hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1])
            if (total < 70 * d) return@mapIndexedNotNull null
            var left = total / 2
            for (i in 1 until xs.size) {
                val l = hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1])
                if (l > 0 && left <= l) return@mapIndexedNotNull floatArrayOf(xs[i - 1] + (xs[i] - xs[i - 1]) * left / l, ys[i - 1] + (ys[i] - ys[i - 1]) * left / l, k.toFloat())
                left -= l
            }
            null
        }
    }

    /** Tramo de la ruta bajo el dedo, o -1. */
    private fun legAt(x: Float, y: Float): Int {
        var best = 18 * d
        var leg = -1
        for (k in 0 until lineStop.size - 1) for (i in lineStop[k] until lineStop[k + 1]) {
            val ax = sx(line[i * 2 + 1]); val ay = sy(line[i * 2]); val bx = sx(line[i * 2 + 3]); val by = sy(line[i * 2 + 2])
            val l = (bx - ax) * (bx - ax) + (by - ay) * (by - ay)
            val t = if (l == 0f) 0f else (((x - ax) * (bx - ax) + (y - ay) * (by - ay)) / l).coerceIn(0f, 1f)
            val m = hypot(ax + (bx - ax) * t - x, ay + (by - ay) * t - y)
            if (m < best) { best = m; leg = k }
        }
        return leg
    }

    // ---- Dedos

    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private var dragging = -1
    private var fresh = -1
    private var held = -1
    private var moved = false
    private var pinched = false
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    /** De dónde se agarró el punto, para que no salte al dedo. */
    private var offX = 0f
    private var offY = 0f

    private val hold = Runnable {
        val leg = if (moved || pinched || held >= 0 || fresh >= 0) -1 else legAt(downX, downY)
        if (leg >= 0) {
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            fresh = leg; offX = 0f; offY = 0f
            grab(downX, downY)
        }
    }

    private val pinch = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(g: ScaleGestureDetector): Boolean {
            val before = size(zoom)
            zoom = (zoom + ln(g.scaleFactor.toDouble()) / ln(2.0)).coerceIn(MIN_ZOOM, 18.0)
            val after = size(zoom)
            // El lugar entre los dedos queda quieto.
            cx += (g.focusX - width / 2.0) * (1 / before - 1 / after)
            cy += (g.focusY - height / 2.0) * (1 / before - 1 / after)
            invalidate()
            return true
        }
    })

    private fun grab(x: Float, y: Float) {
        dragging = if (fresh >= 0) fresh else held
        listener?.onDrag(dragging, latAt(y + offY), lonAt(x + offX), fresh >= 0, false)
        fresh = -1
    }

    @Suppress("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!editable) return false
        if (dragging < 0) pinch.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                downX = e.x; downY = e.y; lastX = e.x; lastY = e.y
                moved = false; pinched = false; held = -1; fresh = -1; dragging = -1; offX = 0f; offY = 0f
                stops.indices.minByOrNull { hypot(sx(stops[it].lon) - e.x, sy(stops[it].lat) - e.y) }?.let {
                    val dx = sx(stops[it].lon) - e.x; val dy = sy(stops[it].lat) - e.y
                    if (hypot(dx, dy) < 26 * d) { held = it; offX = dx; offY = dy }
                }
                if (held < 0) handles().minByOrNull { hypot(it[0] - e.x, it[1] - e.y) }?.let {
                    if (hypot(it[0] - e.x, it[1] - e.y) < 22 * d) { fresh = it[2].toInt(); offX = it[0] - e.x; offY = it[1] - e.y }
                }
                postDelayed(hold, ViewConfiguration.getLongPressTimeout().toLong())
            }
            MotionEvent.ACTION_POINTER_DOWN -> if (dragging < 0) { pinched = true; removeCallbacks(hold) }
            MotionEvent.ACTION_MOVE -> {
                if (!moved && hypot(e.x - downX, e.y - downY) > slop) { moved = true; removeCallbacks(hold) }
                if (dragging >= 0) listener?.onDrag(dragging, latAt(e.y + offY), lonAt(e.x + offX), false, false)
                else if (moved && !pinched && (held >= 0 || fresh >= 0)) grab(e.x, e.y)
                else if (moved && !pinched) {
                    cx -= (e.x - lastX) / size(zoom); cy -= (e.y - lastY) / size(zoom)
                    invalidate()
                }
                lastX = e.x; lastY = e.y
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(hold)
                if (dragging >= 0) {
                    val i = dragging
                    dragging = -1
                    listener?.onDrag(i, latAt(e.y + offY), lonAt(e.x + offX), false, true)
                } else if (e.actionMasked == MotionEvent.ACTION_UP && !moved && !pinched) {
                    performClick()
                    if (held >= 0) listener?.onStop(held) else listener?.onTap(latAt(e.y), lonAt(e.x), 24 * d * metersPerPx(), maxKind(zoom))
                } else redraw()
                invalidate()
            }
        }
        return true
    }

    override fun performClick(): Boolean { super.performClick(); return true }

    fun close() { wanted++; painter.shutdown(); base = null }

    companion object {
        private const val MARGIN = 1.6
        private const val MIN_ZOOM = 9.0
        private val GROUND = Color.rgb(14, 16, 20)
        private val ACCENT = Color.rgb(0, 173, 239)
        private val LABEL = Color.rgb(213, 217, 223)
        private val LABEL_DIM = Color.rgb(142, 149, 159)
        private val COLOR = IntArray(8) { Color.parseColor(arrayOf("#5A606A", "#5A606A", "#4A505A", "#474D57", "#3E434C", "#333740", "#24272E", "#1D2026")[it]) }
        private val WIDTH = floatArrayOf(5f, 5f, 3f, 5f, 4.2f, 3.6f, 2.6f, 1.8f)
    }
}
