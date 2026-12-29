package com.jsolaresc.launcher

import java.text.Normalizer

/** Hacia dónde manda la indicación, leído del texto. */
enum class Turn {
    LEFT, RIGHT, SLIGHT_LEFT, SLIGHT_RIGHT, SHARP_LEFT, SHARP_RIGHT, UTURN, ROUNDABOUT, STRAIGHT, ARRIVE;

    val left get() = this == LEFT || this == SLIGHT_LEFT || this == SHARP_LEFT
    val right get() = this == RIGHT || this == SLIGHT_RIGHT || this == SHARP_RIGHT
}

/** La notificación de Google Maps (o de OsmAnd) partida en distancia, calle y maniobra. */
data class NavText(val distance: String, val street: String, val maneuver: String) {

    val turn: Turn? by lazy { turnOf(maneuver) ?: turnOf(street) }

    /** La distancia en metros, si vino. */
    val meters: Double? by lazy {
        val m = Regex("(\\d+(?:[.,]\\d+)?)\\s?(km|m)\\b", RegexOption.IGNORE_CASE).find(distance)
        m?.let { it.groupValues[1].replace(',', '.').toDouble() * if (it.groupValues[2].equals("km", true)) 1000 else 1 }
    }

    companion object {
        private val distanceRe = Regex("^\\s*\\d+([.,]\\d+)?\\s?(m|km|mi|ft)\\b", RegexOption.IGNORE_CASE)

        /**
         * Como Google Maps: la calle grande; la distancia debajo de la flecha; la maniobra chica.
         * Maps manda "300 m" + "Doblá a la derecha en Av. Directorio"; OsmAnd "120 m • Girar a la
         * derecha" + la calle.
         */
        fun parse(rawTitle: String?, rawText: String?): NavText {
            // Llegando al giro, Maps deja de mandar los metros: " · Gira a la derecha con dirección a Av. X".
            val title = rawTitle.orEmpty().trim().trimStart('·', '•', ' ')
            val text = rawText.orEmpty().trim()
            // "700 m · Gira a la derecha con dirección a Av. X" (Maps) o "120 m • Girar…" (OsmAnd).
            val sep = listOf(" · ", " • ", "•").firstOrNull { title.contains(it) }
            if (sep != null && distanceRe.containsMatchIn(title.substringBefore(sep))) {
                val d = title.substringBefore(sep).trim()
                val m = title.substringAfter(sep).trim()
                if (text.isNotBlank() && distanceRe.find(text) == null && sep != " · ") return NavText(d, text, m)
                val (street, man) = splitStreet(m)
                return NavText(d, street, man)
            }
            val distance = distanceRe.find(title)?.value?.trim()
            if (distance != null && title.length <= distance.length + 2) {
                val (street, man) = splitStreet(text)
                return NavText(distance, street.ifBlank { title }, man)
            }
            // Título con la calle (otra versión de Maps): la distancia puede venir al principio del texto.
            val d2 = distanceRe.find(text)?.value?.trim()
            if (d2 != null) return NavText(d2, title, text.removePrefix(d2).trimStart(' ', '·', '-', '•'))
            if (title.isBlank() || text.isBlank()) {
                val (street, man) = splitStreet(title.ifBlank { text })
                // Solo si es una maniobra: el nombre de una calle también puede tener " en " o " de ".
                if (man.isNotBlank() && turnOf(man) != null) return NavText("", street, man)
            }
            return NavText("", title.ifBlank { text }, if (title.isBlank()) "" else text)
        }

        /** "Gira a la derecha con dirección a Av. X" → calle "Av. X", maniobra "Gira a la derecha". */
        private fun splitStreet(s: String): Pair<String, String> {
            for (w in listOf(" con dirección a ", " en dirección a ", " hacia ", " en ", " por ", " sobre ", " onto ", " toward ", " on ")) {
                val i = s.lastIndexOf(w, ignoreCase = true)
                if (i > 0) return s.substring(i + w.length).trim().trimEnd('.') to s.substring(0, i).trim()
            }
            return s to ""
        }

        /** Sin tildes y en minúsculas. */
        fun plain(s: String): String =
            Normalizer.normalize(s, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").lowercase()

        fun turnOf(text: String): Turn? {
            val s = plain(text)
            fun has(re: String) = Regex("\\b(?:$re)\\b").containsMatchIn(s)
            val left = Regex("\\b(izquierda|izquierdo|left)\\b").find(s)?.range?.first ?: Int.MAX_VALUE
            val right = Regex("\\b(derecha|right)\\b|carril(es)? derecho").find(s)?.range?.first ?: Int.MAX_VALUE
            val side = left != right
            return when {
                // "Tu destino está a la derecha" no es un giro.
                has("destino|llegaste|llegas|llegaras|llegada|destination|arrive") -> Turn.ARRIVE
                has("rotonda|roundabout") -> Turn.ROUNDABOUT
                has("vuelta en u|giro en u|cambio de sentido|retoma|u-turn") -> Turn.UTURN
                side -> {
                    val l = left < right
                    when {
                        has("cerrad[oa]|pronunciad[oa]|bruscamente|sharp") -> if (l) Turn.SHARP_LEFT else Turn.SHARP_RIGHT
                        has("leve|levemente|ligeramente|ligero|suave|suavemente|mante|mantente|mantenete|mantenerse|carril|carriles|rampa|salida|incorporate|slight|slightly|keep|ramp|exit|merge") ->
                            if (l) Turn.SLIGHT_LEFT else Turn.SLIGHT_RIGHT
                        else -> if (l) Turn.LEFT else Turn.RIGHT
                    }
                }
                has("continua|continue|segui|sigue|derecho|recto|dirigete|dirigite|straight|head") -> Turn.STRAIGHT
                else -> null
            }
        }
    }
}
