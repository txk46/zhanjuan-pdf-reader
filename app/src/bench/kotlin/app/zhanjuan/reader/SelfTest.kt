package app.zhanjuan.reader

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import app.zhanjuan.core.Box
import app.zhanjuan.core.Config
import app.zhanjuan.core.DocStats
import app.zhanjuan.core.Layout
import app.zhanjuan.core.PageInfo
import app.zhanjuan.core.Stop
import app.zhanjuan.core.Toc
import app.zhanjuan.reader.pdf.BookException
import app.zhanjuan.reader.pdf.Halt
import app.zhanjuan.reader.pdf.LockedException
import app.zhanjuan.reader.pdf.Pdf
import java.io.File
import java.io.FileWriter
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 只在测试包里有：把一个文件夹里的 PDF 逐个打开、分析、按四种显示方式各画几屏，结果一行一行写进外部目录的 selftest.txt。
 * 进程崩了由电脑上的脚本从下一个文件接着跑。
 */
object SelfTest {
    @JvmStatic fun start(ctx: Context, dir: String, from: Int) {
        Thread({ if (dir.startsWith("toc:")) landing(ctx, File(dir.substring(4))) else run(ctx, File(dir), from) }, "selftest").start()
    }

    private fun run(ctx: Context, dir: File, from: Int) {
        val files = (dir.listFiles() ?: emptyArray()).filter { it.isFile }.sortedBy { it.name }
        val out = FileWriter(File(ctx.getExternalFilesDir(null), "selftest.txt"), true)
        fun log(s: String) { out.write(s + "\n"); out.flush() }
        log("接着跑 从 $from 共 ${files.size}")
        val bmp = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
        for (k in from until files.size) {
            val f = files[k]; log("开始 $k ${f.name}")
            val t0 = SystemClock.uptimeMillis(); val halt = Halt()
            val dog = Thread { try { Thread.sleep(30_000); halt.stop() } catch (_: InterruptedException) {} }.apply { start() }
            try {
                val pdf = Pdf.open(f)
                try {
                    val n = pdf.count; val toc = pdf.outline().size; val tOpen = SystemClock.uptimeMillis() - t0
                    val pages = listOf(0, 1, n / 2, n - 1).filter { it in 0 until n }.distinct()
                    val infos = ArrayList<Pair<Int, PageInfo>>(); var texts = 0; var links = 0
                    for (p in pages) {
                        val i = pdf.analyse(p, true, halt) ?: continue; infos.add(p to i)
                        texts += pdf.text(p).visible; links += pdf.links(p).size; pdf.small(p, 240, halt)?.recycle()
                    }
                    val d = if (infos.isEmpty()) DocStats(Box(0f, 0f, 595f, 842f), Box(0f, 0f, 595f, 842f), 0f, false, -1f, false, false, false, false, 595f, 842f) else DocStats.of(infos)
                    var screens = 0
                    for (mode in 0..3) {
                        val lay = Layout(Config(1920, 1080, mode, 40f, true, 0, false, true, 54), d, n)
                        for ((p, i) in infos.take(2)) {
                            val st = if (mode == 3) listOf(lay.spread(listOf(p to i))) else lay.stops(p, i)
                            for (s in st.take(3)) { bmp.eraseColor(-1); for (q in s.pieces) pdf.draw(q.page, bmp, q.x0, q.y0, q.x1, q.y1, q.sx, q.sy, q.scale, i.skew, halt); screens++ }
                        }
                    }
                    val ms = SystemClock.uptimeMillis() - t0; val hv = pages.firstNotNullOfOrNull { pdf.heavy(it) }
                    log("好 $k ${f.name} ${n}页 目录$toc 字$texts 链接$links 屏$screens 打开${tOpen}ms 共${ms}ms${if (d.scanned) " 扫描" else ""}${if (halt.stopped) " 超时停下" else ""}${if (hv != null) " 跳过：$hv" else ""}")
                } finally { pdf.close() }
            } catch (e: LockedException) { log("密码 $k ${f.name}") }
            catch (e: BookException) { log("打不开 $k ${f.name} ${e.message}") }
            catch (e: Throwable) { log("出错 $k ${f.name} ${e.javaClass.simpleName} ${e.message?.take(160)}") }
            finally { dog.interrupt(); halt.destroy(); try { com.artifex.mupdf.fitz.Context.emptyStore() } catch (_: Throwable) {} }
        }
        log("完成"); out.close()
    }

