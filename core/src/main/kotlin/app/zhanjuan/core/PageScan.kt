package app.zhanjuan.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** 页面上的一块，单位是磅，扶正后的坐标。 */
class Box(@JvmField val x0: Float, @JvmField val y0: Float, @JvmField val x1: Float, @JvmField val y1: Float) {
    val w get() = x1 - x0
    val h get() = y1 - y0
    fun union(b: Box) = Box(min(x0, b.x0), min(y0, b.y0), max(x1, b.x1), max(y1, b.y1))
    override fun toString() = "%.0f,%.0f–%.0f,%.0f".format(x0, y0, x1, y1)
}

/** 一处可以分开的空隙。[level] 0 完全空白；1 只有竖线或底色（表格、色块里面），万不得已才从这里分。 */
class Gap(@JvmField val a: Float, @JvmField val b: Float, @JvmField val level: Int)

/** 从上到下读的一条内容：整页宽的一条，或者左右两栏中的一栏。 */
class Strip(@JvmField val box: Box, @JvmField val gaps: List<Gap>)

/** 一页的分析结果。 */
class PageInfo(
    @JvmField val w: Float, @JvmField val h: Float,
    /** 歪了多少度，正数表示要逆时针扶正。 */ @JvmField val skew: Float,
    /** 整页就是一张图。 */ @JvmField val scanned: Boolean,
    /** 以图为主，不做去灰底。 */ @JvmField val photo: Boolean,
    /** 竖排文字。 */ @JvmField val vertical: Boolean,
    /** 纸色和墨色的亮度。 */ @JvmField val paper: Int, @JvmField val black: Int,
    /** 正文一行字的高度（磅），0 表示看不出来。 */ @JvmField val text: Float,
    /** 按整页宽看。空白页的 box 宽高为 0。 */ @JvmField val whole: Strip,
    /** 按左右两栏看，没有中缝时为 null。 */ @JvmField val cols: List<Strip>?,
    /** 中缝的位置（磅），没有为 -1。 */ @JvmField val gutter: Float,
    /** 扫描页的底色，文字版为 null。 */ @JvmField val shade: Shade? = null,
) { val blank get() = whole.box.w <= 0f }

/** 看懂一页的版面：内容在哪、歪没歪、哪里能分开、有没有左右两栏。文字版和扫描版用同一套办法。 */
object PageScan {
    /** [tint] 是这一页的纸色 RGB，去灰底时用。[text] 是已经知道的正文行高（磅），0 表示要自己量。 */
    class Opt(@JvmField val scanned: Boolean, @JvmField val deskew: Boolean = true, @JvmField val tint: Int = 0xFFFFFF, @JvmField val text: Float = 0f)

    fun scan(g: Gray, wpt: Float, hpt: Float, o: Opt): PageInfo {
        val w = g.w; val h = g.h; val k = wpt / w
        val m = inkMap(g, o.scanned)
        val flat = if (o.scanned) m.ink.despeckle() else m.ink
        val total = run { var n = 0; for (y in 0 until h) n += flat.count(y, 0, w); n }
        if (m.photo || total > w.toLong() * h * 0.34) picture(g, o.scanned).let { return PageInfo(wpt, hpt, 0f, o.scanned, true, false, m.paper, m.black, 0f, it.scaled(k), null, -1f) }
        val skew = if (o.scanned && o.deskew && total > 400) skewOf(flat) else 0f
        if (skew != 0f) { val p = read(g, rotate(flat, skew), m, wpt, hpt, skew, o); if (p.vertical || p.text > 0f && p.whole.gaps.size >= 6) return p }   // 没几行字的页面看不准，不去转它
        return read(g, flat, m, wpt, hpt, 0f, o)
    }

