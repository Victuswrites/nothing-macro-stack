package com.nothingmacrostack

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class FusionResult(val uri: Uri, val width: Int, val height: Int, val frameCount: Int)

/**
 * On-device MVP focus fusion.
 * Decodes bounded proxy frames, estimates local edge sharpness, and selects the
 * sharpest source at each pixel. Originals are never modified.
 */
object StackFusion {
    suspend fun fuse(context: Context, sources: List<Uri>): Result<FusionResult> =
        withContext(Dispatchers.IO) {
            runCatching {
                require(sources.size >= 2) { "A focus stack needs at least two frames." }
                val decoded = sources.mapNotNull { decodeProxy(context, it, 1024) }
                require(decoded.size >= 2) { "Could not read at least two source frames." }
                val width = decoded.minOf { it.width }
                val height = decoded.minOf { it.height }
                val normalized = decoded.map { centerCrop(it, width, height) }
                // Register small camera shifts before sharpness analysis. This is a bounded
                // translation-only alignment; it cannot fully correct focus breathing.
                val frames = normalized.mapIndexed { index, bitmap ->
                    if (index == 0) bitmap else alignTranslation(normalized[0], bitmap)
                }
                normalized.forEachIndexed { index, bitmap ->
                    if (index > 0 && bitmap !== frames[index] && !bitmap.isRecycled) bitmap.recycle()
                }
                val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                val pixels = frames.map { bitmap -> IntArray(width * height).also { bitmap.getPixels(it, 0, width, 0, 0, width, height) } }
                val out = IntArray(width * height)
                val luminance = pixels.map { p -> FloatArray(p.size) { i ->
                    val c = p[i]
                    (((c shr 16 and 255) * 0.299f) + ((c shr 8 and 255) * 0.587f) + ((c and 255) * 0.114f))
                } }
                // 3x3 Laplacian magnitude is a lightweight local focus measure.
                for (y in 1 until height - 1) {
                    for (x in 1 until width - 1) {
                        val i = y * width + x
                        var bestFrame = 0
                        var bestScore = -1f
                        for (f in luminance.indices) {
                            val l = luminance[f]
                            val lap = abs(4f * l[i] - l[i - 1] - l[i + 1] - l[i - width] - l[i + width])
                            val gx = abs(l[i + 1] - l[i - 1])
                            val gy = abs(l[i + width] - l[i - width])
                            val score = lap + 0.20f * (gx + gy)
                            if (score > bestScore) { bestScore = score; bestFrame = f }
                        }
                        out[i] = pixels[bestFrame][i]
                    }
                }
                // Fill the outermost border from the first frame.
                for (x in 0 until width) { out[x] = pixels[0][x]; out[(height - 1) * width + x] = pixels[0][(height - 1) * width + x] }
                for (y in 0 until height) { out[y * width] = pixels[0][y * width]; out[y * width + width - 1] = pixels[0][y * width + width - 1] }
                output.setPixels(out, 0, width, 0, 0, width, height)
                val name = "NMS_STACKED_${System.currentTimeMillis()}.jpg"
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, name)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/NothingMacroStack/Exports")
                    }
                }
                val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    ?: error("Could not create the output image.")
                context.contentResolver.openOutputStream(uri)?.use {
                    check(output.compress(Bitmap.CompressFormat.JPEG, 95, it)) { "Could not encode the fused image." }
                } ?: error("Could not write the output image.")
                frames.forEach { if (it !== output) it.recycle() }
                decoded.forEach { if (it !in frames && !it.isRecycled) it.recycle() }
                output.recycle()
                FusionResult(uri, width, height, frames.size)
            }
        }

    private fun decodeProxy(context: Context, uri: Uri, maxSide: Int): Bitmap? {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) } ?: return null
        var sample = 1
        while (max(bounds.outWidth / sample, bounds.outHeight / sample) > maxSide) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 }
        return resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
    }

    private fun alignTranslation(reference: Bitmap, candidate: Bitmap): Bitmap {
        if (reference.width != candidate.width || reference.height != candidate.height) return candidate
        val width = reference.width
        val height = reference.height
        val margin = 18
        val stride = max(8, max(width, height) / 90)
        var bestX = 0
        var bestY = 0
        var bestScore = Double.MAX_VALUE
        // Sparse luminance SAD search is deliberately small to bound on-device work.
        for (dy in -12..12 step 2) {
            for (dx in -12..12 step 2) {
                var score = 0.0
                var samples = 0
                var y = margin
                while (y < height - margin) {
                    var x = margin
                    while (x < width - margin) {
                        val a = reference.getPixel(x, y)
                        val b = candidate.getPixel(x + dx, y + dy)
                        val la = ((a shr 16 and 255) * 3 + (a shr 8 and 255) * 6 + (a and 255)).toInt()
                        val lb = ((b shr 16 and 255) * 3 + (b shr 8 and 255) * 6 + (b and 255)).toInt()
                        score += abs(la - lb)
                        samples++
                        x += stride
                    }
                    y += stride
                }
                if (samples > 0) {
                    score /= samples
                    if (score < bestScore) {
                        bestScore = score
                        bestX = dx
                        bestY = dy
                    }
                }
            }
        }
        if (bestX == 0 && bestY == 0) return candidate
        val aligned = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(aligned)
        canvas.drawBitmap(reference, 0f, 0f, Paint())
        canvas.drawBitmap(candidate, -bestX.toFloat(), -bestY.toFloat(), Paint(Paint.FILTER_BITMAP_FLAG))
        return aligned
    }

    private fun centerCrop(source: Bitmap, width: Int, height: Int): Bitmap {
        if (source.width == width && source.height == height) return source
        val scale = max(width.toFloat() / source.width, height.toFloat() / source.height)
        val scaledW = (source.width * scale).toInt()
        val scaledH = (source.height * scale).toInt()
        val scaled = Bitmap.createScaledBitmap(source, scaledW, scaledH, true)
        val result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val left = (scaledW - width) / 2
        val top = (scaledH - height) / 2
        Canvas(result).drawBitmap(scaled, -left.toFloat(), -top.toFloat(), Paint(Paint.FILTER_BITMAP_FLAG))
        if (scaled !== source) scaled.recycle()
        if (source !== result) source.recycle()
        return result
    }
}
