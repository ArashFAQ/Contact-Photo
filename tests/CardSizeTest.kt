package app.contactphotos
fun main() {
    check(CardSize.layout(3000,4000,1508f) == CardSize.Layout(1500,2000,293,0,923,2000))
    for (w in listOf(1,720,1080,3000,4000,8000))
        for (h in listOf(1,720,2340,4000,8000))
            for (face in listOf(null, 0f, w.toFloat())) {
                val r = CardSize.layout(w,h,face)
                check(r.x >= 0 && r.y >= 0 && r.cw > 0 && r.ch > 0)
                check(r.x+r.cw <= r.w && r.y+r.ch <= r.h && r.h <= 2000)
            }
    check(CardSize.sample(3120,3120)==1)
    check(CardSize.sample(8000,6000)==2)
    println("OK")
}
