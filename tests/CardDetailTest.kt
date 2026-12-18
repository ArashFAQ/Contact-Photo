package app.contactphotos
fun main() {
    val gray = 0xff807061.toInt()
    check(CardDetail.enlarge(intArrayOf(gray),1,1,20,20).all { it == gray })
    val pixels = IntArray(64) { it * 16723 or -0x1000000 }
    check(CardDetail.enlarge(pixels,8,8,8,8).contentEquals(pixels))
    val edge = IntArray(295*640) { if (it%295 < 147) -0x1000000 else -1 }
    val out = CardDetail.enlarge(edge,295,640,1080,2340)
    check(out.size == 1080*2340 && out.first() == -0x1000000 && out.last() == -1)
    check(out.all { it ushr 24 == 255 })
    println("OK")
}
