package com.brawlcoach

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class Match(val name: String, val score: Float, val alternatives: List<String>, val feat: FloatArray, val crop: Bitmap,
                 val ranked: List<Pair<String, Float>> = emptyList())

/**
 * Retratos oficiales de todos los brawlers (descargados del CDN público de Brawlify y guardados en el móvil)
 * + las correcciones que haga el usuario. Compara cada hueco del draft con todos ellos.
 */
class PortraitBank(private val dir: File, private val learnedFile: File) {
    private class Ref(val name: String, val feats: List<FloatArray>)
    private class Learned(val name: String, val feat: FloatArray)

    @Volatile private var refs: List<Ref> = emptyList()
    @Volatile private var pins: List<Ref> = emptyList()
    private val learned = mutableListOf<Learned>()
    @Volatile var progress = ""; private set
    val ready get() = refs.isNotEmpty()
    val learnedCount get() = synchronized(learned) { learned.size }

    init { dir.mkdirs(); loadLearned() }

    /** Carga (y descarga si faltan) los retratos de [meta]. Llamar en segundo plano. */
    fun load(meta: Meta) {
        val out = ArrayList<Ref>(); val outPins = ArrayList<Ref>()
        meta.brawlers.forEachIndexed { i, b ->
            progress = "Cargando retratos ${i + 1}/${meta.brawlers.size}"
            ref(b.name, File(dir, "${b.id}.png"), "https://cdn.brawlify.com/brawlers/borderless/${b.id}.png")?.let { out += it }
            // Los baneos se muestran como "pins" (emoji) pequeños
            ref(b.name, File(dir, "pin_${b.id}.png"), "https://cdn.brawlify.com/brawlers/emoji/${b.id}.png")?.let { outPins += it }
        }
        refs = out; pins = outPins
        progress = if (out.isEmpty()) "No se pudieron descargar los retratos (¿sin internet?)" else "${out.size} retratos listos"
    }

    private fun ref(name: String, f: File, url: String): Ref? {
        if (!f.exists() || f.length() == 0L) download(url, f)
        val bmp = (if (f.exists()) BitmapFactory.decodeFile(f.path) else null) ?: return null
        val img = Features.onBlack(bmp)
        val feats = listOf(0f, 0.08f, 0.15f).map { z ->
            val x = (img.width * z).toInt(); val y = (img.height * z).toInt()
            Features.of(Bitmap.createBitmap(img, x, y, img.width - 2 * x, img.height - 2 * y))
        }
        return Ref(name, feats)
    }

    private fun download(url: String, to: File) {
        runCatching {
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 8000; c.readTimeout = 8000
            if (c.responseCode == 200) c.inputStream.use { inp -> to.outputStream().use { inp.copyTo(it) } }
        }
    }

    /**
     * Busca el mejor brawler para el rectángulo [r] de [bmp], probando pequeños desplazamientos y tamaños
     * por si la pantalla no encaja exactamente.
     */
    fun match(bmp: Bitmap, r: Rect, pin: Boolean = false): Match? {
        val base = crop(bmp, r) ?: return null
        val variants = ArrayList<FloatArray>(27)
        val w = r.width().toFloat(); val h = r.height().toFloat()
        for (sc in floatArrayOf(0.85f, 1f, 1.15f)) for (dx in floatArrayOf(-0.2f, 0f, 0.2f)) for (dy in floatArrayOf(-0.2f, 0f, 0.2f)) {
            val cx = r.exactCenterX() + dx * w; val cy = r.exactCenterY() + dy * h
            val rr = Rect((cx - w * sc / 2).toInt(), (cy - h * sc / 2).toInt(), (cx + w * sc / 2).toInt(), (cy + h * sc / 2).toInt())
            crop(bmp, rr)?.let { variants += Features.of(it) }
        }
        val baseFeat = Features.of(base)
        val scores = HashMap<String, Float>()
        for (ref in (if (pin) pins else refs)) {
            var best = -1f
            for (rf in ref.feats) for (v in variants) { val d = Features.dot(rf, v); if (d > best) best = d }
            scores[ref.name] = best
        }
        // Correcciones del usuario: pesan un poco más
        synchronized(learned) {
            for (l in learned) {
                var best = -1f
                for (v in variants) { val d = Features.dot(l.feat, v); if (d > best) best = d }
                val s = best + 0.05f
                if (s > (scores[l.name] ?: -1f)) scores[l.name] = s
            }
        }
        if (scores.isEmpty()) return null
        val sorted = scores.entries.sortedByDescending { it.value }
        return Match(sorted[0].key, sorted[0].value, sorted.drop(1).take(4).map { it.key }, baseFeat, base,
            sorted.take(6).map { it.key to it.value })
    }

    fun learn(name: String, feat: FloatArray) {
        synchronized(learned) { learned += Learned(name, feat) }
        saveLearned()
    }

    fun clearLearned() { synchronized(learned) { learned.clear() }; saveLearned() }

    private fun loadLearned() {
        if (!learnedFile.exists()) return
        runCatching {
            val arr = JSONObject(learnedFile.readText()).getJSONArray("examples")
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i); val a = o.getJSONArray("v")
                learned += Learned(o.getString("l"), FloatArray(a.length()) { a.getDouble(it).toFloat() })
            }
        }
    }

    private fun saveLearned() {
        val arr = JSONArray()
        synchronized(learned) {
            for (e in learned) arr.put(JSONObject().put("l", e.name).put("v", JSONArray(e.feat.map { (it * 1000).toInt() / 1000.0 })))
        }
        learnedFile.writeText(JSONObject().put("examples", arr).toString())
    }

    companion object {
        fun crop(bmp: Bitmap, r: Rect): Bitmap? {
            val x = r.left.coerceIn(0, bmp.width - 1); val y = r.top.coerceIn(0, bmp.height - 1)
            val w = r.right.coerceAtMost(bmp.width) - x; val h = r.bottom.coerceAtMost(bmp.height) - y
            if (w < 8 || h < 8) return null
            return Bitmap.createBitmap(bmp, x, y, w, h)
        }
    }
}
