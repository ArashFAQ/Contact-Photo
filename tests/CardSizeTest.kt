package app.contactphotos
fun main() {
    for (h in listOf(320,640,1080,1440,2560,3120,4096)) {
        check(CardSize.cropHeight(h,true) == minOf(h,3120))
        check(CardSize.cropHeight(h,false) == h.coerceIn(640,1080))
    }
    check(CardSize.sample(3120,3120)==1)
    check(CardSize.sample(8000,6000)==2)
    println("OK")
}