    private fun read(g: Gray, ink: Bits, m: Map, wpt: Float, hpt: Float, skew: Float, o: Opt): PageInfo {
        val scanned = o.scanned; val w = g.w; val h = g.h; val k = wpt / w; val tol = if (scanned) 1 + w / 600 else 0
        val edge = if (scanned) borders(ink, g, m.paper) else intArrayOf(0, 0, w, h)
        if (scanned && w > h * 1.1f) spine(ink, g, m.paper)
        var c = content(ink, edge, tol, scanned)
        if (!scanned) { val f = frame(g, false); c = if (c == null) f else if (f == null) c else intArrayOf(min(c[0], f[0]), min(c[1], f[1]), max(c[2], f[2]), max(c[3], f[3])) }
        if (c == null) return PageInfo(wpt, hpt, 0f, scanned, false, false, m.paper, m.black, 0f, Strip(Box(0f, 0f, 0f, 0f), emptyList()), null, -1f)
        val text = ink.minus(ink.widen().tall(max(24, w / 20)).widen())
        val whole = strip(ink, text, c[0], c[1], c[2], c[3], tol, k, scanned)
        val lane = isVertical(text, c); val vertical = lane > 0; var cols: List<Strip>? = null; var gx = -1
        if (!vertical) { gx = gutter(ink, c, w); if (gx >= 0) cols = columns(ink, text, c, gx, w, tol, k, scanned) }
        val th = if (vertical) lane * k else if (o.text > 0f) o.text else lineHeight(if (cols != null) cols.filter { it.box.w < (c[2] - c[0]) * k * 0.75f } else listOf(whole), wpt)
        return PageInfo(wpt, hpt, skew, scanned, false, vertical, m.paper, m.black, th, whole, cols, if (cols == null) -1f else gx * k, if (scanned) Tone.shade(m.bg, m.tw, m.th, m.paper, o.tint) else null)
    }

    // ---------- 图画页 ----------

    /** 页边是不是一种颜色。返回这个颜色，不是就返回 -1。 */
    private fun rim(g: Gray, scanned: Boolean): Int {
        val w = g.w; val h = g.h; val hist = IntArray(32); var n = 0; val d = max(1, w / 150)
        fun add(x: Int, y: Int) { hist[g[x, y] shr 3]++; n++ }
        for (x in 0 until w step 3) { add(x, d); add(x, h - 1 - d) }; for (y in 0 until h step 3) { add(d, y); add(w - 1 - d, y) }
        var b = 0; for (i in 1 until 32) if (hist[i] > hist[b]) b = i
        val near = if (scanned) 2 else 1; var s = 0; for (i in max(0, b - near)..min(31, b + near)) s += hist[i]
        return if (s < n * 0.55f) -1 else if (b == 31) 255 else b * 8 + 4
    }

    /** 四周同色的边以内是什么范围。整页铺满颜色的返回整页，空白页返回 null。 */
    private fun frame(g: Gray, scanned: Boolean): IntArray? {
        val w = g.w; val h = g.h; val e = rim(g, scanned); if (e < 0 || !scanned && e < 235) return intArrayOf(0, 0, w, h)
        val d = if (scanned) 40 else 14; val lim = if (scanned) w / 200 else 0; val col = IntArray(w); var y0 = -1; var y1 = 0
        for (y in 0 until h) { var n = 0; var i = y * w; for (x in 0 until w) if (abs((g.px[i++].toInt() and 255) - e) > d) { n++; col[x]++ }; if (n > lim) { if (y0 < 0) y0 = y; y1 = y + 1 } }
        if (y0 < 0) return null
        var x0 = 0; while (x0 < w - 1 && col[x0] <= lim) x0++; var x1 = w; while (x1 > x0 + 1 && col[x1 - 1] <= lim) x1--
        return intArrayOf(x0, y0, x1, y1)
    }

