package app.zhanjuan.reader.reader

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import app.zhanjuan.core.Mode
import app.zhanjuan.reader.App
import app.zhanjuan.reader.data.*
import app.zhanjuan.reader.transfer.Qr
import app.zhanjuan.reader.ui.*
import kotlin.math.max
import kotlin.math.min

/** 确定键呼出的底部菜单。上方仍能看到正文。 */
class ReaderMenu(private val r: ReaderLayer, private val backFirst: Boolean) : Layer(r.stage) {
    override val opaque get() = false
    private class Item(val label: String, val f: () -> Unit)
    private var items = listOf<Item>()
    private var i = 0
    private var moved = false

    override fun onShow() = build()

    private fun build() {
        val l = ArrayList<Item>(); var first = -1; val e = r.engine
        if (r.back != null) { l.add(Item("回到原处") { close(); r.goBack() }); if (backFirst) first = 0 }
        if (e.links.isNotEmpty()) l.add(Item("链接 ${e.links.size}") { swap(LinkLayer(r)) })
        if (first < 0) first = l.size
        l.add(Item("目录") { swap(TocLayer(r)) })
        l.add(Item("总览") { swap(GridLayer(r)) })
        l.add(Item("跳页") { swap(JumpLayer(r)) })
        l.add(Item("书签") { swap(BookmarkLayer(r)) })
        l.add(Item("搜索") { swap(SearchLayer(r)) })
        l.add(Item("显示") { swap(Panels.look(r)) })
        l.add(Item("配色") { swap(Panels.palette(stage)) })
        l.add(Item("放大") { val c = r.cur; if (c != null) swap(LoupeLayer(r, c)) })
        l.add(Item("自动翻页") { close(); r.startAuto() })
        l.add(Item("更多") { swap(Panels.more(r)) })
        val keep = items.getOrNull(i)?.label; items = l
        i = if (moved) l.indexOfFirst { it.label == keep }.takeIf { it >= 0 } ?: first else first
    }
    /** 链接是翻页之后才查出来的，菜单已经开着就补上。 */
    fun refresh() { build(); redraw() }

    /** 打开下一级时自己退场，返回键直接回到正文。 */
    private fun swap(l: Layer) { stage.pop(this, false); stage.push(l) }

    override fun draw(c: Canvas) {
        val h = 212f; val y = H - h * vis.v; val x0 = 72f
        T.rect(c, 0f, y, W, H + 2, p.panel); T.rect(c, 0f, y - 1.5f, W, y, p.line)
        val s = r.cur
        if (s != null) {
            val right = listOf("第 ${r.place(s, 1)} 页", Fmt.percent(r.engine.progress), Fmt.clock()).joinToString("   ")
            val w = T.text(c, right, W - x0, y + 66, 26f, p.sub, 400, 2)
            val ch = r.chapter(); val t = r.row.short; val tw = T.text(c, t, x0, y + 66, 28f, p.ink, 700, 0, 700f)
            if (ch.isNotEmpty() && ch != t) T.text(c, ch, x0 + tw + 32, y + 66, 26f, p.sub, 400, 0, W - x0 * 2 - tw - w - 80)
        }
        val ws = items.map { T.width(it.label, 30f, 500) }; val gap = 10f
        val pad = ((W - 2 * x0 + 60 - gap * (items.size - 1) - ws.sum()) / items.size / 2).coerceIn(14f, 32f)
        var x = x0 - pad.coerceAtMost(30f); val cy = y + 144
        for ((k, it) in items.withIndex()) {
            val w = ws[k] + pad * 2; val on = k == i
            if (on) T.pill(c, x, cy - 33, x + w, cy + 33, p.acc)
            T.text(c, it.label, x + w / 2, cy + 30 * .38f, 30f, if (on) p.onAcc else p.ink, if (on) 500 else 400, 1)
            hit(x, cy - 44, x + w, cy + 44) { i = k; key(Key(K.OK)) }
            x += w + gap
        }
    }

