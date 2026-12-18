package app.contactphotos
fun main() {
    val p = ApplyProgress(2, 2)
    check(p.done == 0 && p.percent == 0)
    p.record(false, true, 1000)
    check(p.percent == 25 && p.estimate() == "3 ثانیه")
    p.record(false, false, 1000)
    p.stop()
    p.record(true, true, 5000)
    check(p.stopping && p.done == 3 && p.result().contains("1 مورد انجام نشد"))
    val cards = ApplyProgress(0, 2)
    cards.record(true, false, 61000)
    check(cards.estimate() == "1 دقیقه و 1 ثانیه")
    cards.record(true, true, 1000)
    check(cards.percent == 100 && cards.result().contains("ناموفق: 1"))
    println("OK")
}
