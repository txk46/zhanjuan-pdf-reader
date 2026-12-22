package app.zhanjuan.reader.reader

import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.RectF
import android.os.Debug
import android.os.Process
import android.os.SystemClock
import app.zhanjuan.core.*
import app.zhanjuan.reader.App
import app.zhanjuan.reader.Logs
import app.zhanjuan.reader.data.*
import app.zhanjuan.reader.pdf.*
import com.artifex.mupdf.fitz.Context
import app.zhanjuan.reader.pdf.Halt
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Future
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** 文件里的一个位置：第几页（从 0 起），以及在这一页上的高度和左右，各分成一万份。 */
class Pos(@JvmField val page: Int, @JvmField val at: Int = 0) {
    val y get() = at / 10000 / 9999f
    val x get() = at % 10000 / 9999f
    companion object { fun of(page: Int, x: Float, y: Float) = Pos(page, (y.coerceIn(0f, 1f) * 9999).toInt() * 10000 + (x.coerceIn(0f, 1f) * 9999).toInt()) }
}

/** 画好的一屏。画面是白底的，配色在显示时再换。 */
class Shot(
    @JvmField val key: Long, @JvmField val unit: Int, @JvmField val stop: Stop, @JvmField val bmp: Bitmap,
    /** 深色配色下保持原色的地方：照片、彩图。 */ @JvmField val photos: List<Rect>,
    /** 整屏都保持原色（页面本来就是深底）。 */ @JvmField val plain: Boolean,
    /** 页面占满了整个屏幕，不画页脚。 */ @JvmField val full: Boolean,
    @JvmField val broken: String?,
) {
    /** 正在退场动画里用着，画面不能被覆盖。 */
    @JvmField @Volatile var held = false
    val page get() = stop.page
}

/** 屏幕上的一处链接。 */
class LinkHit(@JvmField val rect: RectF, @JvmField val link: PageLink)

/**
 * 阅读引擎。界面线程只管「想看哪一屏」，分析和绘制都在后台线程里做：
 * 先做眼前要看的，再提前备好后面两屏和前面一屏，所以按键时画面多半已经在手边。
 */
class Engine(val row: BookRow, private val host: Host) {
    interface Host {
        /** 换到了新的一屏。[dir] 1 往后 -1 往前 0 跳转或重排。 */ fun onShot(dir: Int)
        fun onEdge(dir: Int)
        fun onFail(msg: String)
        /** 需要密码。 */ fun onLocked(wrong: Boolean)
        /** 目录、小图、链接这些陆续到了，重画一下。 */ fun onInfo()
    }

    private val lock = Object()
    @Volatile private var closed = false
    @Volatile var look = Look.of(row.look); private set
    @Volatile var stats: DocStats? = null; private set
    @Volatile var count = 0; private set
    @Volatile var toc: List<TocEntry> = emptyList(); private set
    /** 这一屏上的链接，翻页后过一会儿才有。 */
    var links: List<LinkHit> = emptyList(); private set

    var cur: Shot? = null; private set
    /** 重排版面时要回到的地方，只在真正翻页、跳转后才更新。 */
    var anchor = Pos(row.page, row.at); private set
    val opened get() = cur != null

    private var w = 1920; private var h = 1080; private var sw = 1920; private var sh = 1080
    /** 屏幕点数和设计尺寸的比例。 */
    private var s = 1f

    fun startAt(p: Pos) { anchor = p }

    // ---------- 打开 ----------

    private var worker: Thread? = null
    @Volatile private var password = row.pass
    private var side: Side? = null

    fun open(width: Int, height: Int) {
        size(width, height)
        worker = Thread({ Process.setThreadPriority(-2); run() }, "pdf").also { it.start() }
    }
    private fun size(width: Int, height: Int) { sw = width; sh = height; s = height / 1080f; w = Math.round(width / s); h = 1080 }

    /** 用户输入了密码，再试一次。 */
    fun unlock(p: String) { password = p; worker = Thread({ Process.setThreadPriority(-2); run() }, "pdf").also { it.start() } }

    private fun run() {
        Guard.use(row.id); val t0 = SystemClock.uptimeMillis()
        val pdf = try { if (Guard.isBad(row.id, -2)) throw BookException("这份文件上次让应用意外退出，已经停用"); Pdf.open(row.path, password, look.turn) }
        catch (e: LockedException) { App.ui { if (!closed) host.onLocked(e.wrong) }; return }
        catch (e: BookException) { Logs.i("打开 ${row.id} 失败：${e.message}"); App.ui { if (!closed) host.onFail(e.message ?: "打不开") }; return }
        catch (e: Throwable) { Logs.e("打开 ${row.id} 出错", e); App.ui { if (!closed) host.onFail(if (e is OutOfMemoryError) "内存不够" else "打不开这份文件") }; return }
        try {
            count = pdf.count; val t1 = SystemClock.uptimeMillis()
            if (row.locked && password != row.pass) { val p = password; App.write { Library.setPass(row.id, p, count) } } else if (row.count != count) App.write { Library.setCount(row.id, count) }
            prepare(pdf); val t2 = SystemClock.uptimeMillis()
            Logs.i("打开 ${row.id}：${count} 页，读文件 ${t1 - t0}ms，看版式 ${t2 - t1}ms，${stats?.let { describe(it) }}")
            App.ui { if (!closed) { goal = Goal(unitOf(clamp(anchor.page)), -2, anchor); settle() } }
            side = Side(row, password, look.turn) { App.ui { if (!closed) host.onInfo() } }.also { s -> s.outline { l -> toc = l; App.ui { if (!closed) host.onInfo() } } }
            loop(pdf)
        } catch (e: Throwable) { Logs.e("阅读 ${row.id} 出错", e); App.ui { if (!closed) host.onFail(if (e is OutOfMemoryError) "内存不够" else "阅读时出错了") } }
        finally { try { pdf.close(); Context.emptyStore() } catch (_: Throwable) {} }
    }
    private fun describe(d: DocStats) = "页面 ${d.w.toInt()}x${d.h.toInt()} 字高 ${"%.1f".format(d.text)}${if (d.scanned) " 扫描" else ""}${if (d.twoCols) " 两栏" else ""}${if (d.vertical) " 竖排" else ""}${if (d.pictures) " 图画" else ""} 方式 ${look.mode(d)}"

