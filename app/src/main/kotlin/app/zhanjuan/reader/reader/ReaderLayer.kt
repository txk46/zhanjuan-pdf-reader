package app.zhanjuan.reader.reader

import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import app.zhanjuan.core.Mode
import app.zhanjuan.reader.App
import app.zhanjuan.reader.Logs
import app.zhanjuan.reader.data.*
import app.zhanjuan.reader.ui.*
import kotlin.math.max
import kotlin.math.min

/** 画面换配色：浅色配色把白纸染成底色；深色配色把明暗翻过来，颜色的色相不变。 */
object Ink {
    private val cache = HashMap<String, Paint>()
    val plain = Paint(Paint.FILTER_BITMAP_FLAG)
    fun paint(p: Palette): Paint = cache.getOrPut(p.id) {
        val m = ColorMatrix(); fun ch(c: Int, s: Int) = ((c shr s) and 255).toFloat()
        if (!p.dark) m.setScale(ch(p.bg, 16) / 255f, ch(p.bg, 8) / 255f, ch(p.bg, 0) / 255f, 1f)
        else {
            val k = floatArrayOf((ch(p.ink, 16) - ch(p.bg, 16)) / 255f, (ch(p.ink, 8) - ch(p.bg, 8)) / 255f, (ch(p.ink, 0) - ch(p.bg, 0)) / 255f); val b = floatArrayOf(ch(p.bg, 16), ch(p.bg, 8), ch(p.bg, 0))
            // 每个通道 c 变成 底色 + (字色 - 底色) × (255 - 亮度 + (c - 亮度)) / 255
            val r = floatArrayOf(0.402f, -1.174f, -0.228f); val g = floatArrayOf(-0.598f, -0.174f, -0.228f); val bl = floatArrayOf(-0.598f, -1.174f, 0.772f); val rows = arrayOf(r, g, bl)
            val a = FloatArray(20); for (i in 0..2) { for (j in 0..2) a[i * 5 + j] = k[i] * rows[i][j]; a[i * 5 + 4] = k[i] * 255 + b[i] }; a[18] = 1f; m.set(a)
        }
        Paint(Paint.FILTER_BITMAP_FLAG).apply { colorFilter = ColorMatrixColorFilter(m) }
    }
}

/** 阅读页。 */
class ReaderLayer(stage: Stage, val row: BookRow, start: Pos? = null) : Layer(stage), Engine.Host {
    override val longOk get() = cur != null
    override val volumeKeys get() = true

    val engine = Engine(row, this)
    val cur get() = engine.cur
    private var old: Shot? = null
    private var dir = 0
    private val turn = Anim(stage, 1f)
    private var error: String? = null
    private val openedAt = SystemClock.uptimeMillis()
    private val meter = TurnMeter()
    private val dst = RectF()
    private val shade = Paint()

    /** 跳转前的位置，可以一键回去。 */
    var back: Pos? = null; private set
    private var backFresh = false
    var bookmarks: List<Bookmark> = emptyList(); private set
    private var flash: List<RectF> = emptyList()
    private val flashA = Anim(stage)
    private var flashNext: IntArray? = null

    init { start?.let { engine.startAt(it) } }

    override fun onShow() { engine.open(stage.width, stage.height); if (row.id > 0) Prefs.lastBook = row.id; Survey.pause = true; loadMarks(); tick(); Logs.i("阅读 ${row.id} 画面 ${stage.width}x${stage.height}") }
    override fun onHide() {
        meter.report(row.id); saveNow(); flushStats(); stopAuto(); sleepAt = 0; App.main.removeCallbacks(ticker); App.main.removeCallbacks(saver); App.main.removeCallbacks(settleFlip)
        engine.close(); Survey.pause = false; Survey.idle()
    }
    override fun onPause() { if (cur != null) { saveNow(); flushStats() }; pauseAuto() }
    override fun onResume() { shownAt = SystemClock.elapsedRealtime() }
    override fun onTheme() { engine.resize(stage.width, stage.height); redraw() }
    override fun onBack() { redraw() }

    fun loadMarks() { if (row.id < 0) return; App.bg { val b = Library.bookmarks(row.id); App.ui { bookmarks = b; redraw() } } }

    // ---------- 引擎回调 ----------

