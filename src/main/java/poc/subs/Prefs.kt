package poc.subs

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Color

/** All user settings. The overlay listens to [sp] so changes apply live. */
class Prefs(ctx: Context) {
    val sp: SharedPreferences = ctx.applicationContext.getSharedPreferences("subs", Context.MODE_PRIVATE)
    private val systemDark = (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
        Configuration.UI_MODE_NIGHT_YES

    private fun s(k: String, d: String) = sp.getString(k, d) ?: d
    private fun putS(k: String, v: String) = sp.edit().putString(k, v).apply()
    private fun i(k: String, d: Int) = sp.getInt(k, d)
    private fun putI(k: String, v: Int) = sp.edit().putInt(k, v).apply()
    private fun b(k: String, d: Boolean) = sp.getBoolean(k, d)
    private fun putB(k: String, v: Boolean) = sp.edit().putBoolean(k, v).apply()

    var src: String
        get() = s("src", "auto")
        set(v) = putS("src", v)
    var tgt: String
        get() = s("tgt", "ar")
        set(v) = putS("tgt", v)
    var mode: String
        get() = s("mode", "internal")
        set(v) = putS("mode", v)     // internal | mic
    var engine: String
        get() = s("engine", "auto")
        set(v) = putS("engine", v)   // auto | cloud | offline
    var dgKey: String
        get() = s("dgKey", "")
        set(v) = putS("dgKey", v.trim())   // Deepgram (speech)
    var gtKey: String
        get() = s("gtKey", "")
        set(v) = putS("gtKey", v.trim())   // Google Translate
    var micAllowed: Boolean
        get() = b("micAllowed", false)
        set(v) = putB("micAllowed", v)   // off: device audio only
    var livePreview: Boolean
        get() = b("live", true)
        set(v) = putB("live", v)             // offline partial results
    var uiLang: String
        get() = s("uiLang", "auto")
        set(v) = putS("uiLang", v)              // auto | en | ar
    var fontSp: Int
        get() = i("font", 22)
        set(v) = putI("font", v)
    var color: Int
        get() = i("color", Color.WHITE)
        set(v) = putI("color", v)
    var bgAlpha: Int
        get() = i("bg", 70)
        set(v) = putI("bg", v)                 // 0..100
    var holdSec: Int
        get() = i("hold", 5)
        set(v) = putI("hold", v)
    var yPct: Int
        get() = i("y", 78)
        set(v) = putI("y", v)                      // % of screen height
    var xOff: Int
        get() = i("x", 0)
        set(v) = putI("x", v)                       // px from centre
    var showSource: Boolean
        get() = b("showSrc", false)
        set(v) = putB("showSrc", v)
    var lock: Boolean
        get() = b("lock", false)
        set(v) = putB("lock", v)         // touches pass through
    var dark: Boolean
        get() = b("dark", systemDark)
        set(v) = putB("dark", v)
    var capExplained: Boolean
        get() = b("capExplained", false)
        set(v) = putB("capExplained", v)

    fun setPosition(x: Int, y: Int) { sp.edit().putInt("x", x).putInt("y", y).apply() }
}
