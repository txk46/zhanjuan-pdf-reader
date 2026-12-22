package app.zhanjuan.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** 显示方式：放大分屏、半页并排、整页、双页。 */
object Mode { const val FLOW = 0; const val HALVES = 1; const val PAGE = 2; const val SPREAD = 3 }

/** 排版用的全部设定。长度单位是屏幕像素。 */
data class Config(
    val w: Int, val h: Int, val mode: Int,
    /** 正文字高的目标，0 表示撑满屏宽。 */ val em: Float,
    /** 裁掉白边。 */ val crop: Boolean = true,
    /** 左右分栏：0 自动 1 分 2 不分。 */ val cols: Int = 0,
    /** 从右往左。 */ val rtl: Boolean = false,
    /** 双页时第一页单独放。 */ val single: Boolean = true,
    /** 页脚占的高度。 */ val foot: Int = 54,
)

/** 屏幕上的一块：把页面 [page] 上以 (sx, sy) 为左上角的内容放大 [scale] 倍，画到 [x0, x1)×[y0, y1)。 */
class Piece(@JvmField val page: Int, @JvmField val sx: Float, @JvmField val sy: Float, @JvmField val scale: Float, @JvmField val x0: Int, @JvmField val y0: Int, @JvmField val x1: Int, @JvmField val y1: Int) {
    /** 页面坐标换成屏幕坐标。 */
    fun px(x: Float) = x0 + (x - sx) * scale
    fun py(y: Float) = y0 + (y - sy) * scale
    val ex get() = sx + (x1 - x0) / scale
    val ey get() = sy + (y1 - y0) / scale
}

/** 一屏。[index] 是这一页（或这一对页）里的第几屏，共 [of] 屏。 */
class Stop(@JvmField val page: Int, @JvmField val index: Int, @JvmField val of: Int, @JvmField val pieces: List<Piece>) {
    val last get() = pieces.maxOf { it.page }
}

/** 整份文件的概况，由抽样的若干页算出。 */
class DocStats(
    /** 单数页、双数页常见的内容范围。 */ @JvmField val odd: Box, @JvmField val even: Box,
    /** 正文行高（磅），0 表示不知道。 */ @JvmField val text: Float,
    @JvmField val twoCols: Boolean, @JvmField val gutter: Float, @JvmField val vertical: Boolean, @JvmField val scanned: Boolean, @JvmField val landscape: Boolean,
    /** 以图为主：漫画、画册。 */ @JvmField val pictures: Boolean,
    /** 最常见的页面宽高。 */ @JvmField val w: Float, @JvmField val h: Float,
) {
    fun typical(page: Int) = if (page % 2 == 0) odd else even

    companion object {
        private fun med(l: List<Float>, q: Float = 0.5f): Float { if (l.isEmpty()) return 0f; val s = l.sorted(); return s[((s.size - 1) * q + 0.5f).toInt()] }

        /** [pages] 是页号（从 0 起）和分析结果。 */
        fun of(pages: List<Pair<Int, PageInfo>>): DocStats {
            val w = med(pages.map { it.second.w }); val h = med(pages.map { it.second.h })
            val same = pages.filter { abs(it.second.w - w) < w * 0.06f && abs(it.second.h - h) < h * 0.06f }.ifEmpty { pages }
            val full = same.filter { !it.second.blank && !it.second.photo && it.second.whole.box.h > h * 0.25f }.ifEmpty { same.filter { !it.second.blank } }
            // 内容左右边界取大多数页都不超过的位置，个别页的批注、污点不算
            fun typ(l: List<Pair<Int, PageInfo>>): Box { val b = l.map { it.second.whole.box }; return if (b.isEmpty()) Box(0f, 0f, w, h) else Box(med(b.map { it.x0 }, 0.15f), med(b.map { it.y0 }, 0.2f), med(b.map { it.x1 }, 0.85f), med(b.map { it.y1 }, 0.8f)) }
            val o = full.filter { it.first % 2 == 0 }; val e = full.filter { it.first % 2 == 1 }
            var a = typ(if (o.size >= 3) o else full); var b = typ(if (e.size >= 3) e else full)
            if (abs(a.x0 - b.x0) < w * 0.02f && abs(a.x1 - b.x1) < w * 0.02f) { val u = Box(min(a.x0, b.x0), min(a.y0, b.y0), max(a.x1, b.x1), max(a.y1, b.y1)); a = u; b = u }
            val gs = full.filter { p -> p.second.gutter > 0 && p.second.cols!!.any { it.box.w < p.second.whole.box.w * 0.75f && it.gaps.count { g -> g.level == 0 } >= 6 } }; val gx = med(gs.map { it.second.gutter })
            val near = gs.count { abs(it.second.gutter - gx) < w * 0.045f }
            return DocStats(a, b, med(full.map { it.second.text }.filter { it > 0 }), full.size >= 2 && near >= full.size * 0.55f, gx, full.count { it.second.vertical } > full.size * 0.5f,
                pages.count { it.second.scanned } > pages.size * 0.5f, w > h * 1.05f, pages.count { it.second.photo } > pages.size * 0.5f, w, h)
        }
    }
}

