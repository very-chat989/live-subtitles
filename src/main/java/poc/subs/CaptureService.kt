package poc.subs

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.*
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Foreground service: audio capture -> VAD -> Whisper -> ML Kit packs (or cloud) -> overlay.
 * mode "internal" = playback capture via MediaProjection, mode "mic" = microphone fallback.
 */
class CaptureService : Service() {
    companion object { const val STOP = "poc.subs.STOP" }

    @Volatile private var alive = false
    private fun t(en: String, ar: String) = Ui.t(en, ar)
    private var overlay: SubtitleOverlay? = null
    private var projection: MediaProjection? = null
    private val ui = Handler(Looper.getMainLooper())
    private val rate = 16000

    override fun onBind(i: Intent?): IBinder? = null

    @Suppress("DEPRECATION", "MissingPermission")
    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        if (i?.action == STOP) { stopSelf(); return START_NOT_STICKY }
        if (alive || overlay != null || i == null) return START_NOT_STICKY
        val internal = i.getStringExtra("mode") != "mic"
        CrashLog.install(this)
        val prefs = Prefs(this); Ui.init(prefs)

        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel("c", "Live subtitles", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 0, Intent(this, CaptureService::class.java).setAction(STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(this, "c").setContentTitle(t("Live subtitles running", "الترجمة الفورية تعمل"))
            .setContentText(if (internal) t("Translating phone audio only", "تترجم صوت الهاتف فقط") else t("Microphone: voices around you are included", "الميكروفون: يشمل الأصوات حولك"))
            .setSmallIcon(R.drawable.ic_stat)
            .addAction(Notification.Action.Builder(Icon.createWithResource(this, android.R.drawable.ic_media_pause),
                t("Stop", "إيقاف"), stop).build()).build()
        val type = when {
            internal -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            Build.VERSION.SDK_INT >= 30 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            else -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MANIFEST
        }
        try { startForeground(1, n, type) } catch (e: Exception) {
            Report.log("startForeground failed: $e"); Status.set("Could not start: $e"); stopSelf(); return START_NOT_STICKY
        }

        val ov = SubtitleOverlay(this, prefs)
        try { ov.attach() } catch (e: Exception) {
            Report.log("overlay failed: $e"); Status.set("Overlay permission missing"); stopSelf(); return START_NOT_STICKY
        }
        overlay = ov

        val rec = try { makeRecord(i, internal) } catch (e: Throwable) {
            Report.log("AudioRecord failed: $e")
            Status.set("Audio capture failed: ${e.message}")
            ov.message("Audio capture failed. Try Microphone mode.", 8000)
            ui.postDelayed({ stopSelf() }, 8000)
            return START_NOT_STICKY
        }
        alive = true; Status.running = true; Status.set("Starting…")
        Thread { pipeline(rec, internal, prefs, ov) }.start()
        return START_NOT_STICKY
    }

    @Suppress("DEPRECATION", "MissingPermission")
    private fun makeRecord(i: Intent, internal: Boolean): AudioRecord {
        val fmt = AudioFormat.Builder().setSampleRate(rate)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()
        if (internal) {
            val mp = getSystemService(MediaProjectionManager::class.java)
                .getMediaProjection(i.getIntExtra("code", 0), i.getParcelableExtra("data")!!)
                ?: throw IllegalStateException("Screen capture was not granted")
            projection = mp
            mp.registerCallback(object : MediaProjection.Callback() { override fun onStop() { stopSelf() } }, ui)
            val cfg = AudioPlaybackCaptureConfiguration.Builder(mp)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN).build()
            return AudioRecord.Builder().setAudioFormat(fmt).setBufferSizeInBytes(64000)
                .setAudioPlaybackCaptureConfig(cfg).build()
        }
        val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        return AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            .setAudioFormat(fmt).setBufferSizeInBytes(maxOf(min * 4, 32000)).build()
    }

