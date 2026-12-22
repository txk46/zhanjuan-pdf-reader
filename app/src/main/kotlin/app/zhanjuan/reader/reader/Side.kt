package app.zhanjuan.reader.reader

import android.os.Process
import app.zhanjuan.reader.App
import app.zhanjuan.reader.Logs
import app.zhanjuan.reader.data.BookRow
import app.zhanjuan.reader.data.Pinyin
import app.zhanjuan.reader.data.Thumbs
import app.zhanjuan.reader.pdf.Guard
import app.zhanjuan.reader.pdf.Pdf
import app.zhanjuan.core.TocEntry
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File

/** 阅读时的零碎后台活：读目录、出小图、全文搜索。自己另开一份文件，不耽误翻页。 */
class Side(private val row: BookRow, private val password: String, @Volatile private var turn: Int, private val news: () -> Unit) {
    /** 搜到的一处。[text] 是前后文，[from, to) 是命中的部分；[a, b) 是在那一页文字里的位置。 */
    class Found(@JvmField val page: Int, @JvmField val a: Int, @JvmField val b: Int, @JvmField val x: Float, @JvmField val y: Float, @JvmField val text: String, @JvmField val from: Int, @JvmField val to: Int)

    private val lock = Object()
    @Volatile private var closed = false
    private val thumbs = ArrayList<Long>()          // 后要的先做，眼前的格子总是最后要的
    private var outline: ((List<TocEntry>) -> Unit)? = null
    private var query: Query? = null
    private class Query(val q: String, val done: (List<Found>, Int, Boolean) -> Unit) { @Volatile var stop = false }