    override fun onShot(dir: Int) {
        val c = cur ?: return
        val animate = dir != 0 && flipTo < 0 && Prefs.anim != 0 && shown != null && shown !== c
        old?.held = false
        old = if (animate) shown else null; old?.held = true; this.dir = dir
        shown = c
        if (animate) { turn.set(0f); turn.to(1f, if (Prefs.anim == 1) 130 else 220) { old?.held = false; old = null } } else turn.set(1f)
        flash = emptyList()
        if (dir != 0) { backFresh = false; meter.ready() }
        flashNext?.let { f -> flashNext = null; App.main.postDelayed({ engine.rectsFor(f[0], f[1], f[2]) { r -> flash = r; flashA.set(1f); App.main.postDelayed({ flashA.to(0f, 600) { flash = emptyList() } }, 1800); redraw() } }, 30) }
        countPage(); scheduleSave(); restartAuto(); (stage.top as? ReaderMenu)?.refresh(); redraw()
    }
    private var shown: Shot? = null
    override fun onInfo() { (stage.top as? ReaderMenu)?.refresh(); redraw() }
    override fun onEdge(dir: Int) {
        // 从右往左翻的书，在第一页按右键多半是按反了，提示一下
        if (dir > 0) { stopAuto(); if (stage.top === this) finished() } else stage.toast(if (engine.rtl && lastKey == K.RIGHT) "这份文件从右往左翻，按左键往后看" else "已经是第一页")
    }
    override fun onFail(msg: String) { if (cur == null) { error = msg; redraw() } else stage.toast(msg, 8000) }
    override fun onLocked(wrong: Boolean) { if (stage.top === this) stage.push(PasswordLayer(this, wrong)) }

    private fun finished() {
        if (row.id < 0) { stage.toast("已经是最后一页"); return }
        stage.push(ConfirmLayer(stage, "读完了", "《${row.short}》已经到最后一页。", listOf("标为读完" to { App.write { Library.setState(row.id, BookRow.DONE) }; close() }, "再看看" to {}, "回书架" to { close() })))
    }

    // ---------- 进度保存与阅读统计 ----------

    private val saver = Runnable { saveNow() }
    private fun scheduleSave() { App.main.removeCallbacks(saver); App.main.postDelayed(saver, 350) }
    private fun saveNow() { App.main.removeCallbacks(saver); if (cur == null || row.id < 0) return; val a = engine.anchor; Library.saveProgress(row.id, a.page, a.at, engine.progress) }

    private var shownAt = 0L; private var sec = 0; private var pages = 0
    private fun countPage() {
        val now = SystemClock.elapsedRealtime()
        // 一屏停留超过三分钟，多半是人走开了，只算三分钟；一秒内翻走的不算读
        if (shownAt > 0) { val d = now - shownAt; if (d > 1000) { sec += (minOf(d, 180_000) / 1000).toInt(); pages++ } }
        shownAt = now; if (sec >= 60) flushStats(false)
    }
    private fun flushStats(close: Boolean = true) { if (row.id < 0) return; if (close) { countPage(); pages = maxOf(0, pages - 1) }; if (sec > 0) { Library.addReading(row.id, sec, pages); sec = 0; pages = 0 } }

    // ---------- 跳转 ----------

    /** 记下现在的位置再跳走。 */
    /** 跳走之前记下这一屏的位置，菜单里会多一个「回到原处」。 */
    fun mark(f: () -> Unit) { if (cur != null) { back = engine.pos; backFresh = true }; f() }
    fun goBack() { val b = back ?: return; val here = engine.pos; engine.jump(b); back = here; backFresh = true; stage.toast("已回到原处") }
    /** 跳过去以后，把第 [page] 页的第 [a] 到 [b] 个字闪一下。 */
    fun flashAfter(page: Int, a: Int, b: Int) { flashNext = intArrayOf(page, a, b) }

    // ---------- 定时器：时钟、日夜切换、休息 ----------

    /** 到点休息的时刻（开机毫秒），0 表示没设。 */
    var sleepAt = 0L; private set
    fun setSleep(min: Int) { sleepAt = if (min == 0) 0 else SystemClock.elapsedRealtime() + min * 60_000L }
    private val ticker = Runnable { tick() }
    private fun tick() {
        if (Prefs.autoNight && Theme.refresh()) stage.themeChanged()
        if (sleepAt > 0 && SystemClock.elapsedRealtime() >= sleepAt) { sleepAt = 0; stopAuto(); saveNow(); flushStats(); stage.push(SleepLayer(stage)) }
        redraw(); App.main.removeCallbacks(ticker); App.main.postDelayed(ticker, 15_000)
    }

