package com.jsolaresc.celular

import java.text.Normalizer
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Calles del AMBA en memoria, para armar una ruta sin internet: la más cercana a un toque, búsqueda
 * por nombre y el recorrido que pasa por los puntos elegidos. Sin nada de Android: se prueba en la PC.
 */
class StreetNet private constructor(
    private val names: List<String>,
    private val wayName: IntArray,
    private val wayKind: ByteArray,
    private val wayOneway: BooleanArray,
    private val wayStart: IntArray,
    private val la: IntArray,
    private val lo: IntArray
) {
    class Builder {
        private val names = LinkedHashMap<String, Int>()
        private val name = Ints()
        private val kind = Ints()
        private val oneway = Ints()
        private val start = Ints().apply { add(0) }
        private val la = Ints()
        private val lo = Ints()

        /** [pts]: lat, lon intercalados, en millonésimas de grado. */
        fun add(name: String?, kind: Int, oneway: Boolean, pts: IntArray) {
            if (pts.size < 4) return
            this.name.add(if (name == null) -1 else names.getOrPut(name) { names.size })
            this.kind.add(kind)
            this.oneway.add(if (oneway) 1 else 0)
            for (i in pts.indices step 2) { la.add(pts[i]); lo.add(pts[i + 1]) }
            start.add(la.size)
        }

        fun build(): StreetNet {
            val k = kind.get(); val o = oneway.get()
            return StreetNet(names.keys.toList(), name.get(), ByteArray(k.size) { k[it].toByte() }, BooleanArray(o.size) { o[it] == 1 }, start.get(), la.get(), lo.get())
        }
    }

    internal class Ints(cap: Int = 1024) {
        private var a = IntArray(cap)
        var size = 0
            private set
        fun add(v: Int) { if (size == a.size) a = a.copyOf(size * 2); a[size++] = v }
        fun get(): IntArray = a.copyOf(size)
    }

    /** Un lugar sobre una cuadra: [pos] metros desde su comienzo. */
    class At(val edge: Int, val pos: Float, val lat: Double, val lon: Double)

    /** Parada elegida. [street]: se eligió la calle y no un lugar justo, así que se puede correr a lo largo de ella. */
    class Stop(val at: At, val street: Boolean)

    /** Recorrido armado. [stops]: las paradas, en la mano que corresponde. [steps]: cuadra * 2 + (1 si va al revés). [stopStep]: en qué paso cae cada parada. */
    class Drawn(val stops: List<At>, val steps: IntArray, val stopStep: IntArray, val line: DoubleArray, val lineStop: IntArray, val meters: Double)

    /** Calle encontrada: dónde conviene tomarla ([at]), entre qué paradas ([gap]) y una avenida cercana para ubicarla. */
    class Hit(val name: String, val at: At, val near: String?, val gap: Int)

    // Cuadras: tramos de calle entre dos esquinas.
    private val eFrom: IntArray
    private val eTo: IntArray
    private val eWay: IntArray
    private val eA: IntArray
    private val eB: IntArray
    private val eLen: FloatArray
    private val nLat: IntArray
    private val nLon: IntArray
    private val adjStart: IntArray
    private val adj: IntArray

    // Cuadras por celda de ~1 km, para dibujar y para saber qué se tocó.
    private val south = la.minOrNull() ?: 0
    private val west = lo.minOrNull() ?: 0
    private val rows = ((la.maxOrNull() ?: 0) - south) / CELL + 1
    private val cols = ((lo.maxOrNull() ?: 0) - west) / CELL + 1
    private val cellStart: IntArray
    private val cellEdges: IntArray

    init {
        val keys = LongArray(la.size) { key(it) }
        keys.sort()
        val node = BooleanArray(la.size)
        for (w in wayKind.indices) for (i in wayStart[w] until wayStart[w + 1]) {
            node[i] = i == wayStart[w] || i == wayStart[w + 1] - 1 || keys.binarySearch(key(i)).let { k ->
                (k > 0 && keys[k - 1] == keys[k]) || (k < keys.size - 1 && keys[k + 1] == keys[k])
            }
        }
        val nodeKeys = LongArray(node.count { it }).also { a -> var n = 0; for (i in node.indices) if (node[i]) a[n++] = key(i) }.distinct().toLongArray()
        nodeKeys.sort()
        nLat = IntArray(nodeKeys.size) { (nodeKeys[it] shr 32).toInt() }
        nLon = IntArray(nodeKeys.size) { nodeKeys[it].toInt() }
        val f = Ints(); val t = Ints(); val wy = Ints(); val a = Ints(); val b = Ints()
        for (w in wayKind.indices) {
            var from = wayStart[w]
            for (i in from + 1 until wayStart[w + 1]) if (node[i]) {
                f.add(nodeKeys.binarySearch(key(from))); t.add(nodeKeys.binarySearch(key(i))); wy.add(w); a.add(from); b.add(i)
                from = i
            }
        }
        eFrom = f.get(); eTo = t.get(); eWay = wy.get(); eA = a.get(); eB = b.get()
        eLen = FloatArray(eFrom.size) { e -> var m = 0.0; for (i in eA[e] until eB[e]) m += seg(i); m.toFloat() }

        val deg = IntArray(nLat.size + 1)
        for (e in eFrom.indices) { deg[eFrom[e] + 1]++; if (!wayOneway[eWay[e]]) deg[eTo[e] + 1]++ }
        for (i in 1 until deg.size) deg[i] += deg[i - 1]
        adjStart = deg.copyOf()
        adj = IntArray(deg.last())
        for (e in eFrom.indices) { adj[deg[eFrom[e]]++] = e * 2; if (!wayOneway[eWay[e]]) adj[deg[eTo[e]]++] = e * 2 + 1 }

        val count = IntArray(rows * cols + 1)
        for (e in eFrom.indices) cellsOf(e) { count[it + 1]++ }
        for (i in 1 until count.size) count[i] += count[i - 1]
        cellStart = count.copyOf()
        cellEdges = IntArray(count.last())
        for (e in eFrom.indices) cellsOf(e) { cellEdges[count[it]++] = e }
    }

    private fun key(i: Int) = (la[i].toLong() shl 32) or (lo[i].toLong() and 0xffffffffL)
    private fun seg(i: Int) = meters(la[i], lo[i], la[i + 1], lo[i + 1])

    private inline fun cellsOf(e: Int, f: (Int) -> Unit) {
        var s = Int.MAX_VALUE; var w = Int.MAX_VALUE; var n = Int.MIN_VALUE; var x = Int.MIN_VALUE
        for (i in eA[e]..eB[e]) { s = min(s, la[i]); n = max(n, la[i]); w = min(w, lo[i]); x = max(x, lo[i]) }
        for (r in (s - south) / CELL..(n - south) / CELL) for (c in (w - west) / CELL..(x - west) / CELL) f(r * cols + c)
    }

    val edges get() = eFrom.size
    fun kind(e: Int) = wayKind[eWay[e]].toInt()
    fun oneway(e: Int) = wayOneway[eWay[e]]
    private fun nameId(e: Int) = wayName[eWay[e]]
    fun name(e: Int): String? = nameId(e).let { if (it < 0) null else short(names[it]) }
    fun length(e: Int) = eLen[e]
    fun first(e: Int) = eA[e]
    fun last(e: Int) = eB[e]
    fun lat(i: Int) = la[i] / 1e6
    fun lon(i: Int) = lo[i] / 1e6

    /** Cuadras que pasan por el rectángulo; alguna puede venir repetida. */
    fun each(s: Double, w: Double, n: Double, e: Double, f: (Int) -> Unit) {
        val r0 = (floor(s * 1e6).toInt() - south).floorDiv(CELL).coerceAtLeast(0)
        val r1 = (floor(n * 1e6).toInt() - south).floorDiv(CELL).coerceAtMost(rows - 1)
        val c0 = (floor(w * 1e6).toInt() - west).floorDiv(CELL).coerceAtLeast(0)
        val c1 = (floor(e * 1e6).toInt() - west).floorDiv(CELL).coerceAtMost(cols - 1)
        for (r in r0..r1) for (c in c0..c1) for (i in cellStart[r * cols + c] until cellStart[r * cols + c + 1]) f(cellEdges[i])
    }

    /** La calle más cercana, hasta [within] metros. [maxKind]: solo las que se ven con ese zoom. */
    fun snap(lat: Double, lon: Double, within: Double, maxKind: Int = 7) = nearest(lat, lon, within) { kind(it) <= maxKind }

    private fun nearest(lat: Double, lon: Double, within: Double, ok: (Int) -> Boolean): At? {
        val dLat = within / M_LAT
        val dLon = within / (M_LAT * cos(Math.toRadians(lat)))
        var best: At? = null
        var bestD = within
        each(lat - dLat, lon - dLon, lat + dLat, lon + dLon) { e ->
            if (ok(e)) {
                var along = 0.0
                for (i in eA[e] until eB[e]) {
                    val l = seg(i)
                    val t = project(i, lat, lon)
                    val y = lat(i) + (lat(i + 1) - lat(i)) * t
                    val x = lon(i) + (lon(i + 1) - lon(i)) * t
                    val d = dist(lat, lon, y, x)
                    if (d < bestD) { bestD = d; best = At(e, (along + l * t).toFloat(), y, x) }
                    along += l
                }
            }
        }
        // En la esquina, Google puede tomar el punto como de la calle que cruza: se corre unos metros.
        return best?.let { val gap = min(CORNER, eLen[it.edge] / 2); at(it.edge, it.pos.coerceIn(gap, eLen[it.edge] - gap)) }
    }

    private fun project(i: Int, lat: Double, lon: Double): Double {
        val k = cos(Math.toRadians(lat))
        val dx = (lon(i + 1) - lon(i)) * k
        val dy = lat(i + 1) - lat(i)
        val l = dx * dx + dy * dy
        return if (l == 0.0) 0.0 else (((lon - lon(i)) * k * dx + (lat - lat(i)) * dy) / l).coerceIn(0.0, 1.0)
    }

    private fun at(e: Int, pos: Float): At {
        var left = pos.toDouble()
        for (i in eA[e] until eB[e]) {
            val l = seg(i)
            if (left <= l || i == eB[e] - 1) {
                val t = if (l == 0.0) 0.0 else (left / l).coerceIn(0.0, 1.0)
                return At(e, pos, lat(i) + (lat(i + 1) - lat(i)) * t, lon(i) + (lon(i + 1) - lon(i)) * t)
            }
            left -= l
        }
        return At(e, pos, lat(eA[e]), lon(eA[e]))
    }

    // ---- Recorrido

    private val cost = FloatArray(nLat.size)
    private val via = IntArray(nLat.size)
    private val seen = IntArray(nLat.size)
    private var stamp = 0

    private fun seconds(e: Int, m: Float) = m / (SPEED[kind(e).coerceIn(0, 8)] / 3.6f)
    private fun head(step: Int) = if (step and 1 == 0) eTo[step shr 1] else eFrom[step shr 1]
    private fun tail(step: Int) = if (step and 1 == 0) eFrom[step shr 1] else eTo[step shr 1]

    private class Way(val steps: IntArray, val cost: Float)

    /** Del lugar [a] yendo en sentido [dir] hasta [b], para cada sentido de llegada. */
    private fun leg(a: At, dir: Int, b: At, prefer: Set<Int>): Array<Way?> {
        val out = arrayOfNulls<Way>(2)
        fun mult(e: Int) = if (prefer.isNotEmpty() && nameId(e) in prefer) PREFER else 1f
        val dirs = if (oneway(b.edge)) 1 else 2
        fun ahead(at: At, d: Int) = if (d == 0) eLen[at.edge] - at.pos else at.pos
        if (a.edge == b.edge && (if (dir == 0) b.pos >= a.pos else b.pos <= a.pos)) {
            out[dir] = Way(intArrayOf(a.edge * 2 + dir), seconds(a.edge, abs(b.pos - a.pos)) * mult(a.edge))
        }
        stamp++
        val heap = Heap()
        val first = a.edge * 2 + dir
        val bLat = Math.round(b.lat * 1e6).toInt(); val bLon = Math.round(b.lon * 1e6).toInt()
        val fast = SPEED[1] / 3.6f / (if (prefer.isEmpty()) 1f else PREFER)
        fun guess(n: Int) = (meters(nLat[n], nLon[n], bLat, bLon) / fast).toFloat()
        fun reach(n: Int, c: Float, step: Int) {
            if (seen[n] == stamp && cost[n] <= c) return
            seen[n] = stamp; cost[n] = c; via[n] = step
            heap.push(c + guess(n), n)
        }
        reach(head(first), seconds(a.edge, ahead(a, dir)) * mult(a.edge), -1)
        val done = BooleanArray(2) { it >= dirs || out[it] != null }
        while (!heap.isEmpty() && !(done[0] && done[1])) {
            val f = heap.topKey()
            val n = heap.pop()
            if (f > cost[n] + guess(n) + 0.01f) continue
            for (d in 0 until dirs) {
                val last = b.edge * 2 + d
                if (!done[d] && n == tail(last)) {
                    done[d] = true
                    val l = ArrayList<Int>()
                    l.add(last)
                    var at = n
                    while (via[at] >= 0) { l.add(via[at]); at = tail(via[at]) }
                    l.add(first)
                    out[d] = Way(l.reversed().toIntArray(), cost[n] + seconds(b.edge, eLen[b.edge] - ahead(b, d)) * mult(b.edge))
                }
            }
            val came = if (via[n] >= 0) via[n] else first
            val corner = if (adjStart[n + 1] - adjStart[n] > 2) 3f else 0f
            for (i in adjStart[n] until adjStart[n + 1]) {
                val s = adj[i]
                if (s == came xor 1) continue
                val e = s shr 1
                val turn = if (nameId(e) != nameId(came shr 1)) 5f else 0f
                reach(head(s), cost[n] + seconds(e, eLen[e]) * mult(e) + corner + turn, s)
            }
        }
        return out
    }

    /**
     * Recorrido por todas las paradas, en orden y sin pegar la vuelta en ninguna. Entre una y otra se
     * prefieren sus propias calles: tocar una avenida alcanza para seguirla.
     */
    @Synchronized
    fun route(stops: List<At>): Drawn? {
        if (stops.size < 2) return null
        class Best(val cost: Float, val from: Int, val steps: IntArray?)
        // En una avenida de dos manos separadas, el punto puede haber quedado del lado de enfrente.
        val sides = stops.map { a -> listOfNotNull(a, facing(a)) }
        var now = arrayOfNulls<Best>(4)
        sides[0].forEachIndexed { c, a -> now[c * 2] = Best(0f, -1, null); if (!oneway(a.edge)) now[c * 2 + 1] = Best(0f, -1, null) }
        val all = arrayListOf(now)
        for (i in 1 until stops.size) {
            // La salida y la llegada no se eligieron por su calle.
            val prefer = setOfNotNull(if (i > 1) nameId(stops[i - 1].edge) else null, if (i < stops.size - 1) nameId(stops[i].edge) else null) - setOf(-1)
            val next = arrayOfNulls<Best>(4)
            for (k in 0..3) {
                val b = now[k] ?: continue
                sides[i].forEachIndexed { c, to ->
                    cached(sides[i - 1][k / 2], k and 1, to, prefer).forEachIndexed { d, w ->
                        if (w != null && (next[c * 2 + d]?.cost ?: Float.MAX_VALUE) > b.cost + w.cost) next[c * 2 + d] = Best(b.cost + w.cost, k, w.steps)
                    }
                }
            }
            if (next.all { it == null }) return null
            now = next
            all.add(now)
        }
        val ways = ArrayList<IntArray>()
        val used = ArrayList<At>()
        var k = (0..3).minByOrNull { now[it]?.cost ?: Float.MAX_VALUE }!!
        for (i in all.size - 1 downTo 0) {
            used.add(0, sides[i][k / 2])
            val b = all[i][k]!!
            b.steps?.let { ways.add(0, it) }
            k = b.from
        }
        return drawn(used, ways)
    }

    private data class LegKey(val a: Int, val aPos: Float, val dir: Int, val b: Int, val bPos: Float, val prefer: Set<Int>)
    private val legs = object : LinkedHashMap<LegKey, Array<Way?>>(64, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<LegKey, Array<Way?>>?) = size > 200
    }

    /** Al arrastrar un punto cambian solo los tramos de al lado. */
    private fun cached(a: At, dir: Int, b: At, prefer: Set<Int>) = legs.getOrPut(LegKey(a.edge, a.pos, dir, b.edge, b.pos, prefer)) { leg(a, dir, b, prefer) }

    /** El mismo lugar en la mano de enfrente, si la avenida las tiene separadas. */
    private fun facing(a: At): At? {
        if (!oneway(a.edge) || nameId(a.edge) < 0) return null
        val (y, x) = course(a.edge)
        return nearest(a.lat, a.lon, 45.0) { e -> oneway(e) && nameId(e) == nameId(a.edge) && course(e).let { (v, u) -> v * y + u * x < 0 } }
    }

    /** Hacia dónde va la cuadra: norte y este. */
    private fun course(e: Int) = (la[eB[e]] - la[eA[e]]).toDouble() to (lo[eB[e]] - lo[eA[e]]) * cos(Math.toRadians(lat(eA[e])))

    private fun drawn(stops: List<At>, ways: List<IntArray>): Drawn {
        val steps = Ints(256)
        val stopStep = IntArray(stops.size)
        val line = ArrayList<Double>()
        val lineStop = IntArray(stops.size)
        var m = 0.0
        fun put(lat: Double, lon: Double) {
            val n = line.size
            if (n >= 2) m += dist(line[n - 2], line[n - 1], lat, lon)
            line.add(lat); line.add(lon)
        }
        put(stops[0].lat, stops[0].lon)
        ways.forEachIndexed { k, w ->
            val a = stops[k]; val b = stops[k + 1]
            w.forEachIndexed { i, s ->
                if (i > 0 || k == 0) steps.add(s)
                val e = s shr 1
                val from = if (i == 0) a.pos else -1f
                val to = if (i == w.size - 1) b.pos else -1f
                inside(e, s and 1 == 1, from, to) { put(lat(it), lon(it)) }
            }
            put(b.lat, b.lon)
            stopStep[k + 1] = steps.size - 1
            lineStop[k + 1] = line.size / 2 - 1
        }
        return Drawn(stops, steps.get(), stopStep, line.toDoubleArray(), lineStop, m)
    }

    /** Vértices de la cuadra entre dos posiciones (-1: la punta). */
    private inline fun inside(e: Int, back: Boolean, from: Float, to: Float, f: (Int) -> Unit) {
        val along = DoubleArray(eB[e] - eA[e] + 1)
        for (i in 1 until along.size) along[i] = along[i - 1] + seg(eA[e] + i - 1)
        val lo = if (back) to else from
        val hi = if (back) from else to
        val idx = along.indices.filter { (lo < 0 || along[it] > lo) && (hi < 0 || along[it] < hi) }
        for (i in if (back) idx.reversed() else idx) f(eA[e] + i)
    }

    /** Calles por las que pasa, con sus metros. */
    fun streets(d: Drawn): List<Pair<String, Double>> {
        val out = ArrayList<Pair<String, Double>>()
        for (s in d.steps) {
            val n = name(s shr 1) ?: continue
            if (out.lastOrNull()?.first == n) out[out.size - 1] = n to out.last().second + eLen[s shr 1] else out.add(n to eLen[s shr 1].toDouble())
        }
        return out
    }

    /** Puntos para Google Maps. [loose]: calle en la que, aun con todos los puntos, Google podría ir por otro lado. */
    class Pins(val at: List<At>, val loose: String?)

    /**
     * Los puntos elegidos y, donde el camino más corto se saldría de lo dibujado, alguno más en el medio.
     * Si pasan de [limit] se sacan los que menos falta hacen.
     */
    @Synchronized
    fun pins(d: Drawn, limit: Int): Pins {
        class Pin(val step: Int, val at: At)
        val pins = ArrayList(d.stops.mapIndexed { i, a -> Pin(d.stopStep[i], a) })
        val gaps = HashMap<Pair<Pin, Pin>, Pair<Int, Double>?>()
        fun gap(p: Pin, q: Pin) = gaps.getOrPut(p to q) { astray(d, p.step, p.at, q.step, q.at) }
        while (pins.size - 2 > limit) {
            val least = (1 until pins.size - 1).minByOrNull { gap(pins[it - 1], pins[it + 1])?.second ?: 0.0 }!!
            pins.removeAt(least)
        }
        while (true) {
            val worst = pins.zipWithNext().mapNotNull { (p, q) -> gap(p, q) }.maxByOrNull { it.second }?.takeIf { it.second > STRAY }
            val s = worst?.first
            if (s == null || pins.size - 2 >= limit) return Pins(pins.subList(1, pins.size - 1).map { it.at }, s?.let { name(d.steps[it] shr 1) })
            val e = d.steps[s] shr 1
            pins.add(pins.indexOfFirst { it.step > s }.let { if (it < 0) pins.size - 1 else it }, Pin(s, at(e, eLen[e] / 2)))
        }
    }

    /** El tramo más largo que el camino directo se saltea: la cuadra de su mitad y sus metros. */
    private fun astray(d: Drawn, i: Int, a: At, j: Int, b: At): Pair<Int, Double>? {
        val dir = d.steps[i] and 1
        val direct = leg(a, dir, b, emptySet())[d.steps[j] and 1]?.steps?.toHashSet() ?: return null
        var best: Pair<Int, Double>? = null
        var k = i + 1
        while (k < j) {
            if (d.steps[k] in direct) { k++; continue }
            val from = k
            var m = 0.0
            while (k < j && d.steps[k] !in direct) m += eLen[d.steps[k++] shr 1]
            if (m > (best?.second ?: 0.0)) {
                var half = 0.0
                var mid = from
                for (s in from until k) { half += eLen[d.steps[s] shr 1]; mid = s; if (half >= m / 2) break }
                // Una cuadra muy corta (cruce de doble mano) no sirve de punto: se busca una larga al lado.
                val near = (max(from, mid - 3)..min(k - 1, mid + 3)).maxByOrNull { min(eLen[d.steps[it] shr 1], 60f) - abs(it - mid) }!!
                best = near to m
            }
        }
        return best
    }

    // ---- Búsqueda por nombre

    private val tokens by lazy { names.map { words(it) } }

    /** Calles que se llaman así: primero las que quedan de camino y cerca de la última elegida. [path]: salida, puntos y llegada. */
    fun search(query: String, path: List<At>, max: Int = 12): List<Hit> {
        val q = words(query).filter { it !in FILLER }.ifEmpty { return emptyList() }
        val ids = HashSet<Int>()
        tokens.forEachIndexed { i, t -> if (q.all { w -> t.any { it.startsWith(w) } }) ids.add(i) }
        if (ids.isEmpty()) return emptyList()
        val byName = HashMap<Int, ArrayList<Int>>()
        for (e in eFrom.indices) nameId(e).let { if (it in ids) byName.getOrPut(it) { ArrayList() }.add(e) }
        val exact = byName.keys.filter { id -> tokens[id].filter { it !in FILLER }.toSet() == q.toSet() }.toSet()
        // La que cruza la última elegida es casi seguro la que se busca.
        val last = path.getOrNull(path.size - 2)?.takeIf { path.size > 2 }?.let { ends(streetEdges(it)) } ?: emptySet()
        val follows = HashSet<Int>()
        return byName.flatMap { (id, es) ->
            clusters(es).map { c -> place(c, path).let { (e, m) -> e to if (last.isNotEmpty() && ends(c).any { it in last }) { follows.add(e); m - 3000 } else m } }
                .sortedBy { it.second }.take(3).map { (e, c) -> e to c + if (id in exact) 0.0 else 3000.0 }
        }
            .sortedBy { it.second }.take(max).map { (e, _) ->
                val a = at(e, eLen[e] / 2)
                Hit(name(e)!!, a, crossing(a), if (e in follows) path.size - 2 else detour(a.lat, a.lon, path, 1500.0).second)
            }
    }

    /** La avenida con otro nombre más cercana, para distinguir calles que se llaman igual. */
    private fun crossing(a: At): String? {
        var best: String? = null
        var bestD = 1500.0
        each(a.lat - 0.012, a.lon - 0.014, a.lat + 0.012, a.lon + 0.014) { e ->
            if (kind(e) in 1..4 && nameId(e) >= 0 && nameId(e) != nameId(a.edge)) {
                val d = dist(a.lat, a.lon, lat(eA[e]), lon(eA[e]))
                if (d < bestD) { bestD = d; best = name(e) }
            }
        }
        return best
    }

    /** Hay muchas «San Martín»: se separan las que no se tocan. */
    private fun clusters(es: List<Int>): List<List<Int>> {
        val cell = 4000 // ~400 m
        val at = HashMap<Long, ArrayList<Int>>()
        for (e in es) at.getOrPut((la[eA[e]] / cell).toLong() * 1_000_000 + lo[eA[e]] / cell) { ArrayList() }.add(e)
        val left = HashSet(at.keys)
        val out = ArrayList<List<Int>>()
        while (left.isNotEmpty()) {
            val todo = arrayListOf(left.first().also { left.remove(it) })
            val group = ArrayList<Int>()
            while (todo.isNotEmpty()) {
                val c = todo.removeAt(todo.size - 1)
                group.addAll(at.getValue(c))
                for (r in -2..2) for (k in -2..2) (c + r * 1_000_000 + k).let { if (left.remove(it)) todo.add(it) }
            }
            out.add(group)
        }
        return out
    }

    /** Dónde tomar la calle: la cuadra y cuánto cuesta (lo que desvía y lo lejos que queda de la última elegida). */
    private fun place(es: List<Int>, path: List<At>): Pair<Int, Double> {
        val last = path.getOrNull(path.size - 2)
        class Spot(val e: Int, val lat: Double, val lon: Double, val cost: Double)
        val all = es.map { e ->
            val m = (eA[e] + eB[e]) / 2
            Spot(e, lat(m), lon(m), detour(lat(m), lon(m), path).first + if (last == null) 0.0 else dist(last.lat, last.lon, lat(m), lon(m)) * 0.2)
        }
        val least = all.minOf { it.cost }
        // De lo que queda de camino, el medio: es la parte de la calle que seguro se quiere recorrer.
        val near = all.filter { it.cost <= least + 300 }
        val cLat = near.map { it.lat }.average()
        val cLon = near.map { it.lon }.average()
        return near.minByOrNull { dist(it.lat, it.lon, cLat, cLon) + max(0f, 40 - eLen[it.e]) * 5 }!!.e to least
    }

    private fun ends(es: Collection<Int>) = HashSet<Int>().also { h -> es.forEach { h.add(eFrom[it]); h.add(eTo[it]) } }

    /** Todas las cuadras de esa calle que siguen la una a la otra (no las de otra que se llama igual). */
    private fun streetEdges(a: At): List<Int> = streets.getOrPut(a.edge) {
        val id = nameId(a.edge)
        if (id < 0) listOf(a.edge)
        else streets.values.firstOrNull { a.edge in it } ?: clusters(eFrom.indices.filter { nameId(it) == id }).first { a.edge in it }
    }
    private val streets = HashMap<Int, List<Int>>()

    /**
     * Corre las paradas elegidas por su calle al tramo que de verdad se recorre: entre la esquina con la
     * calle anterior y la esquina con la siguiente. Las que ya están ahí no se tocan.
     */
    @Synchronized
    fun settle(stops: List<Stop>): List<Stop> {
        val out = stops.toMutableList()
        for (i in 1 until stops.size - 1) if (stops[i].street) {
            val me = streetEdges(stops[i].at)
            val mine = ends(me)
            fun corner(j: Int): Int? {
                if (j == 0 || j == stops.size - 1 || nameId(stops[j].at.edge) == nameId(stops[i].at.edge)) return null
                val o = out[j].at
                return ends(streetEdges(o)).filter { it in mine }
                    .minByOrNull { dist(nLat[it] / 1e6, nLon[it] / 1e6, o.lat, o.lon) + dist(nLat[it] / 1e6, nLon[it] / 1e6, out[i].at.lat, out[i].at.lon) }
            }
            val inn = corner(i - 1)
            val exit = corner(i + 1)
            if (inn == null && exit == null || inn == exit) continue
            val aLat = inn?.let { nLat[it] / 1e6 } ?: out[i - 1].at.lat
            val aLon = inn?.let { nLon[it] / 1e6 } ?: out[i - 1].at.lon
            val bLat = exit?.let { nLat[it] / 1e6 } ?: out[i + 1].at.lat
            val bLon = exit?.let { nLon[it] / 1e6 } ?: out[i + 1].at.lon
            val whole = dist(aLat, aLon, bLat, bLon)
            fun extra(lat: Double, lon: Double) = dist(aLat, aLon, lat, lon) + dist(lat, lon, bLat, bLon) - whole
            if (extra(out[i].at.lat, out[i].at.lon) < whole * 0.15 + 30) continue
            // Con las dos esquinas, el medio; con una sola, cerca de ella.
            val aim = if (inn != null && exit != null) 0.5 else if (inn != null) min(0.5, 300 / whole) else max(0.5, 1 - 300 / whole)
            val best = me.minByOrNull { e ->
                val m = at(e, eLen[e] / 2)
                val (y, x) = course(e)
                val against = oneway(e) && y * (bLat - aLat) + x * (bLon - aLon) < 0
                extra(m.lat, m.lon) * 2 + abs(dist(aLat, aLon, m.lat, m.lon) - whole * aim) + (if (against) 1000 else 0) + max(0f, 40 - eLen[e])
            }!!
            out[i] = Stop(at(best, eLen[best] / 2), true)
        }
        return out
    }

    /** Metros de más por pasar por ahí, y entre qué paradas conviene. A igualdad, la última: se eligen en orden. */
    fun detour(lat: Double, lon: Double, path: List<At>, slack: Double = 500.0): Pair<Double, Int> {
        if (path.size < 2) return 0.0 to 0
        val l = path.zipWithNext { a, b -> dist(a.lat, a.lon, lat, lon) + dist(lat, lon, b.lat, b.lon) - dist(a.lat, a.lon, b.lat, b.lon) }
        val least = l.min()
        return least to l.indexOfLast { it <= least + slack }
    }

    private class Heap {
        private var a = LongArray(256)
        private var n = 0
        fun isEmpty() = n == 0
        fun topKey() = Float.fromBits((a[0] shr 32).toInt())
        fun push(k: Float, v: Int) {
            if (n == a.size) a = a.copyOf(n * 2)
            val x = (k.toRawBits().toLong() shl 32) or v.toLong()
            var i = n++
            while (i > 0) { val p = (i - 1) / 2; if (a[p] <= x) break; a[i] = a[p]; i = p }
            a[i] = x
        }
        fun pop(): Int {
            val top = a[0].toInt()
            val x = a[--n]
            var i = 0
            while (true) {
                var c = i * 2 + 1
                if (c >= n) break
                if (c + 1 < n && a[c + 1] < a[c]) c++
                if (a[c] >= x) break
                a[i] = a[c]; i = c
            }
            a[i] = x
            return top
        }
    }

    companion object {
        private const val CELL = 10_000
        private const val M_LAT = 111_320.0
        private const val CORNER = 25f
        private const val PREFER = 0.3f
        /** Metros fuera de lo dibujado a partir de los que se agrega un punto. */
        private const val STRAY = 150.0
        private val SPEED = floatArrayOf(20f, 85f, 45f, 38f, 32f, 26f, 18f, 10f, 10f)
        private val FILLER = setOf("avenida", "av", "avda", "calle", "de", "del", "la", "el", "los", "las", "y")

        fun words(s: String) = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{M}"), "").split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }

        fun short(s: String) = s.replaceFirst(Regex("^Avenida "), "Av. ").replaceFirst(Regex("^Camino "), "Cno. ").replaceFirst(Regex("^Autopista "), "Au. ")

        fun dist(aLat: Double, aLon: Double, bLat: Double, bLon: Double) =
            hypot((bLon - aLon) * cos(Math.toRadians(aLat)), bLat - aLat) * M_LAT

        private fun meters(aLat: Int, aLon: Int, bLat: Int, bLon: Int) = dist(aLat / 1e6, aLon / 1e6, bLat / 1e6, bLon / 1e6)
    }
}
