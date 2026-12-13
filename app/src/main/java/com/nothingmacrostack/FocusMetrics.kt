package com.nothingmacrostack

import kotlin.math.*

internal object FocusMetrics {
    // A three-sample box filter cancels fine repeating textures at 1/3 cycle per
    // pixel. A binomial kernel retains that band. Clip only isolated extremes
    // outside the horizontal AND vertical neighbour range before measuring.
    private fun prefilter(gray: FloatArray, w: Int, h: Int): FloatArray {
        val rows = gray.copyOf()
        for (y in 1 until h - 1) {
            var left = gray[y*w]
            var middle = clean(gray, y*w+1, w)
            for (x in 1 until w-1) {
                val i = y*w+x
                val right = if (x == w-2) gray[i+1] else clean(gray, i+1, w)
                rows[i] = (left + 2f * middle + right) * .25f
                left = middle
                middle = right
            }
        }
        val result = rows.copyOf()
        for (i in w until gray.size-w)
            result[i] = (rows[i-w] + 2f*rows[i] + rows[i+w]) * .25f
        return result
    }

    private fun clean(g: FloatArray, i: Int, w: Int): Float {
        val low = min(min(g[i-1], g[i+1]), min(g[i-w], g[i+w]))
        val high = max(max(g[i-1], g[i+1]), max(g[i-w], g[i+w]))
        return g[i].coerceIn(low - 12f, high + 12f)
    }

    fun focusEnergy(gray: FloatArray, w: Int, h: Int): FloatArray {
        // Combine band-pass contrast with first-derivative energy.
        // A local denoising prefilter avoids rewarding isolated JPEG noise,
        // while the fine term preserves genuine small texture.
        val smooth = prefilter(gray, w, h)
        val broad = boxBlur(smooth, w, h, 2)
        val energy = FloatArray(gray.size)
        for (y in 2 until h - 2) for (x in 2 until w - 2) {
            val i = y * w + x
            val dx = smooth[i + 1] - smooth[i - 1]
            val dy = smooth[i + w] - smooth[i - w]
            val lap = abs(2f * smooth[i] - smooth[i - 1] - smooth[i + 1]) +
                abs(2f * smooth[i] - smooth[i - w] - smooth[i + w])
            val band = abs(smooth[i] - broad[i])
            energy[i] = 0.55f * sqrt(dx * dx + dy * dy) + 1.2f * lap + 1.5f * band
        }
        val fine = boxBlur(energy, w, h, 3)
        val context = boxBlur(energy, w, h, 8)
        for (i in energy.indices) fine[i] = 0.8f * fine[i] + 0.2f * context[i]
        return fine
    }

    fun boxBlur(input: FloatArray, w: Int, h: Int, radius: Int): FloatArray {
        val tmp = FloatArray(input.size)
        val out = FloatArray(input.size)
        val length = 2 * radius + 1
        for (y in 0 until h) {
            val base = y * w
            var sum = 0.0
            for (k in -radius..radius) sum += input[base + k.coerceIn(0, w - 1)]
            for (x in 0 until w) {
                tmp[base + x] = (sum / length).toFloat()
                sum += input[base + (x + radius + 1).coerceAtMost(w - 1)] -
                    input[base + (x - radius).coerceAtLeast(0)]
            }
        }
        for (x in 0 until w) {
            var sum = 0.0
            for (k in -radius..radius) sum += tmp[k.coerceIn(0, h - 1) * w + x]
            for (y in 0 until h) {
                out[y * w + x] = (sum / length).toFloat()
                sum += tmp[(y + radius + 1).coerceAtMost(h - 1) * w + x] -
                    tmp[(y - radius).coerceAtLeast(0) * w + x]
            }
        }
        return out
    }
}