    // ---------- 自动翻页 ----------

    private var auto = false; private var autoPaused = false; private var autoFrom = 0L; private var autoMs = 0L; private var autoUsed = 0L
    val autoOn get() = auto
    fun startAuto() { auto = true; autoPaused = false; restartAuto(); stage.toast("自动翻页已开始 · 确定键暂停，上下键调快慢，返回键结束", 3600) }
    fun stopAuto() { if (auto) { auto = false; App.main.removeCallbacks(autoTurn); redraw() } }
    private val autoTurn = Runnable { if (auto && !autoPaused) { if (stage.top === this) engine.turn(1) else restartAuto() } }
    /** 一屏停多久：满满一屏按设定的秒数，内容少的按比例缩短。 */
    private fun restartAuto() {
        App.main.removeCallbacks(autoTurn); if (!auto) return
        val s = cur?.stop; val fill = if (s == null) 1f else ((s.pieces.maxOf { it.y1 } - s.pieces.minOf { it.y0 }) / 990f).coerceIn(0.25f, 1f)
        autoMs = (Prefs.autoSec * 1000L * fill).toLong().coerceAtLeast(3000); autoUsed = 0; autoFrom = SystemClock.uptimeMillis()
        if (!autoPaused) App.main.postDelayed(autoTurn, autoMs)
    }
    private fun pauseAuto() { if (auto && !autoPaused) { autoPaused = true; autoUsed += SystemClock.uptimeMillis() - autoFrom; App.main.removeCallbacks(autoTurn); redraw() } }
    private fun resumeAuto() { if (auto && autoPaused) { autoPaused = false; autoFrom = SystemClock.uptimeMillis(); App.main.postDelayed(autoTurn, maxOf(1500, autoMs - autoUsed)); redraw() } }
    private fun autoSpeed(d: Int) { Prefs.autoSec = (Prefs.autoSec - d * 5).coerceIn(10, 300); restartAuto(); stage.toast("满屏停 ${Prefs.autoSec} 秒") }

    // ---------- 绘制 ----------

    /** 画一屏，深色配色下照片保持原色。 */
    private fun blit(c: Canvas, x: Shot, dx: Float, alpha: Int) {
        val dark = p.dark; val keep = dark && x.plain; val f = if (keep) Ink.plain else Ink.paint(p)
        f.alpha = alpha; c.drawBitmap(x.bmp, dx, 0f, f); f.alpha = 255
        if (dark && !keep && x.photos.isNotEmpty()) { Ink.plain.alpha = alpha; for (r in x.photos) { dst.set(r); dst.offset(dx, 0f); c.drawBitmap(x.bmp, r, dst, Ink.plain) }; Ink.plain.alpha = 255 }
    }

    override fun draw(c: Canvas) {
        val s = shown
        if (s == null || s.bmp.isRecycled) { waiting(c); return }
        if (flipTo >= 0) { flipping(c); return }
        c.drawColor(p.bg)
        val k = c.save(); c.scale(1 / stage.s, 1 / stage.s)
        val o = old?.takeIf { !it.bmp.isRecycled }; val t = turn.v; val w = stage.width.toFloat()
        if (o == null || t >= 1f) blit(c, s, 0f, 255)
        else when (Prefs.anim) {
            2 -> { val x = w * (1 - t) * dir; blit(c, o, x - w * dir, 255); blit(c, s, x, 255) }
            3 -> if (dir > 0) { blit(c, s, 0f, 255); val x = -w * t; edge(c, x + w); blit(c, o, x, 255) } else { blit(c, o, 0f, 255); val x = -w * (1 - t); edge(c, x + w); blit(c, s, x, 255) }
            else -> { blit(c, o, 0f, 255); blit(c, s, 0f, (t * 255).toInt()) }
        }
        meter.drawn(o != null && t < 1f); if (meter.full) meter.report(row.id)
        c.restoreToCount(k)
        if (flash.isNotEmpty()) { shade.color = Theme.alpha(p.acc, 0.25f * flashA.v); for (r in flash) c.drawRect(r.left - 3, r.top - 3, r.right + 3, r.bottom + 3, shade) }
        s.broken?.let { m -> val t2 = "第 ${s.page + 1} 页：$m"; val tw = T.width(t2, 26f) + 64; T.pill(c, (W - tw) / 2, H / 2 - 40, (W + tw) / 2, H / 2 + 40, p.panel); T.text(c, t2, W / 2, H / 2 + 10, 26f, p.sub, 400, 1) }
        if (!s.full) footer(c, s)
        if (auto) {
            val used = autoUsed + if (autoPaused) 0 else SystemClock.uptimeMillis() - autoFrom
            T.rect(c, 0f, H - 4, W * (used.toFloat() / maxOf(1, autoMs)).coerceIn(0f, 1f), H, Theme.alpha(p.sub, if (autoPaused) 0.35f else 0.7f))
            if (autoPaused) T.text(c, "已暂停 · 确定键继续", W / 2, H - 44, 22f, p.sub, 400, 1)
            if (!autoPaused && stage.top === this) stage.postInvalidateDelayed(200)
        }
    }

