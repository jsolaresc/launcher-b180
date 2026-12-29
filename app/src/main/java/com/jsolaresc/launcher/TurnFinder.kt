package com.jsolaresc.launcher

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToLong

/**
 * Ubica en las calles guardadas la próxima indicación de Google Maps ("en 850 m, a la izquierda en
 * Av. Belgrano"): sigue la calle por la que va el auto hasta encontrar ese giro. Maps no comparte el
 * recorrido, solo la próxima indicación; con esto se sabe por dónde pasa hasta ahí.
 */
object TurnFinder {
    /** Puntos: [lat, lon]. */
    class Target(
        /** Del auto hasta un poco después del giro. */
        val path: List<DoubleArray>,
        /** La esquina donde se dobla. */
        val node: DoubleArray,
        /** Unos metros adentro de la calle nueva, y el rumbo ahí. */
        val exit: DoubleArray,
        val exitBearing: Double,
        /** Del auto a la esquina. */
        val meters: Double
    )

    private const val EXIT_M = 60.0

    private class Ref(val way: Roads.Way, val i: Int)
    private class Edge(val way: Roads.Way, val i: Int, val step: Int) {
        fun point(k: Int = 1): DoubleArray? {
            val j = i + step * k
            return if (j < 0 || j * 2 + 1 >= way.pts.size) null else doubleArrayOf(way.pts[j * 2], way.pts[j * 2 + 1])
        }
    }

    private fun key(lat: Double, lon: Double) = ((lat + 90) * 1e6).roundToLong() * 1_000_000_000L + ((lon + 180) * 1e6).roundToLong()

    fun dist(a: DoubleArray, b: DoubleArray) =
        hypot((b[1] - a[1]) * 111_320 * cos(Math.toRadians(a[0])), (b[0] - a[0]) * 110_540)

    private fun heading(a: DoubleArray, b: DoubleArray) =
        (Math.toDegrees(atan2((b[1] - a[1]) * cos(Math.toRadians(a[0])), b[0] - a[0])) + 360) % 360

    /** De −180 a 180: negativo, a la izquierda. */
    private fun delta(from: Double, to: Double) = ((to - from + 540) % 360) - 180

    private val abbreviations = mapOf(
        "av" to "avenida", "avda" to "avenida", "gral" to "general", "tte" to "teniente", "cnel" to "coronel",
        "pres" to "presidente", "pte" to "presidente", "dr" to "doctor", "int" to "intendente", "ing" to "ingeniero",
        "alte" to "almirante", "bv" to "boulevard", "blvd" to "boulevard", "diag" to "diagonal", "au" to "autopista",
        "sta" to "santa", "sto" to "santo", "cte" to "comandante", "sgto" to "sargento", "brig" to "brigadier"
    )
    private val generic = setOf("avenida", "calle", "de", "del", "la", "las", "los", "el", "y")