    /** 文件夹写成 toc:路径 时：照着目录逐条跳，看落到的那一屏里是不是真看得见这个标题。顺便用 1.0 的老算法算一遍，好比较。 */
    private fun landing(ctx: Context, dir: File) {
        val out = FileWriter(File(ctx.getExternalFilesDir(null), "landing.txt")); fun log(s: String) { out.write(s + "\n"); out.flush() }
        fun norm(t: String) = t.filter { it.isLetterOrDigit() }.lowercase()
        // 1.0 的算法：不管左右，离哪一块最近就算哪一屏
        fun old(st: List<Stop>, page: Int, y: Float): Int { var b = 0; var bd = Float.MAX_VALUE; for ((k, t) in st.withIndex()) for (q in t.pieces) if (q.page == page) { val d = max(0f, max(q.sy - y, y - q.ey)) + max(0f, q.sx) * 0.3f + (if (y > q.ey) 0.5f else 0f); if (d < bd - 0.01f) { bd = d; b = k } }; return b }
        val sum = IntArray(4)
        for (f in (dir.listFiles() ?: emptyArray()).filter { it.isFile }.sortedBy { it.name }) {
            val halt = Halt(); val dog = Thread { try { Thread.sleep(40_000); halt.stop() } catch (_: InterruptedException) {} }.apply { start() }
            try {
                val pdf = Pdf.open(f)
                try {
                    val toc = pdf.outline(); if (toc.isEmpty()) continue
                    val infos = HashMap<Int, PageInfo>(); for (p in toc.map { it.page }.distinct().take(40)) if (pdf.heavy(p) == null) pdf.analyse(p, true, halt)?.let { infos[p] = it }
                    if (infos.isEmpty()) continue
                    val d = DocStats.of(infos.toList()); val lay = Layout(Config(1920, 1080, 0, 40f), d, pdf.count); val c = IntArray(4)
                    for (e in toc) {
                        val i = infos[e.page] ?: continue; val key = norm(e.title).take(14); if (key.length < 3) continue
                        val t = pdf.text(e.page); val x = e.x * i.w; val y = e.y * i.h
                        val l = t.lines.filter { norm(String(t.text, it.a, it.b - it.a)).contains(key) }.minByOrNull { abs(it.box.y0 - y) + abs(it.box.x0 - x) * 0.3f } ?: continue
                        if (abs(l.box.y0 - y) > i.h * 0.06f) continue                     // 只指到页顶，或者根本不是指着标题的，没法比
                        val st = lay.stops(e.page, i); val cy = (l.box.y0 + l.box.y1) / 2; val ty = max(0f, e.y - 0.002f) * i.h
                        fun sees(k: Int) = st[k].pieces.any { q -> q.page == e.page && q.sx <= l.box.x0 + 3 && q.ex >= min(l.box.x1, l.box.x0 + 20) - 1 && q.sy <= cy && q.ey >= cy }
                        c[0]++; if (sees(Toc.stopAt(st, e.page, x, ty))) c[1]++ else log("  没看见 ${f.name} 第 ${e.page + 1} 页 目标 ${"%.3f %.3f".format(e.x, e.y)} 标题 ${"%.3f %.3f".format(l.box.x0 / i.w, l.box.y0 / i.h)} 共 ${st.size} 屏")
                        if (sees(old(st, e.page, ty))) c[2]++; if (l.box.x0 > i.w * 0.5f) c[3]++
                    }
                    for (k in c.indices) sum[k] += c[k]
                    if (c[0] > 0) log("${f.name} 目录 ${toc.size}，能比的 ${c[0]}，看得见 ${c[1]}，老算法 ${c[2]}，标题在右半边 ${c[3]}${if (d.twoCols) " 两栏" else ""}")
                } finally { pdf.close() }
            } catch (_: BookException) {} catch (e: Throwable) { log("出错 ${f.name} ${e.javaClass.simpleName} ${e.message?.take(120)}") }
            finally { dog.interrupt(); halt.destroy(); try { com.artifex.mupdf.fitz.Context.emptyStore() } catch (_: Throwable) {} }
        }
        log("合计 能比的 ${sum[0]}，看得见 ${sum[1]}，老算法 ${sum[2]}，标题在右半边 ${sum[3]}"); log("完成"); out.close()
    }
}