    /** 没有整体概况时，抽几页看看版式。 */
    private fun prepare(pdf: Pdf) {
        val k = look.kind; val d = Library.stats(row.id, k) ?: Survey.sample(pdf, row.id, look, 6, 900)
        stats = d; synchronized(lock) { infos.clear(); layout = make(d); stopsOf.clear(); ver++ }
    }
    private fun make(d: DocStats): Layout {
        val v = look; val foot = if (Prefs.footer != 0 || Prefs.clock) 54 else 30
        return Layout(Config(w, h, v.mode(d), v.size().toFloat(), v.crop, v.cols, v.rtl(d), v.single, foot), d, count)
    }

    // ---------- 版面 ----------

    private val infos = ConcurrentHashMap<Int, PageInfo>()
    private val stopsOf = ConcurrentHashMap<Int, List<Stop>>()
    private val bad = ConcurrentHashMap<Int, String>()
    @Volatile private var layout: Layout? = null
    @Volatile private var ver = 0L

    val mode get() = layout?.c?.mode ?: Mode.FLOW
    val rtl get() = layout?.c?.rtl ?: false
    /** 现在是按左右两栏来读。 */
    val split get() = layout?.split ?: false
    fun info(page: Int): PageInfo? = infos[page]
    private fun clamp(p: Int) = p.coerceIn(0, max(0, count - 1))

    /** 一起显示的一组页：双页时是一对里的第一页，其余就是这一页。 */
    private fun unitOf(p: Int): Int { val l = layout ?: return p; return if (l.c.mode == Mode.SPREAD) l.pair(p).min() else p }
    private fun members(u: Int): List<Int> { val l = layout ?: return listOf(u); return if (l.c.mode == Mode.SPREAD) l.pair(u) else listOf(u) }
    private fun after(u: Int) = (members(u).max() + 1).let { if (it < count) unitOf(it) else -1 }
    private fun before(u: Int) = if (u <= 0) -1 else unitOf(u - 1)

    /** 这一组页分成哪几屏。还没分析好的返回 null。 */
    private fun stops(u: Int): List<Stop>? {
        stopsOf[u]?.let { return it }
        val l = layout ?: return null; val v = ver; val ps = members(u).map { it to (infos[it] ?: return null) }
        val r = if (l.c.mode == Mode.SPREAD) listOf(l.spread(ps)) else l.stops(u, ps[0].second)
        if (v == ver) stopsOf[u] = r
        return r
    }
    private fun key(u: Int, i: Int) = (ver shl 44) or (u.toLong() shl 12) or i.toLong()

    // ---------- 想看哪一屏（界面线程） ----------

    /** [index] 是第几屏；-1 表示最后一屏；-2 表示 [pos] 所在的那一屏。 */
    private class Goal(val unit: Int, val index: Int, val pos: Pos? = null)
    private var goal: Goal? = null
    private var dir = 0
    /** 版面还没分析好时按下的翻页，等分析好再走。 */
    private var queued = 0
    private val here: Goal? get() = goal ?: cur?.let { Goal(it.unit, it.stop.index) }

    fun turn(d: Int) { val g = here ?: return; picked = null; dir = d; if (abs(queued) < 4) queued += d; goal = g; settle() }
    /** 翻整页。 */
    fun page(d: Int) {
        val g = here ?: return; picked = null; queued = 0; dir = d
        if (d < 0 && (goal == null && (cur?.stop?.index ?: 0) > 0)) { goal = Goal(g.unit, 0); settle(); return }
        val u = if (d > 0) after(g.unit) else before(g.unit); if (u < 0) { host.onEdge(d); return }
        goal = Goal(u, 0); settle()
    }
    fun go(p: Pos) { picked = null; queued = 0; dir = 0; goal = Goal(unitOf(clamp(p.page)), -2, Pos(clamp(p.page), p.at)); settle() }

    /** 把目标落实到具体的一屏；画好了就显示，没画好就叫后台去画。 */
    private fun settle() {
        if (closed) return
        var g = goal ?: return
        while (true) {
            val st = stops(g.unit)
            if (st == null) { goal = g; wake(); return }
            if (g.index < 0) g = Goal(g.unit, if (g.index == -1) st.size - 1 else find(st, g.pos!!))
            if (queued == 0) break
            val d = if (queued > 0) 1 else -1; val i = g.index + d
            if (i in st.indices) { g = Goal(g.unit, i); queued -= d; continue }
            val u = if (d > 0) after(g.unit) else before(g.unit)
            if (u < 0) { queued = 0; val c = cur; if (c != null && c.unit == g.unit && c.stop.index == g.index && c.key == key(g.unit, g.index)) { goal = null; host.onEdge(d); return }; break }
            g = Goal(u, if (d > 0) 0 else -1); queued -= d
        }
        goal = g
        val shot = synchronized(lock) { shots[key(g.unit, g.index)] }
        if (shot != null) show(shot) else wake()
    }