    override fun key(e: Key): Boolean {
        when (e.k) {
            K.LEFT -> { moved = true; i = if (i > 0) i - 1 else if (e.repeat == 0) items.size - 1 else 0 }
            K.RIGHT -> { moved = true; i = if (i < items.size - 1) i + 1 else if (e.repeat == 0) 0 else i }
            K.OK -> if (e.repeat == 0) items[i].f()
            K.MENU -> if (e.repeat == 0) swap(Panels.look(r))
            K.UP, K.DOWN -> if (e.repeat == 0) close()
            K.BACK -> return false
            K.NEXT, K.PREV -> { close(); r.key(e) }
            else -> {}
        }
        return true
    }
    override fun miss() = close()
}

/** 左侧抽屉：目录、书签共用的骨架。 */
abstract class Drawer(protected val r: ReaderLayer, private val title: String, rowH: Float) : Layer(r.stage) {
    override val opaque get() = false
    protected open val width get() = W / 2
    protected val list = Lister(this, rowH)
    protected open val hint get() = ""
    protected open val empty get() = ""
    protected open val count get() = ""
    protected abstract fun row(c: Canvas, i: Int, x: Float, y: Float, w: Float, on: Boolean)
    override fun draw(c: Canvas) {
        val x = -width * (1 - vis.v)
        T.rect(c, x - 2, 0f, x + width, H, p.panel); T.rect(c, x + width, 0f, x + width + 1.5f, H, p.line)
        val tw = T.text(c, title, x + 64, 100f, 40f, p.ink, 700); if (count.isNotEmpty()) T.text(c, count, x + 64 + tw + 20, 100f, 24f, p.sub)
        if (list.count == 0) { T.lines(c, T.wrap(empty, 28f, 400, width - 150), x + 64, 200f, 28f, 46f, p.sub); return }
        list.draw(c, x + 28, 140f, width - 80, H - 140 - (if (hint.isEmpty()) 30 else 88)) { i, y, on -> row(c, i, x + 28, y, width - 80, on) }
        if (hint.isNotEmpty()) T.text(c, hint, x + 64, H - 40, 22f, p.sub)
    }
    override fun miss() = close()
    override fun key(e: Key): Boolean {
        when (e.k) {
            K.UP -> list.step(-1, e.repeat); K.DOWN -> list.step(1, e.repeat)
            K.PREV, K.CH_PREV -> list.move(-8); K.NEXT, K.CH_NEXT -> list.move(8)
            K.OK -> if (e.repeat == 0 && list.count > 0) ok(list.i)
            K.BACK -> return false
            K.MENU -> close()
            else -> {}
        }
        return true
    }
    protected abstract fun ok(i: Int)
}

class TocLayer(r: ReaderLayer) : Drawer(r, "目录", 70f) {
    private val toc = r.engine.toc; private val here = r.engine.tocHere
    private val base = toc.minOfOrNull { it.level } ?: 0
    init { list.reset(toc.size, maxOf(0, here)) }
    override val empty get() = "这份文件没有目录。可以用「总览」看着小图找页，或者用「跳页」。"
    override val count get() = if (toc.isEmpty()) "" else "${toc.size} 条"
    private val deep = toc.any { it.level > base }
    override val hint get() = if (deep) "左右键 跳到上一个、下一个大标题" else if (toc.size > 16) "左右键 一次走八条" else ""
    override fun row(c: Canvas, i: Int, x: Float, y: Float, w: Float, on: Boolean) {
        val e = toc[i]; val cy = y + 35; val lv = minOf(e.level - base, 4); val ink = if (on) p.onAcc else if (lv == 0 || i == here) p.ink else p.sub
        if (on) T.pill(c, x, y + 4, x + w, y + 66, p.acc)
        val pw = T.text(c, "${e.page + 1}", x + w - 30, cy + 9, 24f, if (on) p.onAcc else p.sub, 400, 2)
        val lx = x + 36 + lv * 34f
        if (i == here) T.circle(c, lx - 18, cy, 5f, if (on) p.onAcc else p.acc)
        T.text(c, e.title, lx, cy + 29 * .38f, 29f, ink, if (i == here || lv == 0 && deep) 700 else 400, 0, w - (lx - x) - pw - 60)
    }
    override fun key(e: Key): Boolean {
        if (e.k == K.LEFT || e.k == K.RIGHT) {
            if (toc.isEmpty()) return true
            if (!deep) { list.move(if (e.k == K.LEFT) -8 else 8); return true }
            val d = if (e.k == K.LEFT) -1 else 1; var k = list.i + d
            while (k in toc.indices && toc[k].level != base) k += d
            if (k in toc.indices) list.move(k - list.i) else if (d < 0) list.move(-list.i)
            return true
        }
        return super.key(e)
    }
    override fun ok(i: Int) { close(); r.mark { r.engine.goToc(toc[i]) } }
}