    /** 翻页时页边的一道浅影。 */
    private fun edge(c: Canvas, x: Float) { for (i in 0 until 12) { shade.color = Theme.alpha(0xFF000000.toInt(), 0.05f * (1 - i / 12f)); c.drawRect(x + i * 2, 0f, x + i * 2 + 2, stage.height.toFloat(), shade) } }

    private fun waiting(c: Canvas) {
        c.drawColor(p.bg)
        val e = error
        if (e != null) { T.text(c, "《${row.short}》打不开", W / 2, 500f, 40f, p.ink, 700, 1, W - 300); T.lines(c, T.wrap(e, 28f, 400, W - 400, 3), W / 2, 566f, 28f, 44f, p.sub, 400, 1); T.text(c, "按返回键回书架", W / 2, 720f, 24f, p.sub, 400, 1); return }
        if (SystemClock.uptimeMillis() - openedAt > 500) T.text(c, "正在打开《${row.short}》…", W / 2, 550f, 30f, p.sub, 400, 1, W - 300) else stage.postInvalidateDelayed(120)
    }

    fun chapter(i: Int = engine.tocHere): String = engine.toc.getOrNull(i)?.title ?: ""

    private fun footer(c: Canvas, s: Shot) {
        if (Prefs.footer == 0 && !Prefs.clock) return
        val y = H - 20; val x0 = 40f; var right = W - 40
        if (Prefs.clock) { val w = T.text(c, Fmt.clock(), right, y, 21f, p.sub, 400, 2); right -= w + 32 }
        if (Prefs.footer != 0) {
            right -= T.text(c, place(s), right, y, 21f, p.sub, 400, 2) + 22
            // 这一页分成几屏、现在是第几屏
            val st = s.stop; if (st.of in 2..12) { val dw = 14f; val g = 6f; var x = right - st.of * (dw + g) + g; for (k in 0 until st.of) { T.round(c, x, y - 9, x + dw, y - 5, 2f, if (k == st.index) p.sub else Theme.alpha(p.sub, .3f)); x += dw + g }; right -= st.of * (dw + g) + 22 }
            T.text(c, chapter().ifEmpty { row.short }, x0, y, 21f, p.sub, 400, 0, right - x0 - 40)
        }
    }

    /** 页脚右侧的进度文字。 */
    fun place(s: Shot, mode: Int = Prefs.footer): String {
        val n = engine.count; val pg = s.stop.pieces.map { it.page }.distinct().sorted(); val a = if (pg.size > 1) "${pg.first() + 1}–${pg.last() + 1}" else "${s.page + 1}"
        if (mode == 3) { val t = engine.toc; val i = engine.tocHere; val next = (i + 1 until t.size).firstOrNull { t[it].page > s.stop.last }?.let { t[it].page } ?: n; val left = next - s.stop.last - 1; if (i >= 0 || t.isNotEmpty()) return if (left <= 0) "本章最后一页" else "本章还有 $left 页" }
        return if (mode == 2) Fmt.percent(engine.progress) else "$a / $n"
    }

    // ---------- 快翻 ----------

    /** 按住翻页键时翻到第几页，-1 表示没在快翻。 */
    private var flipTo = -1; private var flipDir = 0; private var heldFrom = 0L; private var lastStep = 0L
    private val settleFlip = Runnable { endFlip() }

