package com.brawlcoach

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class Brawler(val id: Int, val name: String, val cls: String, val r: Int, val tier: String, val tags: Set<String>)
data class MapInfo(val mode: String, val name: String, val en: String, val open: Int, val bush: Int)

/** [games, wins] por nombre de brawler. */
typealias Record = Map<String, IntArray>

class Stats(
    val battles: Int,
    val maps: Map<String, Record>,      // por nombre de mapa (inglés, como lo da la API)
    val modes: Map<String, Record>,
    val pairs: Map<String, IntArray>    // "A|B" → partidas de A contra B, victorias de A
)

data class Meta(val version: String, val brawlers: List<Brawler>, val maps: List<MapInfo>, val stats: Stats?) {
    val byName: Map<String, Brawler> = brawlers.associateBy { it.name }
}

object Modes {
    val NAMES = mapOf(
        "gem" to "Atrapagemas", "ball" to "Balón Brawl", "heist" to "Atraco",
        "bounty" to "Caza estelar", "zone" to "Zona restringida", "ko" to "Noqueo"
    )
    /** Texto (normalizado, sin tildes) que aparece en el banner del draft → modo. */
    val KEYS = listOf(
        "ATRAPAGEMAS" to "gem", "BALON BRAWL" to "ball", "ATRACO" to "heist",
        "CAZA ESTELAR" to "bounty", "ZONA RESTRINGIDA" to "zone", "NOQUEO" to "ko",
        "GEM GRAB" to "gem", "BRAWL BALL" to "ball", "HEIST" to "heist",
        "BOUNTY" to "bounty", "HOT ZONE" to "zone", "KNOCKOUT" to "ko"
    )
}

/** Carga el meta: copia descargada (si existe) o la que viene dentro de la app. */
class MetaRepo(private val ctx: Context) {
    private val cache = File(ctx.filesDir, "meta.json")
    @Volatile var meta: Meta = load()
        private set

    fun reload() { meta = load() }

    private fun load(): Meta {
        if (cache.exists()) runCatching { return parse(cache.readText()) }
        return parse(ctx.assets.open("meta.json").bufferedReader().readText())
    }

    /** Descarga el meta desde [url]. Devuelve un mensaje para el usuario. Llamar fuera del hilo principal. */
    fun update(url: String): String = try {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 10000; conn.readTimeout = 15000
        conn.setRequestProperty("Cache-Control", "no-cache")
        val text = conn.inputStream.bufferedReader().readText()
        val m = parse(text)
        cache.writeText(text)
        meta = m
        "Meta actualizado a ${m.version} (${m.brawlers.size} brawlers)"
    } catch (e: Exception) {
        "No se pudo actualizar: ${e.message}"
    }

    companion object {
        fun parse(text: String): Meta {
            val o = JSONObject(text)
            val bs = o.getJSONArray("brawlers")
            val brawlers = (0 until bs.length()).map { i ->
                val b = bs.getJSONObject(i)
                val t = b.optJSONArray("tags")
                Brawler(
                    b.optInt("id", 0), b.getString("name"), b.getString("cls"), b.getInt("r"), b.getString("tier"),
                    (0 until (t?.length() ?: 0)).map { t!!.getString(it) }.toSet()
                )
            }
            val ms = o.getJSONArray("maps")
            val maps = (0 until ms.length()).map { i ->
                val m = ms.getJSONObject(i)
                MapInfo(m.getString("mode"), m.getString("name"), m.optString("en"), m.getInt("open"), m.getInt("bush"))
            }
            val idName = brawlers.associate { it.id.toString() to it.name }
            val stats = o.optJSONObject("stats")?.let { s ->
                fun rec(j: JSONObject?): Record {
                    if (j == null) return emptyMap()
                    val out = HashMap<String, IntArray>()
                    for (k in j.keys()) { val a = j.getJSONArray(k); idName[k]?.let { out[it] = intArrayOf(a.getInt(0), a.getInt(1)) } }
                    return out
                }
                val mapsJ = s.optJSONObject("maps")
                val mapRecs = HashMap<String, Record>()
                mapsJ?.keys()?.forEach { k -> mapRecs[k] = rec(mapsJ.getJSONObject(k).optJSONObject("b")) }
                val modesJ = s.optJSONObject("modes")
                val modeRecs = HashMap<String, Record>()
                modesJ?.keys()?.forEach { k -> modeRecs[k] = rec(modesJ.getJSONObject(k)) }
                val pairsJ = s.optJSONObject("pairs")
                val pairs = HashMap<String, IntArray>()
                pairsJ?.keys()?.forEach { k ->
                    val (a, b) = k.split(":").let { it[0] to it.getOrElse(1) { "" } }
                    val na = idName[a]; val nb = idName[b]
                    if (na != null && nb != null) { val v = pairsJ.getJSONArray(k); pairs["$na|$nb"] = intArrayOf(v.getInt(0), v.getInt(1)) }
                }
                Stats(s.optInt("battles"), mapRecs, modeRecs, pairs)
            }
            return Meta(o.optString("version", "?"), brawlers, maps, stats)
        }
    }
}
