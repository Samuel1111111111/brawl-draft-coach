package com.brawlcoach

import android.graphics.Bitmap
import android.graphics.Rect
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.sqrt

/**
 * Reconoce retratos de brawlers comparándolos con ejemplos que el usuario ha etiquetado.
 * No incluye ninguna imagen del juego: aprende de lo que ve en tu propia pantalla.
 */
class Recognizer(private val file: File) {
    data class Example(val label: String, val v: FloatArray)

    private val examples = mutableListOf<Example>()

    init { load() }

    val size: Int get() = synchronized(examples) { examples.size }
    val labels: Set<String> get() = synchronized(examples) { examples.map { it.label }.toSet() }

    fun best(v: FloatArray): Pair<String?, Float> = synchronized(examples) {
        var bestL: String? = null; var bestS = -1f
        for (e in examples) { val s = sim(v, e.v); if (s > bestS) { bestS = s; bestL = e.label } }
        bestL to bestS
    }

    fun classify(v: FloatArray): String? { val (l, s) = best(v); return if (s >= THRESHOLD) l else null }

    fun add(label: String, v: FloatArray) {
        synchronized(examples) { examples += Example(label, v) }
        save()
    }

    fun clear() { synchronized(examples) { examples.clear() }; save() }

    private fun load() {
        if (!file.exists()) return
        runCatching {
            val arr = JSONObject(file.readText()).getJSONArray("examples")
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i); val a = o.getJSONArray("v")
                examples += Example(o.getString("l"), FloatArray(a.length()) { a.getDouble(it).toFloat() })
            }
        }
    }

    private fun save() {
        val arr = JSONArray()
        synchronized(examples) {
            for (e in examples) arr.put(JSONObject().put("l", e.label).put("v", JSONArray(e.v.map { (it * 1000).toInt() / 1000.0 })))
        }
        file.writeText(JSONObject().put("examples", arr).toString())
    }

    companion object {
        const val EMPTY = "__vacio__"
        const val THRESHOLD = 0.90f
        private const val N = 20

        fun feature(src: Bitmap): FloatArray {
            val s = Bitmap.createScaledBitmap(src, N, N, true)
            val px = IntArray(N * N); s.getPixels(px, 0, N, 0, 0, N, N)
            val v = FloatArray(N * N * 3)
            for (i in px.indices) {
                val c = px[i]
                v[i * 3] = ((c shr 16) and 255) / 255f
                v[i * 3 + 1] = ((c shr 8) and 255) / 255f
                v[i * 3 + 2] = (c and 255) / 255f
            }
            val mean = v.average().toFloat(); var norm = 0f
            for (i in v.indices) { v[i] -= mean; norm += v[i] * v[i] }
            norm = sqrt(norm).coerceAtLeast(1e-6f)
            for (i in v.indices) v[i] /= norm
            return v
        }

        fun sim(a: FloatArray, b: FloatArray): Float {
            var d = 0f; for (i in a.indices) d += a[i] * b[i]; return d
        }

        fun crop(bmp: Bitmap, r: Rect): Bitmap? {
            val x = r.left.coerceIn(0, bmp.width - 1); val y = r.top.coerceIn(0, bmp.height - 1)
            val w = (r.right.coerceAtMost(bmp.width) - x); val h = (r.bottom.coerceAtMost(bmp.height) - y)
            if (w < 6 || h < 6) return null
            return Bitmap.createBitmap(bmp, x, y, w, h)
        }
    }
}