    /** 图画、漫画：去掉四周同色的边；整行都是边色的地方（画格之间）可以分开。单位是像素。 */
    private fun picture(g: Gray, scanned: Boolean): Strip {
        val w = g.w; val h = g.h; val f = frame(g, scanned) ?: return Strip(Box(0f, 0f, w.toFloat(), h.toFloat()), emptyList()); val e = rim(g, scanned)
        val out = ArrayList<Gap>(); val box = Box(f[0].toFloat(), f[1].toFloat(), f[2].toFloat(), f[3].toFloat()); if (e < 0) return Strip(box, out)
        val lim = (f[2] - f[0]) / 100; var from = -1
        for (y in f[1]..f[3]) {
            var clear = y < f[3]; if (clear) { var n = 0; var i = y * w + f[0]; for (x in f[0] until f[2]) if (abs((g.px[i++].toInt() and 255) - e) > 48) n++; clear = n <= lim }
            if (clear) { if (from < 0) from = y } else { if (from >= 0 && y - from >= max(4, w / 250)) out.add(Gap(from.toFloat(), y.toFloat(), 0)); from = -1 }
        }
        return Strip(box, out)
    }
    private fun Strip.scaled(k: Float) = Strip(Box(box.x0 * k, box.y0 * k, box.x1 * k, box.y1 * k), gaps.map { Gap(it.a * k, it.b * k, it.level) })

    // ---------- 哪里有墨 ----------

    private class Map(val ink: Bits, val paper: Int, val black: Int, val photo: Boolean, val bg: IntArray, val tw: Int, val th: Int)

    /** 每一小格先找出底色，和底色差得够多的才算墨。所以深色底上的白字也认得出来。 */
    private fun inkMap(g: Gray, smooth: Boolean): Map {
        val w = g.w; val h = g.h; val px = g.px; val t = max(16, w / 25); val tw = (w + t - 1) / t; val th = (h + t - 1) / t
        val bg = IntArray(tw * th); val all = IntArray(256); val hist = IntArray(32)
        for (ty in 0 until th) for (tx in 0 until tw) {
            hist.fill(0); val y1 = min(h, ty * t + t); val x1 = min(w, tx * t + t); var y = ty * t
            while (y < y1) { var i = y * w + tx * t; val e = y * w + x1; while (i < e) { val v = px[i].toInt() and 255; hist[v shr 3]++; all[v]++; i += 2 }; y += 2 }
            var b = 0; for (i in 1 until 32) if (hist[i] >= hist[b]) b = i
            // 取众数附近的平均值，比格子宽度更准
            var s = 0; var n = 0; y = ty * t
            while (y < y1) { var i = y * w + tx * t; val e = y * w + x1; while (i < e) { val v = px[i].toInt() and 255; if (abs((v shr 3) - b) <= 1) { s += v; n++ }; i += 2 }; y += 2 }
            bg[ty * tw + tx] = if (n > 0) s / n else 255
        }
        // 整页的纸色：所有小格底色里最常见的亮色
        val ph = IntArray(32); for (v in bg) ph[v shr 3]++
        var b = 31; for (i in 30 downTo 8) if (ph[i] > ph[b]) b = i
        var s = 0; var n = 0; for (v in bg) if (abs((v shr 3) - b) <= 1) { s += v; n++ }
        val paper = if (n > 0) s / n else 255
        var sum = 0; for (v in all) sum += v
        var dark = 0; var acc = 0; while (dark < 255 && acc < sum / 60) acc += all[dark++]
        val off = bg.count { it < paper - 60 }; val photo = smooth && off > bg.size * 0.3f
        val thr = ((paper - dark) * 0.24f).toInt().coerceIn(11, 46)
        val ink = Bits(w, h); val row = IntArray(w)
        for (y in 0 until h) {
            if (smooth) {                                                   // 扫描页的阴影是渐变的，底色在小格之间过渡
                val fy = (y - t / 2f) / t; val r0 = fy.toInt().coerceIn(0, th - 1); val r1 = min(th - 1, r0 + 1); val ay = (fy - r0).coerceIn(0f, 1f)
                var px0 = 0; var v0 = lerp(bg[r0 * tw], bg[r1 * tw], ay)
                for (tx in 0..tw) {
                    val x2 = if (tx == tw) w else min(w, tx * t + t / 2); val v1 = if (tx == tw) v0 else lerp(bg[r0 * tw + tx], bg[r1 * tw + tx], ay)
                    val d = max(1, x2 - px0); val step = ((v1 - v0) * 256 / d).toInt(); var v = (v0 * 256).toInt()
                    for (x in px0 until x2) { row[x] = v shr 8; v += step }
                    px0 = x2; v0 = v1
                }
            }
            var i = y * w; val o = y * ink.n; val ty = y / t
            for (x in 0 until w) {
                val q = if (smooth) row[x] else bg[ty * tw + x / t]
                if (abs((px[i++].toInt() and 255) - q) > thr) ink.a[o + (x shr 6)] = ink.a[o + (x shr 6)] or (1L shl (x and 63))
            }
        }
        // 墨色：墨点里偏深的那部分
        val ih = IntArray(256); var cnt = 0
        ink.each { x, y -> val v = px[y * w + x].toInt() and 255; if (v < paper) { ih[v]++; cnt++ } }
        var black = 0; acc = 0; while (black < 255 && acc < cnt / 4) acc += ih[black++]
        return Map(ink, paper, if (cnt < 50) 0 else black, photo, bg, tw, th)
    }
    private fun lerp(a: Int, b: Int, t: Float) = a + (b - a) * t