/** 按显示方式把每一页排成若干屏。 */
class Layout(@JvmField val c: Config, @JvmField val d: DocStats, @JvmField val count: Int) {
    private val padX = 40f                                  // 左右留边
    private val top = 30
    private val room = (c.h - top - c.foot).toFloat()       // 一屏能放内容的高度
    private val wide = c.w - 2 * padX
    private val slit = 72f                                  // 并排两块之间的间隔

    /** 有没有按左右两栏来读。 */
    val split = when (c.cols) { 1 -> true; 2 -> false; else -> d.twoCols }

    /** 一行字要放大到多高。行高量的是墨的高度，比字号略小。 */
    private fun want(text: Float) = if (c.em <= 0f || text <= 0f) Float.MAX_VALUE else c.em * 0.9f / text

    private fun box(p: PageInfo, i: Int): Box {
        if (!c.crop || p.blank) return Box(0f, 0f, p.w, p.h)
        return p.whole.box
    }
    /** 左右边界：常见范围和本页内容合起来，保证不裁掉东西。页面大小和别页不同时只看自己。 */
    private fun span(p: PageInfo, i: Int): Pair<Float, Float> {
        val b = box(p, i); if (!c.crop || p.blank || p.photo || abs(p.w - d.w) > d.w * 0.06f || abs(p.h - d.h) > d.h * 0.06f) return b.x0 to b.x1
        val t = d.typical(i); return min(t.x0, b.x0) to max(t.x1, b.x1)
    }

    // ---------- 各种显示方式 ----------

    fun stops(i: Int, p: PageInfo): List<Stop> = when (c.mode) {
        Mode.FLOW -> flow(i, p)
        Mode.HALVES -> halves(i, p)
        else -> page(i, p)
    }

    private fun wrap(i: Int, l: List<List<Piece>>) = l.mapIndexed { k, x -> Stop(i, k, l.size, x) }

    /** 整页缩进一屏。 */
    private fun page(i: Int, p: PageInfo): List<Stop> = wrap(i, listOf(listOf(fit(i, p, 0f, c.w.toFloat()))))

    private fun fit(i: Int, p: PageInfo, x0: Float, x1: Float, align: Int = 0): Piece {
        val b = box(p, i); val (l, r) = span(p, i); val same = c.crop && !p.blank && !p.photo && abs(p.w - d.w) <= d.w * 0.06f && abs(p.h - d.h) <= d.h * 0.06f
        val t = if (same) min(b.y0, d.typical(i).y0) else b.y0; val e = if (same) max(b.y1, d.typical(i).y1) else b.y1
        // 满幅的图直接顶到屏幕边，文字页留一点边
        val full = l <= p.w * 0.01f && r >= p.w * 0.99f && t <= p.h * 0.01f && e >= p.h * 0.99f
        val m = if (full) 0f else 24f; val hh = if (full) c.h.toFloat() else c.h - m - max(m, c.foot.toFloat())
        val s = min((x1 - x0 - 2 * m) / (r - l), hh / (e - t)); val w = (r - l) * s; val h = (e - t) * s
        val x = when (align) { -1 -> x0 + m; 1 -> x1 - m - w; else -> (x0 + x1 - w) / 2 }; val y = if (full) (c.h - h) / 2 else m + (hh - h) / 2
        return piece(i, p, l, t, r, e, s, x, y)
    }

    /** 画到屏幕的一块：四周多带一点点，免得笔画边缘被削掉。 */
    private fun piece(i: Int, p: PageInfo, l: Float, t: Float, r: Float, b: Float, s: Float, x: Float, y: Float, up: Float = 3f, down: Float = 3f): Piece {
        val sx = max(0f, l - 4f / s); val sy = max(0f, t - up / s); val ex = min(p.w, r + 4f / s); val ey = min(p.h, b + down / s)
        val x0 = Math.round(x - (l - sx) * s); val y0 = Math.round(y - (t - sy) * s)
        return Piece(i, sx, sy, s, max(0, x0), max(0, y0), min(c.w, x0 + Math.round((ex - sx) * s)), min(c.h, y0 + Math.round((ey - sy) * s)))
    }