    private fun show(x: Shot) {
        val same = cur === x; val d = dir; cur = x; goal = null; dir = 0; hereOf = null
        if (d != 0 || pendingAnchor) { anchor = posOf(x.stop); pendingAnchor = false }
        if (!same) links = emptyList()
        wake(); host.onShot(d); App.main.removeCallbacks(extras); App.main.postDelayed(extras, 220)
    }
    private var pendingAnchor = false
    /** 跳转：落地以后以新位置为准。 */
    fun jump(p: Pos) { pendingAnchor = true; go(p) }
    fun goPage(i: Int) = jump(Pos(clamp(i)))
    fun goToc(e: TocEntry) { jump(posOf(e)); picked = e; hereOf = null }
    fun goLink(l: PageLink) = jump(Pos.of(l.page, l.x, max(0f, l.y - 0.002f)))
    /** 刚从目录里选中的那一条：一屏里有好几个标题时以它为准，一翻页就不算了。 */
    private var picked: TocEntry? = null

    /** 这一屏的正文实际放到多大，和“字的大小”同一把尺子；不是放大分屏或者没有正文时返回 null。 */
    fun shownEm(): Int? {
        val c = cur ?: return null; val d = stats ?: return null; if (d.text <= 0f || mode != Mode.FLOW) return null
        val q = c.stop.pieces.firstOrNull() ?: return null; return Math.round(q.scale * d.text / 0.9f)
    }

    /** 这一屏在文件里的位置：取最先读到的那一块的左上角，往里收一点，重排后还能落回同一处。 */
    private fun posOf(x: Stop): Pos { val p = x.pieces[0]; val i = infos[p.page] ?: return Pos(x.page); return Pos.of(p.page, (p.sx + (p.ex - p.sx) * 0.2f) / i.w, (p.sy + min((p.ey - p.sy) * 0.15f, i.h * 0.012f)) / i.h) }
    val pos: Pos get() = cur?.let { posOf(it.stop) } ?: anchor

    private fun find(st: List<Stop>, p: Pos): Int {
        if (st.size == 1) return 0
        val i = infos[p.page] ?: return 0; return Toc.stopAt(st, p.page, p.x * i.w, p.y * i.h)
    }

    /** 读到哪里的比例。最后一屏算读完。 */
    val progress: Float get() { val c = cur ?: return row.progress; if (count <= 0) return 0f; val last = c.stop.last; return if (last >= count - 1 && c.stop.index == c.stop.of - 1) 1f else (c.stop.page + c.stop.index.toFloat() / c.stop.of) / count }

    // ---------- 目录 ----------

    private fun posOf(e: TocEntry) = Pos.of(e.page, e.x, max(0f, e.y - 0.002f))
    /** 目录里的一条从眼前这一屏的哪里开始，含义见 [Toc.spot]。和跳转用同一个算法，算出来在哪一屏，跳过去就在哪一屏。 */
    private fun spot(e: TocEntry): Float {
        val c = cur ?: return 2f; val s = c.stop; if (e.page < s.page) return -1f; if (e.page > s.last) return 2f
        val i = infos[e.page] ?: return 0f; val a = posOf(e); val st = if (c.key shr 44 == ver) stops(c.unit) else null
        return if (st == null) Toc.spot(listOf(s), 0, e.page, a.x * i.w, a.y * i.h) else Toc.spot(st, s.index, e.page, a.x * i.w, a.y * i.h)
    }
    private var hereOf: Shot? = null; private var hereIn: List<TocEntry>? = null; private var hereIs = -1
    /** 现在读的是目录的第几条，没有为 -1。 */
    val tocHere: Int get() {
        val c = cur ?: return -1; val t = toc; if (hereOf === c && hereIn === t) return hereIs
        val k = picked?.let { t.indexOf(it) } ?: -1; hereOf = c; hereIn = t
        hereIs = if (k >= 0 && spot(t[k]) in 0f..1f) k else Toc.here(t) { spot(t[it]) }
        return hereIs
    }
    /** 某一页上从 [y] 往下 [h] 这么高的一段（都是占页高的比例）算在第几条；不给出时按整页算。 */
    fun tocAt(page: Int, y: Float = -0.001f, h: Float = 1f): Int { val t = toc; return Toc.here(t) { k -> val e = t[k]; if (e.page < page || e.page == page && e.y <= y) -1f else if (e.page > page || e.y > y + h) 2f else (e.y - y) / h } }
    /** 往后（1）或往前（-1）跳一章该去第几条，没有为 -1。 */
    fun tocStep(d: Int): Int {
        val t = toc; val w = picked; val wi = if (goal != null && w != null) t.indexOf(w) else -1
        if (wi < 0 || w == null) return Toc.step(t, d, tocHere) { spot(t[it]) }
        // 上一次跳转还没画出来又按了一下：从那一条接着数
        return Toc.step(t, d, wi) { k -> val e = t[k]; if (e.page == w.page && abs(e.y - w.y) < 0.01f && abs(e.x - w.x) < 0.2f) 0f else if (e.page > w.page || e.page == w.page && k > wi) 2f else -1f }
    }

