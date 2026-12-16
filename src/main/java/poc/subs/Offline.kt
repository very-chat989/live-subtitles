package poc.subs

import android.os.SystemClock
import com.k2fsa.sherpa.onnx.*
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** On-device path: Silero VAD -> Whisper small -> ML Kit packs. Loads models in the constructor (seconds). */
class Offline(
    dir: File, private val srcPref: String, private val tgt: String,
    private val ov: SubtitleOverlay, private val livePreview: Boolean, private val alive: () -> Boolean
) {
    private val rate = 16000
    private class Job(val audio: FloatArray, val at: Long, val partial: Boolean)
    private val queue = LinkedBlockingQueue<Job>()
    private val busy = java.util.concurrent.atomic.AtomicBoolean(false)
    // audio of the sentence being spoken right now, used for live partial results
    private var cur = FloatArray(16000 * 10); private var curLen = 0
    private var sincePartial = 0; private var lastLoudAt = 0L
    private val recognizer: OfflineRecognizer
    private val detector: Vad
    private val translator = MlTranslator()
    private val worker: Thread
    @Volatile var dropped = 0

    // Whisper invents these on near-silence, so they are only dropped for very short clips.
    private val ghosts = listOf("thanks for watching", "thank you for watching", "subscribe", "amara.org",
        "untertitel", "sous-titres", "اشتركوا", "ترجمة")

    private fun junk(text: String, audioMs: Long): Boolean {
        if (text.length < 2 || text.none { it.isLetter() }) return true
        val l = text.lowercase()
        if (audioMs < 2500 && ghosts.any { l.contains(it) }) return true
        val w = l.split(' ').filter { it.isNotEmpty() }
        return w.size >= 6 && w.toSet().size <= 2
    }

    init {
        fun path(n: String) = File(dir, n).path
        val t0 = SystemClock.elapsedRealtime()
        recognizer = OfflineRecognizer(config = OfflineRecognizerConfig(modelConfig = OfflineModelConfig(
            whisper = OfflineWhisperModelConfig(encoder = path("small-encoder.int8.onnx"),
                decoder = path("small-decoder.int8.onnx"),
                language = if (srcPref == "auto") "" else srcPref, task = "transcribe"),
            tokens = path("small-tokens.txt"), numThreads = 3)))
        // Short segments = lower delay: cut at 0.3 s pauses or after 4 s of continuous speech.
        detector = Vad(config = VadModelConfig(sileroVadModelConfig = SileroVadModelConfig(
            model = path("silero_vad.onnx"), minSilenceDuration = 0.3f, maxSpeechDuration = 4f),
            sampleRate = rate))
        Report.log("Offline models loaded in ${SystemClock.elapsedRealtime() - t0} ms")

        var lastText = ""; var lastAt = 0L; var lastPartial = ""
        worker = Thread {
            while (alive()) {
                val job = queue.poll(500, TimeUnit.MILLISECONDS) ?: continue
                if (job.partial && queue.isNotEmpty()) continue            // a newer/final job is waiting
                busy.set(true)
                try {
                    val audio = job.audio
                    val a0 = SystemClock.elapsedRealtime()
                    val stream = recognizer.createStream()
                    stream.acceptWaveform(audio, rate); recognizer.decode(stream)
                    val res = recognizer.getResult(stream); stream.release()
                    val text = res.text.trim()
                    val audioMs = audio.size * 1000L / rate
                    if (if (job.partial) (text.length < 2 || text.none { it.isLetter() }) else junk(text, audioMs)) continue
                    if (job.partial) { if (text == lastPartial) continue; lastPartial = text }
                    else { if (text == lastText && a0 - lastAt < 8000) continue; lastText = text; lastAt = a0; lastPartial = "" }
                    val l = if (srcPref != "auto") srcPref else res.lang.filter { it.isLetter() }
                    val a1 = SystemClock.elapsedRealtime()
                    val out: String
                    if (l == tgt || !translator.canTranslate(l, tgt)) {
                        if (l != tgt && !job.partial) Report.log("No offline pack for $l or $tgt: showing original")
                        out = text; ov.show(text, text)
                    } else {
                        ov.show(text, null)                         // progressive: original first
                        out = try { translator.translate(text, l, tgt) } catch (e: Exception) {
                            Report.log("translate failed: $e"); text }
                        ov.show(text, out)
                    }
                    val a2 = SystemClock.elapsedRealtime()
                    if (!job.partial) {
                        History.add("$l→$tgt", text, out)
                        Report.log("[offline $l] audio $audioMs ms, whisper ${a1 - a0}, translate ${a2 - a1}, " +
                            "total delay ${a2 - job.at}\n  $text\n  $out")
                    }
                } catch (e: Throwable) { Report.log("Error: $e") }
                finally { busy.set(false) }
            }
        }
        worker.start()
    }

    /** [loud] = this chunk is clearly not silence (used only to time the live partial results). */
    fun feed(buf: ShortArray, n: Int, loud: Boolean) {
        val f = FloatArray(n) { buf[it] / 32768f }
        val now = SystemClock.elapsedRealtime()
        if (loud) lastLoudAt = now
        if (livePreview) {
            if (curLen > 0 && now - lastLoudAt > 800) curLen = 0            // it was only noise
            if (curLen + n > cur.size) curLen = 0                           // sentence too long: restart
            if (curLen > 0 || loud) {
                System.arraycopy(f, 0, cur, curLen, n); curLen += n; sincePartial += n
                if (curLen >= rate && sincePartial >= rate * 9 / 10 && queue.isEmpty() && !busy.get()) {
                    sincePartial = 0
                    queue.add(Job(cur.copyOf(curLen), now, true))
                }
            }
        }
        detector.acceptWaveform(f)
        while (!detector.empty()) {
            queue.add(Job(detector.front().samples, SystemClock.elapsedRealtime(), false)); detector.pop()
            curLen = 0; sincePartial = 0                                    // the final result replaces the partials
            while (queue.size > 3) { queue.poll(); dropped++ }
        }
    }

    fun close() {
        try { worker.join() } catch (ignored: Exception) {}
        try { recognizer.release() } catch (ignored: Throwable) {}
        try { detector.release() } catch (ignored: Throwable) {}
        translator.close()
    }
}
