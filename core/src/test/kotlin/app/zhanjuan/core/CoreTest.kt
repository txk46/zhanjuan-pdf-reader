package app.zhanjuan.core

import java.util.Random
import kotlin.math.min
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 用造出来的页面检查：分析结果能存能取，分屏不切断任何一行，所有内容都出现在某一屏里。 */
class CoreTest {
    private val k = 0.595f                        // 每个像素多少磅
    private val wpt = 1000 * k; private val hpt = 1414 * k

    /** 一行字的墨迹范围（像素）。 */
    private class Ink(val x0: Int, val x1: Int, val y0: Int, val y1: Int)

    /** 一页 A4 的假文字：一行行小黑块，七行一段，段后空一行；[cols] 为 2 时排成左右两栏。返回图和每一行的墨迹范围，按栏分开。 */
    private fun page(seed: Int, cols: Int = 1, lh: Int = 22, gap: Int = 14, top: Int = 120, bottom: Int = 120): Pair<Gray, List<List<Ink>>> {
        val w = 1000; val h = 1414; val px = ByteArray(w * h) { -1 }; val rnd = Random(seed.toLong())
        val spans = if (cols == 2) listOf(100..470, 530..900) else listOf(100..900)
        val out = ArrayList<List<Ink>>()
        for (c in spans) {
            val rows = ArrayList<Ink>(); var y = top; var n = 0
            while (y + lh <= h - bottom) {
                if (n % 7 == 6) { y += lh; n++; continue }
                var x = c.first; val end = if (n % 7 == 5) c.first + (c.last - c.first) / 2 else c.last; var last = x
                while (x < end) {
                    val gw = 14 + rnd.nextInt(8)
                    for (yy in y + 2 until y + lh - 2) for (xx in x until min(x + gw, end)) if ((xx + yy) % 5 != 0) px[yy * w + xx] = 0
                    last = min(x + gw, end); x += gw + 5
                }
                rows.add(Ink(c.first, last, y + 2, y + lh - 2)); y += lh + gap; n++
            }
            out.add(rows)
        }
        return Gray(w, h, px) to out
    }

    private fun scan(g: Gray) = PageScan.scan(g, wpt, hpt, PageScan.Opt(false))

    @Test fun pageInfoRoundTrip() {
        val (g, _) = page(1, cols = 2); val p = scan(g)
        val q = assertNotNull(Codec.page(Codec.pack(p)))
        assertEquals(p.w, q.w); assertEquals(p.h, q.h); assertEquals(p.skew, q.skew); assertEquals(p.scanned, q.scanned); assertEquals(p.photo, q.photo)
        assertEquals(p.vertical, q.vertical); assertEquals(p.paper, q.paper); assertEquals(p.black, q.black); assertEquals(p.text, q.text); assertEquals(p.gutter, q.gutter)
        fun same(a: Strip, b: Strip) {
            assertEquals(listOf(a.box.x0, a.box.y0, a.box.x1, a.box.y1), listOf(b.box.x0, b.box.y0, b.box.x1, b.box.y1))
            assertEquals(a.gaps.map { Triple(it.a, it.b, it.level) }, b.gaps.map { Triple(it.a, it.b, it.level) })
        }
        same(p.whole, q.whole); assertEquals(p.cols?.size, q.cols?.size); p.cols?.indices?.forEach { same(p.cols!![it], q.cols!![it]) }
        assertTrue(p.cols != null, "两栏的页面应该认出中缝")
    }

    @Test fun docStatsRoundTrip() {
        val l = (1..4).map { it to scan(page(it).first) }; val d = DocStats.of(l)
        val e = assertNotNull(Codec.stats(Codec.pack(d)))
        assertEquals(listOf(d.odd.x0, d.odd.y0, d.odd.x1, d.odd.y1, d.even.x0, d.even.y0, d.even.x1, d.even.y1), listOf(e.odd.x0, e.odd.y0, e.odd.x1, e.odd.y1, e.even.x0, e.even.y0, e.even.x1, e.even.y1))
        assertEquals(listOf(d.text, d.gutter, d.w, d.h), listOf(e.text, e.gutter, e.w, e.h))
        assertEquals(listOf(d.twoCols, d.vertical, d.scanned, d.landscape, d.pictures), listOf(e.twoCols, e.vertical, e.scanned, e.landscape, e.pictures))
    }

