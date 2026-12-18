package app.contactphotos

internal class ApplyProgress(private val photos: Int, private val cards: Int) {
    val total = photos + cards
    private val successes = IntArray(2)
    private val failures = IntArray(2)
    private val times = LongArray(2)
    val done get() = successes.sum() + failures.sum()
    val percent get() = 100 * done / total
    var stopping = false
        private set
    fun stop() { stopping = true }

    fun record(card: Boolean, success: Boolean, millis: Long) {
        val i = if (card) 1 else 0
        if (success) successes[i]++ else failures[i]++
        times[i] += millis
    }

    fun estimate(): String {
        if (done == total) return "۰ ثانیه"
        val p = successes[0] + failures[0]
        val c = done - p
        if (done == 0) return "در حال محاسبه…"
        val remaining = times[0] * (photos - p) / maxOf(1, p) +
            (if (c > 0) times[1] / c else times[0] / done) * (cards - c)
        val sec = maxOf(1L, (remaining + 999) / 1000)
        return if (sec < 60) "$sec ثانیه" else "${sec / 60} دقیقه و ${sec % 60} ثانیه"
    }

    fun counts() = "$done از $total مورد • $percent٪\nموفق: ${successes.sum()}   ناموفق: ${failures.sum()}"
    fun result() = (if (done < total) "متوقف شد • ${total - done} مورد انجام نشد" else "پایان عملیات") +
        "\n" + counts() + "\nعکس جایگزین شد: ${successes[0]} • کارت جایگزین شد: ${successes[1]}"
}