    private fun pipeline(rec: AudioRecord, internal: Boolean, prefs: Prefs, ov: SubtitleOverlay) {
        val dir = getExternalFilesDir(null)!!
        History.init(dir)
        val srcPref = prefs.src; val tgt = prefs.tgt
        var cloud: Cloud? = null
        var failed = false
        val offline = AtomicReference<Offline?>(null)
        val loading = AtomicBoolean(false)
        fun loadOffline() = Offline(dir, srcPref, tgt, ov, prefs.livePreview) { alive }
        try {
            Status.set("Starting…")
            if (Cloud.usable(prefs, this)) {
                val c = Cloud(prefs.dgKey, prefs.gtKey, srcPref, tgt, ov) { msg ->
                    Report.log(msg); Status.set(msg)
                    ov.message("$msg\n" + t("Switching to offline mode…", "التحويل إلى الوضع الأوفلاين…"), 5000)
                }
                c.start(); cloud = c
            } else {
                if (!Models.ready(dir)) throw IllegalStateException(
                    "Cloud is not available (keys, internet or language) and offline models are not downloaded")
                ov.message(t("Loading offline models…", "جارٍ تحميل النماذج…"), 60000)
                offline.set(loadOffline()); loading.set(true)
            }

            rec.startRecording()
            val mode = if (cloud != null) "cloud" else "offline"
            ov.message(if (internal) t("Translating phone audio ($mode)…", "جارٍ ترجمة صوت الهاتف ($mode)…") else t("Microphone mode ($mode)…", "وضع الميكروفون ($mode)…"), 3000)
            val buf = ShortArray(512)
            val start = SystemClock.elapsedRealtime()
            var heardEver = false; var warned = false; var heard = 0L; var reads = 0
            val battery = getSystemService(BatteryManager::class.java)
            val level0 = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            while (alive) {
                val n = rec.read(buf, 0, buf.size)
                if (n < 0) break
                if (n == 0) continue
                var loud = false
                for (k in 0 until n) if (Math.abs(buf[k].toInt()) > 300) { loud = true; break }
                if (loud) { heardEver = true; heard += n }

                val c = cloud
                if (c != null && !c.failed) c.send(buf, n)
                else {
                    if (offline.get() == null && loading.compareAndSet(false, true)) {
                        if (Models.ready(dir)) Thread {
                            try {
                                val o = loadOffline()
                                if (alive) { offline.set(o); ov.message(t("Offline mode", "الوضع الأوفلاين"), 2000) } else o.close()
                            } catch (e: Throwable) { Report.log("Offline load failed: $e"); ov.message("Offline models failed: ${e.message}", 8000) }
                        }.start()
                        else throw IllegalStateException("Cloud failed and offline models are not downloaded")
                    }
                    offline.get()?.feed(buf, n, loud)
                }

                val now = SystemClock.elapsedRealtime()
                if (internal && !heardEver && !warned && now - start > 20000) {
                    warned = true
                    ov.message(t("No phone audio captured. Nothing is playing, or this app blocks audio capture.", "لا يوجد صوت من الهاتف. إما لا شيء يعمل أو أن التطبيق يمنع التقاط صوته."), 10000)
                }
                if (reads++ % 100 == 0) {
                    val sec = (now - start) / 1000
                    Status.set("Listening · ${if (c != null && !c.failed) "cloud" else "offline"} · %d:%02d".format(sec / 60, sec % 60))
                    if (reads % 3000 == 1) Report.log("t=${sec}s speech=${heard / rate}s skipped=${offline.get()?.dropped ?: 0} " +
                        "battery $level0%→${battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)}%")
                }
            }
        } catch (e: Throwable) {
            failed = true
            Report.log("Fatal: $e"); Status.set("Error: ${e.message}"); ov.message("Error: ${e.message}", 6000)
        } finally {
            alive = false
            try { cloud?.close() } catch (ignored: Exception) {}
            try { offline.get()?.close() } catch (ignored: Throwable) {}
            try { rec.stop() } catch (ignored: Exception) {}
            rec.release()
            Status.running = false
            ui.postDelayed({ stopSelf() }, if (failed) 6000L else 0L)   // let the error be read
        }
    }

    override fun onConfigurationChanged(c: android.content.res.Configuration) {
        super.onConfigurationChanged(c); overlay?.apply()
    }

    override fun onDestroy() {
        super.onDestroy()
        alive = false
        Status.running = false
        if (!Status.text.startsWith("Error") && !Status.text.startsWith("Could not")) Status.set("Stopped")
        overlay?.remove(); overlay = null
        try { projection?.stop() } catch (ignored: Exception) {}
        projection = null
    }
}