    @Test fun badDataIsIgnored() {
        assertEquals(null, Codec.page(null)); assertEquals(null, Codec.page(ByteArray(0))); assertEquals(null, Codec.page(byteArrayOf(99, 1, 2)))
        assertEquals(null, Codec.stats(byteArrayOf(1, 2, 3)))
    }

    /** 每种字的大小、单栏两栏，都检查：屏与屏的分界不落在一行字里；每一行都完整地出现在某一屏的某一块里。 */
    @Test fun flowNeverCutsALineAndLosesNothing() {
        for (cols in 1..2) for (seed in 1..3) for (em in listOf(28f, 40f, 54f, 0f)) {
            val (g, rows) = page(seed, cols); val p = scan(g); val d = DocStats.of(listOf(0 to p, 1 to p, 2 to p))
            val lay = Layout(Config(1920, 1080, Mode.FLOW, em), d, 3)
            val stops = lay.stops(0, p); assertTrue(stops.isNotEmpty())
            val pieces = stops.flatMap { it.pieces }
            val lines = rows.flatten().map { (it.y0 * k) to (it.y1 * k) }
            for (q in pieces) for ((a, b) in lines) {
                // 一块的上下边如果落在一行里面（留 0.6 磅余量给笔画的抗锯齿），这一行就被切断了
                val tol = 0.6f
                assertTrue(!(q.sy > a + tol && q.sy < b - tol), "第 ${cols} 栏样本 $seed 字高 $em：一块的上边 ${q.sy} 切进了一行 $a..$b")
                assertTrue(!(q.ey > a + tol && q.ey < b - tol), "第 ${cols} 栏样本 $seed 字高 $em：一块的下边 ${q.ey} 切进了一行 $a..$b")
            }
            for ((ci, col) in rows.withIndex()) for (r in col) {
                val a = r.y0 * k; val b = r.y1 * k; val x0 = r.x0 * k; val x1 = r.x1 * k
                assertTrue(pieces.any { it.sy <= a + 0.6f && it.ey >= b - 0.6f && it.sx <= x0 + 0.6f && it.ex >= x1 - 0.6f }, "第 ${cols} 栏样本 $seed 字高 $em：第 ${ci + 1} 栏的一行 $a..$b 没有完整出现在任何一屏")
            }
        }
    }

    /** 两栏页面顶上横跨两栏、字距很大的居中标题，正好被中缝隔开：要整个出现在一块里，不能被拆到两栏。 */
    @Test fun spanningTitleStaysWhole() {
        for (seed in 1..3) {
            val (g, _) = page(seed, cols = 2, top = 230)
            val px = g.px; val w = g.w
            val chars = listOf(380..418, 428..466, 534..572, 582..620)
            for (r in chars) for (yy in 110 until 150) for (xx in r) if ((xx + yy) % 4 != 0) px[yy * w + xx] = 0
            val p = scan(g); assertTrue(p.cols != null, "样本 $seed 应该认出两栏")
            val d = DocStats.of(listOf(0 to p, 1 to p, 2 to p))
            for (em in listOf(28f, 40f, 54f)) {
                val pieces = Layout(Config(1920, 1080, Mode.FLOW, em), d, 3).stops(0, p).flatMap { it.pieces }
                assertTrue(pieces.any { it.sx <= 380 * k + 0.6f && it.ex >= 620 * k - 0.6f && it.sy <= 110 * k + 0.6f && it.ey >= 150 * k - 0.6f }, "样本 $seed 字高 $em：横跨两栏的标题被拆开了")
            }
        }
    }