class BookmarkLayer(r: ReaderLayer) : Drawer(r, "书签", 104f) {
    private var l = r.bookmarks; private var here = r.bookmarkHere()
    init { list.reset(l.size + 1) }
    override val count get() = if (l.isEmpty()) "" else "${l.size} 条"
    override val hint get() = if (l.isEmpty()) "" else "确定 跳转 · 右键 删除"
    // 书签列表和行数要一起换，不然换到一半时重画会越界
    private fun reload() { App.bg { val n = Library.bookmarks(r.row.id); App.ui { l = n; list.reset(n.size + 1, minOf(list.i, n.size)); r.loadMarks(); redraw(); App.main.postDelayed({ here = r.bookmarkHere(); redraw() }, 60) } } }
    override fun row(c: Canvas, i: Int, x: Float, y: Float, w: Float, on: Boolean) {
        if (on) T.round(c, x, y + 5, x + w, y + 99, 28f, p.acc)
        val ink = if (on) p.onAcc else p.ink; val sub = if (on) Theme.mix(p.acc, p.onAcc, .72f) else p.sub
        if (i == 0) { T.text(c, if (here != null) "取消这一屏的书签" else "在这一屏加书签", x + 36, y + 62, 30f, ink, 500); return }
        val b = l.getOrNull(i - 1) ?: return
        T.text(c, b.text.ifEmpty { "第 ${b.page + 1} 页" }, x + 36, y + 47, 28f, ink, 400, 0, w - 72)
        T.text(c, listOf("第 ${b.page + 1} 页", r.engine.toc.getOrNull(r.engine.tocAt(b.page, Pos(b.page, b.at).y - 0.012f, if (r.engine.mode == Mode.FLOW) 0.3f else 1f))?.title ?: "", Fmt.ago(b.time)).filter { it.isNotEmpty() }.joinToString(" · "), x + 36, y + 82, 21f, sub, 400, 0, w - 72)
    }
    override fun ok(i: Int) {
        if (i == 0) { r.toggleBookmark(); App.main.postDelayed({ reload() }, 150); return }
        val b = l.getOrNull(i - 1) ?: return; close(); r.mark { r.engine.jump(Pos(b.page, b.at)) }
    }
    override fun key(e: Key): Boolean {
        if (e.k == K.RIGHT && list.i > 0 && e.repeat == 0) { val b = l.getOrNull(list.i - 1) ?: return true; stage.push(ConfirmLayer(stage, "删除这条书签？", b.text.take(60), listOf("删除" to { App.write { Library.deleteBookmark(b.id); App.ui { reload() } } }, "取消" to {}), 1)); return true }
        return super.key(e)
    }
}

/** 跳页：左右键一页一页走，按住越走越快；上下键按章跳。上方显示目标页的小图。 */
class JumpLayer(private val r: ReaderLayer) : Layer(r.stage) {
    override val opaque get() = false
    private val n = r.engine.count
    private val start = r.cur?.page ?: 0
    private var page = start
    private val t get() = r.engine.toc