    private fun words(name: String) = NavText.plain(name).split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }
        .map { abbreviations[it] ?: it }.filter { it !in generic }.toSet()

    /** "Av. Belgrano" (Maps) y "Avenida Manuel Belgrano" (OpenStreetMap) son la misma. */
    fun sameStreet(maps: String, osm: String?): Boolean {
        val b = words(osm ?: return false)
        if (b.isEmpty()) return false
        return maps.split('/').any { part ->
            val a = words(part)
            a.isNotEmpty() && (b.containsAll(a) || a.containsAll(b))
        }
    }

    private fun turns(turn: Turn, d: Double): Boolean {
        val side = if (turn.left) -d else d
        return when (turn) {
            Turn.SLIGHT_LEFT, Turn.SLIGHT_RIGHT -> side in 8.0..100.0
            Turn.LEFT, Turn.RIGHT -> side in 25.0..165.0
            Turn.SHARP_LEFT, Turn.SHARP_RIGHT -> side in 60.0..178.0
            else -> false
        }
    }

    /** [waysAt]: las calles que pasan por la celda de esa posición. */
    fun find(
        waysAt: (Double, Double) -> List<Roads.Way>, lat: Double, lon: Double, bearing: Double,
        meters: Double, street: String, turn: Turn
    ): Target? {
        if (!(turn.left || turn.right) || street.isBlank()) return null
        val nodes = HashMap<Long, HashMap<Long, MutableList<Ref>>>()

        fun refs(p: DoubleArray): List<Ref> = nodes.getOrPut(Roads.cell(p[0], p[1])) {
            val m = HashMap<Long, MutableList<Ref>>()
            for (w in waysAt(p[0], p[1])) for (i in 0 until w.pts.size / 2) m.getOrPut(key(w.pts[i * 2], w.pts[i * 2 + 1])) { ArrayList(2) }.add(Ref(w, i))
            m
        }[key(p[0], p[1])].orEmpty()

        fun edges(at: DoubleArray, from: DoubleArray?): List<Edge> {
            val out = ArrayList<Edge>()
            for (r in refs(at)) {
                out.add(Edge(r.way, r.i, 1))
                if (!r.way.oneway) out.add(Edge(r.way, r.i, -1))
            }
            return out.filter { e -> e.point()?.let { from == null || key(it[0], it[1]) != key(from[0], from[1]) } == true }
        }

        /** Rumbo de los primeros ~25 m: el primer tramo de una esquina suele ser muy corto. */
        fun headingOut(at: DoubleArray, e: Edge): Double {
            var k = 1
            while (dist(at, e.point(k)!!) < 25 && e.point(k + 1) != null) k++
            return heading(at, e.point(k)!!)
        }

        fun headingIn(path: List<DoubleArray>): Double {
            val at = path.last()
            var k = path.size - 2
            while (k > 0 && dist(path[k], at) < 25) k--
            return heading(path[k], at)
        }

        // El tramo por el que va el auto.
        val here = doubleArrayOf(lat, lon)
        var start: Edge? = null
        var bestScore = Double.MAX_VALUE
        val near = LinkedHashSet<Roads.Way>()
        for (a in intArrayOf(-1, 0, 1)) for (b in intArrayOf(-1, 0, 1)) if (a == 0 || b == 0) near.addAll(waysAt(lat + a * 0.0004, lon + b * 0.0004))
        for (w in near) for (i in 0 until w.pts.size / 2 - 1) {
            val a = doubleArrayOf(w.pts[i * 2], w.pts[i * 2 + 1])
            val b = doubleArrayOf(w.pts[i * 2 + 2], w.pts[i * 2 + 3])
            val away = project(a, b, here).second
            if (away > 35) continue
            for (step in if (w.oneway) intArrayOf(1) else intArrayOf(1, -1)) {
                val off = abs(delta(bearing, if (step == 1) heading(a, b) else heading(b, a)))
                if (off > 50) continue
                val score = away + off * 0.5 + if (w.kind >= 8) 10 else 0
                if (score < bestScore) {
                    bestScore = score
                    start = Edge(w, if (step == 1) i else i + 1, step)
                }
            }
        }
        var edge = start ?: return null
        val path = arrayListOf(here)
        var prev = doubleArrayOf(edge.way.pts[edge.i * 2], edge.way.pts[edge.i * 2 + 1])
        var at = edge.point()!!
        var done = dist(here, at)
        path.add(at)

        val tolerance = maxOf(120.0, meters * 0.2)
        var best: Pair<Int, Edge>? = null
        var bestMeters = 0.0
        var bestMiss = tolerance
        var steps = 0
        while (done <= meters + tolerance && steps++ < 2000) {
            val inward = if (dist(here, at) < 25) bearing else headingIn(path)
            val out = edges(at, prev)
            val name = edge.way.name
            for (e in out) {
                if (!sameStreet(street, e.way.name)) continue
                val d = delta(inward, headingOut(at, e))
                // Si ya iba por esa calle, una curva suave no es el giro.
                if (!turns(turn, d) || (sameStreet(street, name) && abs(d) < 45)) continue
                val miss = abs(done - meters)
                if (miss < bestMiss) {
                    bestMiss = miss
                    best = path.size - 1 to e
                    bestMeters = done
                }
            }
            // Mientras Maps no diga otra cosa, se sigue por la misma calle (o lo más derecho posible).
            edge = follow(out, at, inward, name, ::headingOut) ?: break
            prev = at
            at = edge.point()!!
            done += dist(prev, at)
            path.add(at)
        }

        val (index, first) = best ?: return null
        val full = ArrayList(path.subList(0, index + 1))
        val node = full.last()
        var e = first
        var from = node
        var after = 0.0
        while (true) {
            val to = e.point()!!
            val len = dist(from, to)
            if (after + len >= EXIT_M) {
                val t = (EXIT_M - after) / len
                val exit = doubleArrayOf(from[0] + (to[0] - from[0]) * t, from[1] + (to[1] - from[1]) * t)
                full.add(exit)
                return Target(full, node, exit, heading(from, to), bestMeters)
            }
            full.add(to)
            after += len
            e = follow(edges(to, from), to, headingIn(full), e.way.name, ::headingOut)
                ?: return Target(full, node, to, heading(from, to), bestMeters)
            from = to
        }
    }

    private fun follow(out: List<Edge>, at: DoubleArray, inward: Double, name: String?, headingOut: (DoubleArray, Edge) -> Double): Edge? {
        var best: Edge? = null
        var bestScore = Double.MAX_VALUE
        for (e in out) {
            val d = abs(delta(inward, headingOut(at, e)))
            val same = name != null && e.way.name == name
            if (d > if (same) 100 else 60) continue
            val score = d + (if (same) 0 else 25) + (if (e.way.kind >= 8) 20 else 0)
            if (score < bestScore) {
                bestScore = score
                best = e
            }
        }
        return best
    }

    /** Parte del tramo (0 a 1) más cercana a [p] y a cuántos metros queda. */
    private fun project(a: DoubleArray, b: DoubleArray, p: DoubleArray): Pair<Double, Double> {
        val k = 111_320 * cos(Math.toRadians(p[0]))
        val ax = (a[1] - p[1]) * k; val ay = (a[0] - p[0]) * 110_540
        val dx = (b[1] - a[1]) * k; val dy = (b[0] - a[0]) * 110_540
        val len = dx * dx + dy * dy
        val t = if (len == 0.0) 0.0 else (-(ax * dx + ay * dy) / len).coerceIn(0.0, 1.0)
        return t to hypot(ax + t * dx, ay + t * dy)
    }

    /**
     * ¿La línea dibujada hace lo que dice Maps? Tiene que pasar por la esquina y por la calle nueva,
     * en ese orden, y llegar a la esquina sin dar un rodeo.
     */
    fun agrees(line: List<DoubleArray>, lat: Double, lon: Double, target: Target): Boolean {
        val here = doubleArrayOf(lat, lon)
        val from = closest(line, here, 0.0, Double.MAX_VALUE) ?: return false
        if (from.second > 60) return false
        val direct = path(target, here)
        val node = closest(line, target.node, from.first, from.first + direct * 1.3 + 100) ?: return false
        if (node.second > 30) return false
        val exit = closest(line, target.exit, node.first, node.first + EXIT_M * 2 + 40) ?: return false
        return exit.second <= 25
    }

    /** Lo que falta hasta la esquina por el camino del giro (el auto ya avanzó desde que se ubicó). */
    private fun path(target: Target, here: DoubleArray): Double {
        val pts = target.path
        val end = closest(pts, target.node, 0.0, Double.MAX_VALUE)?.first ?: return 0.0
        val now = closest(pts, here, 0.0, Double.MAX_VALUE)?.first ?: return end
        return (end - now).coerceAtLeast(0.0)
    }

    /** Metros recorridos sobre la línea hasta el punto más cercano a [p], y a cuánto queda, entre [min] y [max]. */
    private fun closest(line: List<DoubleArray>, p: DoubleArray, min: Double, max: Double): Pair<Double, Double>? {
        var along = 0.0
        var best: Pair<Double, Double>? = null
        for (i in 0 until line.size - 1) {
            val len = dist(line[i], line[i + 1])
            if (along > max) break
            if (along + len >= min) {
                val (t, away) = project(line[i], line[i + 1], p)
                val x = along + t * len
                if (x >= min - 1 && x <= max && (best == null || away < best.second)) best = x to away
            }
            along += len
        }
        return best
    }
}
