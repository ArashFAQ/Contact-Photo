package app.contactphotos

internal object CardSize {
    fun cropHeight(height: Int, ultra: Boolean) =
        if (ultra) minOf(height, 3120) else height.coerceIn(640, 1080)

    fun sample(width: Int, height: Int): Int {
        var factor = 1
        while (width.toLong() * height / factor / factor > 16_000_000L) factor *= 2
        return factor
    }
}