    override fun draw(c: Canvas) {
        val h = 270f; val y = H - h * vis.v; val x0 = 96f; val x1 = W - 96
        val by = y + 136; val w = x1 - x0; val q = if (n > 1) page / (n - 1f) else 0f; val px = x0 + w * q
        // 目标页的小图
        val b = r.engine.thumb(page); val th = 330f
        if (vis.v > 0.9f) {
            val ar = if (b != null) b.width / b.height.toFloat() else r.engine.stats?.let { it.w / it.h } ?: 0.707f; val tw = th * ar; val tx = (px - tw / 2).coerceIn(40f, W - 40 - tw); val ty = y - th - 34
            T.round(c, tx - 8, ty - 8, tx + tw + 8, ty + th + 8, 12f, p.panel); T.ring(c, tx - 8, ty - 8, tx + tw + 8, ty + th + 8, 12f, 1.5f, p.line)
            if (b != null) c.drawBitmap(b, null, RectF(tx, ty, tx + tw, ty + th), if (p.dark) Ink.paint(p) else Ink.plain) else T.text(c, "${page + 1}", tx + tw / 2, ty + th / 2 + 16, 44f, p.sub, 400, 1)
        }
        T.rect(c, 0f, y, W, H + 2, p.panel); T.rect(c, 0f, y - 1.5f, W, y, p.line)
        val ci = r.engine.tocAt(page); T.text(c, t.getOrNull(ci)?.title ?: r.row.short, x0, y + 72, 32f, p.ink, 700, 0, W - 620)
        T.text(c, "第 ${page + 1} 页 / 共 $n 页", x1, y + 72, 28f, p.sub, 400, 2)
        T.round(c, x0, by - 3, x1, by + 3, 3f, p.line); T.round(c, x0, by - 3, px, by + 3, 3f, p.acc)
        val base = t.minOfOrNull { it.level } ?: 0; val marks = t.filter { it.level == base }
        if (marks.size in 2..80) for (m in marks) { val mq = if (n > 1) m.page / (n - 1f) else 0f; T.circle(c, x0 + w * mq, by, 4f, if (mq <= q) p.acc else p.line) }
        if (page != start) { val sx = x0 + w * (if (n > 1) start / (n - 1f) else 0f); T.circle(c, sx, by, 9f, p.panel); T.ring(c, sx - 9, by - 9, sx + 9, by + 9, 9f, 2.5f, p.sub) }
        T.circle(c, px, by, 15f, p.acc)
        T.text(c, if (t.isEmpty()) "左右键 前后一页，按住快走 · 上下键 前后十页 · 确定 跳转" else "左右键 前后一页，按住快走 · 上下键 换章 · 确定 跳转", W / 2, y + 216, 23f, p.sub, 400, 1)
        hit(x0 - 40, by - 40, x1 + 40, by + 40) {}
    }
    override fun tap(x: Float, y: Float) { val by = H - 270 + 136; if (y in by - 50..by + 50) { page = Math.round(((x - 96) / (W - 192)).coerceIn(0f, 1f) * (n - 1)); go() } else if (y < H - 270) close() }
    private fun go() { close(); if (page != start) r.mark { r.engine.goPage(page) } }
    private fun want() { r.engine.thumb(page) }

    override fun key(e: Key): Boolean {
        when (e.k) {
            K.LEFT, K.RIGHT, K.PREV, K.NEXT -> {
                val d = (if (e.k == K.LEFT || e.k == K.PREV) -1 else 1) * (if (r.engine.rtl && (e.k == K.LEFT || e.k == K.RIGHT)) -1 else 1)
                val step = if (e.repeat > 30) max(1, n / 50) else if (e.repeat > 10) max(1, n / 200) else 1
                page = (page + d * step).coerceIn(0, n - 1); want()
            }
            K.UP, K.DOWN, K.CH_PREV, K.CH_NEXT -> if (e.repeat % 2 == 0) {
                val d = if (e.k == K.UP || e.k == K.CH_PREV) -1 else 1
                if (t.isEmpty()) page = (page + d * 10).coerceIn(0, n - 1)
                else { val i = r.engine.tocAt(page); if (d < 0 && i >= 0 && page > t[i].page) page = t[i].page else { var k = i + d; while (k in t.indices && t[k].page == page) k += d; page = if (k in t.indices) t[k].page else if (d < 0) 0 else page } }
                want()
            }
            K.OK -> if (e.repeat == 0) go()
            K.BACK -> return false
            else -> {}
        }
        return true
    }
}

