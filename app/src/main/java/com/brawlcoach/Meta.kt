package com.brawlcoach

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class Brawler(val name: String, val cls: String, val r: Int, val tier: String, val tags: Set<String>)
data class MapInfo(val mode: String, val name: String, val en: String, val open: Int, val bush: Int)
data class Meta(val version: String, val brawlers: List<Brawler>, val maps: List<MapInfo>) {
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
        conn.connectTimeout = 10000; conn.readTimeout = 10000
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
                    b.getString("name"), b.getString("cls"), b.getInt("r"), b.getString("tier"),
                    (0 until (t?.length() ?: 0)).map { t!!.getString(it) }.toSet()
                )
            }
            val ms = o.getJSONArray("maps")
            val maps = (0 until ms.length()).map { i ->
                val m = ms.getJSONObject(i)
                MapInfo(m.getString("mode"), m.getString("name"), m.optString("en"), m.getInt("open"), m.getInt("bush"))
            }
            return Meta(o.optString("version", "?"), brawlers, maps)
        }
    }
}