    // ---------- 改显示设置 ----------

    fun setLook(v: Look, delay: Long = 0) {
        if (v == look) return
        val old = look; look = v; if (row.id > 0) Library.setLook(row.id, v.json())
        if (v.kind != old.kind) { deep = true; if (v.turn != old.turn) { side?.turn(v.turn); anchor = Pos(anchor.page) } }
        restyle(delay)
    }
    private var deep = false
    private val restyleNow = Runnable {
        if (closed || stats == null) return@Runnable
        dir = 0; queued = 0
        if (deep) { deep = false; task("deep") { pdf -> pdf.rotate(look.turn); prepare(pdf); App.ui { if (!closed) { goal = Goal(unitOf(clamp(anchor.page)), -2, anchor); settle() } } } }
        else { synchronized(lock) { ver++; stopsOf.clear(); layout = make(stats!!) }; goal = Goal(unitOf(clamp(anchor.page)), -2, anchor); settle() }
    }
    /** 重新分屏，停在原来读到的地方。连着调几下时只算最后一次。 */
    fun restyle(delay: Long = 0) { App.main.removeCallbacks(restyleNow); if (delay <= 0) restyleNow.run() else App.main.postDelayed(restyleNow, delay) }
    fun resize(width: Int, height: Int) { if (width == sw && height == sh) return; size(width, height); synchronized(lock) { for (x in shots.values) if (x !== cur && !x.held) x.bmp.recycle(); shots.clear(); for (b in free) b.recycle(); free.clear(); made = 0 }; restyle() }

    // ---------- 后台线程 ----------

    private val tasks = LinkedHashMap<String, (Pdf) -> Unit>()
    private val shots = HashMap<Long, Shot>()
    private val free = ArrayList<Bitmap>()
    private var made = 0
    @Volatile private var running = ""
    private var cookie: Halt? = null
    /** 界面线程想要的东西，后台每做完一件就重新看一遍。 */
    private var need: Goal? = null

    /** 交给后台线程做的一次性事情，同名的只留最后一个。 */
    private fun task(name: String, f: (Pdf) -> Unit) = synchronized(lock) { tasks.remove(name); tasks[name] = f; lock.notifyAll() }

    private fun wake() = synchronized(lock) {
        need = goal; val g = goal
        // 手头正在做的如果不是眼前要的，先停下
        if (g != null && running.isNotEmpty()) { val ok = if (stops(g.unit) == null) members(g.unit).any { running == "i$it" } else running == "s" + key(g.unit, g.index); if (!ok && !running.startsWith("t")) cookie?.stop() }
        lock.notifyAll()
    }

    private class Job(val name: String, val run: (Pdf, Halt) -> Unit)

    private fun infoJob(p: Int) = Job("i$p") { pdf, ck -> analyse(pdf, p, ck) }
    private fun shotJob(u: Int, st: Stop) = Job("s" + key(u, st.index)) { pdf, ck -> render(pdf, u, st, ck) }

    /** 挑下一件事：先眼前，再后两屏、前一屏，再往前多看几页的版面。 */
    private fun pick(): Job? {
        tasks.entries.firstOrNull()?.let { e -> tasks.remove(e.key); return Job("t" + e.key) { pdf, _ -> e.value(pdf) } }
        if (layout == null) return null
        fun missing(u: Int): Int = members(u).firstOrNull { infos[it] == null } ?: -1
        val g = need
        if (g != null) {
            missing(g.unit).let { if (it >= 0) return infoJob(it) }
            val st = stops(g.unit) ?: return null; val i = if (g.index == -1) st.size - 1 else if (g.index == -2) find(st, g.pos!!) else g.index
            if (i in st.indices && shots[key(g.unit, i)] == null) return shotJob(g.unit, st[i])
        }
        val c = cur ?: return null; val bu = g?.unit ?: c.unit; val bi = if (g != null && g.index >= 0) g.index else if (g == null) c.stop.index else return null
        if (g == null && c.key shr 44 != ver) return null
        // 从现在这屏往后数两屏、往前数一屏
        var u = bu; var i = bi
        for (n in 1..2) {
            val st = stops(u) ?: return infoJob(missing(u)); i++
            if (i >= st.size) { u = after(u); i = 0; if (u < 0) break; missing(u).let { if (it >= 0) return infoJob(it) } }
            val t = stops(u)!!; if (shots[key(u, i)] == null) return shotJob(u, t[i])
        }
        u = bu; i = bi - 1
        if (i < 0) { u = before(u); if (u >= 0) { missing(u).let { if (it >= 0) return infoJob(it) }; i = stops(u)!!.size - 1 } }
        if (u >= 0) { val t = stops(u)!!; if (shots[key(u, i)] == null) return shotJob(u, t[i]) }
        u = bu; for (n in 1..3) { u = after(u); if (u < 0) break; missing(u).let { if (it >= 0) return infoJob(it) } }
        return null
    }