    /** 其他三种显示方式：一屏就装下整页内容。 */
    @Test fun otherModesShowEverything() {
        val (g, rows) = page(5); val p = scan(g); val d = DocStats.of(listOf(0 to p, 1 to p, 2 to p))
        val a = rows.flatten().first().y0 * k; val b = rows.flatten().last().y1 * k
        for (mode in listOf(Mode.HALVES, Mode.PAGE)) {
            val pieces = Layout(Config(1920, 1080, mode, 40f), d, 3).stops(1, p).flatMap { it.pieces }
            assertTrue(pieces.minOf { it.sy } <= a + 0.6f && pieces.maxOf { it.ey } >= b - 0.6f, "方式 $mode 丢了内容")
            for (q in pieces) assertTrue(q.x0 >= 0 && q.y0 >= 0 && q.x1 <= 1920 && q.y1 <= 1080, "方式 $mode 画到了屏幕外面")
        }
        val lay = Layout(Config(1920, 1080, Mode.SPREAD, 40f), d, 3)
        assertEquals(listOf(0), lay.pair(0)); assertEquals(listOf(1, 2), lay.pair(2))
        val s = lay.spread(listOf(1 to p, 2 to p)); assertEquals(2, s.pieces.size); assertTrue(s.pieces[0].x1 <= s.pieces[1].x0, "双页的两页重叠了")
    }

    // ---------- 目录 ----------

    /** 标题上面有页眉，中间隔着一大片空白：标题就在眼前，章节名就该是它，不能还写上一章。 */
    @Test fun chapterNameFollowsTheHeadingOnScreen() {
        val (g, rows) = page(7, top = 300)
        for (yy in 60 until 78) for (xx in 100 until 700) if ((xx + yy) % 4 != 0) g.px[yy * g.w + xx] = 0
        val p = scan(g); val st = Layout(Config(1920, 1080, Mode.FLOW, 40f), DocStats.of(listOf(0 to p, 1 to p, 2 to p)), 3).stops(1, p)
        assertTrue(st.size >= 2 && st[0].pieces.size > 1, "这一页应该分成几屏，第一屏里页眉和正文是分开的两块")
        val col = rows[0]; val last = col.last { r -> st.last().pieces[0].let { it.sy <= r.y0 * k && it.ey >= r.y1 * k } }
        val toc = listOf(TocEntry("上一章", 0, 0, 0f, 0.3f), TocEntry("这一章", 0, 1, 0.1f, 298 / 1414f), TocEntry("快到页尾的一节", 1, 1, 0.1f, last.y0 / 1414f), TocEntry("下一章", 0, 2, 0.1f, 0.2f))
        fun here(i: Int) = Toc.here(toc) { val e = toc[it]; Toc.spot(st, i, e.page, e.x * p.w, e.y * p.h) }
        assertEquals(1, here(0), "第一屏顶上就是新标题")
        assertEquals(1, here(st.size - 1), "新标题在这一屏的最底下，还算上一节")
        assertEquals(-1, Toc.here(toc) { if (toc[it].page < 0) -1f else 2f }, "还没到第一章")
    }

    /** 跳到某一行标题，落到的那一屏必须看得见这一行。目标写得比标题高一点、落在行间空白里的也一样；右栏的标题不能跳到左栏去。 */
    @Test fun jumpLandsWhereTheHeadingIs() {
        for (cols in 1..2) for (seed in 1..3) for (em in listOf(28f, 40f, 54f)) for (mode in listOf(Mode.FLOW, Mode.HALVES)) {
            val (g, rows) = page(seed, cols); val p = scan(g); val st = Layout(Config(1920, 1080, mode, em), DocStats.of(listOf(0 to p, 1 to p, 2 to p)), 3).stops(0, p)
            for ((ci, col) in rows.withIndex()) for (r in col) for (up in listOf(0f, 1f, 5f)) {
                val a = r.y0 * k; val s = st[Toc.stopAt(st, 0, r.x0 * k - 1f, a - up)]
                assertTrue(s.pieces.any { it.sx <= r.x0 * k + 0.6f && it.ex >= r.x1 * k - 0.6f && it.sy <= a + 0.6f && it.ey >= r.y1 * k - 0.6f }, "$cols 栏样本 $seed 字高 $em 方式 $mode：跳到第 ${ci + 1} 栏高 $a 的一行（目标高出 $up 磅），落到的那一屏里没有它")
            }
        }
    }

