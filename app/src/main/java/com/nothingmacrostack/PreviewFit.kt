package com.nothingmacrostack

// TextureView stretches the stream to its bounds before applying our matrix.
internal fun previewFit(bw: Int, bh: Int, vw: Int, vh: Int, sensor: Int, rotation: Int): Pair<Float, Float> {
    val swap = (sensor - rotation) % 180 != 0
    val w = if (swap) bh else bw
    val h = if (swap) bw else bh
    val scale = maxOf(vw.toFloat() / w, vh.toFloat() / h)
    val turned = rotation % 180 != 0
    return (w * scale / (if (turned) vh else vw)) to (h * scale / (if (turned) vw else vh))
}

internal data class SquareRegion(val left: Int, val top: Int, val side: Int)

internal fun centerSquare(width: Int, height: Int): SquareRegion {
    require(width > 0 && height > 0)
    val side = minOf(width, height)
    return SquareRegion((width - side) / 2, (height - side) / 2, side)
}
