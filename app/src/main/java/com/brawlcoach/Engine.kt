package com.brawlcoach

import kotlin.math.abs
import kotlin.math.min

data class Reason(val v: Double, val text: String)
data class Rec(val name: String, val cls: String, val tier: String, val score: Double, val reasons: List<Reason>)

/** Mismo modelo que la versión web: meta + mapa + counters + turno + necesidades del equipo. */
object Engine {
    val CLASSES = mapOf("T" to "Tanque", "A" to "Asesino", "D" to "Daño", "M" to "Tirador",
        "R" to "Artillería", "C" to "Control", "S" to "Soporte")
    private val TIER = mapOf("S" to 10.0, "A" to 7.5, "B" to 5.0, "C" to 2.5, "D" to 0.0)
    private val MATRIX = mapOf(
        "T" to mapOf("T" to 0.0, "A" to -1.0, "D" to -0.5, "M" to 2.0, "R" to 2.0, "C" to -1.0, "S" to 1.0),
        "A" to mapOf("T" to -2.0, "A" to 0.0, "D" to 0.0, "M" to 2.0, "R" to 2.0, "C" to -1.0, "S" to 1.0),
        "D" to mapOf("T" to 2.0, "A" to 1.0, "D" to 0.0, "M" to -1.0, "R" to 0.0, "C" to 0.0, "S" to 0.0),
        "M" to mapOf("T" to -1.5, "A" to -2.0, "D" to 1.0, "M" to 0.0, "R" to 0.0, "C" to 1.0, "S" to 1.0),
        "R" to mapOf("T" to -1.0, "A" to -2.0, "D" to 1.0, "M" to 0.0, "R" to 0.0, "C" to 1.0, "S" to 1.0),
        "C" to mapOf("T" to 1.0, "A" to 2.0, "D" to 0.0, "M" to -1.0, "R" to -1.0, "C" to 0.0, "S" to 0.0),
        "S" to mapOf("T" to 0.0, "A" to 0.0, "D" to 0.0, "M" to 0.0, "R" to 0.0, "C" to 0.0, "S" to 0.0),
    )

    private fun tier(b: Brawler) = TIER[b.tier] ?: 2.5

    fun matchup(me: Brawler, e: Brawler): Double {
        var v = MATRIX[me.cls]?.get(e.cls) ?: 0.0
        if ("at" in me.tags && e.cls == "T") v += 1.5
        if ("at" in e.tags && me.cls == "T") v -= 1.5
        if ("cc" in me.tags && (e.cls == "A" || e.cls == "T")) v += 1.0
        if ("cc" in e.tags && (me.cls == "A" || me.cls == "T")) v -= 1.0
        if ("mob" in me.tags && e.cls == "R") v += 0.5
        if ("thr" in me.tags && e.cls == "M" && e.r == 3) v += 0.5
        return v
    }

