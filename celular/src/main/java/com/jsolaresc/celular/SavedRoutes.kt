package com.jsolaresc.celular

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder

/**
 * Ruta guardada de un destino: los puntos por los que tiene que pasar. [from]: se ofrece solo
 * saliendo de ahí («Desde Lo de mamá»); null, siempre. Mismo formato en las dos apps.
 */
data class SavedRoute(val name: String, val via: List<Pt>, val from: Pt?) {
    data class Pt(val lat: Double, val lon: Double)

    companion object {
        /** Google Maps acepta hasta 9 puntos intermedios. */
        const val MAX_VIA = 9

        private fun pt(a: JSONArray) = Pt(a.getDouble(0), a.getDouble(1))
        private fun json(p: Pt) = JSONArray().put(p.lat).put(p.lon)

        fun points(a: JSONArray?) = if (a == null) emptyList() else (0 until a.length()).map { pt(a.getJSONArray(it)) }
        fun points(l: List<Pt>) = JSONArray().also { a -> l.forEach { a.put(json(it)) } }

        fun parse(a: JSONArray?) = if (a == null) emptyList() else (0 until a.length()).map { a.getJSONObject(it) }
            .map { SavedRoute(it.getString("name"), points(it.getJSONArray("via")), it.optJSONArray("from")?.let(::pt)) }

        fun json(l: List<SavedRoute>) = JSONArray().also { a ->
            l.forEach { r -> a.put(JSONObject().put("name", r.name).put("via", points(r.via)).apply { r.from?.let { put("from", json(it)) } }) }
        }
    }
}

/** Link de un recorrido con paradas de Google Maps → puntos intermedios (sin la salida ni la llegada). */
object MapsLink {
    /** Parada del link: con coordenadas o, si no las trae, con el texto para buscar. */
    data class Stop(val at: SavedRoute.Pt?, val text: String)

    private val URL_RE = Regex("https?://\\S+")
    private val POINT_RE = Regex("^\\s*(-?\\d+(?:\\.\\d+)?)\\s*,\\s*(-?\\d+(?:\\.\\d+)?)\\s*$")

    /** null: no es un recorrido o no se pudo leer. Vacía: el recorrido no tiene paradas intermedias. */
    fun resolve(shared: String, find: (String) -> SavedRoute.Pt?): List<SavedRoute.Pt>? {
        var url = URL_RE.find(shared)?.value ?: return null
        for (i in 0 until 6) {
            stops(url)?.let { l -> return l.map { it.at ?: find(it.text) ?: return null } }
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 8000
            conn.readTimeout = 8000
            conn.setRequestProperty("User-Agent", "Mozilla/5.0")
            val next = try { conn.getHeaderField("Location") } finally { conn.disconnect() } ?: return null
            url = if (next.startsWith("http")) next else URL(URL(url), next).toString()
        }
        return null
    }

    private fun dec(s: String) = try { URLDecoder.decode(s, "UTF-8") } catch (e: Exception) { s }
    private fun stop(s: String) = Stop(POINT_RE.find(s)?.let { SavedRoute.Pt(it.groupValues[1].toDouble(), it.groupValues[2].toDouble()) }, s.trim())

    fun stops(url: String): List<Stop>? {
        val query = url.substringAfter('?', "").substringBefore('#').split('&').filter { '=' in it }
            .associate { it.substringBefore('=') to dec(it.substringAfter('=')) }
        // maps/dir/?api=1&destination=…&waypoints=A|B
        if (query["destination"] != null) return query["waypoints"].orEmpty().split('|').filter { it.isNotBlank() }.map { stop(it) }
        // maps?saddr=…&daddr=A to:B to:Destino
        query["daddr"]?.let { d -> return d.split(Regex("\\s*\\bto:")).filter { it.isNotBlank() }.dropLast(1).map { stop(it) } }
        // maps/dir/Salida/A/B/Destino/@…/data=…
        val path = url.substringBefore('?').substringAfter("/maps/dir/", "").ifEmpty { return null }
        val parts = path.split('/')
        val names = parts.takeWhile { !it.startsWith("@") && !it.startsWith("data=") && !it.startsWith("am=") }.dropLastWhile { it.isEmpty() }
        if (names.size < 2) return null
        val data = parts.firstOrNull { it.startsWith("data=") }?.let { fromData(dec(it.removePrefix("data="))) }?.takeIf { it.size == names.size }
        val out = ArrayList<Stop>()
        names.forEachIndexed { i, n ->
            val s = stop(dec(n))
            if (i in 1 until names.size - 1) out.add(if (s.at == null) s.copy(at = data?.get(i)?.first) else s)
            // Puntos por donde se arrastró la línea en la computadora, entre esta parada y la siguiente.
            data?.get(i)?.second?.forEach { out.add(Stop(it, "")) }
        }
        return out
    }

    private class Node(val id: Int, val type: Char, val value: String) { val kids = ArrayList<Node>() }

    /** «!4m17!4m16!1m5…»: cada «m» dice cuántos campos la siguen adentro. Por parada: dónde queda y sus puntos arrastrados. */
    private fun fromData(s: String): List<Pair<SavedRoute.Pt?, List<SavedRoute.Pt>>>? = try {
        val f = Regex("!(\\d+)([a-z])([^!]*)").findAll(s).map { Node(it.groupValues[1].toInt(), it.groupValues[2][0], it.groupValues[3]) }.toList()
        fun build(from: Int, to: Int): List<Node> {
            val l = ArrayList<Node>()
            var i = from
            while (i < to) {
                val n = f[i++]
                if (n.type == 'm') { val end = minOf(to, i + n.value.toInt()); n.kids.addAll(build(i, end)); i = end }
                l.add(n)
            }
            return l
        }
        fun Node.kid(id: Int) = kids.firstOrNull { it.id == id && it.type == 'm' }
        fun Node.pt(): SavedRoute.Pt? {
            val lon = kids.firstOrNull { it.id == 1 && it.type == 'd' }?.value?.toDoubleOrNull() ?: return null
            val lat = kids.firstOrNull { it.id == 2 && it.type == 'd' }?.value?.toDoubleOrNull() ?: return null
            return SavedRoute.Pt(lat, lon)
        }
        build(0, f.size).firstOrNull { it.id == 4 && it.type == 'm' }?.kid(4)?.kids?.filter { it.id == 1 && it.type == 'm' }
            ?.map { n -> n.kid(2)?.pt() to n.kids.filter { it.id == 3 && it.type == 'm' }.mapNotNull { it.kid(1)?.pt() } }
    } catch (e: Exception) {
        null
    }
}
