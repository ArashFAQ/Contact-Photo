package app.contactphotos

import android.app.Application
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

/** Saves the stack trace of any crash so the next launch can show it. */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        val old = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                val sw = StringWriter()
                e.printStackTrace(PrintWriter(sw))
                val step = getSharedPreferences("p", MODE_PRIVATE).getString("last_step", "?")
                File(filesDir, "last_crash.txt").writeText(
                    "last button: $step\nthread: ${t.name}\nversion: ${Updater.currentCode(this)}\n\n$sw"
                )
            } catch (_: Throwable) {
            }
            old?.uncaughtException(t, e)
        }
    }
}
