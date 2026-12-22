package app.zhanjuan.core

import kotlin.math.max
import kotlin.math.min

/** 分出来的一段：从 [a] 到 [b]。[shrink] 小于 1 表示这一段比一屏高，要缩小才放得下。 */
class Seg(@JvmField val a: Float, @JvmField val b: Float, @JvmField val shrink: Float = 1f) { val h get() = b - a }

/** 页面上连续的一小块，以及它在连接起来的长条里的起点 [at]。 */
class Part(@JvmField val x0: Float, @JvmField val x1: Float, @JvmField val a: Float, @JvmField val b: Float, @JvmField val at: Float)

/**
 * 把一条或几条内容首尾相接，连成一根长条，大片的空白压缩到 [most] 以内。
 * 分屏都在长条上进行，分完再换回页面上的位置。
 */
class Ribbon(strips: List<Strip>, most: Float) {
    @JvmField val parts = ArrayList<Part>()
    @JvmField val gaps = ArrayList<Gap>()
    @JvmField val len: Float

    init {
        var at = 0f
        for ((n, s) in strips.withIndex()) {
            if (n > 0) { gaps.add(Gap(at, at + most, 0)); at += most }
            var y = s.box.y0
            for (g in s.gaps) {
                val z = g.b - g.a
                if (g.level == 0 && z > most) {
                    val m = g.a + most / 2; parts.add(Part(s.box.x0, s.box.x1, y, m, at)); at += m - y; gaps.add(Gap(at - most / 2, at + most / 2, 0)); y = g.b - most / 2
                } else gaps.add(Gap(at + g.a - y, at + g.b - y, g.level))
            }
            parts.add(Part(s.box.x0, s.box.x1, y, s.box.y1, at)); at += s.box.y1 - y
        }
        len = at
    }

    /** 长条上的一段对应页面上的哪几块。 */
    fun pick(a: Float, b: Float): List<Part> {
        val out = ArrayList<Part>()
        for (p in parts) { val s = max(a, p.at); val e = min(b, p.at + p.b - p.a); if (e - s > 0.01f) out.add(Part(p.x0, p.x1, p.a + s - p.at, p.a + e - p.at, s)) }
        return out
    }

    /** 从 [y] 往外还能多露出多少空白，不碰到邻近的行。 */
    fun spare(y: Float, up: Boolean): Float {
        for (g in gaps) if (g.level == 0 && (if (up) g.b else g.a) in y - 0.01f..y + 0.01f) return min(3f, (g.b - g.a) * 0.4f)
        return if (up && y <= 0.01f || !up && y >= len - 0.01f) 3f else 0f
    }
}

/**
 * 把长条分成几屏。只在空隙处分开：先看完全空白的行间、段间；
 * 表格和色块比一屏还高时，才从里面的行间分；连这样的空隙都没有的大图，缩小到一屏。
 */
object Cutter {
    private class Cut(val a: Float, val b: Float, val cost: Float, val level: Int)

