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
 * Las posiciones están en unidades de la altura de pantalla (H). Se colocan solas usando como referencia
 * el texto del modo (p. ej. "NOQUEO"), y se pueden afinar a mano desde la app.
 */
class DraftAnalyzer(private val prefs: SharedPreferences, private val metaRepo: MetaRepo, private val bank: PortraitBank) {

    data class Line(val raw: String, val norm: String, val box: Rect)
    /** Un hueco del draft. [match] es null si el hueco está vacío. */
    data class Slot(val kind: String, val index: Int, val rect: Rect, val match: Match?)
    data class Frame(
        val inDraft: Boolean, val mode: String? = null, val map: MapInfo? = null, val mapRaw: String? = null,
        val yourTurn: Boolean = false, val allies: List<Slot> = emptyList(), val enemies: List<Slot> = emptyList(),
        val bans: List<Slot> = emptyList(), val lines: List<Line> = emptyList()
    )

    private val ocr = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    // Pantalla de competitivo rediseñada (medida con capturas reales de un móvil 1584x720)
    private val allyBoxes = listOf(
        floatArrayOf(0.13f, 0.135f, 0.285f, 0.30f),
        floatArrayOf(0.13f, 0.32f, 0.285f, 0.487f),
        floatArrayOf(0.13f, 0.51f, 0.285f, 0.675f),
    )
    private val enemyBoxes = listOf(0.251f, 0.439f, 0.625f).map { cx -> floatArrayOf(cx - 0.075f, 0.76f, cx + 0.075f, 0.905f) }
    /** Baneos: pin pequeño a la derecha de cada fila de tu equipo y debajo de cada hueco rival. */
    private val banBoxes = listOf(
        floatArrayOf(0.688f, 0.135f, 0.778f, 0.23f),
        floatArrayOf(0.678f, 0.33f, 0.768f, 0.425f),
        floatArrayOf(0.667f, 0.52f, 0.757f, 0.615f),
    ) + listOf(0.253f, 0.438f, 0.625f).map { cx -> floatArrayOf(cx - 0.045f, 0.875f, cx + 0.045f, 0.965f) }
    /** Dónde empieza el texto del modo en la pantalla de referencia. */
    private val modeTextX = 0.678f
    private val modeTextY = 0.018f

    // Desplazamiento automático (suavizado entre capturas)
    private var autoX = Float.NaN
    private var autoY = Float.NaN

    fun regions(h: Int): Pair<List<Rect>, List<Rect>> {
        val s = prefs.getFloat("scale", 1f) * h
        val ox = (prefs.getFloat("offsetX", 0f) + (if (autoX.isNaN()) 0f else autoX)) * h
        val oy = (prefs.getFloat("offsetY", 0f) + (if (autoY.isNaN()) 0f else autoY)) * h
        fun r(b: FloatArray) = Rect((ox + b[0] * s).toInt(), (oy + b[1] * s).toInt(), (ox + b[2] * s).toInt(), (oy + b[3] * s).toInt())
        return allyBoxes.map(::r) to enemyBoxes.map(::r)
    }

    fun banRegions(h: Int): List<Rect> {
        val s = prefs.getFloat("scale", 1f) * h
        val ox = (prefs.getFloat("offsetX", 0f) + (if (autoX.isNaN()) 0f else autoX)) * h
        val oy = (prefs.getFloat("offsetY", 0f) + (if (autoY.isNaN()) 0f else autoY)) * h
        return banBoxes.map { b -> Rect((ox + b[0] * s).toInt(), (oy + b[1] * s).toInt(), (ox + b[2] * s).toInt(), (oy + b[3] * s).toInt()) }
    }

