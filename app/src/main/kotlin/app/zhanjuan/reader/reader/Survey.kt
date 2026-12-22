package app.zhanjuan.reader.reader

import android.os.SystemClock
import app.zhanjuan.core.DocStats
import app.zhanjuan.core.PageInfo
import app.zhanjuan.reader.App
import app.zhanjuan.reader.Logs
import app.zhanjuan.reader.data.Library
import app.zhanjuan.reader.data.Look
import app.zhanjuan.reader.pdf.Guard
import app.zhanjuan.reader.pdf.Pdf

/** 抽几页看看一份文件的版式：内容范围、字多大、有没有分栏。导入后在空闲时先做好，打开时就不用等。 */
object Survey {
    /** 在全书里均匀抽 [n] 页，最多花 [ms] 毫秒（至少看三页）。封面和封底常常不一样，不抽。 */
    fun sample(pdf: Pdf, id: Long, look: Look, n: Int, ms: Long): DocStats {
        val c = pdf.count; val t0 = SystemClock.uptimeMillis(); val out = ArrayList<Pair<Int, PageInfo>>()
        // 先隔得远，再往中间补；单双页都要抽到
        val order = LinkedHashSet<Int>(); if (c <= n + 2) for (i in 0 until c) order.add((i + c / 3) % c) else { var i = 0; var f = 0.5; while (order.size < n && i < n * 4) { f = (f + 0.6180339887) % 1.0; order.add((2 + f * (c - 4)).toInt().coerceIn(0, c - 1) / 2 * 2 + i % 2); i++ } }
        for (p in order) {
            if (p >= c || Guard.isBad(id, p)) continue
            val i = Library.page(id, look.kind, p) ?: try { pdf.analyse(p, look.deskew)?.also { Library.savePage(id, look.kind, p, it) } } catch (e: RuntimeException) { null } ?: continue
            out.add(p to i); if (out.size >= 3 && SystemClock.uptimeMillis() - t0 > ms) break
        }
        if (out.isEmpty()) return DocStats(app.zhanjuan.core.Box(0f, 0f, 595f, 842f), app.zhanjuan.core.Box(0f, 0f, 595f, 842f), 0f, false, -1f, false, false, false, false, 595f, 842f)
        val d = DocStats.of(out); if (id > 0) Library.saveStats(id, look.kind, d); return d
    }

    @Volatile private var busy = false
    @Volatile private var again = false
    @Volatile var pause = false
    /** 给还没看过的文件补上。正在阅读时停下，不抢着用。正在补的时候又进来新文件，补完再来一轮。 */
    fun idle() {
        if (busy) { again = true; return }; busy = true; again = false
        App.bg { try { for (b in Library.all()) {
            if (pause) break
            if (b.locked && b.pass.isEmpty() || !b.path.exists() || Guard.isBad(b.id, -2)) continue
            val k = Look.of(b.look); if (Library.stats(b.id, k.kind) != null) continue
            Guard.use(b.id); try { val p = Pdf.open(b.path, b.pass, k.turn); try { sample(p, b.id, k, 12, 4000) } finally { p.close() } } catch (e: Exception) { Logs.i("看版式 ${b.id} 失败 ${e.message}") }
        } } finally { Guard.use(0); busy = false; if (again && !pause) App.main.postDelayed({ idle() }, 1000) } }
    }

    /** 刚导入了文件：等一会儿（可能还在接着传）再看版式。 */
    private val later = Runnable { if (!pause) idle() }
    fun soon() { App.main.removeCallbacks(later); App.main.postDelayed(later, 3000) }
}
