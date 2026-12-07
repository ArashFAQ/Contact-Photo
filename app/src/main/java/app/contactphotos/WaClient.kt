package app.contactphotos

import android.content.Context
import app.contactphotos.wabridge.WaSession
import kotlinx.coroutines.*
import java.io.File

class WaClient(private val ctx: Context) {
    private var session: WaSession? = null

    fun init() {
        if (session != null) return
        val dir = File(ctx.filesDir, "wa").apply { mkdirs() }.absolutePath
        session = WaSession(dir)
    }

    fun isLoggedIn(): Boolean = session?.isLoggedIn() ?: false

    suspend fun connect() = withContext(Dispatchers.IO) {
        val s = session!!
        s.connect()
        s.waitConnected(30L)
    }

    /** Returns the 8-character pairing code to type in WhatsApp > Linked devices. */
    suspend fun pair(phone: String): String {
        val s = session!!
        // Own scope: the Go call cannot be interrupted, so the timeout must not wait for it.
        val job = CoroutineScope(Dispatchers.IO).async {
            s.connect()
            s.waitConnected(20L)
            s.pairPhone(phone)
        }
        try {
            return withTimeout(90_000L) { job.await() }
        } catch (e: TimeoutCancellationException) {
            throw Exception("اتصال به واتساپ برقرار نشد (زمان تمام شد). VPN را روشن کن و دوباره امتحان کن.")
        }
    }

    /** digits-only query number -> jid, only for numbers that are on WhatsApp. */
    suspend fun check(phones: List<String>): Map<String, String> = withContext(Dispatchers.IO) {
        val out = session!!.checkNumbers(phones.joinToString("\n"))
        val map = HashMap<String, String>()
        for (line in out.split("\n")) {
            val parts = line.split("\t")
            if (parts.size == 2) map[parts[0].filter { it.isDigit() }] = parts[1]
        }
        map
    }

    suspend fun photo(jid: String): ByteArray? = withContext(Dispatchers.IO) { session!!.getPhoto(jid) }

    suspend fun logout() = withContext(Dispatchers.IO) { session!!.logout() }
}

object Intl {
    /** Converts a phone-book number to international digits (no +). */
    fun normalize(raw: String, cc: String): String? {
        val plus = raw.trim().startsWith("+")
        val d = raw.filter { it.isDigit() }
        if (d.length < 7) return null
        if (plus) return d
        if (d.startsWith("00")) return d.substring(2)
        if (d.startsWith("0")) return cc + d.substring(1)
        return if (d.length <= 10) cc + d else d
    }
}