/** 页面总览：一屏看十几页的小图，扫描书没有目录时靠它找页。 */
class GridLayer(private val r: ReaderLayer) : Layer(r.stage) {
    private val n = r.engine.count
    private val wide = r.engine.stats?.let { it.w > it.h * 1.05f } ?: false
    private val cols = if (wide) 4 else 6; private val rows = if (wide) 3 else 2
    private val cw = if (wide) 360f else 240f; private val ch = if (wide) 254f else 339f; private val gx = if (wide) 64f else 56f; private val gy = if (wide) 56f else 74f
    private var at = r.cur?.page ?: 0
    private var first = at / (cols * rows) * cols * rows
    private val x0 get() = (W - cols * cw - (cols - 1) * gx) / 2
    private val y0 = 150f

    override fun onShow() = want()
    private fun want() { val l = (first until min(n, first + cols * rows * 2)).sortedByDescending { abs(it - at) }; for (p in l) r.engine.thumb(p) }
    private fun abs(v: Int) = if (v < 0) -v else v

    override fun draw(c: Canvas) {
        c.drawColor(p.bg)
        val ti = r.engine.tocAt(at); T.text(c, "总览", 96f, 96f, 40f, p.ink, 700); T.text(c, r.engine.toc.getOrNull(ti)?.title ?: r.row.short, 230f, 94f, 26f, p.sub, 400, 0, W - 760)
        T.text(c, "第 ${at + 1} 页 / 共 $n 页", W - 96, 94f, 26f, p.sub, 400, 2)
        val cur = r.cur?.page ?: -1
        for (k in 0 until cols * rows) {
            val pg = first + k; if (pg >= n) break
            val x = x0 + (k % cols) * (cw + gx); val y = y0 + (k / cols) * (ch + gy); val on = pg == at; val b = r.engine.thumb(pg)
            var l = x; var t = y; var rr = x + cw; var bb = y + ch
            if (b != null) { val s = min(cw / b.width, ch / b.height); val w = b.width * s; val h = b.height * s; l = x + (cw - w) / 2; t = y + (ch - h) / 2; rr = l + w; bb = t + h; c.drawBitmap(b, null, RectF(l, t, rr, bb), if (p.dark) Ink.paint(p) else Ink.plain) }
            else T.round(c, x, y, x + cw, y + ch, 6f, p.panel)
            if (on) { val g = 7f; T.ring(c, l - g, t - g, rr + g, bb + g, 10f, 4f, p.acc) } else T.ring(c, l, t, rr, bb, 4f, 1f, p.line)
            T.text(c, "${pg + 1}", x + cw / 2, y + ch + 40, 24f, if (on) p.ink else p.sub, if (on || pg == cur) 700 else 400, 1)
            if (pg == cur) T.circle(c, x + cw / 2 - T.width("${pg + 1}", 24f, 700) / 2 - 16, y + ch + 32, 5f, p.acc)
            hit(x, y, x + cw, y + ch + 50) { if (at == pg) key(Key(K.OK)) else { at = pg; redraw() } }
        }
        T.text(c, "方向键 选页 · 确定 跳过去 · 返回 关闭", W / 2, H - 40, 22f, p.sub, 400, 1)
    }

    private fun move(d: Int) {
        val t = (at + d).coerceIn(0, n - 1); if (t == at) return; at = t
        val per = cols * rows; if (at < first) first = at / cols * cols else if (at >= first + per) first = at / cols * cols - (rows - 1) * cols
        first = first.coerceIn(0, max(0, (n - 1) / cols * cols - (rows - 1) * cols)); want()
    }
    override fun key(e: Key): Boolean {
        val fast = if (e.repeat > 20) 3 else 1
        when (e.k) {
            K.LEFT -> move(-fast); K.RIGHT -> move(fast)
            K.UP -> move(-cols * fast); K.DOWN -> move(cols * fast)
            K.PREV, K.CH_PREV -> move(-cols * rows); K.NEXT, K.CH_NEXT -> move(cols * rows)
            K.OK -> if (e.repeat == 0) { close(); if (at != r.cur?.page) r.mark { r.engine.goPage(at) } }
            K.BACK -> return false
            K.MENU -> close()
            else -> {}
        }
        return true
    }
    override fun wheel(dir: Int) { move(dir * cols) }
}