    private fun flipStep(d: Int) {
        val now = SystemClock.uptimeMillis(); val n = engine.count; if (n <= 1) return
        if (flipTo < 0) { flipTo = cur?.page ?: 0; flipDir = d; heldFrom = now; lastStep = 0 }
        val t = now - heldFrom; if (now - lastStep < (if (t < 2000) 150 else if (t < 5000) 80 else 45)) { App.main.removeCallbacks(settleFlip); App.main.postDelayed(settleFlip, 600); return }
        lastStep = now; val step = if (t > 9000) 4 else if (t > 6000) 2 else 1
        flipTo = (flipTo + d * step).coerceIn(0, n - 1); engine.thumb(flipTo); for (k in 1..3) (flipTo + d * k).takeIf { it in 0 until n }?.let { engine.thumb(it) }
        App.main.removeCallbacks(settleFlip); App.main.postDelayed(settleFlip, 600); redraw()
    }
    private fun endFlip() {
        App.main.removeCallbacks(settleFlip); val t = flipTo; if (t < 0) return; flipTo = -1
        if (t != cur?.page) { backFresh = false; engine.jump(Pos(t)); meter.start(0) } ; redraw()
    }
    override fun up(k: K) { if (flipTo >= 0) endFlip() }

    private fun flipping(c: Canvas) {
        c.drawColor(p.bg); val t = flipTo; val b = engine.thumb(t); val top = 60f; val bottom = H - 170
        if (b != null) {
            val k = min((W - 200) / b.width, (bottom - top) / b.height); val w = b.width * k; val h = b.height * k; dst.set((W - w) / 2, top + (bottom - top - h) / 2, (W + w) / 2, top + (bottom - top + h) / 2)
            c.drawBitmap(b, null, dst, if (p.dark) Ink.paint(p) else Ink.plain); T.ring(c, dst.left, dst.top, dst.right, dst.bottom, 4f, 1.5f, p.line)
        } else { val i = engine.info(t); val ar = if (i != null) i.w / i.h else engine.stats?.let { it.w / it.h } ?: 0.707f; val h = bottom - top; val w = min(W - 200, h * ar); T.round(c, (W - w) / 2, top, (W + w) / 2, bottom, 6f, p.panel); T.ring(c, (W - w) / 2, top, (W + w) / 2, bottom, 6f, 1.5f, p.line); T.text(c, "${t + 1}", W / 2, H / 2, 64f, p.sub, 400, 1) }
        val a = "第 ${t + 1} 页 / 共 ${engine.count} 页"; val ch = engine.toc.getOrNull(engine.tocAt(t))?.title ?: ""; val wa = T.width(a, 30f, 700); val wb = if (ch.isEmpty()) 0f else minOf(T.width(ch, 26f, 400), 760f) + 32; val w0 = wa + wb + 88; val x = (W - w0) / 2; val y = H - 130
        T.pill(c, x, y, x + w0, y + 76, p.acc); T.text(c, a, x + 44, y + 49, 30f, p.onAcc, 700); if (wb > 0) T.text(c, ch, x + 44 + wa + 32, y + 47, 26f, Theme.alpha(p.onAcc, .75f), 400, 0, wb - 30)
    }

    // ---------- 按键 ----------

    /** 从右往左读的文件，左键是往后。 */
    private fun way(k: K): Int = when (k) {
        K.RIGHT -> if (engine.rtl) -1 else 1; K.LEFT -> if (engine.rtl) 1 else -1
        K.DOWN, K.NEXT -> 1; K.UP, K.PREV -> -1; else -> 0
    }