    fun analyze(bmp: Bitmap): Frame {
        val text = Tasks.await(ocr.process(InputImage.fromBitmap(bmp, 0)))
        val lines = text.textBlocks.flatMap { b ->
            b.lines.mapNotNull { l -> l.boundingBox?.let { Line(l.text, norm(l.text), it) } }
        }

        var modeLine: Line? = null; var mode: String? = null
        loop@ for (l in lines) for ((k, m) in Modes.KEYS) if (l.norm.contains(k)) { modeLine = l; mode = m; break@loop }
        val draftUi = lines.any { val n = it.norm
            n.contains("BUSCAR") || n == "VS" || n.contains("BLOQUEAR") || n.contains("PRESELECCIONAR") || n.contains("TANQUES") ||
            n.contains("SEARCH") || n.contains("YOUR TURN") || n.contains("TURN TO") || n.contains("PICK") || n.contains("NEXT") ||
            n.contains("BAN") || n.contains("TANKS") || n.contains("PRESELECT") || n.contains("ELEGIR") || n.contains("SIGUIENTE") || n.contains("BLOQUE") || n.contains("ELEGIDO") }
        if (mode == null || modeLine == null || !draftUi) return Frame(false, lines = lines)

        val h = bmp.height
        // Ancla: el texto del modo. Si en tu pantalla está movido, movemos todas las zonas igual.
        if (prefs.getBoolean("autoAnchor", false)) {
            val ax = (modeLine.box.left.toFloat() / h - modeTextX * prefs.getFloat("scale", 1f)).coerceIn(-0.3f, 0.3f)
            val ay = (modeLine.box.top.toFloat() / h - modeTextY).coerceIn(-0.08f, 0.08f)
            autoX = if (autoX.isNaN()) ax else autoX * 0.7f + ax * 0.3f
            autoY = if (autoY.isNaN()) ay else autoY * 0.7f + ay * 0.3f
        } else { autoX = 0f; autoY = 0f }

        val meta = metaRepo.meta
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
        val ml = modeLine
        val mapRaw = lines.filter { it !== ml && it.box.top >= ml.box.centerY() &&
                it.box.top < ml.box.bottom + ml.box.height() * 2 &&
                it.box.left < ml.box.right && it.box.right > ml.box.left }
            .minByOrNull { it.box.top }?.raw

        // Mapas que el usuario ya nos dijo cuáles eran
        if (bestMap == null && mapRaw != null) {
            val alias = runCatching { org.json.JSONObject(prefs.getString("mapAliases", "{}")!!).optString(norm(mapRaw), "") }.getOrDefault("")
            if (alias.isNotEmpty()) bestMap = meta.maps.firstOrNull { it.en == alias && it.mode == mode } ?: meta.maps.firstOrNull { it.en == alias }
        }

        val yourTurn = lines.any { it.norm.contains("TE TOCA") || it.norm.contains("YOUR TURN") }

        val (aR, eR) = regions(h)
        val allies = aR.mapIndexed { i, r -> slot(bmp, "aliado", i, r, emptyIfBlue = true) }
        val enemies = eR.mapIndexed { i, r -> slot(bmp, "rival", i, r, emptyIfBlue = false) }

        val bans = banRegions(h).mapIndexed { i, full ->
            // Solo la zona del pin (sin el ⊘ de abajo a la derecha)
            val r = Rect(full.left, full.top, full.left + (full.width() * 0.85f).toInt(), full.top + (full.height() * 0.925f).toInt())
            val c = PortraitBank.crop(bmp, r)
            val m = if (c == null) null else {
                val (_, bgShare) = Features.maskBackground(c)
                if (bgShare >= 0.85f) null else bank.match(bmp, r, pin = true)?.takeIf { it.score >= 0.45f }
            }
            Slot("baneo", i, r, m)
        }
        return Frame(true, mode, bestMap, mapRaw, yourTurn, allies, enemies, bans, lines)
    }

    private fun slot(bmp: Bitmap, kind: String, i: Int, r: Rect, emptyIfBlue: Boolean): Slot {
        val c = PortraitBank.crop(bmp, r) ?: return Slot(kind, i, r, null)
        val (blue, red) = Features.colorShare(c)
        // Hueco vacío: silueta "?" sobre azul (tu equipo) o sobre rojo (rivales)
        if (emptyIfBlue && blue >= 0.6f) return Slot(kind, i, r, null)
        if (!emptyIfBlue && red >= 0.7f) return Slot(kind, i, r, null)
        return Slot(kind, i, r, bank.match(bmp, r))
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