/** 在这一屏的链接之间移动并打开。 */
class LinkLayer(private val r: ReaderLayer) : Layer(r.stage) {
    override val opaque get() = false
    private val links = r.engine.links
    private var i = 0
    override fun draw(c: Canvas) {
        for ((k, l) in links.withIndex()) {
            val q = l.rect; val x0 = q.left - 6; val y0 = q.top - 3; val x1 = q.right + 6; val y1 = q.bottom + 3
            if (k == i) { T.round(c, x0, y0, x1, y1, 8f, Theme.alpha(p.acc, .14f * vis.v)); T.ring(c, x0, y0, x1, y1, 8f, 3f, Theme.alpha(p.acc, vis.v)) } else T.ring(c, x0, y0, x1, y1, 8f, 1.5f, Theme.alpha(p.sub, .5f * vis.v))
            hit(x0, y0, x1, y1) { i = k; key(Key(K.OK)) }
        }
        val l = links.getOrNull(i)?.link; val where = if (l == null) "" else if (l.url != null) "网址 · " + l.url.take(60) else "跳到第 ${l.page + 1} 页"
        val t = "$where    方向键选链接 · 确定 打开 · 返回 取消"; val w = min(W - 120, T.width(t, 24f) + 64); T.pill(c, (W - w) / 2, H - 84, (W + w) / 2, H - 28, p.acc); T.text(c, t, W / 2, H - 47, 24f, p.onAcc, 400, 1, W - 180)
    }
    override fun key(e: Key): Boolean {
        when (e.k) {
            K.LEFT, K.UP -> i = maxOf(0, i - 1); K.RIGHT, K.DOWN -> i = minOf(links.size - 1, i + 1)
            K.OK -> if (e.repeat == 0) { val l = links.getOrNull(i)?.link ?: return true; close(); if (l.url != null) stage.push(UrlLayer(stage, l.url)) else r.mark { r.engine.goLink(l) } }
            K.BACK -> return false
            else -> {}
        }
        return true
    }
    override fun miss() = close()
}

/** 文件里的网址：投影仪上不开网页，给个二维码用手机看。 */
class UrlLayer(stage: Stage, private val url: String) : Layer(stage) {
    override val opaque get() = false
    private val qr = try { Qr(url) } catch (_: Exception) { null }
    override fun draw(c: Canvas) {
        T.rect(c, 0f, 0f, W, H, Theme.alpha(0xFF000000.toInt(), 0.45f * vis.v)); val w = 1000f; val h = 620f; val x = (W - w) / 2; val y = (H - h) / 2
        T.round(c, x, y, x + w, y + h, 24f, p.panel); qr?.draw(c, x + 60, y + 110, 400f)
        T.text(c, "用手机扫码打开", x + 520, y + 170, 36f, p.ink, 700); T.lines(c, T.wrap(url, 24f, 400, w - 580, 8), x + 520, y + 230, 24f, 36f, p.sub)
        T.text(c, "按确定或返回键关闭", x + 520, y + h - 70, 22f, p.sub)
    }
    override fun key(e: Key): Boolean { if (e.repeat == 0 && (e.k == K.OK || e.k == K.BACK || e.k == K.MENU)) close(); return true }
    override fun miss() = close()
}

/** 放大看局部：把这一屏放大，方向键移动，确定键再放大，返回键退出。 */
class LoupeLayer(private val r: ReaderLayer, private val shot: Shot) : Layer(r.stage) {
    private val zs = floatArrayOf(1.8f, 2.7f, 4f)
    private var zi = 0; private val z get() = zs[zi]
    private val ox = Anim(stage); private val oy = Anim(stage)
    private val box = shot.stop.pieces.let { l -> RectF(l.minOf { it.x0 }.toFloat(), l.minOf { it.y0 }.toFloat(), l.maxOf { it.x1 }.toFloat(), l.maxOf { it.y1 }.toFloat()) }
    private var sharp: Bitmap? = null; private var sx = 0f; private var sy = 0f; private var sz = 0f
    private var hint = true
    private val dst = RectF()