    /** 双页：返回这一对的页号，从左到右。 */
    fun pair(i: Int): List<Int> {
        val a = if (c.single) (if (i == 0) 0 else (i - 1) / 2 * 2 + 1) else i / 2 * 2
        val l = if (c.single && i == 0) listOf(0) else listOf(a, a + 1).filter { it < count }
        return if (c.rtl) l.reversed() else l
    }
    fun spread(ps: List<Pair<Int, PageInfo>>): Stop {
        val a = ps.minOf { it.first }; if (ps.size == 1) return Stop(a, 0, 1, listOf(fit(a, ps[0].second, 0f, c.w.toFloat())))
        val mid = c.w / 2f; return Stop(a, 0, 1, listOf(fit(ps[0].first, ps[0].second, 0f, mid, 1), fit(ps[1].first, ps[1].second, mid, c.w.toFloat(), -1)))
    }

    /** 大片空白最多留多高（磅）。 */
    private fun most(p: PageInfo) = if (d.text > 0) d.text * 2.6f else if (p.text > 0) p.text * 2.6f else p.w * 0.045f

    /** 长条上的一段画到屏幕上，[x] 是左边，[y] 是上边。 */
    private fun lay(i: Int, p: PageInfo, r: Ribbon, g: Seg, z: Float, x: Float, y: Float, l: Float, w: Float): List<Piece> {
        val ps = r.pick(g.a, g.b)
        return ps.mapIndexed { k, q ->
            // 同一条里用统一的左右边界，栏和栏之间才对得齐
            val x0 = if (ps.size > 0 && r.parts.all { it.x0 == r.parts[0].x0 }) l else q.x0; val x1 = if (x0 == l) l + w else q.x1
            // 每一块的上下边都看看能不能多露一点空白：左栏接右栏的地方也是内容的边，不留就可能削掉笔画边缘
            piece(i, p, x0, q.a, x1, q.b, z, x, y + (q.at - g.a) * z, r.spare(q.at, true) * z, r.spare(q.at + q.b - q.a, false) * z)
        }
    }

    /** 放大后分成几屏。 */
    private fun flow(i: Int, p: PageInfo): List<Stop> {
        if (p.blank) return page(i, p)
        val cols = p.cols; if (split && cols != null && c.crop) columns(i, p, cols)?.let { return it }
        val b = box(p, i); val (l, r) = span(p, i); val text = if (d.text > 0) d.text else p.text
        val s0 = min(wide / (r - l), want(text)); val strip = if (c.crop) p.whole else Strip(b, p.whole.gaps); val rib = Ribbon(listOf(strip), most(p))
        if (p.photo) {                                                      // 图画页：每排画格都放得下才分，不然一屏看全
            if (c.em <= 0f || b.h * s0 <= room) return page(i, p)
            var y = 0f; var tall = 0f; for (g in rib.gaps) { tall = max(tall, g.a - y); y = g.b }; tall = max(tall, rib.len - y); val s = wide / (r - l)
            if (tall * s > room * 1.25f && rib.len * s < room * 4) return page(i, p)
            return wrap(i, Cutter.cut(rib, room / s).map { g -> val z = s * g.shrink; lay(i, p, rib, g, z, (c.w - (r - l) * z) / 2, top + (room - g.h * z) / 2, l, r - l) })
        }
        // 整页都是图，或者字很少的封面、扉页：一屏看全
        val ink = p.whole.gaps.filter { it.level == 0 }.fold(b.h) { a, g -> a - (g.b - g.a) }; val none = p.whole.gaps.none { it.level == 0 }
        if (b.h * s0 > room && (ink * s0 < room * 0.42f || none && rib.len * s0 < room * 2.2f || p.whole.box.w < p.w * 0.16f)) return page(i, p)
        var s = s0; var segs = Cutter.cut(rib, room / s)
        // 稍微缩小一点就能少一屏的话，就缩
        for (q in floatArrayOf(0.97f, 0.94f, 0.91f, 0.88f)) { if (segs.size == 1) break; val t = Cutter.cut(rib, room / (s0 * q)); if (t.size < segs.size && t.all { it.shrink == 1f }) { segs = t; s = s0 * q; break } }
        return wrap(i, segs.map { g ->
            val z = s * g.shrink; val w = (r - l) * z; val h = g.h * z
            // 只有一屏又没占满的，上下居中；接着往下读的从顶上开始
            val y = if (segs.size == 1 && h < room * 0.6f) top + (room - h) / 2 else top.toFloat()
            lay(i, p, rib, g, z, (c.w - w) / 2, y, l, r - l)
        })
    }