    // ---------- 歪斜 ----------

    /** 试着转不同角度，哪个角度下行与行分得最清楚，就是它。 */
    private fun skewOf(ink: Bits): Float {
        var n = 0; for (y in 0 until ink.h) n += ink.count(y, 0, ink.w)
        val step = max(1, n / 60000); val xs = FloatArray(n / step + 1); val ys = FloatArray(n / step + 1); var m = 0; var i = 0
        ink.each { x, y -> if (i++ % step == 0 && m < xs.size) { xs[m] = x - ink.w / 2f; ys[m] = y.toFloat(); m++ } }
        val pad = (ink.w * 0.06f).toInt(); val c = IntArray(ink.h + pad * 2 + 2)
        fun score(deg: Float): Double {
            c.fill(0); val t = Math.tan(Math.toRadians(deg.toDouble())).toFloat()
            for (j in 0 until m) c[(ys[j] - xs[j] * t + pad).toInt().coerceIn(0, c.size - 1)]++
            var s = 0.0; for (j in 1 until c.size) { val d = (c[j] - c[j - 1]).toDouble(); s += d * d }
            return s
        }
        val zero = score(0f); var best = 0f; var top = zero
        var a = -3f; while (a <= 3.01f) { val s = score(a); if (s > top) { top = s; best = a }; a += 0.5f }
        val mid = best; a = mid - 0.4f; while (a <= mid + 0.41f) { val s = score(a); if (s > top) { top = s; best = a }; a += 0.1f }
        return if (abs(best) < 0.25f || abs(best) > 2.95f || top < zero * 1.15) 0f else best
    }

    /** 小角度旋转：直接搬动墨点。 */
    private fun rotate(b: Bits, deg: Float): Bits {
        val t = Math.tan(Math.toRadians(deg.toDouble())).toFloat(); val o = Bits(b.w, b.h); val cx = b.w / 2f; val cy = b.h / 2f
        b.each { x, y -> val xx = (x + (y - cy) * t + 0.5f).toInt(); val yy = (y - (x - cx) * t + 0.5f).toInt(); if (xx in 0 until b.w && yy in 0 until b.h) o.set(xx, yy) }
        return o
    }

    // ---------- 内容边界 ----------

