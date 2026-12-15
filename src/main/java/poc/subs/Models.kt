package poc.subs

import com.google.android.gms.tasks.Tasks
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import java.io.File
import java.net.URL
import java.util.concurrent.TimeUnit

object Langs {
    val source = listOf("auto" to "Auto-detect", "en" to "English", "de" to "Deutsch (German)",
        "ar" to "العربية (Arabic)", "fr" to "Français (French)", "es" to "Español", "tr" to "Türkçe",
        "ru" to "Русский", "it" to "Italiano")
    val target = source.drop(1)
    fun label(code: String) = source.firstOrNull { it.first == code }?.second ?: code
}

/** Speech-recognition files (one multilingual Whisper model + voice-activity detector). */
object Models {
    private const val HF = "https://huggingface.co"
    private const val W = "$HF/csukuangfj/sherpa-onnx-whisper-small/resolve/main"
    private val urls = listOf(
        "$W/small-encoder.int8.onnx", "$W/small-decoder.int8.onnx", "$W/small-tokens.txt",
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx")

    fun ready(dir: File) = urls.all { File(dir, it.substringAfterLast('/')).exists() }

    /** Resumable download with timeouts. Finished files are skipped, partial files continue. */
    fun download(dir: File, progress: (String) -> Unit) {
        if (dir.usableSpace < 1_000_000_000L) throw java.io.IOException("Not enough free storage (need about 1 GB)")
        for ((idx, u) in urls.withIndex()) {
            val out = File(dir, u.substringAfterLast('/'))
            if (out.exists()) continue
            val part = File(dir, out.name + ".part")
            val have = if (part.exists()) part.length() else 0L
            val c = URL(u).openConnection() as java.net.HttpURLConnection
            try {
                c.connectTimeout = 15000; c.readTimeout = 30000
                c.setRequestProperty("User-Agent", "LiveSubtitles/0.9")
                if (have > 0) c.setRequestProperty("Range", "bytes=$have-")
                val code = c.responseCode
                if (code != 200 && code != 206) throw java.io.IOException("HTTP $code for ${out.name}")
                val append = code == 206 && have > 0
                val total = (if (append) have else 0L) + c.contentLengthLong
                var done = if (append) have else 0L
                var shown = 0L
                c.inputStream.use { input -> java.io.FileOutputStream(part, append).use { o ->
                    val buf = ByteArray(1 shl 16)
                    while (true) {
                        val n = input.read(buf); if (n < 0) break
                        o.write(buf, 0, n); done += n
                        if (done - shown > 2_000_000) {
                            shown = done
                            val pct = if (total > 0) " ${done * 100 / total}%" else ""
                            progress("Downloading ${idx + 1}/${urls.size}: ${out.name}$pct")
                        }
                    }
                } }
                if (c.contentLengthLong > 0 && done != total) throw java.io.IOException("Incomplete ${out.name}")
            } finally { c.disconnect() }
            if (!part.renameTo(out)) throw java.io.IOException("Cannot save ${out.name}")
        }
        progress("Ready. Works offline.")
    }
}

/**
 * Per-language offline translation packs (ML Kit on-device translation, about 30 MB each).
 * A pack can be translated to or from any other downloaded pack; no internet needed afterwards.
 */
object LangPacks {
    @Volatile var have: Set<String> = emptySet()
    private val mgr get() = RemoteModelManager.getInstance()

    fun has(lang: String) = lang in have

    /** Re-checks which packs are on the device. Runs on a background thread; [done] is called there too. */
    fun refresh(done: (() -> Unit)? = null) {
        Thread {
            val found = HashSet<String>()
            for ((code, _) in Langs.target) try {
                if (Tasks.await(mgr.isModelDownloaded(TranslateRemoteModel.Builder(code).build()))) found.add(code)
            } catch (e: Exception) { Report.log("pack check $code: $e") }
            have = found
            done?.invoke()
        }.start()
    }

    /** [done] gets null on success or an error message. */
    fun download(lang: String, done: (String?) -> Unit) {
        Thread {
            val err = try {
                Tasks.await(mgr.download(TranslateRemoteModel.Builder(lang).build(), DownloadConditions.Builder().build()))
                null
            } catch (e: Exception) { e.cause?.message ?: e.message ?: "Download failed" }
            refresh { done(err) }
        }.start()
    }

    fun delete(lang: String, done: () -> Unit) {
        Thread {
            try { Tasks.await(mgr.deleteDownloadedModel(TranslateRemoteModel.Builder(lang).build())) }
            catch (e: Exception) { Report.log("delete $lang: $e") }
            refresh { done() }
        }.start()
    }
}

/** On-device translation with already-downloaded packs. Call from a worker thread only. */
class MlTranslator {
    private val cache = HashMap<String, com.google.mlkit.nl.translate.Translator>()

    fun canTranslate(src: String, tgt: String) = LangPacks.has(src) && LangPacks.has(tgt)

    fun translate(text: String, src: String, tgt: String): String {
        val t = cache.getOrPut("$src>$tgt") {
            Translation.getClient(TranslatorOptions.Builder().setSourceLanguage(src).setTargetLanguage(tgt).build())
        }
        return Tasks.await(t.translate(text), 10, TimeUnit.SECONDS)
    }

    fun close() { for (t in cache.values) try { t.close() } catch (ignored: Throwable) {}; cache.clear() }
}
