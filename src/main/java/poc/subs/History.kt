package poc.subs

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object Status {
    @Volatile var running = false
    @Volatile var text = "Idle"
    @Volatile var onChange: (() -> Unit)? = null
    fun set(t: String) { text = t; onChange?.invoke() }
}

/** Diagnostics log, capped so it cannot grow forever. */
object Report {
    private val sb = StringBuilder()
    @Synchronized fun log(s: String) {
        sb.append(s).append('\n')
        if (sb.length > 40_000) sb.delete(0, sb.length - 30_000)
    }
    @Synchronized fun all() = sb.toString()
}

object History {
    class Entry(val time: Long, val lang: String, val src: String, val dst: String)
    private val list = ArrayList<Entry>()
    private var file: File? = null
    @Volatile var onChange: (() -> Unit)? = null

    @Synchronized fun init(dir: File) {
        if (file != null) return
        val f = File(dir, "history.tsv"); file = f
        if (f.exists()) f.readLines().takeLast(200).forEach {
            val p = it.split('\t', limit = 4)
            if (p.size == 4) list.add(Entry(p[0].toLongOrNull() ?: 0L, p[1], p[2], p[3]))
        }
    }

    private fun clean(t: String) = t.replace('\t', ' ').replace('\n', ' ')

    fun add(lang: String, src: String, dst: String) {
        synchronized(this) {
            val e = Entry(System.currentTimeMillis(), lang, clean(src), clean(dst))
            list.add(e); if (list.size > 200) list.removeAt(0)
            try { file?.appendText("${e.time}\t${e.lang}\t${e.src}\t${e.dst}\n") } catch (ignored: Exception) {}
        }
        onChange?.invoke()
    }

    @Synchronized fun latest(n: Int): List<Entry> = list.takeLast(n).reversed()

    @Synchronized fun clear() { list.clear(); try { file?.delete() } catch (ignored: Exception) {} }

    @Synchronized fun export(): String {
        val f = SimpleDateFormat("HH:mm:ss", Locale.US)
        return list.joinToString("\n") { "[${f.format(Date(it.time))}] ${it.lang}\n  ${it.src}\n  ${it.dst}" }
    }
}