    /** 扫描留下的黑边：从页边开始连续的深色部分，以及紧靠页边的一条竖黑线。返回剩下的范围 x0 y0 x1 y1。 */
    private fun borders(ink: Bits, g: Gray, paper: Int): IntArray {
        val w = ink.w; val h = ink.h; val lim = min(paper - 55, 112); val skip = max(2, w / 90)   // 黑边接近全黑，图画的深色底不算
        fun colAvg(x: Int): Int { var s = 0; var n = 0; var y = h / 10; while (y < h * 9 / 10) { s += g[x, y]; n++; y += 4 }; return s / n }
        fun rowAvg(y: Int): Int { var s = 0; var n = 0; var x = w / 10; while (x < w * 9 / 10) { s += g[x, y]; n++; x += 4 }; return s / n }
        // 从边上往里走，连着三条都不黑就停
        fun walk(most: Int, at: (Int) -> Int): Int { var last = -1; var light = 0; var i = 0; while (i < most && (light < 3 || i < skip)) { if (at(i) < lim) { last = i; light = 0 } else light++; i++ }; return if (last < 0) 0 else last + 2 }
        var x0 = walk(w / 6) { colAvg(it) }; var x1 = w - walk(w / 6) { colAvg(w - 1 - it) }; val y0 = walk(h / 6) { rowAvg(it) }; val y1 = h - walk(h / 6) { rowAvg(h - 1 - it) }
        // 页边附近单独一条从上到下的竖线，外面没有别的东西
        val col = IntArray(w); ink.each { x, _ -> col[x]++ }; val most = w * 7 / 100; val thin = max(4, w / 80)
        var i = x0; while (i < x0 + most && col[i] < h * 0.6f) i++
        if (i < x0 + most) { var j = i; while (j < w - 1 && col[j] > h * 0.15f) j++; if (j - i <= thin && (x0 until max(x0, i - thin)).all { col[it] < h * 0.02f }) x0 = j + 1 }
        i = x1 - 1; while (i > x1 - most && col[i] < h * 0.6f) i--
        if (i > x1 - most) { var j = i; while (j > 0 && col[j] > h * 0.15f) j--; if (i - j <= thin && (min(x1, i + thin) until x1).all { col[it] < h * 0.02f }) x1 = j }
        return intArrayOf(x0, y0, x1, y1)
    }

    /** 一张图扫了左右两页：中间的书脊阴影不算内容。 */
    private fun spine(ink: Bits, g: Gray, paper: Int) {
        val w = ink.w; val h = ink.h; val col = IntArray(w); ink.each { x, _ -> col[x]++ }
        val a = w * 42 / 100; val b = w * 58 / 100; var p = -1; var q = -1
        for (x in a until b) { var s = 0; var n = 0; var y = h / 10; while (y < h * 9 / 10) { s += g[x, y]; n++; y += 4 }; if (col[x] > h * 0.5f || s / n < paper - 50) { if (p < 0) p = x; q = x } }
        if (p < 0 || q - p > w / 12) return
        while (p > a && col[p - 1] > h * 0.1f) p--; while (q < b && col[q + 1] > h * 0.1f) q++
        ink.wipe(p - 1, q + 2)
    }

    private fun content(ink: Bits, e: IntArray, tol: Int, scanned: Boolean): IntArray? {
        val w = ink.w; val h = ink.h; val keep = BooleanArray(h); var y = e[1]; var any = false
        while (y < e[3]) {
            if (ink.count(y, e[0], e[2]) <= tol) { y++; continue }
            val a = y; var n = 0; while (y < e[3]) { val c = ink.count(y, e[0], e[2]); if (c <= tol) break; n += c; y++ }
            if (scanned && (y - a <= 3 && n < 40 || n < 14)) continue        // 一点脏东西
            for (i in a until y) keep[i] = true; any = true
        }
        if (!any) return null
        val col = IntArray(w); var sum = 0
        for (yy in e[1] until e[3]) if (keep[yy]) ink.each(yy, yy + 1) { x, _ -> if (x >= e[0] && x < e[2]) { col[x]++; sum++ } }
        val need = if (scanned) max(10, sum / 900) else 1
        var x0 = e[0]; var acc = 0; while (x0 < e[2] - 1) { acc += col[x0]; if (acc >= need) break; x0++ }
        var x1 = e[2]; acc = 0; while (x1 > x0 + 1) { acc += col[x1 - 1]; if (acc >= need) break; x1-- }
        // 笔画往外连着的部分都要留下，遇到空白才停
        if (scanned) { var z = 0; while (x0 > e[0] && z < 3) { x0--; z = if (col[x0] == 0) z + 1 else 0 }; z = 0; while (x1 < e[2] && z < 3) { z = if (col[x1] == 0) z + 1 else 0; x1++ } }
        val y0 = (0 until h).first { keep[it] }; val y1 = (h - 1 downTo 0).first { keep[it] } + 1
        return intArrayOf(x0, y0, x1, y1)
    }

