package app.zhanjuan.core

import kotlin.math.max

/** 目录的一条。[page] 从 0 起，没有去处的为 -1；[x]、[y] 是标题在那一页上的左右和高度，各从 0 到 1，[x] 为 0 表示不知道。 */
class TocEntry(@JvmField val title: String, @JvmField val level: Int, @JvmField val page: Int, @JvmField val x: Float, @JvmField val y: Float)

/** 目录和眼前这一屏怎么对上：现在读到哪一条，往前往后跳该去哪一条。 */
object Toc {
    /** 页面上的一点（单位是磅）在哪一屏的哪一块里。 */
    private fun locate(st: List<Stop>, page: Int, x: Float, y: Float): Pair<Int, Piece>? {
        val all = ArrayList<Pair<Int, Piece>>()
        for ((k, s) in st.withIndex()) for (q in s.pieces) if (q.page == page) all.add(k to q)
        if (all.isEmpty()) return null
        // 分栏的页面先看在哪一栏，横跨两栏的块哪一栏都算；不知道左右的，算先读的那一栏
        val wide = (all.maxOf { it.second.ex } - all.minOf { it.second.sx }) * 0.6f
        val cols = all.filter { it.second.ex - it.second.sx <= wide }
        val ax = if (x > 0f || cols.isEmpty()) x else cols[0].second.let { (it.sx + it.ex) / 2 }
        fun off(q: Piece) = if (q.ex - q.sx > wide) 0f else max(0f, max(q.sx - ax, ax - q.ex))
        val near = cols.minOfOrNull { off(it.second) } ?: 0f
        val lane = all.filter { off(it.second) <= near + 3f }
        // 落在两块之间的空白里，算后面那一块；比最后一块还低，算最后一块
        return lane.firstOrNull { y <= it.second.ey } ?: lane.last()
    }

    /** 页面上的一点在哪一屏。 */
    fun stopAt(st: List<Stop>, page: Int, x: Float, y: Float): Int = locate(st, page, x, y)?.first ?: 0

    /** 页面上的一点和第 [i] 屏的关系：小于 0 是在前面的屏，大于 1 是在后面的屏；0 到 1 是就在这一屏，按阅读顺序走到了几成。 */
    fun spot(st: List<Stop>, i: Int, page: Int, x: Float, y: Float): Float {
        val s = st[i]; if (page < s.page) return -1f; if (page > s.last) return 2f
        val (k, at) = locate(st, page, x, y) ?: return 0f; if (k != i) return if (k < i) -1f else 2f
        var all = 0f; var before = 0f
        for (q in s.pieces.sortedBy { it.page }) { val h = (q.y1 - q.y0).toFloat(); if (q === at) before = all + ((y - q.sy) * q.scale).coerceIn(0f, h); all += h }
        return if (all > 0f) before / all else 0f
    }

    /**
     * 现在读的是第几条，没有为 -1。[at] 给出每一条开始的地方，含义同 [spot]。
     * 新标题在这一屏的前一半，就算进了新的一章；在后一半，还算上一章。
     */
    fun here(toc: List<TocEntry>, at: (Int) -> Float): Int {
        var b = -1; var f = -1; var fq = 2f
        for (i in toc.indices) { val q = at(i); if (q < 0f) { if (b < 0 || toc[i].page >= toc[b].page) b = i } else if (q <= 1f && q < fq) { f = i; fq = q } }
        return if (f >= 0 && (b < 0 || fq <= 0.5f)) f else b
    }

    /** 往后（[d] 为 1）或往前（-1）该跳到第几条，没有为 -1。[now] 是现在读的这一条。标题已经在眼前这一屏里的都跳过，所以每跳一次画面都会动。 */
    fun step(toc: List<TocEntry>, d: Int, now: Int, at: (Int) -> Float): Int {
        // 本章不是从这一屏开始的，往前先回到本章开头
        if (d < 0 && now >= 0 && at(now) < 0f) return now
        var r = -1
        for (i in toc.indices) { val q = at(i); if (d > 0 && q > 1f && (r < 0 || toc[i].page < toc[r].page) || d < 0 && q < 0f && (r < 0 || toc[i].page >= toc[r].page)) r = i }
        return r
    }
}
