package poc.subs

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import java.net.HttpURLConnection
import java.net.URL

/** One-tap self-test: tells the user (and us) exactly which part is missing or broken. */
object Diagnostics {
    private fun line(ok: Boolean?, name: String, detail: String) =
        "${when (ok) { true -> "✓"; false -> "✗"; null -> "–" }} $name: $detail"

    /** Blocking (network). Call from a background thread. */
    fun run(ctx: Context, p: Prefs): String {
        val out = ArrayList<String>()
        val dir = ctx.getExternalFilesDir(null)!!
        out += line(Build.VERSION.SDK_INT >= 29, "Android", "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), needs 10+")
        out += line("arm64-v8a" in Build.SUPPORTED_ABIS, "CPU", Build.SUPPORTED_ABIS.joinToString())
        out += line(Settings.canDrawOverlays(ctx), "Display over other apps", "needed for subtitles")
        out += line(ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED,
            "Audio permission", "needed to capture phone audio")
        if (Build.VERSION.SDK_INT >= 33) out += line(
            ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED,
            "Notifications", "optional, shows the Stop button")
        out += line(dir.usableSpace > 1_000_000_000L, "Free storage", "${dir.usableSpace shr 20} MB")

        val lib = try { Class.forName("com.k2fsa.sherpa.onnx.OfflineRecognizer"); null } catch (t: Throwable) { t.toString() }
        out += line(lib == null, "Speech library (sherpa-onnx)", lib ?: "loaded")
        out += line(Models.ready(dir), "Speech model", if (Models.ready(dir)) "downloaded" else "not downloaded")
        val packs = Langs.target.filter { LangPacks.has(it.first) }.joinToString { it.first }
        out += line(LangPacks.has(p.tgt), "Translation pack for ${p.tgt}", "downloaded: ${packs.ifEmpty { "none" }}")

        val online = Cloud.online(ctx)
        out += line(online, "Internet", if (online) "connected" else "offline (cloud disabled, offline engine only)")
        if (online && p.gtKey.isNotBlank()) {
            try {
                val target = if (p.tgt == "en") "fr" else p.tgt
                val t0 = SystemClock.elapsedRealtime()
                val first = Cloud.rawTranslate(p.gtKey, "Hello", "en", target)
                val t1 = SystemClock.elapsedRealtime()
                Cloud.rawTranslate(p.gtKey, "Hello again", "en", target)
                val t2 = SystemClock.elapsedRealtime()
                out += line(true, "Google Translate key", "works: \"$first\", ${t1 - t0} ms first, ${t2 - t1} ms warm")
            } catch (e: Exception) { out += line(false, "Google Translate key", e.message ?: e.toString()) }
        } else out += line(null, "Google Translate key", if (p.gtKey.isBlank()) "not set (optional, free on-device translation is used)" else "skipped (offline)")
        if (online && p.dgKey.isNotBlank()) {
            try {
                val c = URL("https://api.deepgram.com/v1/projects").openConnection() as HttpURLConnection
                c.connectTimeout = 5000; c.readTimeout = 5000
                c.setRequestProperty("Authorization", "Token ${p.dgKey}")
                val code = c.responseCode; c.disconnect()
                out += line(code == 200, "Deepgram key",
                    if (code == 200) "accepted" else if (code == 401 || code == 403) "rejected (HTTP $code), check the key" else "unclear (HTTP $code)")
            } catch (e: Exception) { out += line(false, "Deepgram key", e.message ?: e.toString()) }
        } else out += line(null, "Deepgram key", if (p.dgKey.isBlank()) "not set" else "skipped (offline)")
        return out.joinToString("\n")
    }
}
