package com.nothingmacrostack

// TextureView stretches the stream to its bounds before applying our matrix.
internal fun previewFit(bw: Int, bh: Int, vw: Int, vh: Int, sensor: Int, rotation: Int): Pair<Float, Float> {
    val swap = (sensor - rotation) % 180 != 0
    val w = if (swap) bh else bw
    val h = if (swap) bw else bh
    val scale = minOf(vw.toFloat() / w, vh.toFloat() / h)
    val turned = rotation % 180 != 0
    return (w * scale / (if (turned) vh else vw)) to (h * scale / (if (turned) vw else vh))
}