    // ---------- 哪里能分开 ----------

    private fun strip(ink: Bits, text: Bits, x0: Int, y0: Int, x1: Int, y1: Int, tol: Int, k: Float, scanned: Boolean): Strip {
        val n = y1 - y0; val lv = ByteArray(n)
        for (i in 0 until n) lv[i] = if (ink.count(y0 + i, x0, x1) <= tol) 0 else if (text.count(y0 + i, x0, x1) <= tol) 1 else 2
        if (scanned) {                                                       // 两段空白之间的一点脏东西不算内容
            var i = 0
            while (i < n) { if (lv[i].toInt() == 0) { i++; continue }; val a = i; var s = 0; while (i < n && lv[i].toInt() != 0) { s += ink.count(y0 + i, x0, x1); i++ }; if (s < 14 || i - a <= 3 && s < 40) for (j in a until i) lv[j] = 0 }
        }
        val out = ArrayList<Gap>(); var i = 0
        while (i < n) {
            val l = lv[i].toInt(); val a = i; while (i < n && lv[i].toInt() == l) i++
            if (l == 2 && i - a > ink.w / 5) weak(ink, x0, x1, y0 + a, y0 + i, k, out)
            if (l == 2 || a == 0 || i == n) continue
            if (i - a >= if (l == 0) 2 else 3) out.add(Gap((y0 + a) * k, (y0 + i) * k, l))
        }
        return Strip(Box(x0 * k, y0 * k, x1 * k, y1 * k), out)
    }

    /** 一大块里找不到空行，但墨少的行很多、很规律：多半是文字边上有装订孔、竖着的污迹。这些行也可以分。 */
    private fun weak(ink: Bits, x0: Int, x1: Int, y0: Int, y1: Int, k: Float, out: ArrayList<Gap>) {
        val c = IntArray(y1 - y0) { ink.count(y0 + it, x0, x1) }; val mid = c.copyOf().also { it.sort() }[c.size * 6 / 10]; val lim = mid * 0.3f
        val l = ArrayList<Gap>(); var i = 0
        while (i < c.size) { if (c[i] > lim) { i++; continue }; val a = i; while (i < c.size && c[i] <= lim) i++; if (a > 0 && i < c.size && i - a >= 3) l.add(Gap((y0 + a) * k, (y0 + i) * k, 1)) }
        if (l.size >= 6) out.addAll(l)
    }

    /** 竖排：竖着看，一列一列分得清；横着看分不清行。返回一列字的宽度（像素），不是竖排返回 0。 */
    private fun isVertical(text: Bits, c: IntArray): Int {
        val w = c[2] - c[0]; val h = c[3] - c[1]; if (w < text.w * 0.2f || h < text.h * 0.2f) return 0
        val col = IntArray(w); val row = IntArray(h); text.each(c[1], c[3]) { x, y -> if (x >= c[0] && x < c[2]) { col[x - c[0]]++; row[y - c[1]]++ } }
        fun mid(a: IntArray): Int { val s = a.filter { it > 0 }.sorted(); return if (s.isEmpty()) 0 else s[s.size / 2] }
        fun blank(a: IntArray, m: Int) = a.count { it < m * 0.15f } / a.size.toFloat()
        val mc = mid(col); val bc = blank(col, mc); val br = blank(row, mid(row))
        if (bc < 0.16f || bc < br * 1.8f) return 0
        val ws = ArrayList<Int>(); var x = 0
        while (x < w) { if (col[x] < mc * 0.15f) { x++; continue }; val a = x; while (x < w && col[x] >= mc * 0.15f) x++; if (x - a >= text.w / 100) ws.add(x - a) }
        ws.sort(); return if (ws.size >= 6 && ws[ws.size / 2] < text.w / 10) ws[ws.size / 2] else 0
    }

