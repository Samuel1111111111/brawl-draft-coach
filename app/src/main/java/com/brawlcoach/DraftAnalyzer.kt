package com.brawlcoach

import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Rect
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.text.Normalizer
import kotlin.math.max
import kotlin.math.min

/**
 * Lee una captura de la pantalla de draft.
 * Posiciones medidas sobre la pantalla de draft de competitivo (en unidades de la altura de pantalla,
 * desde el borde izquierdo). Se pueden ajustar desde la app con "Desplazamiento" y "Escala".
 */
class DraftAnalyzer(private val prefs: SharedPreferences, private val metaRepo: MetaRepo, private val rec: Recognizer) {

    data class Line(val raw: String, val norm: String, val box: Rect)
    data class Slot(val kind: String, val index: Int, val rect: Rect, val label: String?, val feat: FloatArray, val crop: Bitmap)
    data class Frame(
        val inDraft: Boolean, val mode: String? = null, val map: MapInfo? = null, val mapRaw: String? = null,
        val yourTurn: Boolean = false, val allies: List<Slot> = emptyList(), val enemies: List<Slot> = emptyList(),
        val bans: List<Slot> = emptyList(), val lines: List<Line> = emptyList()
    )

    private val ocr = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    /** Rectángulos de los huecos [x1, y1, x2, y2] en unidades de altura de pantalla. */
    private val allyBoxes = listOf(
        floatArrayOf(0.02f, 0.095f, 0.17f, 0.235f),
        floatArrayOf(0.02f, 0.255f, 0.17f, 0.39f),
        floatArrayOf(0.02f, 0.41f, 0.17f, 0.545f),
    )
    private val enemyBoxes = listOf(0.12f, 0.27f, 0.425f).map { cx ->
        floatArrayOf(cx - 0.055f, 0.595f, cx + 0.055f, 0.70f)
    }
    private val tileSize = 0.135f

    fun regions(h: Int): Pair<List<Rect>, List<Rect>> {
        val s = prefs.getFloat("scale", 1f) * h
        val ox = prefs.getFloat("offsetX", 0f) * h
        val oy = prefs.getFloat("offsetY", 0f) * h
        fun r(b: FloatArray) = Rect((ox + b[0] * s).toInt(), (oy + b[1] * s).toInt(), (ox + b[2] * s).toInt(), (oy + b[3] * s).toInt())
        return allyBoxes.map(::r) to enemyBoxes.map(::r)
    }

    fun analyze(bmp: Bitmap): Frame {
        val text = Tasks.await(ocr.process(InputImage.fromBitmap(bmp, 0)))
        val lines = text.textBlocks.flatMap { b ->
            b.lines.mapNotNull { l -> l.boundingBox?.let { Line(l.text, norm(l.text), it) } }
        }

        var modeLine: Line? = null; var mode: String? = null
        loop@ for (l in lines) for ((k, m) in Modes.KEYS) if (l.norm.contains(k)) { modeLine = l; mode = m; break@loop }
        val draftUi = lines.any { val n = it.norm
            n.contains("BUSCAR") || n == "VS" || n.contains("ELEGIR") || n.contains("SIGUIENTE") || n.contains("BLOQUE") }
        if (mode == null || !draftUi) return Frame(false, lines = lines)

        val meta = metaRepo.meta
        // Mapa: la línea que más se parezca a un mapa conocido
        var bestMap: MapInfo? = null; var bestScore = 0.0
        for (l in lines) {
            if (l.norm.length < 4 || l === modeLine) continue
            for (m in meta.maps) {
                val sc = max(similarity(l.norm, norm(m.name)), if (m.en.isNotEmpty()) similarity(l.norm, norm(m.en)) else 0.0) +
                        if (m.mode == mode) 0.05 else 0.0
                if (sc > bestScore) { bestScore = sc; bestMap = m }
            }
        }
        if (bestScore < 0.78) bestMap = null
        // Texto justo debajo del modo (para avisar de mapas que no están en la lista)
        val ml = modeLine!!
        val mapRaw = lines.filter { it !== ml && it.box.top >= ml.box.centerY() &&
                it.box.top < ml.box.bottom + ml.box.height() * 2 &&
                it.box.left < ml.box.right && it.box.right > ml.box.left }
            .minByOrNull { it.box.top }?.raw

        val yourTurn = lines.any { it.norm.contains("TE TOCA") }

        val h = bmp.height
        val (aR, eR) = regions(h)
        fun slot(kind: String, i: Int, r: Rect): Slot? {
            val c = Recognizer.crop(bmp, r) ?: return null
            val f = Recognizer.feature(c)
            return Slot(kind, i, r, rec.classify(f), f, c)
        }
        val allies = aR.mapIndexedNotNull { i, r -> slot("aliado", i, r) }
        val enemies = eR.mapIndexedNotNull { i, r -> slot("rival", i, r) }

        // Baneos: casillas de la cuadrícula marcadas "BLOQUEADO"
        val s = prefs.getFloat("scale", 1f) * h
        val tile = (tileSize * s).toInt()
        val bans = lines.filter { it.norm.contains("BLOQUE") }.mapIndexedNotNull { i, l ->
            val cx = l.box.centerX(); val bottom = l.box.bottom + (0.01f * s).toInt()
            // Solo la parte de arriba de la casilla (sin el texto rojo)
            slot("baneo", i, Rect(cx - tile / 2, bottom - tile, cx + tile / 2, bottom - (tile * 0.4f).toInt()))
        }
        return Frame(true, mode, bestMap, mapRaw, yourTurn, allies, enemies, bans, lines)
    }

    companion object {
        fun norm(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFD)
            .replace(Regex("\\p{M}"), "").uppercase().replace(Regex("[^A-Z0-9 ]"), "").trim()

        fun similarity(a: String, b: String): Double {
            if (a.isEmpty() || b.isEmpty()) return 0.0
            val d = levenshtein(a, b)
            return 1.0 - d.toDouble() / max(a.length, b.length)
        }

        private fun levenshtein(a: String, b: String): Int {
            var prev = IntArray(b.length + 1) { it }
            for (i in 1..a.length) {
                val cur = IntArray(b.length + 1); cur[0] = i
                for (j in 1..b.length) cur[j] = min(min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
                prev = cur
            }
            return prev[b.length]
        }
    }
}
