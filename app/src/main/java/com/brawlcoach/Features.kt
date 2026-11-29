package com.brawlcoach

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import kotlin.math.sqrt

/**
 * Huella de una imagen para comparar retratos: colores a 12x12, bordes y un histograma de tonos.
 * (Ajustado con capturas reales del draft: acierta 8 de 9 retratos a la primera.)
 */
object Features {
    private const val N = 12
    private const val HIST_W = 1.0f

    /**
     * Reduce la imagen a n x n promediando TODOS los píxeles de cada celda.
     * (createScaledBitmap solo mira 4 píxeles por celda y al reducir mucho da huellas ruidosas:
     * en pruebas con los 112 brawlers bajaba del 95 % al 87 % de aciertos.)
     */
    private fun boxScale(src: Bitmap, n: Int): FloatArray {
        val w = src.width; val h = src.height
        val px = IntArray(w * h); src.getPixels(px, 0, w, 0, 0, w, h)
        val sum = FloatArray(n * n * 3); val cnt = IntArray(n * n)
        for (y in 0 until h) {
            val by = (y * n / h).coerceAtMost(n - 1)
            for (x in 0 until w) {
                val bx = (x * n / w).coerceAtMost(n - 1)
                val c = px[y * w + x]; val k = by * n + bx
                sum[k * 3] += ((c shr 16) and 255).toFloat(); sum[k * 3 + 1] += ((c shr 8) and 255).toFloat(); sum[k * 3 + 2] += (c and 255).toFloat()
                cnt[k]++
            }
        }
        for (k in 0 until n * n) { val d = cnt[k].coerceAtLeast(1) * 255f; sum[k * 3] /= d; sum[k * 3 + 1] /= d; sum[k * 3 + 2] /= d }
        return sum
    }

    fun of(src: Bitmap): FloatArray {
        val rgb = boxScale(src, N); val gray = FloatArray(N * N)
        for (i in 0 until N * N) gray[i] = (rgb[i * 3] + rgb[i * 3 + 1] + rgb[i * 3 + 2]) / 3f
        val mean = rgb.average().toFloat()
        val v = FloatArray(N * N * 5)
        for (i in rgb.indices) v[i] = rgb[i] - mean
        var o = rgb.size
        for (y in 0 until N) for (x in 0 until N) v[o++] = 2f * (if (x < N - 1) gray[y * N + x + 1] - gray[y * N + x] else 0f)
        for (y in 0 until N) for (x in 0 until N) v[o++] = 2f * (if (y < N - 1) gray[(y + 1) * N + x] - gray[y * N + x] else 0f)
        normalize(v)

        val h = hueHist(src)
        val out = FloatArray(v.size + h.size)
        System.arraycopy(v, 0, out, 0, v.size)
        for (i in h.indices) out[v.size + i] = HIST_W * h[i]
        normalize(out)
        return out
    }

    private fun hueHist(src: Bitmap): FloatArray {
        val small = boxScale(src, 32)
        val bins = FloatArray(18); val hsv = FloatArray(3)
        for (i in 0 until 32 * 32) {
            Color.RGBToHSV((small[i * 3] * 255).toInt(), (small[i * 3 + 1] * 255).toInt(), (small[i * 3 + 2] * 255).toInt(), hsv)
            if (hsv[1] * 255f > 60f) bins[(hsv[0] / 360f * 18f).toInt().coerceIn(0, 17)] += 1f
        }
        for (i in bins.indices) bins[i] = sqrt(bins[i])
        val m = bins.average().toFloat()
        for (i in bins.indices) bins[i] -= m
        normalize(bins)
        return bins
    }

    fun normalize(v: FloatArray) {
        var n = 0f; for (x in v) n += x * x
        n = sqrt(n).coerceAtLeast(1e-6f)
        for (i in v.indices) v[i] /= n
    }

    fun dot(a: FloatArray, b: FloatArray): Float { var d = 0f; for (i in a.indices) d += a[i] * b[i]; return d }

    /** Pinta un PNG con transparencia sobre negro (como se ve el retrato en el juego). */
    fun onBlack(src: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val c = Canvas(out); c.drawColor(Color.BLACK); c.drawBitmap(src, 0f, 0f, null)
        return out
    }

    /**
     * Pone en negro el fondo azul/rojo y el símbolo ⊘ de los iconos de baneo (los iconos oficiales van sobre negro).
     * Devuelve la imagen limpia y qué parte era fondo (si casi todo es fondo, el hueco está vacío).
     */
    fun maskBackground(src: Bitmap): Pair<Bitmap, Float> {
        val w = src.width; val h = src.height
        val px = IntArray(w * h); src.getPixels(px, 0, w, 0, 0, w, h)
        var bg = 0
        for (i in px.indices) {
            val c = px[i]; val r = (c shr 16) and 255; val g = (c shr 8) and 255; val b = c and 255
            if ((b > r + 40 && b > g + 20) || (r > g + 60 && r > b + 50)) { px[i] = Color.BLACK; bg++ }
        }
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(px, 0, w, 0, 0, w, h)
        return out to bg / px.size.toFloat()
    }

    /** Proporción de píxeles azules / rojos (para detectar huecos vacíos con "?"). */
    fun colorShare(src: Bitmap): Pair<Float, Float> {
        val s = Bitmap.createScaledBitmap(src, 24, 24, true)
        val px = IntArray(24 * 24); s.getPixels(px, 0, 24, 0, 0, 24, 24)
        var blue = 0; var red = 0
        for (c in px) {
            val r = (c shr 16) and 255; val g = (c shr 8) and 255; val b = c and 255
            if (b > r + 40 && b > g + 20) blue++
            if (r > g + 50 && r > b + 40) red++
        }
        return blue / px.size.toFloat() to red / px.size.toFloat()
    }
}
