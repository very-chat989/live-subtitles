package poc.subs

import android.content.Context
import android.util.Log
import java.io.File
import java.util.Date
import java.util.Locale

/** Two UI languages (English / Arabic). Strings are written at the call site as t("English", "عربي"). */
object Ui {
    @Volatile var ar = false
    fun t(en: String, arabic: String) = if (ar) arabic else en
    fun init(p: Prefs) {
        ar = when (p.uiLang) { "ar" -> true; "en" -> false; else -> Locale.getDefault().language == "ar" }
    }
}

/** Writes uncaught crashes to a file so the next launch can offer to share them. */
object CrashLog {
    private var file: File? = null

    fun install(ctx: Context) {
        if (file != null) return
        val f = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "crash.txt"); file = f
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                f.writeText("${Date()}  thread=${t.name}\n${Log.getStackTraceString(e)}\n--- log ---\n${Report.all().takeLast(4000)}")
            } catch (ignored: Throwable) {}
            prev?.uncaughtException(t, e)
        }
    }

    fun pending(): String? = try { file?.takeIf { it.exists() }?.readText() } catch (ignored: Exception) { null }
    fun clear() { try { file?.delete() } catch (ignored: Exception) {} }
}
