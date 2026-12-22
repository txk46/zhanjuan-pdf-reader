package app.zhanjuan.bench

import app.zhanjuan.core.*
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/** 开发用：读入 PGM 页面图，画出分析结果。用法 bench 目录 输出目录 显示方式 字高 列数 [格宽] */
class P(val doc: String, val no: Int, val g: Gray, val w: Float, val h: Float)

fun pgm(f: File): P {
    val b = f.readBytes(); var i = 0; fun line(): String { val s = i; while (b[i] != '\n'.code.toByte()) i++; return String(b, s, i++ - s) }
    line(); val pt = line().substring(2).split(' ').map { it.toFloat() }; val (w, h) = line().split(' ').map { it.toInt() }; line()
    val n = f.name.removeSuffix(".pgm"); return P(n.substringBeforeLast('-'), n.substringAfterLast('-').toInt(), Gray(w, h, b.copyOfRange(i, i + w * h)), pt[0], pt[1])
}
fun image(g: Gray) = BufferedImage(g.w, g.h, BufferedImage.TYPE_INT_RGB).also { for (y in 0 until g.h) for (x in 0 until g.w) { val v = g[x, y]; it.setRGB(x, y, (v shl 16) or (v shl 8) or v) } }

fun main(a: Array<String>) {
    if (a[0] == "tone") { tone(a); return }
    val out = File(a[1]).apply { mkdirs() }; val mode = a[2].toInt(); val em = a[3].toFloat(); val cols = a[4].toInt(); val cell = a.getOrNull(5)?.toInt() ?: 300
    val docs = File(a[0]).listFiles()!!.filter { it.name.endsWith(".pgm") }.sorted().groupBy { it.name.substringBeforeLast('-') }
    for ((doc, fs) in docs) {
        if (a.size > 6 && !doc.contains(a[6])) continue
        val scanned = File(a[0], "$doc.scan").exists(); val ps = fs.map { pgm(it) }; var ms = 0L
        val infos = ps.map { val t = System.nanoTime(); PageScan.scan(it.g, it.w, it.h, PageScan.Opt(scanned)).also { ms += System.nanoTime() - t } }
        val st = DocStats.of(ps.indices.map { ps[it].no - 1 to infos[it] })
        println("%-14s %s 行高 %.1f 常见范围 [%s] 两栏 %s 竖排 %s 图册 %s 歪 %s 每页 %d ms 纸 %s 墨 %s".format(doc, if (scanned) "扫描" else "文字", st.text, st.odd, if (st.twoCols) "%.0f".format(st.gutter) else "-", st.vertical, st.pictures, infos.joinToString(",") { "%.1f".format(it.skew) }, ms / 1_000_000 / ps.size, infos.map { it.paper }.average().toInt(), infos.map { it.black }.average().toInt()))
        val lay = Layout(Config(1920, 1080, mode, em, cols = cols), st, 10000)
        // 左：页面和分析结果；右：排出来的每一屏
        val rows = ps.indices.map { i -> i to lay.stops(ps[i].no - 1, infos[i]) }; println("      " + rows.joinToString(" ") { (i, s) -> check(ps[i], infos[i], s) }); val ch = cell * 9 / 16; val rh = maxOf(cell * 1.45f, 60f).toInt(); val per = maxOf(1, (rh + 6) / (ch + 6)); val most = rows.maxOf { (it.second.size + per - 1) / per }.coerceAtMost(4)
        val one = cell + 10 + most * (cell + 8) + 14; val img = BufferedImage(one * cols(rows.size), (rh + 12) * ((rows.size + cols(rows.size) - 1) / cols(rows.size)), BufferedImage.TYPE_INT_RGB); val c = img.createGraphics(); c.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        c.color = Color(90, 90, 100); c.fillRect(0, 0, img.width, img.height)
        for ((r, s) in rows.withIndex()) {
            val (i, stops) = s; val p = ps[i]; val f = infos[i]; val X = r % cols(rows.size) * one; val Y = r / cols(rows.size) * (rh + 12) + 6; val z = minOf(cell / p.w, rh / p.h)
            val src = image(p.g); val g2 = c.create() as java.awt.Graphics2D; g2.translate(X + 4.0, Y.toDouble()); g2.scale(z.toDouble(), z.toDouble()); g2.clipRect(0, 0, p.w.toInt(), p.h.toInt())
            val t = java.awt.geom.AffineTransform(); t.rotate(Math.toRadians(-f.skew.toDouble()), p.w / 2.0, p.h / 2.0); t.scale(p.w / p.g.w.toDouble(), p.w / p.g.w.toDouble()); g2.drawImage(src, t, null)
            fun strip(b: Strip, col: Color) { g2.color = col; g2.stroke = BasicStroke(1.5f / z); g2.drawRect(b.box.x0.toInt(), b.box.y0.toInt(), b.box.w.toInt(), b.box.h.toInt()); for (q in b.gaps) { g2.color = if (q.level == 0) Color(60, 160, 255, 90) else Color(255, 120, 0, 110); g2.fill(java.awt.geom.Rectangle2D.Float(b.box.x0, q.a, b.box.w, q.b - q.a)) } }
            if (!f.blank) { if (lay.split && f.cols != null) f.cols!!.forEach { strip(it, Color(0, 150, 60)) } else strip(f.whole, Color(220, 0, 60)) }
            g2.dispose(); c.color = Color.WHITE; c.font = Font("SansSerif", Font.PLAIN, 11); c.drawString("${p.no}${if (f.photo) " 图" else ""}${if (f.gutter > 0) " 缝" else ""}${if (f.vertical) " 竖" else ""} ${stops.size}屏", X + 4, Y + rh + 5)
            for ((k, q) in stops.withIndex()) {
                if (k / per >= 4) break
                val sx = X + cell + 12 + k / per * (cell + 8); val sy = Y + k % per * (ch + 6); val u = cell / 1920.0
                c.color = Color.WHITE; c.fillRect(sx, sy, cell, ch)
                for (e in q.pieces) {
                    val g3 = c.create() as java.awt.Graphics2D; g3.translate(sx, sy); g3.scale(u, u); g3.clipRect(e.x0, e.y0, e.x1 - e.x0, e.y1 - e.y0); g3.translate(e.x0 - e.sx * e.scale.toDouble(), e.y0 - e.sy * e.scale.toDouble()); g3.scale(e.scale.toDouble(), e.scale.toDouble())
                    g3.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR); g3.drawImage(src, t, null); g3.dispose()
                }
            }
        }
        c.dispose(); ImageIO.write(img, "jpg", File(out, "$doc.jpg"))
    }
}
private fun cols(n: Int) = if (n > 6) 2 else 1