    /** 从内容的左上角开始放大，顺着阅读的方向往右、往下移。 */
    override fun onShow() { shot.held = true; ox.set(clampX(box.left * z - 60)); oy.set(clampY(box.top * z - 40)); ask(); App.main.postDelayed({ hint = false; redraw() }, 3500) }
    override fun onHide() { r.engine.recycle(sharp); sharp = null; if (r.cur !== shot) shot.held = false else App.main.postDelayed({ if (r.cur !== shot) shot.held = false }, 100) }

    private fun clampX(v: Float): Float { val a = box.left * z - 60; val b = box.right * z + 60 - W; return if (b < a) (a + b) / 2 else v.coerceIn(a, b) }
    private fun clampY(v: Float): Float { val a = box.top * z - 40; val b = box.bottom * z + 40 - H; return if (b < a) (a + b) / 2 else v.coerceIn(a, b) }
    private fun ask() { val x = ox.target; val y = oy.target; val k = z; r.engine.loupe(shot, x, y, k) { b -> if (closing || b == null || x != ox.target || y != oy.target || k != z) { r.engine.recycle(b); return@loupe }; r.engine.recycle(sharp); sharp = b; sx = x; sy = y; sz = k; redraw() } }

    override fun draw(c: Canvas) {
        c.drawColor(p.bg); val s = stage.s; val f = if (p.dark && shot.plain) Ink.plain else Ink.paint(p)
        val n = c.save(); c.scale(1 / s, 1 / s)
        if (!shot.bmp.isRecycled) { dst.set(-ox.v * s, -oy.v * s, -ox.v * s + shot.bmp.width * z, -oy.v * s + shot.bmp.height * z); c.drawBitmap(shot.bmp, null, dst, f) }
        val b = sharp; if (b != null && sz == z) c.drawBitmap(b, (sx - ox.v) * s, (sy - oy.v) * s, f)
        c.restoreToCount(n)
        if (hint) { val t = "放大 ${"%.1f".format(z).removeSuffix(".0")} 倍 · 方向键移动 · 确定 再放大 · 返回 退出"; val w = T.width(t, 24f) + 64; T.pill(c, (W - w) / 2, H - 84, (W + w) / 2, H - 28, Theme.alpha(p.acc, 0.92f)); T.text(c, t, W / 2, H - 47, 24f, p.onAcc, 400, 1) }
    }
    override fun key(e: Key): Boolean {
        val step = if (e.repeat > 6) 0.5f else 0.34f
        when (e.k) {
            K.LEFT -> ox.to(clampX(ox.target - W * step), 150) { ask() }
            K.RIGHT -> ox.to(clampX(ox.target + W * step), 150) { ask() }
            K.UP -> oy.to(clampY(oy.target - H * step), 150) { ask() }
            K.DOWN -> oy.to(clampY(oy.target + H * step), 150) { ask() }
            K.OK -> if (e.repeat == 0) {
                val cx = (ox.target + W / 2) / z; val cy = (oy.target + H / 2) / z; zi = (zi + 1) % zs.size
                ox.set(clampX(cx * z - W / 2)); oy.set(clampY(cy * z - H / 2)); hint = true; App.main.postDelayed({ hint = false; redraw() }, 2500); ask()
            }
            K.BACK, K.MENU, K.OK_LONG -> if (e.repeat == 0) close()
            else -> {}
        }
        return true
    }
}

