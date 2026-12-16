package poc.subs

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*

/** Two screens: Home (one big button + languages) and Settings (everything else). English and Arabic UI. */
class MainActivity : Activity() {
    private lateinit var p: Prefs
    private var page = "home"
    private var pendingStart = false
    private var downloading = false
    private val busyPacks = HashSet<String>()

    private var bg = 0; private var card = 0; private var fg = 0; private var sub = 0; private var line = 0
    private val accent = 0xFF3B82F6.toInt(); private val danger = 0xFFE5484D.toInt()

    private var scroll: ScrollView? = null
    private var mainBtn: TextView? = null
    private var statusView: TextView? = null
    private var recentView: TextView? = null
    private var modelsView: TextView? = null
    private var preview: TextView? = null

    private fun t(en: String, ar: String) = Ui.t(en, ar)
    private fun toast(en: String, ar: String, long: Boolean = false) =
        Toast.makeText(this, t(en, ar), if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()
    private fun alive() = !isFinishing && !isDestroyed

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        CrashLog.install(this)
        p = Prefs(this); Ui.init(p)
        History.init(getExternalFilesDir(null)!!)
        render()
        LangPacks.refresh { runOnUiThread { if (alive()) render() } }
        CrashLog.pending()?.let { report ->
            AlertDialog.Builder(this).setTitle(t("The app closed unexpectedly last time", "التطبيق توقف بشكل غير متوقع في المرة السابقة"))
                .setMessage(t("Share the report so it can be fixed?", "هل تريد مشاركة التقرير لإصلاح المشكلة؟"))
                .setPositiveButton(t("Share", "مشاركة")) { _, _ -> share(report); CrashLog.clear() }
                .setNegativeButton(t("Dismiss", "تجاهل")) { _, _ -> CrashLog.clear() }.show()
        }
    }

    override fun onResume() {
        super.onResume()
        Status.onChange = { runOnUiThread { refreshState() } }
        History.onChange = { runOnUiThread { refreshRecent() } }
        refreshState(); refreshRecent()
        if (pendingStart && Settings.canDrawOverlays(this)) { pendingStart = false; proceedStart() }
    }

    override fun onPause() {
        super.onPause(); Status.onChange = null; History.onChange = null
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (page != "home") { page = "home"; render() } else super.onBackPressed()
    }

    // ---------- helpers ----------
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun rounded(color: Int, r: Int = 14) = GradientDrawable().apply { setColor(color); cornerRadius = dp(r).toFloat() }