    private var lastKey: K? = null
    override fun key(e: Key): Boolean {
        lastKey = e.k
        if (cur == null) { if (e.k == K.BACK && e.repeat == 0) close(); return true }
        if (auto) when (e.k) {
            K.OK, K.PLAY -> { if (e.repeat == 0) { if (autoPaused) resumeAuto() else pauseAuto() }; return true }
            K.BACK -> { if (e.repeat == 0) { stopAuto(); stage.toast("自动翻页已结束") }; return true }
            K.UP -> { if (e.repeat % 3 == 0) autoSpeed(1); return true }
            K.DOWN -> { if (e.repeat % 3 == 0) autoSpeed(-1); return true }
            else -> {}
        }
        val d = way(e.k)
        if (d != 0) {
            val upDown = (e.k == K.UP || e.k == K.DOWN) && Prefs.upDown != 0
            if (e.repeat > 0 && !(upDown && Prefs.upDown == 2)) { flipStep(d); return true }
            if (e.repeat == 0) meter.start(stage.keyAt)
            // 按住上下键跳章时，隔几下才跳一次，不然一眨眼就跳过头了
            if (upDown) { if (Prefs.upDown == 1) engine.page(d) else if (e.repeat % 6 == 0) chapterStep(d) } else engine.turn(d)
            return true
        }
        if (flipTo >= 0) endFlip()
        when (e.k) {
            K.CH_NEXT -> if (e.repeat == 0) chapterStep(1)
            K.CH_PREV -> if (e.repeat == 0) chapterStep(-1)
            K.OK -> stage.push(ReaderMenu(this, backFresh))
            K.OK_LONG -> stage.push(LoupeLayer(this, cur!!))
            K.MENU -> if (e.repeat == 0) stage.push(Panels.look(this))
            K.PLAY -> if (e.repeat == 0) startAuto()
            K.BACK -> { if (e.repeat == 0) close() }
            else -> return false
        }
        return true
    }
    override fun tap(x: Float, y: Float) { when { x < W * 0.3f -> engine.turn(-1); x > W * 0.7f -> engine.turn(1); else -> stage.push(ReaderMenu(this, backFresh)) } }
    override fun wheel(dir: Int) { engine.turn(dir) }
    override fun swipe(dir: Int) { engine.turn(dir) }

    /** 跳到上一章或下一章。不在章首时，往回跳先回到本章开头。没有目录就翻整页。 */
    fun chapterStep(d: Int) {
        val t = engine.toc; if (t.isEmpty()) { engine.page(d); return }
        val c = cur ?: return; val i = engine.tocStep(d)
        if (i >= 0) { engine.goToc(t[i]); stage.toast(t[i].title, 1500) }
        else if (d > 0) stage.toast("已经是最后一章")
        else if (c.page > 0 || c.stop.index > 0) mark { engine.goPage(0) } else stage.toast("已经是开头")
    }

    // ---------- 书签 ----------

    /** 落在这一屏里的书签。 */
    fun bookmarkHere(): Bookmark? { val s = cur ?: return null; return bookmarks.firstOrNull { b -> s.stop.pieces.any { q -> q.page == b.page && engine.info(q.page)?.let { i -> val y = b.at / 10000 / 9999f * i.h; val x = b.at % 10000 / 9999f * i.w; y >= q.sy - 1 && y <= q.ey && x >= q.sx - 1 && x <= q.ex } == true } } }
    fun toggleBookmark() {
        if (row.id < 0) return
        val b = bookmarkHere(); val a = engine.pos
        if (b != null) { App.write { Library.deleteBookmark(b.id); App.ui { loadMarks() } }; stage.toast("已取消书签") }
        else engine.snippet { t -> App.write { Library.addBookmark(row.id, a.page, a.at, t); App.ui { loadMarks() } }; stage.toast("已加书签") }
    }
}

/** 到点休息：画面渐黑，并允许投影仪按自己的设置熄屏。 */
class SleepLayer(stage: Stage) : Layer(stage) {
    override val enterMs get() = 1500L
    private val text = Anim(stage, 1f)
    private val rest = Runnable { text.to(0f, 3000); stage.keepScreenOn = false; Logs.i("定时休息：允许系统熄屏") }
    private fun arm() { App.main.removeCallbacks(rest); text.set(1f); App.main.postDelayed(rest, 20_000) }
    override fun onShow() { Logs.i("定时休息：到点"); arm() }
    /** 熄屏后被唤醒：重新显示提示，免得对着黑屏不知道该按什么。 */
    override fun onResume() = arm()
    override fun onHide() { App.main.removeCallbacks(rest); stage.keepScreenOn = true }
    override fun draw(c: Canvas) {
        c.drawColor(0xFF000000.toInt()); val a = text.v; if (a <= 0f) return
        T.text(c, "该休息了", W / 2, 520f, 48f, Theme.alpha(0xFFB0A898.toInt(), a), 400, 1); T.text(c, "进度已保存，按任意键继续读", W / 2, 590f, 26f, Theme.alpha(0xFF6A645A.toInt(), a), 400, 1)
    }
    override fun key(e: Key): Boolean { if (e.repeat == 0) close(); return true }
    override fun tap(x: Float, y: Float) = close()
}