    // ---------- 左右两栏 ----------

    /** 找中缝：靠近中间、从上到下很长一段都没有墨的竖条，两边都有字。返回像素位置，没有为 -1。 */
    private fun gutter(ink: Bits, c: IntArray, w: Int): Int {
        val cw = c[2] - c[0]; val ch = c[3] - c[1]; if (cw < w * 0.35f || ch < 100) return -1
        val half = max(3, w / 170); val a = c[0] + (cw * 0.36f).toInt(); val b = c[0] + (cw * 0.64f).toInt(); val m = b - a
        val run = IntArray(m); val best = IntArray(m); val end = IntArray(m); val blocked = IntArray(m + 1)
        for (y in c[1] until c[3]) {
            // blocked[i]：以 i 为中心的窄条里有没有墨
            blocked.fill(0); var i = (a - half) shr 6; val o = y * ink.n
            while (i <= (b + half) shr 6 && i < ink.n) {
                var v = if (i >= 0) ink.a[o + i] else 0L
                while (v != 0L) { val x = (i shl 6) + java.lang.Long.numberOfTrailingZeros(v) - a; v = v and (v - 1); val p = max(0, x - half); val q = min(m, x + half + 1); if (p < q) { blocked[p]++; blocked[q]-- } }
                i++
            }
            var s = 0
            for (x in 0 until m) { s += blocked[x]; if (s == 0) { if (++run[x] > best[x]) { best[x] = run[x]; end[x] = y + 1 } } else run[x] = 0 }
        }
        var top = 0; for (v in best) top = max(top, v)
        if (top < ch * 0.3f) return -1
        // 取最长的那些位置的正中
        var p = -1; var q = -1; var bp = 0; var bq = -1
        for (x in 0..m) { if (x < m && best[x] >= top * 0.96f) { if (p < 0) p = x; q = x } else if (p >= 0) { if (q - p > bq - bp) { bp = p; bq = q }; p = -1 } }
        val gx = a + (bp + bq) / 2; val y1 = end[(bp + bq) / 2]; val y0 = y1 - best[(bp + bq) / 2]
        var l = 0; var r = 0; for (y in y0 until y1) { if (!ink.empty(y, c[0], gx)) l++; if (!ink.empty(y, gx, c[2])) r++ }
        val n = y1 - y0
        return if (l > n * 0.3f && r > n * 0.3f && gx - c[0] > w * 0.16f && c[2] - gx > w * 0.16f) gx else -1
    }

