package app.contactphotos

internal object SingleNumber {
    fun digits(input: String) = input.filter { it.isDigit() }.map { it.digitToInt() }.joinToString("")

    fun normalize(input: String, country: String): String? {
        val raw = input.filterNot { it in "\u200e\u200f\u202a\u202b\u202c\u2066\u2067\u2068\u2069" }.trim()
        if (raw.any { !it.isDigit() && it !in "+()- ." && it !in "\u200e\u200f" }) return null
        val d = digits(raw)
        val cc = digits(country)
        val n = when {
            raw.trimStart('\u200e','\u200f').startsWith("+") -> d
            d.startsWith("00") -> d.drop(2)
            cc == "98" && d.startsWith("98") && d.length == 12 -> d
            d.startsWith("0") -> cc + d.drop(1)
            d.length <= 10 -> cc + d
            else -> d
        }
        return n.takeIf { it.length in 7..15 && !it.startsWith('0') }
    }
}
