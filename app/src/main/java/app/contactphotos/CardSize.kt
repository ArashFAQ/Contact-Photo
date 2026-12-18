package app.contactphotos

internal object CardSize {
    data class Layout(val w: Int, val h: Int, val x: Int, val y: Int, val cw: Int, val ch: Int)

    fun layout(width: Int, height: Int, faceX: Float?): Layout {
        val scale = minOf(1.0, 2000.0 / height, 6000.0 / width)
        val w = maxOf(1, Math.round(width * scale).toInt())
        val h = maxOf(1, Math.round(height * scale).toInt())
        val cw = Math.round(h * 1080f / 2340).coerceIn(1, w)
        val ch = Math.round(w * 2340f / 1080).coerceIn(1, h)
        val center = (faceX ?: (width / 2f)) * w / width
        val x = Math.round(center - cw / 2f).coerceIn(0, w - cw)
        return Layout(w, h, x, (h - ch) / 2, cw, ch)
    }

    fun sample(width: Int, height: Int): Int {
        var factor = 1
        while (width.toLong() * height / factor / factor > 16_000_000L) factor *= 2
        return factor
    }
}
