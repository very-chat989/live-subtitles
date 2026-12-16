package poc.subs

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.StaticLayout
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Floating caption window, styled like broadcast captions: translation large on top,
 * original smaller and dimmer underneath, on a soft rounded dark panel of fixed width
 * (so it does not jump around while the text grows). Main thread only for attach/remove.
 */
class SubtitleOverlay(ctx: Context, private val p: Prefs) {
    private val app = ctx.applicationContext
    private val wm = app.getSystemService(WindowManager::class.java)
    private val ui = Handler(Looper.getMainLooper())
    private val density = app.resources.displayMetrics.density
    private var attached = false

    private val mainView = TextView(app).apply {
        gravity = Gravity.CENTER; maxLines = 2; ellipsize = TextUtils.TruncateAt.END
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); setLineSpacing(0f, 1.12f)
    }
    private val srcView = TextView(app).apply {
        gravity = Gravity.CENTER; maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        typeface = Typeface.create("sans-serif", Typeface.NORMAL); visibility = View.GONE
    }
    private val box = LinearLayout(app).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; visibility = View.GONE
        addView(mainView, LinearLayout.LayoutParams(-1, -2))
        addView(srcView, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (4 * density).toInt() })
    }
    private val lp = WindowManager.LayoutParams(
        (app.resources.displayMetrics.widthPixels * 0.88f).toInt(), WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, flags(), PixelFormat.TRANSLUCENT
    ).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL }

    private val hide = Runnable {
        box.animate().alpha(0f).setDuration(220).withEndAction { box.visibility = View.GONE }.start()
    }
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> apply() }

    private fun screenH() = app.resources.displayMetrics.heightPixels
    private fun screenW() = app.resources.displayMetrics.widthPixels

    private fun flags(): Int {
        var f = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        if (p.lock) f = f or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        return f
    }

    fun attach() {
        if (attached) return
        installDrag(); apply()
        wm.addView(box, lp)
        attached = true
        p.sp.registerOnSharedPreferenceChangeListener(listener)
    }

    fun apply() {
        mainView.setTextSize(TypedValue.COMPLEX_UNIT_SP, p.fontSp.toFloat())
        srcView.setTextSize(TypedValue.COMPLEX_UNIT_SP, (p.fontSp * 0.62f).coerceAtLeast(12f))
        mainView.setTextColor(p.color)
        srcView.setTextColor(Color.argb(190, 255, 255, 255))
        for (t in listOf(mainView, srcView)) {
            t.textDirection = View.TEXT_DIRECTION_ANY_RTL
            t.setShadowLayer(3f * density, 0f, 1f * density, Color.argb(160, 0, 0, 0))
        }
        val h = (16 * density).toInt(); val v = (10 * density).toInt()
        box.setPadding(h, v, h, v)
        box.background = GradientDrawable().apply {
            setColor(Color.argb(p.bgAlpha * 255 / 100, 8, 8, 12)); cornerRadius = 12 * density
        }
        lp.width = (screenW() * 0.88f).toInt()
        lp.flags = flags(); lp.x = p.xOff; lp.y = p.yPct * screenH() / 100
        if (attached) try { wm.updateViewLayout(box, lp) } catch (ignored: Exception) {}
    }

    private fun installDrag() {
        var sx = 0f; var sy = 0f; var ox = 0; var oy = 0
        box.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; ox = lp.x; oy = lp.y }
                MotionEvent.ACTION_MOVE -> {
                    lp.x = ox + (e.rawX - sx).toInt(); lp.y = oy + (e.rawY - sy).toInt()
                    try { wm.updateViewLayout(box, lp) } catch (ignored: Exception) {}
                }
                MotionEvent.ACTION_UP -> p.setPosition(lp.x, (lp.y * 100 / screenH()).coerceIn(0, 95))
            }
            true
        }
    }

    /** Keeps only the LAST [lines] lines of [text] as laid out in [tv], so old words scroll away as new ones arrive. */
    private fun tail(text: String, tv: TextView, lines: Int): String {
        if (text.isEmpty()) return text
        val width = (lp.width - box.paddingLeft - box.paddingRight).coerceAtLeast(200)
        return try {
            val layout = StaticLayout.Builder.obtain(text, 0, text.length, tv.paint, width).build()
            if (layout.lineCount <= lines) text
            else text.substring(layout.getLineStart(layout.lineCount - lines)).trimStart()
        } catch (ignored: Exception) { text }
    }

    private fun holdFor(text: String) = maxOf(p.holdSec * 1000L, text.length * 70L)

    /** [translated] == null: translation still running, so show the original, dimmed. */
    fun show(source: String, translated: String?) {
        ui.post {
            if (!attached) return@post
            if (translated == null) {
                mainView.maxLines = 2; mainView.text = tail(source, mainView, 2); mainView.alpha = 0.65f; srcView.visibility = View.GONE
            } else {
                mainView.maxLines = 2; mainView.text = tail(translated, mainView, 2); mainView.alpha = 1f
                if (p.showSource && source != translated) { srcView.text = tail(source, srcView, 1); srcView.visibility = View.VISIBLE }
                else srcView.visibility = View.GONE
            }
            reveal(holdFor(translated ?: source) + if (translated == null) 4000 else 0)
        }
    }

    fun message(text: String, ms: Long = 4000) {
        ui.post {
            if (!attached) return@post
            mainView.maxLines = 3; mainView.text = text; mainView.alpha = 0.9f; srcView.visibility = View.GONE
            reveal(ms)
        }
    }

    private fun reveal(ms: Long) {
        ui.removeCallbacks(hide)
        box.animate().cancel()
        if (box.visibility != View.VISIBLE) {
            box.alpha = 0f; box.visibility = View.VISIBLE
            box.animate().alpha(1f).setDuration(120).start()
        } else box.alpha = 1f
        ui.postDelayed(hide, ms)
    }

    fun remove() {
        ui.removeCallbacksAndMessages(null)
        box.animate().cancel()
        if (!attached) return
        attached = false
        p.sp.unregisterOnSharedPreferenceChangeListener(listener)
        try { wm.removeView(box) } catch (ignored: Exception) {}
    }
}
