package com.nothingmacrostack

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build

/**
 * Shared decoder for gallery previews and focus fusion.
 * Prefer ImageDecoder on modern Android, with a BitmapFactory fallback.
 */
internal object PhotoDecoder {
    fun decode(context: Context, uri: Uri, maxSide: Int): Bitmap? {
        require(maxSide > 0) { "Maximum image side must be positive." }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val modern = runCatching {
                val source = ImageDecoder.createSource(context.contentResolver, uri)
                ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    decoder.setTargetSampleSize(sampleFor(info.size.width, info.size.height, maxSide))
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
            }.getOrNull()
            if (modern != null) return modern
        }

        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            // Bounds-only decoding deliberately returns null, even on success.
            val input = context.contentResolver.openInputStream(uri) ?: return null
            input.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val sample = sampleFor(bounds.outWidth, bounds.outHeight, maxSide)
            val options = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, options)
            }
        }.getOrNull()
    }

    internal fun sampleFor(width: Int, height: Int, maxSide: Int): Int {
        require(width > 0 && height > 0 && maxSide > 0)
        var sample = 1
        while (maxOf(width, height) > maxSide.toLong() * sample) {
            require(sample <= Int.MAX_VALUE / 2)
            sample *= 2
        }
        return sample
    }
}