    private fun mapFit(b: Brawler, mode: String, open: Int, bush: Int, rs: MutableList<Reason>): Double {
        val openness = 1 - open / 2.0
        var s = 0.0
        fun add(v: Double, t: String) { s += v; if (abs(v) >= 1 && t.isNotEmpty()) rs += Reason(v, t) }
        val rangeTxt = when (b.r) {
            3 -> if (openness > 0.5) "Largo alcance en mapa abierto" else "Mucho muro para un tirador"
            1 -> if (openness < 0.5) "Mapa cerrado, ideal para corto alcance" else "Mapa abierto castiga el corto alcance"
            else -> ""
        }
        add((b.r - 2) * (openness - 0.5) * 4, rangeTxt)
        if ("thr" in b.tags) add((1 - openness) * 2.5, "Dispara por encima de los muros")
        if (bush > 0) {
            if ((b.cls == "A" || b.cls == "T") && b.r == 1) add(bush * 0.75, "Aprovecha los arbustos")
            if ("bush" in b.tags) add(bush * 0.75, "Controla los arbustos")
            if (b.cls == "M") add(-bush * 0.5, "Los arbustos le dejan expuesto")
        }
        val t = b.tags; val c = b.cls
        when (mode) {
            "gem" -> { if (c == "C") add(1.0, "Control de zona para gemas"); if (c == "S") add(1.0, "Soporte fuerte en gemas")
                if ("cc" in t) add(.5, ""); if (c == "A") add(-.5, "") }
            "ball" -> { if ("wb" in t) add(1.5, "Rompe muros para abrir portería"); if (c == "T") add(1.5, "Tanque para empujar el balón")
                if ("cc" in t) add(1.0, "Control útil para robar el balón"); if ("mob" in t) add(1.0, "Movilidad para llevar el balón")
                if (c == "M") add(-1.0, "Poco impacto en Balón Brawl"); if (c == "R") add(-.5, "") }
            "heist" -> { if ("safe" in t) add(2.5, "Mucho daño a la caja"); if (c == "D") add(1.0, "Daño sostenido")
                if (c == "A" || c == "T") add(.5, ""); if ("wb" in t) add(.5, ""); if (c == "S") add(-1.0, "Poco daño a la caja") }
            "bounty" -> { if (b.r == 3) add(1.5, "Alcance para ganar estrellas sin morir"); if (c == "M") add(1.5, "Tirador fuerte en Caza estelar")
                if ("poke" in t) add(1.0, "Daño a distancia constante"); if (c == "T") add(-1.5, "Regala estrellas"); if (c == "A") add(-.5, "") }
            "zone" -> { if ("push" in t) add(2.0, "Controla la zona"); if (c == "T") add(1.0, "Aguanta dentro de la zona")
                if (c == "R") add(1.0, "Castiga a quien pisa la zona"); if ("heal" in t) add(1.0, "Curación para mantener la zona"); if (c == "M") add(-.5, "") }
            "ko" -> { if (c == "M") add(1.5, "Tirador fuerte en Noqueo"); if (b.r == 3) add(1.0, "Alcance largo en Noqueo")
                if ("poke" in t) add(1.0, "Daño a distancia constante"); if (c == "R") add(.5, ""); if (c == "T") add(-1.0, "Muy castigado en Noqueo") }
        }
        return s
    }

    /**
     * @param slot 0 = primer pick … 3 = último pick
     * @param owned si no es null, solo se recomiendan estos brawlers
     */
    /** % de victorias ajustado: con pocas partidas se acerca al 50 %. */
    private fun adj(r: IntArray?, prior: Int = 40): Double? =
        r?.let { (it[1] + prior / 2.0) / (it[0] + prior) }

    private fun pct(x: Double) = "${(x * 100).toInt()}%"

