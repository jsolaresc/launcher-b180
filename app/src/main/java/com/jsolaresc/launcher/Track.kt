package com.jsolaresc.launcher

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot

/**
 * Recorrido de un viaje como texto corto (polyline de Google, 5 decimales): unos 4 bytes por punto.
 * Está igual en las dos apps, porque se lo pasan por Bluetooth.
 */
object Track {
    /** Agrega un punto a partir del anterior ([lat0], [lon0], en cien milésimas de grado). */
    fun append(out: StringBuilder, lat0: Int, lon0: Int, lat: Int, lon: Int) {
        for (d in intArrayOf(lat - lat0, lon - lon0)) {
            var v = if (d < 0) (d shl 1).inv() else d shl 1
            while (v >= 0x20) {
                out.append(((0x20 or (v and 0x1f)) + 63).toChar())
                v = v shr 5
            }
            out.append((v + 63).toChar())
        }
    }

    fun e5(v: Double) = Math.round(v * 1e5).toInt()

    fun encode(pts: List<DoubleArray>): String {
        val out = StringBuilder()
        var lat = 0
        var lon = 0
        for (p in pts) {
            append(out, lat, lon, e5(p[0]), e5(p[1]))
            lat = e5(p[0])
            lon = e5(p[1])
        }
        return out.toString()
    }

    /** Si el texto quedó cortado (el auto se apagó escribiendo), devuelve los puntos enteros. */
    fun decode(s: String): List<DoubleArray> {
        val out = ArrayList<DoubleArray>()
        var i = 0
        val at = intArrayOf(0, 0)
        while (i < s.length) {
            for (k in 0..1) {
                var shift = 0
                var result = 0
                while (true) {
                    if (i >= s.length) return out
                    val b = s[i++].code - 63
                    if (b < 0) return out
                    result = result or ((b and 0x1f) shl shift)
                    shift += 5
                    if (b < 0x20) break
                }
                at[k] += if (result and 1 != 0) (result shr 1).inv() else result shr 1
            }
            out.add(doubleArrayOf(at[0] / 1e5, at[1] / 1e5))
        }
        return out
    }

    /** Saca los puntos que no cambian el dibujo (a menos de [tol] metros de la línea). */
    fun simplify(pts: List<DoubleArray>, tol: Double = 6.0): List<DoubleArray> {
        if (pts.size < 3) return pts
        val ky = 111_320.0
        val kx = ky * cos(Math.toRadians(pts[0][0]))
        val keep = BooleanArray(pts.size)
        keep[0] = true
        keep[pts.size - 1] = true
        val todo = ArrayList<IntArray>()
        todo.add(intArrayOf(0, pts.size - 1))
        while (todo.isNotEmpty()) {
            val (a, b) = todo.removeAt(todo.size - 1)
            val dx = (pts[b][1] - pts[a][1]) * kx
            val dy = (pts[b][0] - pts[a][0]) * ky
            val len = hypot(dx, dy)
            var worst = tol
            var at = -1
            for (i in a + 1 until b) {
                val x = (pts[i][1] - pts[a][1]) * kx
                val y = (pts[i][0] - pts[a][0]) * ky
                val d = if (len < 1) hypot(x, y) else abs(x * dy - y * dx) / len
                if (d > worst) {
                    worst = d
                    at = i
                }
            }
            if (at < 0) continue
            keep[at] = true
            todo.add(intArrayOf(a, at))
            todo.add(intArrayOf(at, b))
        }
        return pts.filterIndexed { i, _ -> keep[i] }
    }
}