    /** 跳上一章、下一章：不管哪种显示方式、单栏两栏、目录写得粗还是细，每跳一次都要真的换一屏，方向要对；从头一路跳到尾，有标题的屏一个不漏。 */
    @Test fun chapterStepAlwaysMovesAndMissesNothing() {
        val n = 7; val rnd = Random(11)
        for (cols in 1..2) {
            val made = (0 until n).map { page(it + 1, cols) }; val infos = made.map { scan(it.first) }; val d = DocStats.of(infos.mapIndexed { i, p -> i to p })
            for (mode in 0..3) for (rtl in listOf(false, true)) for (round in 1..6) {
                val lay = Layout(Config(1920, 1080, mode, 40f, rtl = rtl), d, n); val two = mode == Mode.SPREAD
                fun unit(p: Int) = if (two) lay.pair(p).min() else p
                val stops = (0 until n).map { unit(it) }.distinct().associateWith { u -> if (two) listOf(lay.spread(lay.pair(u).map { it to infos[it] })) else lay.stops(u, infos[u]) }
                // 有的页没有条目，有的只写到页，有的写到具体哪一行
                val toc = (0 until n).flatMap { pg ->
                    val order = if (rtl && cols == 2) listOf(1, 0) else (0 until cols).toList()
                    when (rnd.nextInt(4)) {
                        0 -> emptyList(); 1 -> List(1 + rnd.nextInt(3)) { TocEntry("第 $pg 页", it, pg, 0f, 0f) }
                        else -> List(1 + rnd.nextInt(3)) { val c = order[rnd.nextInt(cols)]; val l = made[pg].second[c]; Triple(order.indexOf(c), l[rnd.nextInt(l.size)], c) }.sortedWith(compareBy({ it.first }, { it.second.y0 })).map { TocEntry("第 $pg 页", 1, pg, it.second.x0 / 1000f, it.second.y0 / 1414f) }
                    }
                }
                fun land(e: TocEntry) = unit(e.page) * 100 + Toc.stopAt(stops.getValue(unit(e.page)), e.page, e.x * wpt, e.y * hpt)
                fun at(c: Int) = { i: Int -> toc[i].let { Toc.spot(stops.getValue(c / 100), c % 100, it.page, it.x * wpt, it.y * hpt) } }
                val all = stops.flatMap { (u, l) -> l.indices.map { u * 100 + it } }.sorted(); val name = "$cols 栏 方式 $mode 从右往左 $rtl"
                for (c in all) {
                    val now = Toc.here(toc, at(c)); if (now >= 0) assertTrue(land(toc[now]) <= c, "$name：还没读到的一章")
                    for (s in listOf(1, -1)) {
                        val r = Toc.step(toc, s, now, at(c))
                        if (r < 0) assertTrue(toc.none { (land(it) - c) * s > 0 }, "$name：明明还有却说没有了") else assertTrue((land(toc[r]) - c) * s > 0, "$name：按了没动，或者方向反了")
                    }
                }
                for (s in listOf(1, -1)) {
                    var c = if (s > 0) all.first() else all.last(); val seen = ArrayList<Int>(); val from = c
                    while (true) { val r = Toc.step(toc, s, Toc.here(toc, at(c)), at(c)); if (r < 0) break; c = land(toc[r]); seen.add(c) }
                    val want = toc.map { land(it) }.filter { (it - from) * s > 0 }.distinct().sortedBy { it * s }
                    assertEquals(want, seen, "$name：一路跳过去漏了")
                }
            }
        }
    }
}