/** 核对：页面上的墨有没有漏掉，分屏处有没有从字上切过去。 */
fun check(p: P, f: PageInfo, stops: List<Stop>): String {
    val g = p.g; val k = p.w / g.w; val t = Math.tan(Math.toRadians(f.skew.toDouble())).toFloat(); val cx = p.w / 2; val cy = p.h / 2
    val ps = stops.flatMap { it.pieces }; var n = 0; var miss = 0; var mx0 = 9999f; var my0 = 9999f; var mx1 = 0f; var my1 = 0f
    for (y in 0 until g.h step 2) for (x in 0 until g.w step 2) {
        if (g[x, y] > f.paper - 70) continue
        val u = (x + 0.5f) * k; val v = (y + 0.5f) * k; val px = u + (v - cy) * t; val py = v - (u - cx) * t; n++
        if (ps.none { px >= it.sx - 0.6f && px <= it.ex + 0.6f && py >= it.sy - 0.6f && py <= it.ey + 0.6f }) { miss++; mx0 = minOf(mx0, px); my0 = minOf(my0, py); mx1 = maxOf(mx1, px); my1 = maxOf(my1, py) }
    }
    val lost = if (n == 0) 0f else miss * 100f / n
    val shrunk = stops.flatMap { it.pieces }.let { l -> if (l.isEmpty()) 1f else l.minOf { it.scale } / l.maxOf { it.scale } }
    return "${p.no}:${stops.size}屏" + (if (lost > 0.4f) "(漏%.1f%% %.0f,%.0f–%.0f,%.0f)".format(lost, mx0, my0, mx1, my1) else "") + (if (shrunk < 0.8f) "缩%.2f".format(shrunk) else "")
}

/** 去灰底前后对比：tone 目录 输出图 名字… */
fun tone(a: Array<String>) {
    val fs = a.drop(3).map { File(a[1], it) }; val w = 900; val h = 420; val img = BufferedImage(w * 3 + 20, (h + 8) * fs.size, BufferedImage.TYPE_INT_RGB); val c = img.createGraphics()
    for ((n, f) in fs.withIndex()) {
        val p = pgm(f); val i = PageScan.scan(p.g, p.w, p.h, PageScan.Opt(true, tint = 0xFFFFFF)); val x0 = (p.g.w - w) / 2; val y0 = p.g.h / 3
        println("${f.name} 纸 ${i.paper} 墨 ${i.black} 需要 ${Tone.needed(i)}")
        for (k in 0..2) {
            val px = IntArray(w * h); for (y in 0 until h) for (x in 0 until w) { val v = p.g[(x0 + x).coerceIn(0, p.g.w - 1), y0 + y]; px[y * w + x] = -0x1000000 or (v shl 16) or (v shl 8) or v }
            if (k > 0) { val t = Tone(i.shade!!, i.black, k); val t0 = System.nanoTime(); t.apply(px, w, 0, 0, w, h, x0 / p.g.w.toFloat(), 1f / p.g.w, y0 / p.g.h.toFloat(), 1f / p.g.h); if (n == 0) println("  ${(System.nanoTime() - t0) / 1000} us") }
            val b = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB); b.setRGB(0, 0, w, h, px, 0, w); c.drawImage(b, k * (w + 10), n * (h + 8), null)
        }
    }
    c.dispose(); ImageIO.write(img, "jpg", File(a[2]))
}