    private fun label(text: String, size: Float = 15f, bold: Boolean = false, color: Int = fg) = TextView(this).apply {
        this.text = text; setTextSize(TypedValue.COMPLEX_UNIT_SP, size); setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun gap(v: Int = 8) = View(this).apply { layoutParams = LinearLayout.LayoutParams(1, dp(v)) }

    private fun section(title: String, build: LinearLayout.() -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; background = rounded(card, 16); setPadding(dp(16), dp(14), dp(16), dp(16))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) }
        if (title.isNotEmpty()) { addView(label(title, 13f, true, sub)); addView(gap(8)) }
        build()
    }

    private fun pill(text: String, selected: Boolean, on: () -> Unit) = TextView(this).apply {
        this.text = text; gravity = Gravity.CENTER; setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setTextColor(if (selected) Color.WHITE else fg)
        background = rounded(if (selected) accent else line, 20)
        setPadding(dp(14), dp(9), dp(14), dp(9)); setOnClickListener { on() }
    }

    /** A row of equal-width choices. */
    private fun <T> choices(items: List<Pair<String, T>>, sel: T, pick: (T) -> Unit) = LinearLayout(this).apply {
        for ((name, v) in items) addView(pill(name, v == sel) { pick(v); render() },
            LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(6) })
    }

    private fun switchRow(text: String, on: Boolean, change: (Boolean) -> Unit) = Switch(this).apply {
        this.text = text; setTextColor(fg); isChecked = on
        setOnCheckedChangeListener { _, v -> change(v); updatePreview() }
    }

    private fun spinner(items: List<Pair<String, String>>, selected: String, pick: (String) -> Unit): Spinner {
        val labels = items.map { if (it.first == "auto") t("Auto-detect", "تلقائي") else it.second }
        val ad = object : ArrayAdapter<String>(this, android.R.layout.simple_spinner_dropdown_item, labels) {
            override fun getView(pos: Int, v: View?, parent: ViewGroup): View =
                (super.getView(pos, v, parent) as TextView).apply { setTextColor(fg); setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f) }
            override fun getDropDownView(pos: Int, v: View?, parent: ViewGroup): View =
                (super.getDropDownView(pos, v, parent) as TextView).apply {
                    setTextColor(fg); setBackgroundColor(card); setPadding(dp(16), dp(14), dp(16), dp(14)) }
        }
        return Spinner(this).apply {
            adapter = ad; setPopupBackgroundDrawable(ColorDrawable(card))
            setSelection(items.indexOfFirst { it.first == selected }.coerceAtLeast(0))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(a: AdapterView<*>?, v: View?, pos: Int, id: Long) { pick(items[pos].first) }
                override fun onNothingSelected(a: AdapterView<*>?) {}
            }
        }
    }

    // ---------- pages ----------
    @Suppress("DEPRECATION")
    private fun render() {
        val d = p.dark
        bg = if (d) 0xFF0E1013.toInt() else 0xFFF3F4F6.toInt()
        card = if (d) 0xFF181B21.toInt() else Color.WHITE
        fg = if (d) 0xFFECEEF1.toInt() else 0xFF15171A.toInt()
        sub = if (d) 0xFF9AA0A8.toInt() else 0xFF636A73.toInt()
        line = if (d) 0xFF262A32.toInt() else 0xFFE6E8EC.toInt()
        window.statusBarColor = bg; window.navigationBarColor = bg

        val keepY = scroll?.scrollY ?: 0
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), dp(28)) }
        if (page == "home") home(box) else settings(box)
        scroll = ScrollView(this).apply {
            setBackgroundColor(bg); addView(box)
            layoutDirection = if (Ui.ar) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            setOnApplyWindowInsetsListener { v, ins ->
                v.setPadding(0, ins.systemWindowInsetTop, 0, ins.systemWindowInsetBottom); ins }
        }
        setContentView(scroll)
        scroll?.post { scroll?.scrollTo(0, if (page == "home") 0 else keepY) }
        refreshState(); refreshRecent(); updatePreview()
    }

    private fun home(box: LinearLayout) {
        box.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(label(t("Live Subtitles", "ترجمة فورية"), 22f, true), LinearLayout.LayoutParams(0, -2, 1f))
            addView(label(t("Settings", "الإعدادات"), 14f, false, accent).apply {
                setPadding(dp(10), dp(10), dp(4), dp(10)); setOnClickListener { page = "settings"; render() } })
        })
        box.addView(gap(14))

        box.addView(section("") {
            val row = LinearLayout(this@MainActivity).apply { gravity = Gravity.CENTER_VERTICAL }
            val col = { title: String, s: Spinner ->
                LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL
                    addView(label(title, 12f, false, sub)); addView(s) } }
            row.addView(col(t("Spoken", "لغة الكلام"), spinner(Langs.source, p.src) { p.src = it }), LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(label("⇄", 22f, false, accent).apply {
                setPadding(dp(12), dp(14), dp(12), 0)
                setOnClickListener {
                    if (p.src == "auto") toast("Choose a spoken language to swap", "اختر لغة الكلام أولاً للتبديل")
                    else { val s = p.src; p.src = p.tgt; p.tgt = s; render() }
                } })
            row.addView(col(t("Translate to", "الترجمة إلى"), spinner(Langs.target, p.tgt) { p.tgt = it }), LinearLayout.LayoutParams(0, -2, 1f))
            addView(row)
        })

        val btn = TextView(this).apply {
            gravity = Gravity.CENTER; setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setTypeface(typeface, Typeface.BOLD)
            setOnClickListener { if (Status.running) stopService(Intent(this@MainActivity, CaptureService::class.java)) else startFlow() }
        }
        mainBtn = btn
        box.addView(FrameLayout(this).apply {
            addView(btn, FrameLayout.LayoutParams(dp(150), dp(150), Gravity.CENTER))
            layoutParams = LinearLayout.LayoutParams(-1, dp(190))
        })
        val st = label("", 14f, false, sub).apply { gravity = Gravity.CENTER }
        statusView = st
        box.addView(st, LinearLayout.LayoutParams(-1, -2))
        box.addView(gap(12))

        box.addView(label(t("Translates only the sound playing on this phone. Voices around you are ignored.",
            "يترجم فقط الصوت الصادر من هذا الهاتف، ويتجاهل أي أصوات حولك."), 12f, false, sub).apply { gravity = Gravity.CENTER })
        if (p.micAllowed) {
            box.addView(gap(10))
            box.addView(LinearLayout(this).apply {
                gravity = Gravity.CENTER
                addView(pill(t("Phone audio", "صوت الهاتف"), p.mode != "mic") { p.mode = "internal"; render() },
                    LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) })
                addView(pill(t("Microphone", "الميكروفون"), p.mode == "mic") { p.mode = "mic"; render() })
            })
        }
        box.addView(gap(18))

        if (!ready()) box.addView(section("") {
            addView(label(t("One more step", "خطوة أخيرة"), 15f, true))
            addView(label(t("Add cloud keys, or download the speech model and your languages for offline use.",
                "أضف مفاتيح السحابة، أو حمّل نموذج الكلام ولغاتك للاستخدام بدون إنترنت."), 13f, false, sub))
            addView(gap(8))
            addView(pill(t("Open settings", "فتح الإعدادات"), true) { page = "settings"; render() })
        })

        box.addView(section(t("Recent", "الأخيرة")) {
            val rv = label("", 14f); recentView = rv; addView(rv)
            addView(gap(8))
            addView(label(t("See all", "عرض الكل"), 13f, false, accent).apply { setOnClickListener { showHistory() } })
        })
    }

    private fun settings(box: LinearLayout) {
        box.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(label(t("‹ Back", "› رجوع"), 15f, false, accent).apply {
                setPadding(0, dp(10), dp(14), dp(10)); setOnClickListener { page = "home"; render() } })
            addView(label(t("Settings", "الإعدادات"), 20f, true))
        })
        box.addView(gap(10))

        box.addView(section(t("Subtitle style", "شكل الترجمة")) {
            val pv = label("Sample subtitle  ·  نص تجريبي", 22f).apply { gravity = Gravity.CENTER; setPadding(dp(14), dp(14), dp(14), dp(14)) }
            preview = pv; addView(pv); addView(gap(12))
            addView(label(t("Size", "الحجم"), 12f, false, sub))
            addView(choices(listOf("S" to 18, "M" to 22, "L" to 28, "XL" to 34), p.fontSp) { p.fontSp = it })
            addView(gap(10)); addView(label(t("Background", "الخلفية"), 12f, false, sub))
            addView(choices(listOf(t("Clear", "شفاف") to 25, t("Soft", "ناعم") to 60, t("Solid", "معتم") to 88), p.bgAlpha) { p.bgAlpha = it })
            addView(gap(10)); addView(label(t("Text color", "لون النص"), 12f, false, sub))
            addView(choices(listOf(t("White", "أبيض") to Color.WHITE, t("Yellow", "أصفر") to 0xFFFFE066.toInt(),
                t("Cyan", "سماوي") to 0xFF7EE8FA.toInt()), p.color) { p.color = it })
            addView(gap(10)); addView(label(t("Position (or just drag the subtitles)", "الموضع (أو اسحب الترجمة بإصبعك)"), 12f, false, sub))
            val pos = when { p.yPct < 25 -> 6; p.yPct < 62 -> 45; else -> 80 }
            addView(choices(listOf(t("Top", "أعلى") to 6, t("Middle", "وسط") to 45, t("Bottom", "أسفل") to 80), pos) { p.setPosition(0, it) })
            addView(gap(10))
            addView(switchRow(t("Show original text under translation", "إظهار النص الأصلي تحت الترجمة"), p.showSource) { p.showSource = it })
            addView(switchRow(t("Lock (touches pass through to the video)", "قفل (اللمس يمرّ إلى الفيديو)"), p.lock) { p.lock = it })
        })

        box.addView(section(t("Speed", "السرعة")) {
            addView(label(t("Engine", "المحرّك"), 12f, false, sub))
            addView(choices(listOf(t("Auto", "تلقائي") to "auto", t("Cloud", "سحابي") to "cloud", t("Offline", "أوفلاين") to "offline"), p.engine) { p.engine = it })
            addView(gap(10))
            fun key(hint: String, value: String, save: (String) -> Unit) = EditText(this@MainActivity).apply {
                this.hint = hint; setText(value); setTextColor(fg); setHintTextColor(sub); setSingleLine()
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                addTextChangedListener(object : TextWatcher {
                    override fun afterTextChanged(e: Editable?) { save(e?.toString() ?: "") }
                    override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                    override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                })
            }
            addView(key("Deepgram API key", p.dgKey) { p.dgKey = it })
            addView(key(t("Google Translate API key (optional)", "مفتاح Google Translate (اختياري)"), p.gtKey) { p.gtKey = it })
            addView(gap(6))
            addView(label(t("Fast and free: only the Deepgram key is needed (free credit, no card). Translation then runs on the phone " +
                "with your downloaded language packs. A Google key is optional and paid. Arabic and Turkish as the spoken language " +
                "are not supported by cloud recognition and use the offline engine.",
                "سريع ومجاني: تحتاج فقط مفتاح Deepgram (رصيد مجاني بدون كارت). الترجمة تتم على الهاتف بحزم اللغات التي حمّلتها. " +
                "مفتاح Google اختياري وبمقابل. العربية والتركية كلغة كلام غير مدعومتين في السحابة وتستخدمان المحرّك الأوفلاين."), 12f, false, sub))
        })

        box.addView(section(t("Offline use (no internet)", "الاستخدام بدون إنترنت")) {
            addView(label(t("1. Speech recognition (one download, all languages)", "١. التعرف على الكلام (تحميلة واحدة لكل اللغات)"), 13f, true, fg))
            val mv = label("", 13f, false, sub); modelsView = mv; addView(mv); addView(gap(6))
            addView(pill(t("Download speech model", "تحميل نموذج الكلام"), true) { download() })
            refreshModels()
            addView(gap(14))
            addView(label(t("2. Translation languages (about 30 MB each)", "٢. لغات الترجمة (حوالي 30 ميجا لكل لغة)"), 13f, true, fg))
            addView(label(t("Download every language you will translate from or to. Then everything works with no internet.",
                "حمّل كل لغة ستترجم منها أو إليها. بعدها يعمل كل شيء بدون إنترنت."), 12f, false, sub))
            addView(gap(8))
            for ((code, name) in Langs.target) addView(packRow(code, name))
            addView(gap(6))
            addView(pill(t("Download all four main: EN · DE · AR · FR", "تحميل الأربع الأساسية: EN · DE · AR · FR"), false) {
                for (c in listOf("en", "de", "ar", "fr")) if (!LangPacks.has(c)) downloadPack(c)
            })
        })

        box.addView(section(t("Advanced", "متقدم")) {
            addView(switchRow(t("Live preview while speaking (offline, uses more battery)",
                "معاينة حية أثناء الكلام (أوفلاين، تستهلك بطارية أكثر)"), p.livePreview) { p.livePreview = it })
            addView(switchRow(t("Allow microphone mode (also hears people around you)",
                "السماح بوضع الميكروفون (يسمع من حولك أيضاً)"), p.micAllowed) {
                p.micAllowed = it; if (!it) p.mode = "internal"; render() })
        })

        box.addView(section(t("Appearance", "المظهر")) {
            addView(switchRow(t("Dark mode", "الوضع الداكن"), p.dark) { p.dark = it; render() })
            addView(gap(8)); addView(label("Language / اللغة", 12f, false, sub))
            addView(choices(listOf(t("Auto", "تلقائي") to "auto", "English" to "en", "العربية" to "ar"), p.uiLang) { p.uiLang = it; Ui.init(p) })
        })

        box.addView(section(t("Permissions", "الأذونات")) {
            addView(label(t(
                "Display over other apps: draws the subtitles above videos.\n" +
                "Audio (microphone) permission: required by Android for any audio capture, including device audio.\n" +
                "Screen-capture dialog: Android's only way to let an app hear other apps. No picture is recorded.\n" +
                "Notifications: shows the running service with a Stop button.\n" +
                "Internet: model download and cloud mode only.\n\n" +
                "Some apps (for example Netflix) forbid audio capture, so there is nothing to translate from them.",
                "الظهور فوق التطبيقات: لرسم الترجمة فوق الفيديو.\n" +
                "إذن الصوت (الميكروفون): يشترطه أندرويد لأي التقاط للصوت، بما فيه صوت الجهاز.\n" +
                "نافذة التقاط الشاشة: الطريقة الوحيدة التي يسمح بها أندرويد لسماع تطبيقات أخرى. لا يتم تسجيل أي صورة.\n" +
                "الإشعارات: لإظهار الخدمة العاملة مع زر إيقاف.\n" +
                "الإنترنت: لتحميل النماذج ولوضع السحابة فقط.\n\n" +
                "بعض التطبيقات (مثل Netflix) تمنع التقاط الصوت، فلا يوجد صوت لترجمته منها."), 13f, false, sub))
            addView(gap(10))
            addView(pill(t("Run self-test", "فحص التطبيق"), true) { selfTest() })
            addView(gap(8))
            addView(pill(t("Share diagnostics", "مشاركة التقرير"), false) {
                share(Build.MODEL + ", Android " + Build.VERSION.RELEASE + "\n" + Report.all()) })
        })
    }

    private fun packRow(code: String, name: String) = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(4), 0, dp(4))
        val has = LangPacks.has(code); val busy = code in busyPacks
        addView(label(name, 14f), LinearLayout.LayoutParams(0, -2, 1f))
        addView(label(if (busy) t("Downloading…", "جارٍ التحميل…") else if (has) t("Ready ✓", "جاهز ✓") else t("Not downloaded", "غير محمّل"),
            12f, false, sub).apply { setPadding(dp(10), 0, dp(10), 0) })
        if (!busy) addView(pill(if (has) t("Delete", "حذف") else t("Download", "تحميل"), !has) {
            if (has) LangPacks.delete(code) { runOnUiThread { if (alive() && page == "settings") render() } } else downloadPack(code)
        })
    }

    private fun downloadPack(code: String) {
        if (code in busyPacks) return
        busyPacks.add(code); render()
        LangPacks.download(code) { err ->
            runOnUiThread {
                busyPacks.remove(code)
                if (!alive()) return@runOnUiThread
                if (err != null) Toast.makeText(this, "${Langs.label(code)}: $err (" + t("internet needed", "يلزم إنترنت") + ")", Toast.LENGTH_LONG).show()
                if (page == "settings") render()
            }
        }
    }

    /** Languages the offline engine needs but which are not on the device. */
    private fun missingPacks(): List<String> {
        val need = HashSet<String>()
        if (p.src != p.tgt) { need.add(p.tgt); if (p.src != "auto") need.add(p.src) }
        return need.filter { !LangPacks.has(it) }
    }

    // ---------- state ----------
    private fun ready() = Cloud.usable(p, this) || (Models.ready(getExternalFilesDir(null)!!) && missingPacks().isEmpty())

    private fun refreshState() {
        val on = Status.running
        mainBtn?.apply {
            text = if (on) t("Stop", "إيقاف") else t("Start", "ابدأ")
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(if (on) danger else accent) }
        }
        statusView?.text = when {
            Status.text == "Idle" || Status.text == "Stopped" -> t("Ready", "جاهز")
            else -> Status.text
        }
    }

    private fun refreshRecent() {
        val items = History.latest(3)
        recentView?.text = if (items.isEmpty()) t("Translations will appear here.", "ستظهر الترجمات هنا.") else
            items.joinToString("\n\n") { it.dst }
    }

    private fun updatePreview() {
        val v = preview ?: return
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, p.fontSp.toFloat()); v.setTextColor(p.color)
        v.background = rounded(Color.argb(p.bgAlpha * 255 / 100, 8, 8, 12), 12)
        v.setShadowLayer(dp(2).toFloat(), 0f, 1f, Color.BLACK)
        v.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun refreshModels() {
        modelsView?.text = if (Models.ready(getExternalFilesDir(null)!!)) t("Ready ✓", "جاهز ✓")
        else t("Not downloaded (a few hundred MB, use Wi-Fi).", "غير محمّل (بضع مئات الميجا، استخدم Wi-Fi).")
    }

    private fun showHistory() {
        val items = History.latest(100)
        val tv = TextView(this).apply {
            text = if (items.isEmpty()) t("Nothing yet.", "لا شيء بعد.") else items.joinToString("\n\n") { "${it.dst}\n${it.src}" }
            setPadding(dp(20), dp(10), dp(20), dp(10)); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        }
        AlertDialog.Builder(this).setTitle(t("History", "السجل")).setView(ScrollView(this).apply { addView(tv) })
            .setPositiveButton(t("Share", "مشاركة")) { _, _ -> share(History.export().ifEmpty { "-" }) }
            .setNeutralButton(t("Clear", "مسح")) { _, _ -> History.clear(); refreshRecent() }
            .setNegativeButton(t("Close", "إغلاق"), null).show()
    }

    private fun share(text: String) = startActivity(Intent.createChooser(
        Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), t("Share", "مشاركة")))

    private fun selfTest() {
        val dlg = AlertDialog.Builder(this).setTitle(t("Self-test", "فحص التطبيق"))
            .setMessage(t("Checking…", "جارٍ الفحص…")).setNegativeButton(t("Close", "إغلاق"), null).show()
        Thread {
            val result = try { Diagnostics.run(this, p) } catch (e: Throwable) { "Self-test crashed: $e" }
            Report.log("Self-test:\n$result")
            runOnUiThread {
                if (!alive()) return@runOnUiThread
                dlg.setMessage(result)
                dlg.setButton(AlertDialog.BUTTON_POSITIVE, t("Share", "مشاركة")) { _, _ -> share(result) }
            }
        }.start()
    }

    private fun download() {
        if (downloading) return
        val dir = getExternalFilesDir(null)!!
        downloading = true
        Thread {
            try {
                Models.download(dir) { m -> runOnUiThread { modelsView?.text = m } }
                runOnUiThread { downloading = false; if (alive()) { refreshModels(); refreshState() } }
            } catch (e: Exception) {
                runOnUiThread { downloading = false
                    modelsView?.text = t("Download interrupted. Tap again to continue where it stopped. (${e.message})",
                        "انقطع التحميل. اضغط مرة أخرى للمتابعة من حيث توقف. (${e.message})") }
            }
        }.start()
    }

    // ---------- start flow ----------
    private fun explain(title: String, msg: String, ok: String, go: () -> Unit) =
        AlertDialog.Builder(this).setTitle(title).setMessage(msg)
            .setPositiveButton(ok) { _, _ -> go() }.setNegativeButton(t("Cancel", "إلغاء"), null).show()

    private fun startFlow() {
        val cloudOk = Cloud.usable(p, this)
        if (p.engine == "cloud" && !cloudOk) {
            toast("Cloud needs the Deepgram key, internet, and a spoken language it supports (not Arabic/Turkish)",
                "السحابي يحتاج مفتاح Deepgram وإنترنت ولغة كلام يدعمها (ليس العربية أو التركية)", true); return
        }
        if (!cloudOk && !Models.ready(getExternalFilesDir(null)!!)) {
            toast("Download the speech model first (Settings → Offline use)",
                "حمّل نموذج الكلام أولاً (الإعدادات ← الاستخدام بدون إنترنت)", true); return
        }
        if (!cloudOk) {
            val miss = missingPacks()
            if (miss.isNotEmpty()) {
                AlertDialog.Builder(this).setTitle(t("Language packs missing", "حزم اللغات ناقصة"))
                    .setMessage(t("For offline translation, download: ", "للترجمة بدون إنترنت، حمّل: ") +
                        miss.joinToString { Langs.label(it) } +
                        t(".\nOtherwise only the original text will be shown.", ".\nوإلا سيظهر النص الأصلي فقط."))
                    .setPositiveButton(t("Open settings", "فتح الإعدادات")) { _, _ -> page = "settings"; render() }
                    .setNegativeButton(t("Continue anyway", "المتابعة على أي حال")) { _, _ -> proceedStart() }.show()
                return
            }
        }
        proceedStart()
    }

    private fun proceedStart() {
        if (!Settings.canDrawOverlays(this)) {
            explain(t("Display over other apps", "الظهور فوق التطبيقات"),
                t("Subtitles are drawn in a small window above other apps, including full-screen video. " +
                    "Switch it on for Live Subtitles on the next screen, then come back.",
                    "تُرسم الترجمة في نافذة صغيرة فوق التطبيقات الأخرى بما فيها الفيديو بملء الشاشة. " +
                    "فعّلها للتطبيق في الشاشة التالية ثم ارجع."), t("Open settings", "فتح الإعدادات")) {
                pendingStart = true
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            }
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            explain(t("Audio permission", "إذن الصوت"),
                t("Android requires this permission for every kind of audio capture, including the sound playing on " +
                    "your device. In Phone audio mode the microphone itself is not used.",
                    "يشترط أندرويد هذا الإذن لأي التقاط للصوت، بما فيه الصوت الصادر من جهازك. " +
                    "في وضع صوت الهاتف لا يُستخدم الميكروفون نفسه."), t("Continue", "متابعة")) {
                val need = mutableListOf(Manifest.permission.RECORD_AUDIO)
                if (Build.VERSION.SDK_INT >= 33) need.add(Manifest.permission.POST_NOTIFICATIONS)
                requestPermissions(need.toTypedArray(), 1)
            }
            return
        }
        if (p.micAllowed && p.mode == "mic") {
            startForegroundService(Intent(this, CaptureService::class.java).putExtra("mode", "mic"))
        } else if (!p.capExplained) {
            explain(t("Screen capture dialog", "نافذة التقاط الشاشة"),
                t("Android will now ask to record or cast your screen. That is the only way it lets an app hear other " +
                    "apps' audio. Live Subtitles uses the audio only and never records the picture.",
                    "سيسألك أندرويد الآن عن تسجيل الشاشة أو بثّها. هذه هي الطريقة الوحيدة التي يسمح بها لتطبيق بسماع " +
                    "صوت التطبيقات الأخرى. التطبيق يستخدم الصوت فقط ولا يسجّل الصورة أبداً."), t("Continue", "متابعة")) {
                p.capExplained = true; askCapture() }
        } else askCapture()
    }

    private fun askCapture() {
        val pm = getSystemService(MediaProjectionManager::class.java)
        val ask = if (Build.VERSION.SDK_INT >= 34)
            pm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        else pm.createScreenCaptureIntent()
        startActivityForResult(ask, 2)
    }

    override fun onRequestPermissionsResult(req: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(req, perms, res)
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) proceedStart()
        else toast("Audio permission is required", "إذن الصوت مطلوب", true)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        if (req != 2) return
        if (res == RESULT_OK && data != null) {
            startForegroundService(Intent(this, CaptureService::class.java)
                .putExtra("mode", "internal").putExtra("code", res).putExtra("data", data))
        } else {
            val b = AlertDialog.Builder(this).setTitle(t("Phone audio not allowed", "لم يُسمح بصوت الهاتف"))
                .setMessage(t("Without the screen-capture permission the app cannot hear the sound playing on your phone. " +
                    "Press Start and allow it. (The picture is never recorded.)",
                    "بدون إذن التقاط الشاشة لا يستطيع التطبيق سماع الصوت الصادر من هاتفك. " +
                    "اضغط ابدأ ثم اسمح به. (لا يتم تسجيل الصورة أبداً.)"))
                .setNegativeButton(t("Close", "إغلاق"), null)
            if (p.micAllowed) b.setPositiveButton(t("Use microphone", "استخدام الميكروفون")) { _, _ -> p.mode = "mic"; render(); startFlow() }
            else b.setPositiveButton(t("Try again", "حاول مرة أخرى")) { _, _ -> startFlow() }
            b.show()
        }
    }
}
