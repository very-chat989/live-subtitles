package poc.subs

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Low-latency path: Deepgram streaming speech recognition (interim results while the person is
 * still talking) + Google Cloud Translation v2 on every interim result, so the translation is
 * already on screen when the sentence ends.
 */
class Cloud(
    private val dgKey: String, private val gtKey: String,
    private val srcPref: String, private val tgt: String,
    private val ov: SubtitleOverlay, private val onFail: (String) -> Unit
) {
    companion object {
        /** Google Cloud Translation v2. The connection is left open so the next request reuses it. */
        fun rawTranslate(key: String, text: String, src: String, tgt: String): String {
            val body = "q=${URLEncoder.encode(text, "UTF-8")}&target=$tgt&format=text" +
                if (src != "auto") "&source=$src" else ""
            val c = URL("https://translation.googleapis.com/language/translate/v2?key=$key")
                .openConnection() as HttpURLConnection
            c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 3000; c.readTimeout = 5000
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
            c.outputStream.use { it.write(body.toByteArray()) }
            if (c.responseCode != 200) {
                val msg = try { c.errorStream?.bufferedReader()?.use { it.readText() } } catch (ignored: Exception) { null }
                throw RuntimeException("HTTP ${c.responseCode}" + (if (msg != null) ": " + msg.take(120) else ""))
            }
            val r = c.inputStream.bufferedReader().use { it.readText() }
            return JSONObject(r).getJSONObject("data").getJSONArray("translations")
                .getJSONObject(0).getString("translatedText")
        }
        // Nova-3 streaming languages. Arabic and Turkish are NOT in this list -> offline path.
        private val dg = setOf("en", "es", "fr", "de", "hi", "ru", "pt", "ja", "it", "nl")
        fun supports(src: String) = src == "auto" || src in dg
        fun online(c: Context): Boolean {
            val cm = c.getSystemService(ConnectivityManager::class.java)
            val n = cm.activeNetwork ?: return false
            return cm.getNetworkCapabilities(n)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        }
        /** Only the Deepgram key is required; translation falls back to on-device packs (free) without a Google key. */
        fun usable(p: Prefs, c: Context) = p.engine != "offline" && p.dgKey.isNotBlank() &&
            supports(p.src) && online(c)
    }

    @Volatile var failed = false
    @Volatile private var detected = "en"
    private val local = MlTranslator()
    @Volatile private var open = false
    @Volatile private var closing = false
    @Volatile private var inFlight = false
    private var lastReq = 0L
    private var misses = 0
    private val finals = StringBuilder()
    private var interim = ""
    private var ws: WebSocket? = null
    private val exec = Executors.newSingleThreadExecutor()
    private val http = OkHttpClient.Builder().readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(15, TimeUnit.SECONDS).build()

    private fun fail(msg: String) {
        if (failed || closing) return
        failed = true; open = false; onFail(msg)
    }

    fun start() {
        warmUp()
        val lang = if (srcPref == "auto") "multi" else srcPref
        val url = "wss://api.deepgram.com/v1/listen?model=nova-3&language=$lang&encoding=linear16" +
            "&sample_rate=16000&channels=1&interim_results=true&endpointing=250&punctuate=true&smart_format=true"
        val req = Request.Builder().url(url).header("Authorization", "Token $dgKey").build()
        ws = http.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { open = true }
            override fun onMessage(webSocket: WebSocket, text: String) {
                try { handle(text) } catch (e: Exception) { Report.log("cloud parse: $e") }
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                fail("Cloud connection failed: ${response?.code ?: t.message}")
            }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null); fail("Cloud closed ($code $reason)")
            }
        })
    }

    /** Sends [n] samples of 16 kHz mono PCM. Called from the audio thread. */
    fun send(pcm: ShortArray, n: Int) {
        if (!open) return
        val bb = ByteBuffer.allocate(n * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until n) bb.putShort(pcm[i])
        ws?.send(bb.array().toByteString(0, n * 2))
    }

    private fun handle(text: String) {
        val j = JSONObject(text)
        if (j.optString("type") != "Results") return
        val alt = j.getJSONObject("channel").getJSONArray("alternatives").getJSONObject(0)
        val t = alt.optString("transcript").trim()
        alt.optJSONArray("languages")?.optString(0)?.takeIf { it.length in 2..3 }?.let { detected = it.take(2) }
        val isFinal = j.optBoolean("is_final"); val speechFinal = j.optBoolean("speech_final")
        if (t.isNotEmpty()) {
            if (isFinal) { if (finals.isNotEmpty()) finals.append(' '); finals.append(t); interim = "" }
            else interim = t
        }
        val shown = (finals.toString() + " " + interim).trim().takeLast(220)
        if (shown.isEmpty()) return
        if (speechFinal) { request(shown, true); finals.setLength(0); interim = "" }
        else request(shown, false)
    }

    private val lock = Any()
    private var pending: String? = null

    /**
     * Interim results are sent one at a time; while a request runs, the newest text waits in [pending]
     * and goes out the moment the line is free, so the screen always catches up with the speaker.
     */
    private fun request(text: String, commit: Boolean) {
        val now = SystemClock.elapsedRealtime()
        synchronized(lock) {
            if (!commit && (inFlight || now - lastReq < 200)) { pending = text; return }
            inFlight = true; lastReq = now; pending = null
        }
        try {
            exec.execute {
                try {
                    val out = if (srcPref == tgt) text else translate(text)
                    misses = 0
                    ov.show(text, out)
                    if (commit) History.add("${if (srcPref == "auto") "auto" else srcPref}→$tgt", text, out)
                } catch (e: Exception) {
                    Report.log("translate: $e")
                    if (++misses >= 2) fail("Translation failed: ${e.message}")
                    ov.show(text, null)
                } finally {
                    val next = synchronized(lock) { inFlight = false; pending.also { pending = null } }
                    if (next != null && !failed && !closing) request(next, false)
                }
            }
        } catch (ignored: Exception) { synchronized(lock) { inFlight = false } }   // executor already shut down
    }

    /** Opens the HTTPS connection early so the first real translation does not pay for the handshake. */
    fun warmUp() { if (gtKey.isBlank()) return; try { exec.execute { try { translate("ok") } catch (ignored: Exception) {} } } catch (ignored: Exception) {} }

    private fun translate(text: String): String {
        if (gtKey.isNotBlank()) return rawTranslate(gtKey, text, srcPref, tgt)
        val l = if (srcPref != "auto") srcPref else detected
        if (l == tgt || !local.canTranslate(l, tgt)) return text      // pack missing: show the original
        return local.translate(text, l, tgt)
    }

    fun close() {
        closing = true; open = false
        try { ws?.send("{\"type\":\"CloseStream\"}"); ws?.close(1000, null) } catch (ignored: Exception) {}
        exec.shutdownNow()
        try { local.close() } catch (ignored: Throwable) {}
        http.dispatcher.executorService.shutdown()
    }
}