    /** [room] 一屏能放下的高度。[smallest] 大图最多缩到几成，再大就只好切开并留一点重叠。 */
    fun cut(r: Ribbon, room: Float, smallest: Float = 0.5f): List<Seg> {
        val len = r.len; if (len <= 0f) return emptyList()
        if (len <= room) return listOf(Seg(0f, len))
        val cs = cuts(r, room, smallest); val n = cs.size
        // 动态规划：屏数尽量少，每屏尽量匀，尽量在大空隙处分
        val best = FloatArray(n + 1) { Float.MAX_VALUE }; val from = IntArray(n + 1) { -1 }; best[0] = 0f
        val zero = IntArray(n + 1); val one = IntArray(n + 1); for (i in 0 until n) { zero[i + 1] = zero[i] + if (i > 0 && cs[i].level == 0) 1 else 0; one[i + 1] = one[i] + if (cs[i].level == 1) 1 else 0 }
        for (j in 1..n) {
            val end = if (j == n) len else cs[j].a; val pay = if (j == n) 0f else cs[j].cost
            for (i in j - 1 downTo 0) {
                if (best[i] == Float.MAX_VALUE) continue
                val h = end - (if (i == 0) 0f else cs[i].b); if (h <= 0f) continue
                if (h > room * 2.5f) break
                var c = best[i] + pay + 10f
                if (h <= room) { val w = (room - h) / room; c += 4f * w * w }
                else if (room / h < smallest) continue
                else {
                    // 里面有行间空隙的不该靠缩小硬塞；表格缩一点可以，缩多了字就看不清；只有图能缩得多
                    val over = h / room - 1f; val z = zero[j] - zero[i + 1]; val o = one[j] - one[i + 1]
                    c += 4f + (if (o > 0) 60f else 12f) * over + if (z > 0) 30f else 0f
                }
                if (c < best[j]) { best[j] = c; from[j] = i }
            }
        }
        if (from[n] < 0) return plain(len, room)
        val out = ArrayList<Seg>(); var j = n
        while (j > 0) { val i = from[j]; val a = if (i == 0) 0f else cs[i].b; val b = if (j == n) len else cs[j].a; out.add(Seg(a, b, min(1f, room / (b - a)))); j = i }
        out.reverse(); return out
    }

    /** 可以分的地方。第 0 个是占位。 */
    private fun cuts(r: Ribbon, room: Float, smallest: Float): List<Cut> {
        val out = ArrayList<Cut>(); val gs = r.gaps
        val usual = gs.filter { it.level == 0 }.map { it.b - it.a }.sorted().let { if (it.isEmpty()) 0f else it[it.size / 2] }
        val line = gs.indices.filter { it > 0 && gs[it].level == 0 && gs[it - 1].level == 0 }.map { gs[it].a - gs[it - 1].b }.sorted().let { if (it.isEmpty()) 0f else it[it.size / 2] }
        var y = 0f
        // 一整块没有空隙、缩到最小也放不下：等分，相邻两屏重叠一点
        fun far(to: Float) { if (to - y > room / smallest) { val k = Math.ceil(((to - y) / (room * 0.94f)).toDouble()).toInt(); val step = (to - y) / k; for (i in 1 until k) out.add(Cut(y + step * i + room * 0.03f, y + step * i - room * 0.03f, 40f, 2)) } }
        for ((i, g) in gs.withIndex()) {
            far(g.a); val z = g.b - g.a
            if (g.level == 0) {
                // 段间、图文之间的大空隙比普通行间更适合分
                var c = if (usual > 0) 0.8f * (1f - ((z - usual) / (usual * 2.5f)).coerceIn(0f, 1f)) else 0f
                // 标题、段落的头一行不要孤零零留在屏底；段落的末一行也尽量不单独放到下一屏
                val up = gs.getOrNull(i - 1); val dn = gs.getOrNull(i + 1)
                if (line > 0 && up != null && up.level == 0 && g.a - up.b < line * 2.6f && up.b - up.a > z * 1.3f) c += if (g.a - up.b > line * 1.15f) 3f else 1.6f
                if (line > 0 && dn != null && dn.level == 0 && dn.a - g.b < line * 1.6f && dn.b - dn.a > z * 1.3f) c += 0.5f
                out.add(Cut(g.a, g.b, c, 0))
            } else { val rule = g.a - y < room * 0.006f; val m = if (rule) g.a + min(z * 0.3f, room * 0.004f) else g.a + z / 2; out.add(Cut(m, m, if (rule) 22f else 24f, 1)) }   // 表格里最好贴着横线下边分
            y = g.b
        }
        far(r.len); out.sortBy { it.a }; out.add(0, Cut(0f, 0f, 0f, 2)); return out
    }

    private fun plain(len: Float, room: Float): List<Seg> {
        val n = Math.ceil((len / (room * 0.94f)).toDouble()).toInt(); val step = len / n
        return (0 until n).map { Seg(max(0f, step * it - if (it > 0) room * 0.03f else 0f), min(len, step * (it + 1) + room * 0.03f)) }
    }
}