/** 输入密码。大小写字母、数字和常用符号都能按出来，也可以用系统输入法。 */
class PasswordLayer(private val r: ReaderLayer, private val wrong: Boolean) : Layer(r.stage) {
    override val typing get() = true
    private val sets = listOf(listOf("1234567890", "qwertyuiop", "asdfghjkl", "zxcvbnm"), listOf("1234567890", "QWERTYUIOP", "ASDFGHJKL", "ZXCVBNM"), listOf("!@#$%^&*()", "-_=+[]{}\\|", ";:'\",.<>/?", "`~ "))
    private val tail = listOf("大写", "符号", "删除", "输入法", "确定")
    private var set = 0; private var row = 1; private var col = 0; private var text = ""; private var show = true
    private fun keys(rw: Int): List<String> = if (rw == 4) tail else sets[set][rw].map { if (it == ' ') "空格" else it.toString() }

    override fun draw(c: Canvas) {
        c.drawColor(p.bg); val x = 300f
        T.text(c, if (wrong) "密码不对，请再输入一次" else "这份文件设了密码", x, 170f, 48f, p.ink, 700)
        T.text(c, "《${r.row.short}》 · 输入一次就会记住，下次直接打开", x, 228f, 26f, p.sub, 400, 0, W - 2 * x)
        T.round(c, x, 270f, W - x, 360f, 16f, p.panel); T.text(c, if (text.isEmpty()) "密码" else if (show) text else "•".repeat(text.length), x + 36, 330f, 40f, if (text.isEmpty()) p.sub else p.ink, 500, 0, W - 2 * x - 72)
        val kw = (W - 2 * x) / 10; val kh = 96f; val top = 420f
        for (rw in 0..4) {
            val ks = keys(rw); val w = if (rw == 4) (W - 2 * x) / ks.size else kw; val off = if (rw == 4) 0f else (10 - ks.size) * kw / 2
            for ((k, s) in ks.withIndex()) {
                val cx = x + off + w * k + w / 2; val cy = top + kh * rw + kh / 2; val on = rw == row && k == min(col, ks.size - 1); val lab = if (s == "大写") (if (set == 1) "小写" else "大写") else if (s == "符号") (if (set == 2) "字母" else "符号") else s
                if (on) { val hw = if (lab.length > 1) w / 2 - 8 else 38f; T.pill(c, cx - hw, cy - 38, cx + hw, cy + 38, p.acc) }
                T.text(c, lab, cx, cy + (if (lab.length > 1) 28f else 34f) * .37f, if (lab.length > 1) 28f else 34f, if (on) p.onAcc else p.ink, if (on) 700 else 400, 1)
                hit(cx - w / 2, cy - kh / 2, cx + w / 2, cy + kh / 2) { row = rw; col = k; key(Key(K.OK)) }
            }
        }
        T.text(c, "返回键 回书架", W / 2, H - 50, 22f, p.sub, 400, 1)
    }
    private fun submit() { if (text.isEmpty()) return; close(); r.engine.unlock(text) }
    override fun key(e: Key): Boolean {
        val ks = keys(row)
        when (e.k) {
            K.LEFT -> col = (min(col, ks.size - 1) - 1).coerceAtLeast(0)
            K.RIGHT -> col = (min(col, ks.size - 1) + 1).coerceAtMost(ks.size - 1)
            K.UP -> if (row > 0) { val o = keys(row).size; row--; col = min(col, o - 1) * keys(row).size / o }
            K.DOWN -> if (row < 4) { val o = keys(row).size; row++; col = min(col, o - 1) * keys(row).size / o }
            K.OK -> if (e.repeat == 0) when (val s = ks[min(col, ks.size - 1)]) {
                "大写" -> set = if (set == 1) 0 else 1; "符号" -> set = if (set == 2) 0 else 2; "删除" -> text = text.dropLast(1); "确定" -> submit()
                "输入法" -> TextInput.ask(stage, "输入密码", text) { text = it; redraw() }
                "空格" -> if (text.length < 64) text += " "
                else -> if (text.length < 64) text += s
            }
            K.CHAR -> if (text.length < 64) text += e.ch
            K.DEL -> text = text.dropLast(1)
            K.BACK -> { if (e.repeat == 0) { close(); r.close() }; return true }
            else -> {}
        }
        return true
    }
}