    fun recommend(meta: Meta, mode: String, open: Int, bush: Int, bans: Collection<String>,
                  enemyNames: List<String>, allyNames: List<String>, slot: Int,
                  favorites: Set<String> = emptySet(), notOwned: Set<String> = emptySet(),
                  mapEn: String? = null): List<Rec> {
        val st = meta.stats
        val mapRec = mapEn?.let { st?.maps?.get(it) }?.takeIf { r -> r.values.sumOf { it[0] } >= 60 }
        val modeRec = st?.modes?.get(mode)?.takeIf { r -> r.values.sumOf { it[0] } >= 60 }
        val taken = (bans + enemyNames + allyNames).toSet()
        val enemies = enemyNames.mapNotNull { meta.byName[it] }
        val allies = allyNames.mapNotNull { meta.byName[it] }
        val pool = meta.brawlers.filter { it.name !in taken }
        val strongPool = pool.filter { tier(it) >= 7.5 }
        val sw = doubleArrayOf(1.2, 0.8, 0.5, 0.0)[slot.coerceIn(0, 3)]

        return pool.filter { it.name !in notOwned }.map { b ->
            val rs = mutableListOf<Reason>()
            // 1) Meta (tier + datos reales del mapa). Cuando ya hay rivales elegidos pesa mucho menos:
            //    lo importante pasa a ser el matchup.
            val mw = if (enemies.isEmpty()) 1.0 else 0.4
            var m = tier(b)
            if (b.tier == "S" || b.tier == "A") rs += Reason(1.5 * mw, "Tier ${b.tier} en el meta")
            val real = mapRec?.let { adj(it[b.name]) to "en este mapa" } ?: modeRec?.let { adj(it[b.name]) to "en este modo" }
            if (real?.first != null) {
                val wr = real.first!!
                val v = (wr - 0.5) * (if (mapRec != null) 35 else 25)
                m += v
                if (abs(v * mw) >= 1) rs += Reason(v * mw, "${pct(wr)} de victorias ${real.second}")
                val rec = mapRec ?: modeRec!!
                val total = rec.values.sumOf { it[0] } / 6.0
                val share = (rec[b.name]?.get(0) ?: 0) / total
                val pv = minOf(share, 0.4) * 18
                m += pv
                if (pv * mw >= 1.5) rs += Reason(pv * mw, "Muy elegido por los mejores ${real.second} (${pct(share)})")
                m += mapFit(b, mode, open, bush, rs) * 0.5
            } else {
                m += mapFit(b, mode, open, bush, rs) * 1.2
            }
            var s = m * mw

            // 2) Matchup contra cada rival: datos reales de enfrentamientos (si hay partidas) + tipo de brawler
            var c = 0.0
            for (e in enemies) {
                val pr = st?.pairs?.get("${b.name}|${e.name}")
                val h = matchup(b, e)
                val v = if (pr != null && pr[0] >= 8) {
                    val wr = adj(pr, 30)!!
                    val v = (wr - 0.5) * 40 + h * 0.6
                    if (abs(v) >= 1.5) rs += Reason(v, (if (v > 0) "Gana a ${e.name}" else "Pierde contra ${e.name}") +
                            " (${pct(pr[1].toDouble() / pr[0])} en ${pr[0]} partidas)")
                    v
                } else {
                    val v = h * 1.2
                    if (v >= 1.5) rs += Reason(v, "Gana a ${e.name}")
                    else if (v <= -1.5) rs += Reason(v, "Sufre contra ${e.name}")
                    v
                }
                c += v
            }
            s += c * (if (slot >= 3) 1.2 else 1.0)

            if (sw > 0 && enemies.size < 3) {
                val hard = strongPool.filter { it != b && matchup(b, it) <= -2 }
                val pen = -0.5 * min(hard.size, 4) * sw
                s += pen
                if (pen <= -1) rs += Reason(pen, "Counter disponible: " + hard.take(2).joinToString(", ") { it.name })
            }

            fun need(v: Double, t: String) { s += v; rs += Reason(v, t) }
            if (allies.isNotEmpty()) {
                if ((mode == "ball" || mode == "heist") && "wb" in b.tags && allies.none { "wb" in it.tags }) need(1.5, "A tu equipo le falta romper muros")
                if ("heal" in b.tags && allies.none { "heal" in it.tags } && (mode == "zone" || mode == "gem")) need(1.0, "A tu equipo le falta curación")
                if (b.r == 3 && allies.none { it.r == 3 } && mode in setOf("bounty", "ko", "gem")) need(1.2, "A tu equipo le falta alcance")
                if (b.cls == "T" && mode == "ball" && allies.none { it.cls == "T" || it.r == 1 }) need(1.0, "A tu equipo le falta primera línea")
                val dup = allies.count { it.cls == b.cls && b.cls != "D" }
                if (dup > 0) need(-1.2 * dup, "Ya tienes un ${CLASSES[b.cls]?.lowercase()}")
            }
            if (enemies.count { it.cls == "T" || it.cls == "A" } >= 2 && ("at" in b.tags || "cc" in b.tags)) need(1.0, "Rivales con mucho cuerpo a cuerpo")
            if (b.name in favorites) need(1.5, "Es uno de tus favoritos")

            Rec(b.name, b.cls, b.tier, s, rs.sortedByDescending { abs(it.v) })
        }.sortedByDescending { it.score }
    }

    /** Los mejores brawlers disponibles contra [enemyName]: datos reales si hay partidas suficientes, si no por clase. */
    fun countersFor(meta: Meta, enemyName: String, excluded: Set<String>, notOwned: Set<String>, n: Int = 3): List<Pair<String, String>> {
        val e = meta.byName[enemyName] ?: return emptyList()
        val st = meta.stats
        return meta.brawlers.filter { it.name != enemyName && it.name !in excluded && it.name !in notOwned }.map { b ->
            val pr = st?.pairs?.get("${b.name}|${e.name}")
            val h = matchup(b, e)
            if (pr != null && pr[0] >= 12) {
                val wr = (pr[1] + 20.0) / (pr[0] + 40)
                Triple(b.name, (wr - 0.5) * 10 + h * 0.15 + tier(b) * 0.05, pct(pr[1].toDouble() / pr[0]))
            } else Triple(b.name, h * 0.35 + tier(b) * 0.05, "")
        }.sortedByDescending { it.second }.take(n).map { it.first to it.third }
    }
}