    /** 一页切成上下两半，左右并排。 */
    private fun halves(i: Int, p: PageInfo): List<Stop> {
        val b = box(p, i); if (p.blank || p.photo || p.whole.gaps.none { it.level == 0 } || b.w > b.h * 1.1f) return page(i, p)
        val (l, r) = span(p, i); val colW = (wide - slit) / 2; val rib = Ribbon(listOf(p.whole), most(p)); val t = d.typical(i)
        val th = if (abs(p.w - d.w) <= d.w * 0.06f) max(rib.len, t.h) else rib.len
        var s = min(colW / (r - l), room / (th * 0.52f)); var segs = Cutter.cut(rib, room / s)
        while (segs.size > 2 && s > 0.1f) { s *= 0.96f; segs = Cutter.cut(rib, room / s) }
        if (segs.size == 1 && rib.len * s > room * 0.55f) { val m = Cutter.cut(rib, max(rib.len * 0.53f, rib.len - room / s)); if (m.size == 2) segs = m }
        val w = (r - l) * s
        return wrap(i, listOf(segs.flatMapIndexed { k, g -> lay(i, p, rib, g, s * g.shrink, if (k == 0) c.w / 2f - slit / 2 - w else c.w / 2f + slit / 2, top.toFloat(), l, r - l) }))
    }

    /** 左右两栏的页面：先左后右，跨栏的图表单独占一整条。栏窄的时候，屏幕上也排成两栏。 */
    private fun columns(i: Int, p: PageInfo, cs: List<Strip>): List<Stop>? {
        val bw = box(p, i).w; val cw = cs.filter { it.box.w < bw * 0.75f }.maxOfOrNull { it.box.w } ?: return null
        val text = if (d.text > 0) d.text else p.text; val half = (wide - slit) / 2; var s = min(wide / cw, want(text))
        val lanes = if (cw * s * 0.82f <= half) 2 else 1; if (lanes == 2) s = min(s, half / cw)
        val out = ArrayList<List<Piece>>(); var cur = ArrayList<Piece>(); var y = top.toFloat(); val bottom = top + room; var k = 0
        fun flush() { if (cur.isNotEmpty()) out.add(cur); cur = ArrayList(); y = top.toFloat() }
        fun down() { y = (cur.maxOfOrNull { it.y1 } ?: return) + 26f }
        while (k < cs.size) {
            val t = cs[k]
            if (t.box.w >= bw * 0.75f) {                                    // 跨栏
                val z = min(wide / t.box.w, s); val rib = Ribbon(listOf(t), most(p))
                if (y > top && y + rib.len * z > bottom) flush()
                for (g in Cutter.cut(rib, room / z)) { if (y > top && y + g.h * z * g.shrink > bottom + 1) flush(); cur.addAll(lay(i, p, rib, g, z * g.shrink, (c.w - t.box.w * z * g.shrink) / 2, y, t.box.x0, t.box.w)); down() }
                k++; continue
            }
            val run = ArrayList<Strip>(); while (k < cs.size && cs[k].box.w < bw * 0.75f) run.add(cs[k++])
            val tall = run.maxOf { Ribbon(listOf(it), most(p)).len } * s
            if (lanes == 2 && run.size == 2 && y + tall <= bottom) {         // 剩下的地方正好放得下左右两栏，照原样并排
                for ((n, q) in run.withIndex()) { val rib = Ribbon(listOf(q), most(p)); cur.addAll(lay(i, p, rib, Seg(0f, rib.len), s, lane(if (c.rtl) 1 - n else n, 2, cw * s), y, q.box.x0, q.box.w)) }
                down(); continue
            }
            if (y > top + room * 0.3f) flush()
            // 左栏右栏接成一条，依次灌进屏幕上的栏里
            val rib = Ribbon(if (c.rtl && run.size == 2) run.reversed() else run, most(p)); var n = 0
            for (g in Cutter.cut(rib, (bottom - y) / s)) {
                if (n == lanes) { flush(); n = 0 }
                cur.addAll(lay(i, p, rib, g, s * g.shrink, lane(if (c.rtl) lanes - 1 - n else n, lanes, cw * s), y, run[0].box.x0, run[0].box.w)); n++
            }
            down()
        }
        flush(); return wrap(i, out)
    }
    private fun lane(n: Int, lanes: Int, w: Float) = if (lanes == 1) (c.w - w) / 2 else if (n == 0) c.w / 2f - slit / 2 - w else c.w / 2f + slit / 2
}