    /** 沿中缝分成几段：跨栏的整条、左栏、右栏，按阅读顺序排好。 */
    private fun columns(ink: Bits, text: Bits, c: IntArray, gx: Int, w: Int, tol: Int, k: Float, scanned: Boolean): List<Strip> {
        val half = max(2, w / 260); val ch = c[3] - c[1]; val free = BooleanArray(ch) { ink.empty(c[1] + it, gx - half, gx + half + 1) }
        val col = IntArray(ink.w); for (y in 0 until ch) if (free[y]) ink.each(c[1] + y, c[1] + y + 1) { x, _ -> col[x]++ }
        val need = if (scanned) max(2, ch / 250) else 1; var lx = gx; while (lx > c[0] + 1 && col[lx - 1] < need) lx--; var rx = gx; while (rx < c[2] - 1 && col[rx] < need) rx++
        lx = min(gx, lx + w / 300); rx = max(gx, rx - w / 300)
        val out = ArrayList<Strip>(); var i = 0; var from = 0
        fun full(a: Int, b: Int) { trim(ink, c[0], c[1] + a, c[2], c[1] + b, tol)?.let { out.add(strip(ink, text, it[0], it[1], it[2], it[3], tol, k, scanned)) } }
        fun two(a: Int, b: Int) {
            trim(ink, c[0], c[1] + a, gx, c[1] + b, tol)?.let { out.add(strip(ink, text, c[0], it[1], lx, it[3], tol, k, scanned)) }
            trim(ink, gx, c[1] + a, c[2], c[1] + b, tol)?.let { out.add(strip(ink, text, rx, it[1], c[2], it[3], tol, k, scanned)) }
        }
        /** 横跨两栏的居中标题，字距大时正好被中缝隔开：上下都有大段空白，左右两半紧贴中缝、离外边很远。这种块单独当整条，其余照两栏。 */
        fun band(a: Int, b: Int) {
            val cw = c[2] - c[0]; val big = max(4, (ch * 0.025f).toInt()); val n = b - a
            val blank = BooleanArray(n) { ink.count(c[1] + a + it, c[0], c[2]) <= tol }
            val blocks = ArrayList<IntArray>(); var y = 0
            while (y < n) {
                while (y < n && blank[y]) y++
                if (y >= n) break
                val s = y; var e = y
                while (y < n) {
                    if (!blank[y]) { y++; e = y; continue }
                    var g = y; while (g < n && blank[g]) g++
                    y = g; if (g >= n || g - e >= big) break
                }
                blocks.add(intArrayOf(a + s, a + e))
            }
            fun spans(s: Int, e: Int): Boolean {
                if (e - s > ch * 0.08f || blocks.size < 2) return false
                var l0 = Int.MAX_VALUE; var l1 = -1; var r0 = Int.MAX_VALUE; var r1 = -1
                ink.each(c[1] + s, c[1] + e) { x, _ -> if (x >= c[0] && x < c[2]) { if (x < gx) { l0 = min(l0, x); l1 = max(l1, x) } else { r0 = min(r0, x); r1 = max(r1, x) } } }
                if (l1 < 0 || r1 < 0) return false
                return l1 >= gx - cw * 0.08f && r0 <= gx + cw * 0.08f && l0 - c[0] >= cw * 0.1f && c[2] - r1 >= cw * 0.1f && abs((l0 + r1) / 2f - (c[0] + c[2]) / 2f) <= cw * 0.06f
            }
            var at = a
            for (bl in blocks) if (spans(bl[0], bl[1])) { if (bl[0] > at) two(at, bl[0]); full(bl[0], bl[1]); at = bl[1] }
            if (at < b) two(at, b)
        }
        while (i < ch) {
            if (!free[i]) { i++; continue }
            val a = i; while (i < ch && free[i]) i++
            if (i - a < ch * 0.07f) continue
            var l = 0; var r = 0; for (y in a until i) { if (!ink.empty(c[1] + y, c[0], gx)) l++; if (!ink.empty(c[1] + y, gx, c[2])) r++ }
            if (l < (i - a) * 0.2f || r < (i - a) * 0.2f) continue
            if (a > from) full(from, a)
            band(a, i); from = i
        }
        if (from < ch) full(from, ch)
        return out
    }

    /** 收紧到真正有内容的范围，什么都没有返回 null。 */
    private fun trim(ink: Bits, x0: Int, y0: Int, x1: Int, y1: Int, tol: Int): IntArray? {
        var a = y0; var b = y1; while (a < b && ink.count(a, x0, x1) <= tol) a++; while (b > a && ink.count(b - 1, x0, x1) <= tol) b--
        return if (b - a < 2) null else intArrayOf(x0, a, x1, b)
    }

    // ---------- 字有多大 ----------

    /** 一行字的高度：各行高度的中位数。 */
    private fun lineHeight(ss: List<Strip>, wpt: Float): Float {
        val hs = ArrayList<Float>()
        for (s in ss) { var y = s.box.y0; for (g in s.gaps) if (g.level == 0) { hs.add(g.a - y); y = g.b }; hs.add(s.box.y1 - y) }
        val l = hs.filter { it > wpt * 0.006f && it < wpt * 0.055f }.sorted()
        return if (l.size < 3) 0f else l[l.size / 2]
    }
}
