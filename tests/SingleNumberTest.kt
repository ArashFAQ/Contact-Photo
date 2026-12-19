package app.contactphotos
fun main() {
    val expected = "989120000000"
    for (n in listOf("۰۹۱۲ ۰۰۰ ۰۰۰۰", "\u2066+۹۸۹۱۲۰۰۰۰۰۰۰\u2069", "+98 912-000-0000","00989120000000", "9120000000", expected))
        check(SingleNumber.normalize(n, "98") == expected)
    check(SingleNumber.normalize("+1 912 000 0000", "98") != expected)
    check(SingleNumber.normalize("0123", "98") == null)
    check(SingleNumber.normalize("09120000000;123", "98") == null)
    println("OK")
}