    private fun loop(pdf: Pdf) {
        while (!closed) {
            val ck = Halt(); var j: Job? = null
            synchronized(lock) { j = pick(); while (j == null && !closed) { lock.wait(); j = pick() }; if (!closed) { running = j!!.name; cookie = ck } }
            if (closed) { ck.destroy(); break }
            val t0 = SystemClock.uptimeMillis(); App.main.postDelayed(tooLong, 20_000); App.main.postDelayed(stuck, 60_000)
            try { j!!.run(pdf, ck) } finally { App.main.removeCallbacks(tooLong); App.main.removeCallbacks(stuck); synchronized(lock) { running = ""; cookie = null; ck.destroy() } }
            val dt = SystemClock.uptimeMillis() - t0; if (dt > 1500) Logs.i("较慢 ${row.id} ${if (j!!.name[0] == 'i') "分析第 ${j!!.name.substring(1).toInt() + 1} 页" else "画一屏"} ${dt}ms")
            // 引擎会把解开的图片留着备用，占得太多就清掉一些
            if (Debug.getNativeHeapAllocatedSize() > LIMIT) Context.shrinkStore(35)
        }
    }
    /** 个别页面画得太久，先停下显示已经画出来的部分。 */
    private val tooLong = Runnable { synchronized(lock) { if (running.isNotEmpty()) { Logs.i("${row.id} ${running} 超过 20 秒，停下"); slow = running; cookie?.stop() } } }
    @Volatile private var slow = ""
    /** 叫停以后过了 40 秒还没回来，就是卡在引擎里了：记成坏页，告诉看的人重新打开。卡住的线程停不下来，只能留着。 */
    private val stuck = Runnable {
        val w = worker ?: return@Runnable; if (running.isEmpty() || closed) return@Runnable
        val p = Guard.stuck(w) ?: return@Runnable; if (p >= 0) bad[p] = "这一页太复杂，引擎卡住了，已跳过"
        host.onFail("第 ${p + 1} 页太复杂，引擎卡住了。按返回键回书架再打开这份文件，会跳过这一页")
    }

