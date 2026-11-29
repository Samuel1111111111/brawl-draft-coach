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

    fun of(src: Bitmap): FloatArray {
        val s = Bitmap.createScaledBitmap(src, N, N, true)
        val px = IntArray(N * N); s.getPixels(px, 0, N, 0, 0, N, N)
        val rgb = FloatArray(N * N * 3); val gray = FloatArray(N * N)
        for (i in px.indices) {
            val c = px[i]
            val r = ((c shr 16) and 255) / 255f; val g = ((c shr 8) and 255) / 255f; val b = (c and 255) / 255f
            rgb[i * 3] = r; rgb[i * 3 + 1] = g; rgb[i * 3 + 2] = b; gray[i] = (r + g + b) / 3f
        }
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
        val s = Bitmap.createScaledBitmap(src, 32, 32, true)
        val px = IntArray(32 * 32); s.getPixels(px, 0, 32, 0, 0, 32, 32)
        val bins = FloatArray(18); val hsv = FloatArray(3)
        for (c in px) {
            Color.RGBToHSV((c shr 16) and 255, (c shr 8) and 255, c and 255, hsv)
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