    init { Thread({ Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND); run() }, "side").start() }

    fun outline(f: (List<TocEntry>) -> Unit) = synchronized(lock) { outline = f; lock.notifyAll() }
    fun thumb(page: Int, kind: Int) = synchronized(lock) { val k = (kind.toLong() shl 32) or page.toLong(); thumbs.remove(k); thumbs.add(k); while (thumbs.size > 48) thumbs.removeAt(0); lock.notifyAll() }
    fun turn(t: Int) { turn = t; synchronized(lock) { thumbs.clear() } }
    fun search(q: String, done: (List<Found>, Int, Boolean) -> Unit) = synchronized(lock) { query?.stop = true; query = Query(q.trim().lowercase(), done); lock.notifyAll() }
    fun stopSearch() = synchronized(lock) { query?.stop = true; query = null }
    fun close() = synchronized(lock) { closed = true; query?.stop = true; lock.notifyAll() }

    private fun run() {
        Guard.use(row.id); var pdf: Pdf? = null
        try {
            pdf = Pdf.open(row.path, password, turn)
            while (!closed) {
                var o: ((List<TocEntry>) -> Unit)? = null; var t = -1L; var s: Query? = null
                synchronized(lock) {
                    while (!closed && outline == null && thumbs.isEmpty() && query == null) lock.wait()
                    if (outline != null) { o = outline; outline = null } else if (thumbs.isNotEmpty()) t = thumbs.removeAt(thumbs.size - 1) else { s = query; query = null }
                }
                if (closed) break
                if (o != null) { val t0 = System.nanoTime(); val l = pdf.outline(); if (l.isNotEmpty()) Logs.i("目录 ${row.id}：${l.size} 条，${(System.nanoTime() - t0) / 1_000_000}ms"); o!!(l) }
                else if (t >= 0) small(pdf, (t and 0x7FFFFFFF).toInt(), (t shr 32).toInt())
                else s?.let { find(pdf, it) }
            }
        } catch (e: Throwable) { Logs.e("后台处理 ${row.id} 出错", e) } finally { try { pdf?.close() } catch (_: Throwable) {}; if (!closed || row.id > 0) App.bg { Thumbs.sweep(row.id) } }
    }

    private fun small(pdf: Pdf, p: Int, kind: Int) {
        if (p !in 0 until pdf.count || Guard.isBad(row.id, p)) return
        try {
            if (Thumbs.load(row.id, kind, p) == null) { if (kind / 2 * 90 != turn) return; pdf.rotate(turn); Thumbs.put(row.id, kind, p, pdf.small(p, Thumbs.H) ?: return) }
            news()
        } catch (e: RuntimeException) { Logs.i("${row.id} 第 ${p + 1} 页小图失败 ${e.message}") }
    }

    // ---------- 搜索 ----------

    /** 每页的文字，读过一遍就留着。 */
    private var texts: Array<String?>? = null
    private val store get() = File(App.ctx.cacheDir, "text/${row.id}.bin")
    private fun load(n: Int): Array<String?> {
        val a = arrayOfNulls<String>(n); val f = store
        if (f.exists()) try { DataInputStream(f.inputStream().buffered(1 shl 16)).use { d -> if (d.readInt() == n) for (i in 0 until n) { val k = d.readInt(); val b = ByteArray(k); d.readFully(b); a[i] = norm(String(b)) } } } catch (_: java.io.IOException) { a.fill(null) }
        return a
    }
    private fun save(a: Array<String?>) { try { store.parentFile!!.mkdirs(); val t = File(store.path + ".tmp"); DataOutputStream(t.outputStream().buffered(1 shl 16)).use { d -> d.writeInt(a.size); for (s in a) { val b = (s ?: "").toByteArray(); d.writeInt(b.size); d.write(b) } }; t.renameTo(store) } catch (_: java.io.IOException) {} }

    /**
     * PDF 里取出的字有时是长得一样的“兼容字”：康熙部首、兼容汉字、全角字母。
     * 换成通用的写法再搜，一个对一个地换，位置不变。
     */
    private fun norm(x: String): String {
        var sb: StringBuilder? = null
        for (i in x.indices) {
            val c = x[i].code
            if (c in 0x2E80..0x2FDF || c in 0xF900..0xFAFF || c in 0xFF01..0xFF5E) {
                val n = java.text.Normalizer.normalize(x[i].toString(), java.text.Normalizer.Form.NFKC)
                if (n.length == 1 && n[0] != x[i]) { if (sb == null) sb = StringBuilder(x); sb.setCharAt(i, n[0]) }
            }
        }
        return sb?.toString() ?: x
    }

    private fun find(pdf: Pdf, s: Query) {
        val n = pdf.count; val t = texts ?: load(n).also { texts = it }; val out = ArrayList<Found>(); var last = System.nanoTime(); var fresh = false; var chars = 0L
        if (s.q.isEmpty()) return
        fun tell(p: Int, end: Boolean) { val l = ArrayList(out); App.ui { if (!s.stop && !closed) s.done(l, p, end) } }
        for (p in 0 until n) {
            if (s.stop || closed) return
            // 翻页和小图更要紧，搜索中途让一让
            while (synchronized(lock) { thumbs.isNotEmpty() } && !closed) { val k = synchronized(lock) { thumbs.removeAt(thumbs.size - 1) }; small(pdf, (k and 0x7FFFFFFF).toInt(), (k shr 32).toInt()) }
            val x = t[p] ?: (if (Guard.isBad(row.id, p)) "" else try { norm(String(pdf.text(p).text)) } catch (_: RuntimeException) { "" }).also { t[p] = it; fresh = true }
            chars += x.length
            if (x.isNotEmpty() && out.size < 800) {
                var i = 0
                while (i < x.length) {
                    // 英文按单词开头对，免得字母串在词中间乱对上
                    val e = if (i > 0 && x[i].code < 0x2E80 && x[i].isLetter() && x[i - 1].code < 0x2E80 && x[i - 1].isLetter()) -1 else Pinyin.matchAt(x, i, s.q)
                    if (e < 0) { i++; continue }
                    val pt = pdf.text(p); val k = i * 4; val px = if (k + 3 < pt.rects.size) pt.rects[k] / pdf.width(p) else 0f; val py = if (k + 3 < pt.rects.size) (pt.rects[k + 1] + pt.rects[k + 3]) / 2 / pdf.height(p) else 0f
                    var a = i; while (a > 0 && i - a < 16) a--; var b = e; while (b < x.length && b - e < 60) b++
                    val pre = x.substring(a, i).replace(Regex("\\s+"), " ").trimStart(); val mid = x.substring(i, e).replace('\n', ' '); out.add(Found(p, i, e, px, py, pre + mid + x.substring(e, b).replace(Regex("\\s+"), " "), pre.length, pre.length + mid.length))
                    if (out.size >= 800) break; i = e
                }
            }
            val now = System.nanoTime(); if (now - last > 250_000_000L) { last = now; tell(p + 1, false) }
        }
        tell(if (chars < 20) -1 else n, true); if (fresh) save(t)
    }
}