    private fun analyse(pdf: Pdf, p: Int, ck: Halt) {
        val v = look; val kind = v.kind
        var i = if (Guard.isBad(row.id, p)) { bad[p] = "这一页上次让应用意外退出，已跳过"; blank(pdf, p) } else pdf.heavy(p)?.let { bad[p] = it; blank(pdf, p) } ?: Library.page(row.id, kind, p)
        if (i == null) {
            i = try {
                pdf.analyse(p, v.deskew, ck) { b, w, h -> if (!Thumbs.has(row.id, kind, p)) thumb(b, w, h)?.let { t -> App.bg { Thumbs.put(row.id, kind, p, t) } } }
                    ?.also { Library.savePage(row.id, kind, p, it) } ?: if (slow == "i$p") { slow = ""; bad[p] = "这一页太复杂，没能画完"; blank(pdf, p) } else return            // 被叫停，以后再说
            } catch (e: RuntimeException) { Logs.i("${row.id} 第 ${p + 1} 页读不出来 ${e.message}"); bad[p] = "这一页损坏，读不出来"; blank(pdf, p) }
        }
        if (kind != look.kind) return
        infos[p] = i; stops(unitOf(p)); App.ui { if (goal != null) settle() }
    }
    private fun blank(pdf: Pdf, p: Int): PageInfo { val d = stats; val (a, b) = try { pdf.width(p) to pdf.height(p) } catch (_: Throwable) { (d?.w ?: 595f) to (d?.h ?: 842f) }; return PageInfo(a, b, 0f, false, false, false, 255, 0, 0f, Strip(Box(0f, 0f, 0f, 0f), emptyList()), null, -1f) }
    private fun thumb(b: Bitmap, w: Int, h: Int): Bitmap? = try {
        val k = min(Thumbs.H / h.toFloat(), Thumbs.H * 1.8f / w); val c = Bitmap.createBitmap((w * k).toInt().coerceAtLeast(8), (h * k).toInt().coerceAtLeast(8), Bitmap.Config.RGB_565)
        val cv = android.graphics.Canvas(c); cv.drawBitmap(b, Rect(0, 0, w, h), Rect(0, 0, c.width, c.height), android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)); c
    } catch (_: OutOfMemoryError) { null }

    /** 拿一张空白画面：优先用回收的，实在没有就把离得最远的一屏腾出来。 */
    private fun canvas(): Bitmap = synchronized(lock) {
        val now = cur; for (k in shots.keys.filter { it shr 44 != ver }) { val x = shots[k]!!; if (x !== now && !x.held) { shots.remove(k); free.add(x.bmp) } }
        free.removeLastOrNull()?.let { return it }
        if (made < MAX) { made++; return Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888).also { it.setHasAlpha(false) } }
        val at = here?.let { (it.unit.toLong() shl 12) + max(0, it.index) } ?: 0L
        val far = shots.values.filter { it !== now && !it.held }.maxByOrNull { val d = ((it.unit.toLong() shl 12) + it.stop.index) - at; if (d < 0) -d * 2 else d }
        if (far != null) { shots.values.remove(far); return far.bmp }
        made++; Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888).also { it.setHasAlpha(false) }
    }

    private fun render(pdf: Pdf, u: Int, st: Stop, ck: Halt) {
        val k = key(u, st.index); val b = canvas(); val x = try { paint(pdf, st, b, ck, k, u) } catch (e: Throwable) { synchronized(lock) { free.add(b) }; throw e }
        synchronized(lock) { if (x == null || b.width != sw) free.add(b) else if (k shr 44 == ver) shots[k] = x else free.add(b) }
        if (x != null) App.ui { if (goal != null) settle() }
    }

    /** 画一屏。被叫停返回 null。 */
    private fun paint(pdf: Pdf, st: Stop, b: Bitmap, ck: Halt, k: Long, u: Int): Shot? {
        b.eraseColor(-1); val photos = ArrayList<Rect>(); var dark = 0; var err: String? = null; val lk = look
        for (q in st.pieces) {
            val i = infos[q.page] ?: return null; bad[q.page]?.let { err = it }
            if (bad[q.page] != null) continue
            val x0 = Math.round(q.x0 * s); val y0 = Math.round(q.y0 * s); val x1 = min(sw, Math.round(q.x1 * s)); val y1 = min(sh, Math.round(q.y1 * s)); val z = q.scale * s
            try { if (!pdf.draw(q.page, b, x0, y0, x1, y1, q.sx, q.sy, z, i.skew, ck)) { if (slow == "s$k") { slow = ""; err = "这一页太复杂，只画出了一部分" } else return null } }
            catch (e: RuntimeException) { Logs.i("${row.id} 第 ${q.page + 1} 页画不出来 ${e.message}"); err = "这一页损坏，画不出来"; continue }
            if (lk.clean > 0 && Tone.needed(i)) Toner.apply(b, x0, y0, x1, y1, i, q.sx, q.sy, z, lk.clean)
            if (i.scanned && i.photo) photos.add(Rect(x0, y0, x1, y1))
            else if (i.scanned) scanPhotos(b, Rect(x0, y0, x1, y1), if (lk.clean > 0 && Tone.needed(i)) 0xFFFFFF else i.shade?.tint ?: 0xFFFFFF, photos)
            else if (!i.scanned) for (m in pdf.text(q.page).images) {
                val r = Rect(max(x0, Math.round(x0 + (m.x0 - q.sx) * z)), max(y0, Math.round(y0 + (m.y0 - q.sy) * z)), min(x1, Math.round(x0 + (m.x1 - q.sx) * z)), min(y1, Math.round(y0 + (m.y1 - q.sy) * z)))
                if (r.width() > 60 && r.height() > 60 && colourful(b, r)) photos.add(r)
            }
            if (i.paper < 115) dark++
        }
        val full = st.pieces.any { it.y1 * s > sh - 46 * s && it.y0 < 20 }
        b.prepareToDraw()
        return Shot(k, u, st, b, photos, dark > 0 && dark * 2 >= st.pieces.size, full, err)
    }

    private var cells = IntArray(0)
    private val DX = intArrayOf(-1, 1, 0, 0); private val DY = intArrayOf(0, 0, -1, 1)
    /**
     * 扫描页里夹着的彩图、照片：把这一块分成小格，颜色比纸鲜艳得多、或者深浅层次很多（照片）的格子连成片，够大的就保持原色。
     * 文字格子只有纸和墨两种颜色，不会被当成照片。[paper] 是现在的纸色，去过灰底就是白。
     */
    private fun scanPhotos(b: Bitmap, r: Rect, paper: Int, out: MutableList<Rect>) {
        val cell = 24; val cols = r.width() / cell; val rows = r.height() / cell; if (cols < 6 || rows < 6) return
        val w = cols * cell; val h = rows * cell; if (cells.size < w * h) cells = IntArray(w * h)
        b.getPixels(cells, 0, w, r.left, r.top, w, h)
        val tc = max(paper shr 16 and 255, max(paper shr 8 and 255, paper and 255)) - min(paper shr 16 and 255, min(paper shr 8 and 255, paper and 255))
        val mark = BooleanArray(cols * rows); var any = false
        for (cy in 0 until rows) for (cx in 0 until cols) {
            var sat = 0; var mid = 0; var n = 0
            var y = cy * cell; while (y < cy * cell + cell) { var x = cx * cell; while (x < cx * cell + cell) {
                val c = cells[y * w + x]; val R = c shr 16 and 255; val G = c shr 8 and 255; val B = c and 255
                val hi = max(R, max(G, B)); val lo = min(R, min(G, B)); if (hi - lo > tc + 55 && hi > 70) sat++
                val l = (R * 3 + G * 6 + B) / 10; if (l in 60..205) mid++; n++; x += 2 }; y += 2 }
            if (sat * 3 > n || mid * 2 > n) { mark[cy * cols + cx] = true; any = true }
        }
        if (!any) return
        // 连成片的格子取外框；挨着的几片合成一片（彩图中间常有一排白色或黑色的格子）
        val seen = BooleanArray(mark.size); val q = IntArray(mark.size); val parts = ArrayList<IntArray>()
        for (s0 in mark.indices) {
            if (!mark[s0] || seen[s0]) continue
            var head = 0; var tail = 0; q[tail++] = s0; seen[s0] = true; var l = cols; var t = rows; var rr = 0; var bb = 0; var k = 0
            while (head < tail) {
                val s = q[head++]; val x = s % cols; val y = s / cols; k++; l = min(l, x); t = min(t, y); rr = max(rr, x); bb = max(bb, y)
                for (d in 0 until 4) { val nx = x + DX[d]; val ny = y + DY[d]; if (nx in 0 until cols && ny in 0 until rows) { val o = ny * cols + nx; if (mark[o] && !seen[o]) { seen[o] = true; q[tail++] = o } } }
            }
            if (k >= 3) parts.add(intArrayOf(l, t, rr, bb, k))
        }
        var merged = true
        while (merged) {
            merged = false
            loop@ for (i in parts.indices) for (j in i + 1 until parts.size) {
                val u = parts[i]; val v = parts[j]
                if (u[0] - 2 <= v[2] && v[0] - 2 <= u[2] && u[1] - 2 <= v[3] && v[1] - 2 <= u[3]) {
                    parts[i] = intArrayOf(min(u[0], v[0]), min(u[1], v[1]), max(u[2], v[2]), max(u[3], v[3]), u[4] + v[4]); parts.removeAt(j); merged = true; break@loop
                }
            }
        }
        // 太小的（彩色标题、几个字的批注）不算；够大的把边推到图片真正的边上
        for (u in parts) {
            if (u[4] < 12 || u[2] - u[0] < 3 || u[3] - u[1] < 3) continue
            var l = u[0] * cell; var t = u[1] * cell; var rr = (u[2] + 1) * cell; var bb = (u[3] + 1) * cell
            fun busy(x0: Int, y0: Int, x1: Int, y1: Int): Boolean {
                var n = 0; var hit = 0; var y = y0; while (y < y1) { var x = x0; while (x < x1) {
                    val c = cells[y * w + x]; val R = c shr 16 and 255; val G = c shr 8 and 255; val B = c and 255; val hi = max(R, max(G, B)); val lo = min(R, min(G, B)); val lum = (R * 3 + G * 6 + B) / 10
                    if (hi - lo > tc + 55 && hi > 70 || lum in 60..205) hit++; n++; x += 2 }; y += 2 }
                return n > 0 && hit * 4 > n
            }
            while (l > 0 && busy(l - 1, t, l, bb)) l--
            while (rr < w && busy(rr, t, rr + 1, bb)) rr++
            while (t > 0 && busy(l, t - 1, rr, t)) t--
            while (bb < h && busy(l, bb, rr, bb + 1)) bb++
            out.add(Rect(r.left + l, r.top + t, r.left + rr, r.top + bb))
        }
    }

    /** 深色配色下该不该保持原色：白底的图表跟着反色才不刺眼，照片和彩图保持原样。 */
    private fun colourful(b: Bitmap, r: Rect): Boolean {
        val n = 24; var white = 0; var all = 0
        for (j in 0 until n) for (i in 0 until n) { val c = b.getPixel(r.left + (r.width() - 1) * i / (n - 1), r.top + (r.height() - 1) * j / (n - 1)); all++; if ((c shr 16) and 255 > 236 && (c shr 8) and 255 > 236 && c and 255 > 232) white++ }
        return white < all * 0.42f
    }

    // ---------- 放大看局部 ----------

    /** 把现在这屏放大 [z] 倍以后，以 ([ox], [oy]) 为左上角的一屏重新画清楚。画好交给 [done]，由它负责还回来。 */
    fun loupe(x: Shot, ox: Float, oy: Float, z: Float, done: (Bitmap?) -> Unit) = task("loupe") { pdf ->
        var b: Bitmap? = null
        try {
            b = synchronized(lock) { spare.removeLastOrNull() } ?: Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888).also { it.setHasAlpha(false) }; b.eraseColor(-1)
            for (q in x.stop.pieces) {
                val i = infos[q.page] ?: continue; if (bad[q.page] != null) continue
                val x0 = max(0, Math.round((q.x0 * z - ox) * s)); val y0 = max(0, Math.round((q.y0 * z - oy) * s)); val x1 = min(sw, Math.round((q.x1 * z - ox) * s)); val y1 = min(sh, Math.round((q.y1 * z - oy) * s)); if (x1 <= x0 || y1 <= y0) continue
                val k = q.scale * s * z; val sx = q.sx + (x0 - (q.x0 * z - ox) * s) / k; val sy = q.sy + (y0 - (q.y0 * z - oy) * s) / k
                pdf.draw(q.page, b, x0, y0, x1, y1, sx, sy, k, i.skew, null); if (look.clean > 0 && Tone.needed(i)) Toner.apply(b, x0, y0, x1, y1, i, sx, sy, k, look.clean)
            }
            b.prepareToDraw()
        } catch (e: Throwable) { Logs.e("放大时出错", e); b = null }
        val r = b; App.ui { done(r) }
    }
    private val spare = ArrayList<Bitmap>()
    fun recycle(b: Bitmap?) { if (b != null) synchronized(lock) { if (closed || b.width != sw || spare.size >= 2) b.recycle() else spare.add(b) } }

    // ---------- 链接、文字 ----------

    /** 页面坐标换成屏幕上的一块（设计尺寸）。不在这一屏上的返回 null。 */
    private fun place(st: Stop, page: Int, b: Box): RectF? {
        for (q in st.pieces) if (q.page == page) { val cx = (b.x0 + b.x1) / 2; val cy = (b.y0 + b.y1) / 2; if (cx >= q.sx && cx <= q.ex && cy >= q.sy && cy <= q.ey) return RectF(q.px(b.x0), q.py(b.y0), q.px(b.x1), q.py(b.y1)) }
        return null
    }
    private val extras = Runnable {
        val c = cur ?: return@Runnable; if (closed) return@Runnable
        task("links") { pdf ->
            val l = ArrayList<LinkHit>()
            for (p in c.stop.pieces.map { it.page }.distinct()) { if (bad[p] != null) continue; val m = skew(pdf, p); for (k in pdf.links(p)) { val b = m?.box(k.box.x0, k.box.y0, k.box.x1, k.box.y1) ?: k.box; place(c.stop, p, b)?.let { r -> if (r.width() > 6 && r.height() > 4) l.add(LinkHit(r, k)) } } }
            l.sortWith(compareBy({ (it.rect.top / 14).toInt() }, { it.rect.left }))
            App.ui { if (cur === c) { links = l; host.onInfo() } }
        }
    }
    private fun skew(pdf: Pdf, p: Int): Mat? { val i = infos[p] ?: return null; return if (i.skew == 0f) null else pdf.straight(i.skew, i.w, i.h) }

    /** 这一页上第 [a] 到 [b] 个字在屏幕上的位置。 */
    fun rectsFor(page: Int, a: Int, b: Int, done: (List<RectF>) -> Unit) = task("rects") { pdf ->
        val c = cur; val out = ArrayList<RectF>()
        if (c != null && bad[page] == null) {
            val t = pdf.text(page); val m = skew(pdf, page)
            for (i in a until min(b, t.text.size)) {
                val x0 = t.rects[i * 4]; val y0 = t.rects[i * 4 + 1]; val x1 = t.rects[i * 4 + 2]; val y1 = t.rects[i * 4 + 3]; if (x1 <= x0) continue
                val r = place(c.stop, page, m?.box(x0, y0, x1, y1) ?: Box(x0, y0, x1, y1)) ?: continue; val l = out.lastOrNull()
                if (l != null && abs(l.top - r.top) < r.height() * 0.5f && r.left - l.right < r.height()) l.union(r) else out.add(r)
            }
        }
        App.ui { done(out) }
    }
    /** 这一屏开头的几个字，给书签当名字。 */
    fun snippet(done: (String) -> Unit) {
        val c = cur ?: return
        task("snippet") { pdf ->
            val q = c.stop.pieces[0]; val t = if (bad[q.page] != null) null else pdf.text(q.page); val m = skew(pdf, q.page); val sb = StringBuilder()
            if (t != null) for (l in t.lines) { val b = m?.box(l.box.x0, l.box.y0, l.box.x1, l.box.y1) ?: l.box; if ((b.y0 + b.y1) / 2 < q.sy || (b.y0 + b.y1) / 2 > q.ey || (b.x0 + b.x1) / 2 < q.sx || (b.x0 + b.x1) / 2 > q.ex) continue; sb.append(t.text, l.a, l.b - l.a); if (sb.length > 60) break; if (sb.isNotEmpty() && sb.last().code < 0x2E80) sb.append(' ') }
            val x = sb.toString().replace(Regex("\\s+"), " ").trim().take(80); App.ui { done(x) }
        }
    }

    // ---------- 小图、搜索 ----------

    fun thumb(page: Int): Bitmap? { val k = look.kind; return Thumbs.get(row.id, k, page) ?: run { side?.thumb(page, k); null } }
    fun search(q: String, done: (List<Side.Found>, Int, Boolean) -> Unit) { side?.search(q, done) ?: done(emptyList(), 0, true) }
    fun stopSearch() { side?.stopSearch() }

    // ---------- 收尾 ----------

    fun lowMemory() { synchronized(lock) { for (b in free) b.recycle(); made -= free.size; free.clear(); for (b in spare) b.recycle(); spare.clear() }; Thumbs.trim(); task("trim") { Context.shrinkStore(20) } }

    fun close() {
        if (closed) return
        synchronized(lock) { closed = true; cookie?.stop(); lock.notifyAll() }
        App.main.removeCallbacks(restyleNow); App.main.removeCallbacks(extras); App.main.removeCallbacks(tooLong); App.main.removeCallbacks(stuck); side?.close(); val c = cur
        // 当前这屏还在退场动画里，晚一点再回收
        App.main.postDelayed({ synchronized(lock) { for (x in shots.values) x.bmp.recycle(); shots.clear(); if (c != null && !c.bmp.isRecycled) c.bmp.recycle(); for (b in free) b.recycle(); free.clear(); for (b in spare) b.recycle(); spare.clear() } }, 900)
    }

    companion object {
        private const val MAX = 6
        private const val LIMIT = 230L shl 20
    }
}

/** 去灰底这一步分给几个线程一起做。 */
object Toner {
    private val n = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
    private val pool = Executors.newFixedThreadPool(n) { r -> Thread(r, "tone").apply { isDaemon = true } }

    fun apply(b: Bitmap, x0: Int, y0: Int, x1: Int, y1: Int, i: PageInfo, sx: Float, sy: Float, z: Float, strength: Int) {
        val t = Tone(i.shade!!, i.black, strength); val w = x1 - x0; val h = y1 - y0; if (w <= 0 || h <= 0) return
        val m = if (h < 200) 1 else n; val js = ArrayList<Future<*>>()
        for (k in 0 until m) { val a = y0 + h * k / m; val e = y0 + h * (k + 1) / m; js.add(pool.submit { val px = IntArray(w * (e - a)); b.getPixels(px, 0, w, x0, a, w, e - a); t.apply(px, w, 0, 0, w, e - a, sx / i.w, 1 / z / i.w, (sy + (a - y0) / z) / i.h, 1 / z / i.h); b.setPixels(px, 0, w, x0, a, w, e - a) }) }
        for (j in js) j.get()
    }
}
