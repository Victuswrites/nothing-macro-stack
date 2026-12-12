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
import kotlin.math.abs
import kotlin.math.max

data class FusionResult(val uri: Uri, val width: Int, val height: Int, val frameCount: Int)

/**
 * Memory-bounded on-device MVP focus fusion.
 *
 * Frames are decoded and analysed one at a time. This avoids keeping every
 * full proxy, RGB array and luminance map alive together. Alignment is a
 * bounded translation-only search; focus selection uses a local Laplacian
 * energy score. Output is a 2048px proxy, not a full-resolution master.
 */
object StackFusion {
    private const val MAX_PROXY_SIDE = 2048

    suspend fun fuse(context: Context, sources: List<Uri>): Result<FusionResult> =
        withContext(Dispatchers.IO) {
            runCatching {
                require(sources.size >= 2) { "A focus stack needs at least two frames." }

                var reference = decodeProxy(context, sources.first(), MAX_PROXY_SIDE)
                    ?: error("Could not read the first source frame.")
                val width = reference.width
                val height = reference.height
                require(width > 2 && height > 2) { "Source frames are too small to fuse." }

                val pixelCount = width * height
                val bestScores = FloatArray(pixelCount) { -1f }
                val bestPixels = IntArray(pixelCount)
                var processed = 0

                try {
                    updateFocusMap(reference, width, height, bestScores, bestPixels, isFirstFrame = true)
                    processed++

                    for (uri in sources.drop(1)) {
                        var candidate = decodeProxy(context, uri, MAX_PROXY_SIDE)
                            ?: continue
                        try {
                            if (candidate.width != width || candidate.height != height) {
                                candidate = centerCrop(candidate, width, height)
                            }
                            val aligned = alignTranslation(reference, candidate)
                            if (aligned !== candidate && !candidate.isRecycled) candidate.recycle()
                            updateFocusMap(aligned, width, height, bestScores, bestPixels, isFirstFrame = false)
                            processed++
                            if (!aligned.isRecycled) aligned.recycle()
                        } catch (e: Exception) {
                            if (!candidate.isRecycled) candidate.recycle()
                            throw e
                        }
                    }

                    require(processed >= 2) { "Could not read at least two usable frames." }
                    val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    try {
                        output.setPixels(bestPixels, 0, width, 0, 0, width, height)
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
                        try {
                            context.contentResolver.openOutputStream(uri)?.use {
                                check(output.compress(Bitmap.CompressFormat.JPEG, 96, it)) {
                                    "Could not encode the fused image."
                                }
                            } ?: error("Could not write the output image.")
                        } catch (e: Exception) {
                            context.contentResolver.delete(uri, null, null)
                            throw e
                        }
                        FusionResult(uri, width, height, processed)
                    } finally {
                        output.recycle()
                    }
                } finally {
                    if (!reference.isRecycled) reference.recycle()
                }
            }
        }

    private fun updateFocusMap(
        bitmap: Bitmap,
        width: Int,
        height: Int,
        bestScores: FloatArray,
        bestPixels: IntArray,
        isFirstFrame: Boolean
    ) {
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        val luminance = FloatArray(pixels.size) { i ->
            val c = pixels[i]
            ((c shr 16 and 255) * 0.299f) +
                ((c shr 8 and 255) * 0.587f) +
                ((c and 255) * 0.114f)
        }

        for (y in 1 until height - 1) {
            val row = y * width
            for (x in 1 until width - 1) {
                val i = row + x
                val center = luminance[i]
                val laplacian = abs(
                    4f * center - luminance[i - 1] - luminance[i + 1] -
                        luminance[i - width] - luminance[i + width]
                )
                val gradientX = abs(luminance[i + 1] - luminance[i - 1])
                val gradientY = abs(luminance[i + width] - luminance[i - width])
                val score = laplacian + 0.20f * (gradientX + gradientY)
                if (score > bestScores[i]) {
                    bestScores[i] = score
                    bestPixels[i] = pixels[i]
                }
            }
        }
        // The reference frame supplies the one-pixel outer border.
        if (isFirstFrame) {
            for (x in 0 until width) {
                bestPixels[x] = pixels[x]
                bestPixels[(height - 1) * width + x] = pixels[(height - 1) * width + x]
            }
            for (y in 0 until height) {
                bestPixels[y * width] = pixels[y * width]
                bestPixels[y * width + width - 1] = pixels[y * width + width - 1]
            }
        }
    }

    private fun decodeProxy(context: Context, uri: Uri, maxSide: Int): Bitmap? {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) } ?: return null
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (max(bounds.outWidth / sample, bounds.outHeight / sample) > maxSide) sample *= 2
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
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
                        val luminanceA = (a shr 16 and 255) * 3 + (a shr 8 and 255) * 6 + (a and 255)
                        val luminanceB = (b shr 16 and 255) * 3 + (b shr 8 and 255) * 6 + (b and 255)
                        score += abs(luminanceA - luminanceB)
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
        val scaledWidth = (source.width * scale).toInt()
        val scaledHeight = (source.height * scale).toInt()
        val scaled = Bitmap.createScaledBitmap(source, scaledWidth, scaledHeight, true)
        val result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val left = (scaledWidth - width) / 2
        val top = (scaledHeight - height) / 2
        Canvas(result).drawBitmap(scaled, -left.toFloat(), -top.toFloat(), Paint(Paint.FILTER_BITMAP_FLAG))
        if (scaled !== source) scaled.recycle()
        if (source !== result && !source.isRecycled) source.recycle()
        return result
    }
}
