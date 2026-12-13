package com.nothingmacrostack

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.math.*
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class FusionResult(val uri: Uri, val width: Int, val height: Int, val frameCount: Int)

/**
 * Two-pass focus fusion. Estimate a centered similarity transform and coherent
 * focus weights on proxies, then resample original color pixels once into a
 * common crop. Full-size frames are decoded one at a time. The output size is
 * derived from the available heap rather than a fixed 2048-pixel limit.
 */
object StackFusion {
    private const val MIN_PROXY_SIDE = 640
    private const val MAX_PROXY_SIDE = 1536
    private const val MAX_FRAMES = 64
    private const val RESERVE_BYTES = 40L * 1024 * 1024
    private val filterPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    suspend fun fuse(context: Context, sources: List<Uri>): Result<FusionResult> =
        withContext(Dispatchers.Default) {
            try {
                Result.success(fuseInternal(context, sources) { ensureActive() })
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            } catch (e: OutOfMemoryError) {
                Result.failure(IllegalStateException("Not enough memory to fuse these photographs.", e))
            }
        }

    private fun fuseInternal(context: Context, sources: List<Uri>, checkActive: () -> Unit): FusionResult {
        require(sources.size in 2..MAX_FRAMES) { "Choose 2 to $MAX_FRAMES frames." }
        // The midpoint minimizes the worst breathing displacement across a bracket.
        val referenceUri = sources[sources.size / 2]
        val rt = Runtime.getRuntime()
        val heap = rt.maxMemory() - (rt.totalMemory() - rt.freeMemory())
        // Reserve most of the heap for the color pass. Scale focus analysis
        // according to both bracket size and device memory.
        val proxyBudget = (heap * 0.22 / (4.0 * (sources.size + 12))).coerceAtLeast(1.0)
        val proxySide = sqrt(proxyBudget).toInt().coerceIn(MIN_PROXY_SIDE, MAX_PROXY_SIDE)
        val reference = decode(context, referenceUri, proxySide)
            ?: error("Could not decode the reference photograph.")
        val w = reference.width
        val h = reference.height
        require(w >= 64 && h >= 64) { "Photographs are too small." }
        val referenceGray = try { gray(reference, w, h) } finally { reference.recycle() }
        val referenceRegistration = boxBlur(referenceGray, w, h, max(3, proxySide / 240))
        val frames = ArrayList<Frame>()
        for (uri in sources) {
            checkActive()
            val bitmap = decode(context, uri, proxySide) ?: continue
            try {
                if (abs(bitmap.width.toDouble() / bitmap.height - w.toDouble() / h) > 0.02) continue
                val g = if (uri == referenceUri) referenceGray else gray(bitmap, w, h)
                val t = if (uri == referenceUri) Transform() else
                    register(referenceRegistration, boxBlur(g, w, h, max(3, proxySide / 240)), w, h)
                // An unregistered exposure is worse than a shorter, coherent stack.
                if (t.correlation < 0.78) continue
                val aligned = if (uri == referenceUri) g else warpGray(g, w, h, t)
                val field = if (uri == referenceUri) null else estimateLocal(referenceRegistration,
                    boxBlur(aligned, w, h, max(3, proxySide / 240)), w, h, checkActive)
                // Measure texture before interpolation blurs candidates but leaves the reference sharp.
                val energy = focusEnergy(g, w, h)
                val registered = if (uri == referenceUri) energy else warpGray(energy, w, h, t)
                val corrected = if (field == null) registered else warpLocal(registered, w, h, field)
                frames.add(Frame(uri, t, corrected, field))
            } finally {
                bitmap.recycle()
            }
        }
        require(frames.size >= 2) { "Not enough frames aligned reliably. Hold the camera steadier and retry." }
        val overlap = commonCrop(frames.map { it.transform }, w, h)
        val square = centerSquare(overlap.width, overlap.height)
        val crop = Crop(overlap.left + square.left, overlap.top + square.top, square.side, square.side)
        require(crop.width >= w * 0.65 && crop.height >= h * 0.65) {
            "The photographs move too much to produce a reliable stack."
        }

        // Convert each focus-energy image into a normalized soft ownership mask.
        // Weak alternatives are suppressed; mask smoothing removes isolated seams.
        for (i in 0 until w * h) {
            var best = 0f
            for (f in frames) best = max(best, f.weights[i])
            var total = 0f
            for (f in frames) {
                val ratio = if (best > 0.001f) f.weights[i] / best else 1f
                val a = ((ratio - 0.72f) / 0.28f).coerceIn(0f, 1f)
                val a2 = a * a
                val weight = a2 * a2 * a2
                f.weights[i] = weight
                total += weight
            }
            if (total <= 0f) total = 1f
            for (f in frames) f.weights[i] /= total
        }
        for (f in frames) f.weights = boxBlur(f.weights, w, h, 1)

        val runtime = Runtime.getRuntime()
        val available = runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory()) - RESERVE_BYTES
        // Disk-backed strips hold the fusion accumulators; only one decoded
        // source OR the final bitmap is resident at a time. Leave room for
        // decoding overhead and reserve temporary storage for all three bands.
        val diskBudget = (context.cacheDir.usableSpace - 128L * 1024 * 1024) / 24L
        val budgetPixels = min(available / 10L, diskBudget).coerceAtLeast(250_000L)
        val maxSide = sqrt(budgetPixels.toDouble() * max(w.toDouble() / h, h.toDouble() / w))
            .toInt().coerceIn(512, 10000)
        val sizing = decode(context, referenceUri, maxSide) ?: error("Could not decode output resolution.")
        val outputWidth: Int
        val outputHeight: Int
        try {
            outputWidth = (min(sizing.width.toDouble() / w, sizing.height.toDouble() / h) * crop.width)
                .roundToInt().coerceAtLeast(1)
            outputHeight = outputWidth
        } finally {
            sizing.recycle()
        }
        val pixels = outputWidth.toLong() * outputHeight
        val byteCount = pixels * 24L
        require(context.cacheDir.usableSpace > byteCount + 64L * 1024 * 1024) {
            "Not enough free storage for high-resolution fusion."
        }
        val scratch = File.createTempFile("nms-fusion-", ".bin", context.cacheDir)
        try {
            RandomAccessFile(scratch, "rw").use { disk ->
                disk.setLength(byteCount)
                val stripRows = 64
                val stride = outputWidth * 24
                val storage = ByteBuffer.allocate(stride * stripRows).order(ByteOrder.LITTLE_ENDIAN)
                val row = IntArray(outputWidth)
                val maskX = IntArray(outputWidth)
                val fracX = FloatArray(outputWidth)
                for (x in 0 until outputWidth) {
                    val px = crop.left + (x + 0.5f) * crop.width / outputWidth - 0.5f
                    maskX[x] = px.toInt().coerceIn(0, w - 2)
                    fracX[x] = (px - maskX[x]).coerceIn(0f, 1f)
                }
                var used = 0
                for (f in frames) {
                    checkActive()
                    val source = decode(context, f.uri, maxSide)
                        ?: error("A previously readable frame could not be decoded.")
                    try {
                        val detailMask = f.weights
                        val midMask = boxBlur(detailMask, w, h, 3)
                        val baseMask = boxBlur(detailMask, w, h, 7)
                        val transform = outputMatrix(source, f.transform, crop, w, h, outputWidth, outputHeight)
                        val mesh = f.field?.let { createMesh(source, transform, it, crop, w, h, outputWidth, outputHeight) }
                        for (start in 0 until outputHeight step stripRows) {
                            checkActive()
                            val count = min(stripRows, outputHeight - start)
                            val bytes = count * stride
                            val offset = start.toLong() * stride
                            disk.seek(offset)
                            disk.readFully(storage.array(), 0, bytes)
                            storage.position(0)
                            val topHalo = max(0, start - 4)
                            val bottomHalo = min(outputHeight, start + count + 4)
                            val tile = Bitmap.createBitmap(outputWidth, bottomHalo - topHalo, Bitmap.Config.ARGB_8888)
                            try {
                                val canvas = Canvas(tile)
                                canvas.translate(0f, -topHalo.toFloat())
                                if (mesh == null) canvas.drawBitmap(source, transform, filterPaint)
                                else canvas.drawBitmapMesh(source, MESH_DIVISIONS, MESH_DIVISIONS,
                                    mesh, 0, null, 0, filterPaint)
                                fuseStrip(tile, start, topHalo, count, outputWidth, outputHeight, w, h, crop,
                                    maskX, fracX, baseMask, midMask, detailMask, storage, row)
                            } finally { tile.recycle() }
                            disk.seek(offset)
                            disk.write(storage.array(), 0, bytes)
                        }
                        used++
                    } finally { source.recycle() }
                }
                val output = Bitmap.createBitmap(outputWidth, outputHeight, Bitmap.Config.ARGB_8888)
                try {
                    for (start in 0 until outputHeight step stripRows) {
                        checkActive()
                        val count = min(stripRows, outputHeight - start)
                        disk.seek(start.toLong() * stride)
                        disk.readFully(storage.array(), 0, count * stride)
                        storage.position(0)
                        for (y in 0 until count) {
                            for (x in 0 until outputWidth) {
                                val base = storage.getLong()
                                val mid = storage.getLong()
                                val detail = storage.getLong()
                                val bw = (base ushr 48).toInt()
                                val mw = (mid ushr 48).toInt()
                                val dw = (detail ushr 48).toInt()
                                check(bw > 0 && mw > 0 && dw > 0) { "An output pixel has no contributing source." }
                                fun color(shift: Int): Int = (channel(base, shift, bw) +
                                    channel(mid, shift, mw) + channel(detail, shift, dw) - 510).coerceIn(0, 255)
                                row[x] = (255 shl 24) or (color(32) shl 16) or (color(16) shl 8) or color(0)
                            }
                            output.setPixels(row, 0, outputWidth, 0, start + y, outputWidth, 1)
                        }
                    }
                    checkActive()
                    return export(context, output, used)
                } finally { output.recycle() }
            }
        } finally { scratch.delete() }
    }

    /**
     * Three-band, undecimated Laplacian decomposition. The two Gaussian
     * approximations are separable binomial filters; four rows of overlap
     * guarantee exactly the same result on either side of a strip boundary.
     */
    private fun fuseStrip(tile: Bitmap, start: Int, topHalo: Int, count: Int,
        width: Int, height: Int, w: Int, h: Int, crop: Crop, maskX: IntArray,
        fracX: FloatArray, baseMask: FloatArray, midMask: FloatArray, detailMask: FloatArray,
        storage: ByteBuffer, row: IntArray) {
        val k5 = intArrayOf(1, 4, 6, 4, 1)
        val k9 = intArrayOf(1, 8, 28, 56, 70, 56, 28, 8, 1)
        val fineRing = Array(9) { IntArray(width * 3) }
        val broadRing = Array(9) { IntArray(width * 3) }
        val sourceRow = IntArray(width)
        fun horizontal(sy: Int, slot: Int) {
            tile.getPixels(sourceRow, 0, width, 0, sy.coerceIn(0, height - 1) - topHalo, width, 1)
            val fine = fineRing[slot]
            val broad = broadRing[slot]
            for (x in 0 until width) {
                var fr = 0; var fg = 0; var fb = 0
                var br = 0; var bg = 0; var bb = 0
                for (k in -4..4) {
                    val p = sourceRow[(x + k).coerceIn(0, width - 1)]
                    val r = (p ushr 16) and 255
                    val g = (p ushr 8) and 255
                    val b = p and 255
                    val v = k9[k + 4]
                    br += r * v; bg += g * v; bb += b * v
                    if (k in -2..2) {
                        val q = k5[k + 2]
                        fr += r * q; fg += g * q; fb += b * q
                    }
                }
                val i = x * 3
                fine[i] = fr; fine[i + 1] = fg; fine[i + 2] = fb
                broad[i] = br; broad[i + 1] = bg; broad[i + 2] = bb
            }
        }
        for (k in 0..8) horizontal(start + k - 4, k)
        var first = 0
        for (y in start until start + count) {
            tile.getPixels(row, 0, width, 0, y - topHalo, width, 1)
            val py = crop.top + (y + 0.5f) * crop.height / height - 0.5f
            val iy = py.toInt().coerceIn(0, h - 2)
            val fy = (py - iy).coerceIn(0f, 1f)
            val top = iy * w
            val bottom = top + w
            for (x in 0 until width) {
                val ix = maskX[x]; val fx = fracX[x]
                val bw = quantizedWeight(baseMask, top, bottom, ix, fx, fy)
                val mw = quantizedWeight(midMask, top, bottom, ix, fx, fy)
                val dw = quantizedWeight(detailMask, top, bottom, ix, fx, fy)
                val pos = storage.position()
                if (bw == 0 && mw == 0 && dw == 0) {
                    storage.position(pos + 24)
                    continue
                }
                var fr = 0; var fg = 0; var fb = 0
                var br = 0; var bg = 0; var bb = 0
                val i = x * 3
                for (k in 0..8) {
                    val slot = (first + k) % 9
                    val q = k9[k]
                    val broad = broadRing[slot]
                    br += broad[i] * q; bg += broad[i + 1] * q; bb += broad[i + 2] * q
                    if (k in 2..6) {
                        val v = k5[k - 2]
                        val fine = fineRing[slot]
                        fr += fine[i] * v; fg += fine[i + 1] * v; fb += fine[i + 2] * v
                    }
                }
                fr = (fr + 128) / 256; fg = (fg + 128) / 256; fb = (fb + 128) / 256
                br = (br + 32768) / 65536; bg = (bg + 32768) / 65536; bb = (bb + 32768) / 65536
                val p = row[x]
                storage.putLong(storage.getLong(pos) + pack(bw, br, bg, bb))
                storage.putLong(storage.getLong(pos + 8) + pack(mw, fr - br + 255, fg - bg + 255, fb - bb + 255))
                storage.putLong(storage.getLong(pos + 16) + pack(dw, ((p ushr 16) and 255) - fr + 255,
                    ((p ushr 8) and 255) - fg + 255, (p and 255) - fb + 255))
            }
            if (y + 1 < start + count) {
                horizontal(y + 5, first)
                first = (first + 1) % 9
            }
        }
    }

    // Each normalized mask totals 64 nominal units. With at most 64
    // frames, rounding adds at most 32 units; 96 * 510 fits in 16 bits.
    private fun quantizedWeight(mask: FloatArray, top: Int, bottom: Int, ix: Int,
        fx: Float, fy: Float): Int {
        val a = mask[top + ix] * (1f - fx) + mask[top + ix + 1] * fx
        val b = mask[bottom + ix] * (1f - fx) + mask[bottom + ix + 1] * fx
        return ((a * (1f - fy) + b * fy) * 64f).roundToInt().coerceIn(0, 64)
    }

    private fun pack(weight: Int, r: Int, g: Int, b: Int): Long =
        (weight.toLong() shl 48) or ((r * weight).toLong() shl 32) or
            ((g * weight).toLong() shl 16) or (b * weight).toLong()

    private fun channel(value: Long, shift: Int, weight: Int): Int =
        (((value ushr shift) and 65535L).toInt() + weight / 2) / weight

    private const val MESH_DIVISIONS = 24
    private data class Frame(val uri: Uri, val transform: Transform, var weights: FloatArray, val field: LocalField?)
    private data class LocalField(val nx: Int, val ny: Int, val dx: FloatArray, val dy: FloatArray) {
        fun at(x: Double, y: Double, w: Int, h: Int, values: FloatArray): Double {
            val gx = (x / (w - 1) * (nx - 1)).coerceIn(0.0, nx - 1.000001)
            val gy = (y / (h - 1) * (ny - 1)).coerceIn(0.0, ny - 1.000001)
            val ix = gx.toInt(); val iy = gy.toInt()
            val fx = gx - ix; val fy = gy - iy
            val i = iy * nx + ix
            return (values[i] * (1-fx) + values[i+1] * fx) * (1-fy) +
                (values[i+nx] * (1-fx) + values[i+nx+1] * fx) * fy
        }
    }

    /** Small residual motion only; reject low-texture or ambiguous patches.
     * A zero prior and neighborhood smoothing limit local geometric distortion.
     * Both focus masks and final RGB use the same estimated displacement field.
     */
    private fun estimateLocal(a: FloatArray, b: FloatArray, w: Int, h: Int,
        checkActive: () -> Unit): LocalField? {
        val nx = (w / 96 + 1).coerceIn(4, 16)
        val ny = (h / 96 + 1).coerceIn(4, 16)
        val dx = FloatArray(nx * ny)
        val dy = FloatArray(nx * ny)
        val confidence = FloatArray(nx * ny)
        val radius = 25
        val range = 4
        for (gy in 1 until ny - 1) {
            checkActive()
            for (gx in 1 until nx - 1) {
                val x = (gx.toDouble() * (w - 1) / (nx - 1)).roundToInt()
                val y = (gy.toDouble() * (h - 1) / (ny - 1)).roundToInt()
                if (x < radius + range || y < radius + range ||
                    x >= w - radius - range || y >= h - radius - range) continue
                fun score(sx: Int, sy: Int): Double {
                    var n = 0; var sa = 0.0; var sb = 0.0
                    var aa = 0.0; var bb = 0.0; var ab = 0.0
                    for (yy in y-radius..y+radius step 3) for (xx in x-radius..x+radius step 3) {
                        val p = a[yy*w+xx].toDouble(); val q = b[(yy+sy)*w+xx+sx].toDouble()
                        n++; sa+=p; sb+=q; aa+=p*p; bb+=q*q; ab+=p*q
                    }
                    val va = aa-sa*sa/n; val vb = bb-sb*sb/n
                    if (va/n < 12 || vb/n < 12) return -1.0
                    return (ab-sa*sb/n)/sqrt(va*vb)
                }
                val baseline = score(0,0)
                if (baseline < 0.65) continue
                var best = baseline; var bx = 0; var by = 0
                for (sy in -range..range) for (sx in -range..range) {
                    val value = score(sx,sy) - 0.0005 * (sx*sx+sy*sy)
                    if (value > best) { best=value; bx=sx; by=sy }
                }
                if (best < 0.87 || best-baseline < 0.008 || abs(bx)==range || abs(by)==range) continue
                val i=gy*nx+gx
                dx[i]=bx.toFloat(); dy[i]=by.toFloat(); confidence[i]=1f
            }
        }
        if (confidence.none { it > 0f }) return null
        val sx = FloatArray(dx.size); val sy = FloatArray(dy.size)
        for (y in 1 until ny-1) for (x in 1 until nx-1) {
            var weight=1f; var u=0f; var v=0f
            for (j in -1..1) for (i in -1..1) {
                val p=(y+j)*nx+x+i
                val q=confidence[p] * if (i==0 && j==0) 4f else 1f
                weight+=q; u+=dx[p]*q; v+=dy[p]*q
            }
            sx[y*nx+x]=u/weight; sy[y*nx+x]=v/weight
        }
        return LocalField(nx,ny,sx,sy)
    }

    private fun warpLocal(input: FloatArray, w: Int, h: Int, field: LocalField): FloatArray {
        val out = FloatArray(input.size)
        for (y in 0 until h) for (x in 0 until w) {
            val u=x+field.at(x.toDouble(),y.toDouble(),w,h,field.dx)
            val v=y+field.at(x.toDouble(),y.toDouble(),w,h,field.dy)
            out[y*w+x]=sample(input,w,h,u,v).toFloat()
        }
        return out
    }

    private fun createMesh(source: Bitmap, transform: Matrix, field: LocalField, crop: Crop,
        w: Int, h: Int, outW: Int, outH: Int): FloatArray {
        val n=MESH_DIVISIONS
        val verts=FloatArray((n+1)*(n+1)*2)
        for (y in 0..n) for (x in 0..n) {
            val i=(y*(n+1)+x)*2
            verts[i]=source.width.toFloat()*x/n
            verts[i+1]=source.height.toFloat()*y/n
        }
        transform.mapPoints(verts)
        val sx=outW.toDouble()/crop.width
        val sy=outH.toDouble()/crop.height
        for (i in verts.indices step 2) {
            val px=crop.left+verts[i]/sx
            val py=crop.top+verts[i+1]/sy
            // Invert the small smooth reference->aligned displacement by
            // fixed-point iteration, rather than applying the opposite warp twice.
            var x=px; var y=py
            repeat(3) {
                x=px-field.at(x-0.5,y-0.5,w,h,field.dx)
                y=py-field.at(x-0.5,y-0.5,w,h,field.dy)
            }
            verts[i]=((x-crop.left)*sx).toFloat()
            verts[i+1]=((y-crop.top)*sy).toFloat()
        }
        return verts
    }
    private data class Transform(val scale: Double = 1.0, val dx: Double = 0.0,
        val dy: Double = 0.0, val angle: Double = 0.0, val correlation: Double = 1.0)
    private data class Crop(val left: Int, val top: Int, val width: Int, val height: Int)

    private fun decode(context: Context, uri: Uri, maxSide: Int): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val result = runCatching {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { d, info, _ ->
                    val factor = min(1.0, maxSide.toDouble() / max(info.size.width, info.size.height))
                    d.setTargetSize((info.size.width * factor).roundToInt().coerceAtLeast(1),
                        (info.size.height * factor).roundToInt().coerceAtLeast(1))
                    d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    d.setTargetColorSpace(android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB))
                }
            }.getOrNull()
            if (result != null) return result
        }
        return PhotoDecoder.decode(context, uri, maxSide)
    }

    private fun gray(bitmap: Bitmap, w: Int, h: Int): FloatArray {
        val scaled = if (bitmap.width == w && bitmap.height == h) bitmap
            else Bitmap.createScaledBitmap(bitmap, w, h, true)
        try {
            val pixels = IntArray(w * h)
            scaled.getPixels(pixels, 0, w, 0, 0, w, h)
            return FloatArray(pixels.size) { i ->
                val p = pixels[i]
                0.299f * ((p ushr 16) and 255) + 0.587f * ((p ushr 8) and 255) + 0.114f * (p and 255)
            }
        } finally {
            if (scaled !== bitmap) scaled.recycle()
        }
    }

    private fun boxBlur(input: FloatArray, w: Int, h: Int, radius: Int): FloatArray {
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

    private fun sample(a: FloatArray, w: Int, h: Int, x: Double, y: Double): Double {
        val xx = x.coerceIn(0.0, w - 1.001)
        val yy = y.coerceIn(0.0, h - 1.001)
        val ix = xx.toInt()
        val iy = yy.toInt()
        val fx = xx - ix
        val fy = yy - iy
        val i = iy * w + ix
        return (a[i] * (1.0 - fx) + a[i + 1] * fx) * (1.0 - fy) +
            (a[i + w] * (1.0 - fx) + a[i + w + 1] * fx) * fy
    }

    // Normalized cross-correlation tolerates changes in overall exposure.
    // Search scale and translation jointly at coarse resolution, then refine
    // subpixel translation, scale, and small rotation around the best match.
    private fun register(a: FloatArray, b: FloatArray, w: Int, h: Int): Transform {
        val cx = (w - 1) / 2.0
        val cy = (h - 1) / 2.0
        val mx = (w * 0.20).toInt()
        val my = (h * 0.20).toInt()
        fun score(t: Transform, stride: Int): Double {
            val c = t.scale * cos(t.angle)
            val s = t.scale * sin(t.angle)
            var n = 0
            var sa = 0.0; var sb = 0.0
            var aa = 0.0; var bb = 0.0; var ab = 0.0
            for (y in my until h - my step stride) {
                val yy = y - cy
                for (x in mx until w - mx step stride) {
                    val xx = x - cx
                    val u = cx + c * xx - s * yy + t.dx
                    val v = cy + s * xx + c * yy + t.dy
                    if (u < 0.0 || v < 0.0 || u >= w - 1 || v >= h - 1) return -1.0
                    val p = a[y * w + x].toDouble()
                    val q = sample(b, w, h, u, v)
                    n++; sa += p; sb += q; aa += p * p; bb += q * q; ab += p * q
                }
            }
            if (n < 16) return -1.0
            val va = aa - sa * sa / n
            val vb = bb - sb * sb / n
            if (va <= 1e-6 || vb <= 1e-6) return -1.0
            return (ab - sa * sb / n) / sqrt(va * vb)
        }
        val coarse = max(4, max(w, h) / 75)
        var best = Transform(correlation = -1.0)
        for (iscl in -4..4) for (iy in -3..3) for (ix in -3..3) {
            val t = Transform(1.0 + iscl * 0.035, ix * w * 0.035, iy * h * 0.035)
            val value = score(t, coarse)
            if (value > best.correlation) best = t.copy(correlation = value)
        }
        for (level in 0..4) {
            val factor = 0.5.pow(level + 1)
            val stride = max(2, coarse / (level + 1))
            best = best.copy(correlation = score(best, stride))
            // Coordinate descent with a few sweeps avoids a large 4-D grid.
            repeat(3) {
                for (axis in 0..3) {
                    val center = best
                    for (sign in listOf(-1.0, 1.0)) {
                        val t = when (axis) {
                            0 -> center.copy(scale = center.scale + sign * 0.035 * factor)
                            1 -> center.copy(dx = center.dx + sign * w * 0.035 * factor)
                            2 -> center.copy(dy = center.dy + sign * h * 0.035 * factor)
                            else -> center.copy(angle = center.angle + sign * 0.025 * factor)
                        }
                        if (t.scale !in 0.80..1.25 || abs(t.angle) > 0.07) continue
                        val value = score(t, stride)
                        if (value > best.correlation) best = t.copy(correlation = value)
                    }
                }
            }
        }
        return best
    }

    private fun warpGray(input: FloatArray, w: Int, h: Int, t: Transform): FloatArray {
        val out = FloatArray(input.size)
        val cx = (w - 1) / 2.0
        val cy = (h - 1) / 2.0
        val c = t.scale * cos(t.angle)
        val s = t.scale * sin(t.angle)
        for (y in 0 until h) for (x in 0 until w) {
            val xx = x - cx; val yy = y - cy
            out[y * w + x] = sample(input, w, h,
                cx + c * xx - s * yy + t.dx, cy + s * xx + c * yy + t.dy).toFloat()
        }
        return out
    }

    private fun focusEnergy(gray: FloatArray, w: Int, h: Int): FloatArray {
        // Combine band-pass contrast with first-derivative energy.
        // A local denoising prefilter avoids rewarding isolated JPEG noise,
        // while the fine term preserves genuine small texture.
        val smooth = boxBlur(gray, w, h, 1)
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
        for (i in energy.indices) fine[i] = 0.72f * fine[i] + 0.28f * context[i]
        return fine
    }

    private fun commonCrop(transforms: List<Transform>, w: Int, h: Int): Crop {
        val cx = (w - 1) / 2.0
        val cy = (h - 1) / 2.0
        fun valid(x: Int, y: Int): Boolean = transforms.all { t ->
            val c = t.scale * cos(t.angle)
            val s = t.scale * sin(t.angle)
            val xx = x - cx; val yy = y - cy
            val u = cx + c * xx - s * yy + t.dx
            val v = cy + s * xx + c * yy + t.dy
            u >= 9 && v >= 9 && u <= w - 10 && v <= h - 10
        }
        // Keep a common centered aspect-ratio-preserving crop; no fabricated edges.
        for (percent in 98 downTo 60) {
            val left = ((100 - percent) * w / 200).coerceAtLeast(1)
            val top = ((100 - percent) * h / 200).coerceAtLeast(1)
            val right = w - 1 - left
            val bottom = h - 1 - top
            if (valid(left, top) && valid(right, top) && valid(left, bottom) && valid(right, bottom))
                return Crop(left, top, right - left + 1, bottom - top + 1)
        }
        error("No common image area.")
    }

    private fun outputMatrix(source: Bitmap, t: Transform, crop: Crop, w: Int, h: Int,
        outW: Int, outH: Int): Matrix {
        // Invert the ref->candidate registration, accounting for bitmap pixel centers.
        val cx = (w - 1) / 2.0
        val cy = (h - 1) / 2.0
        val c = cos(t.angle) / t.scale
        val s = sin(t.angle) / t.scale
        val sx = w.toDouble() / source.width
        val sy = h.toDouble() / source.height
        val ox = outW.toDouble() / crop.width
        val oy = outH.toDouble() / crop.height
        val tx = cx - c * (cx + t.dx + 0.5) - s * (cy + t.dy + 0.5)
        val ty = cy + s * (cx + t.dx + 0.5) - c * (cy + t.dy + 0.5)
        return Matrix().apply {
            setValues(floatArrayOf(
                (ox * c * sx).toFloat(), (ox * s * sy).toFloat(), (ox * (tx + 0.5 - crop.left)).toFloat(),
                (-oy * s * sx).toFloat(), (oy * c * sy).toFloat(), (oy * (ty + 0.5 - crop.top)).toFloat(),
                0f, 0f, 1f
            ))
        }
    }

    private fun export(context: Context, bitmap: Bitmap, count: Int): FusionResult {
        val resolver = context.contentResolver
        val modern = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "NMS_STACKED_${System.currentTimeMillis()}.jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            if (modern) {
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/NothingMacroStack/Exports")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("Could not create output photograph.")
        try {
            resolver.openOutputStream(uri)?.use {
                check(bitmap.compress(Bitmap.CompressFormat.JPEG, 98, it)) { "Could not encode output." }
            } ?: error("Could not write output photograph.")
            if (modern) {
                val ready = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
                check(resolver.update(uri, ready, null, null) > 0) { "Could not publish output." }
            }
            return FusionResult(uri, bitmap.width, bitmap.height, count)
        } catch (e: Throwable) {
            resolver.delete(uri, null, null)
            throw e
        }
    }
}
