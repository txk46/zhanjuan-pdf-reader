package app.zhanjuan.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * 扫描页的底色：一张很粗的亮度图，加上整页的纸色。
 * [map] 按行存放，每格是这一小块纸的亮度；照片、黑框所在的格子已经用旁边的纸色补上。
 */
class Shade(@JvmField val w: Int, @JvmField val h: Int, @JvmField val map: ByteArray, /** 纸色 RGB。 */ @JvmField val tint: Int)

/**
 * 去灰底、加深文字。每个点除以它所在位置的纸色，纸就变成均匀的白，再把墨色拉到接近黑。
 * [strength] 1 标准，2 加深。
 */
class Tone(private val s: Shade, black: Int, strength: Int) {
    private val lr = IntArray(1024); private val lg = IntArray(1024); private val lb = IntArray(1024)

    init {
        val r = (s.tint shr 16) and 255; val g = (s.tint shr 8) and 255; val b = s.tint and 255; val l = max(1f, (r * 77 + g * 150 + b * 29) / 256f)
        // 墨色越浅，拉得越多；本来就黑的基本不动
        val mean = run { var t = 0L; for (v in s.map) t += v.toInt() and 255; max(1f, t / s.map.size.toFloat()) }
        val ink = min(0.66f, black / mean); val lo = if (strength == 2) min(0.62f, ink * 0.95f + 0.06f) else ink * 0.82f; val hi = if (strength == 2) 0.9f else 0.93f; val gm = if (strength == 2) 1.7f else 1.15f
        for (i in 0 until 1024) { lr[i] = curve(i / 255f * l / max(1, r), lo, hi, gm); lg[i] = curve(i / 255f * l / max(1, g), lo, hi, gm); lb[i] = curve(i / 255f * l / max(1, b), lo, hi, gm) }
    }
    private fun curve(v: Float, lo: Float, hi: Float, g: Float) = (255 * ((v - lo) / (hi - lo)).coerceIn(0f, 1f).pow(g) + 0.5f).toInt()

    /**
     * 处理画面 [px]（每行 [w] 点）里第 [y0, y1) 行、[x0, x1) 列。
     * 画面上的 (x, y) 对应页面宽高的比例是 (ax + x·kx, ay + y·ky)。
     */
    fun apply(px: IntArray, w: Int, x0: Int, y0: Int, x1: Int, y1: Int, ax: Float, kx: Float, ay: Float, ky: Float) {
        val n = x1 - x0; if (n <= 0) return
        val line = IntArray(s.w); val f = IntArray(n)
        for (y in y0 until y1) {
            if (y == y0 || (y - y0) and 7 == 0) {                              // 底色变化很慢，每八行算一次
                val v = ((ay + (y + 4) * ky) * s.h - 0.5f).coerceIn(0f, s.h - 1f); val a = v.toInt(); val b = min(s.h - 1, a + 1); val t = ((v - a) * 256).toInt()
                for (i in 0 until s.w) { val p = s.map[a * s.w + i].toInt() and 255; val q = s.map[b * s.w + i].toInt() and 255; line[i] = max(40 shl 8, p * 256 + (q - p) * t) }
                for (i in 0 until n) { val u = ((ax + (x0 + i) * kx) * s.w - 0.5f).coerceIn(0f, s.w - 1f); val c = u.toInt(); val d = min(s.w - 1, c + 1); val l = line[c] + (line[d] - line[c]) * (u - c); f[i] = (255f * 65536f / l + 0.5f).toInt() }
            }
            var i = y * w + x0; var last = 0; var lf = -1; var out = 0
            for (k in 0 until n) {
                val c = px[i]; val g = f[k]
                if (c != last || g != lf) { last = c; lf = g; out = -0x1000000 or (lr[min(1023, (((c shr 16) and 255) * g) shr 8)] shl 16) or (lg[min(1023, (((c shr 8) and 255) * g) shr 8)] shl 8) or lb[min(1023, ((c and 255) * g) shr 8)] }
                px[i++] = out
            }
        }
    }

    companion object {
        /** 纸本来就白、字本来就黑的页面不用处理。 */
        fun needed(p: PageInfo) = p.scanned && !p.photo && !p.blank && p.shade != null && (p.paper < 249 || p.black > 60 || p.shade.map.any { (it.toInt() and 255) < 246 })

        /** 由每小格的底色 [bg] 得到底色图：明显不是纸的格子用旁边的补。 */
        fun shade(bg: IntArray, w: Int, h: Int, paper: Int, tint: Int): Shade {
            val v = FloatArray(bg.size) { if (abs(bg[it] - paper) > 42 && bg[it] < paper) -1f else bg[it].toFloat() }; var left = v.count { it < 0 }; var guard = 0
            while (left in 1 until v.size && guard++ < 60) {
                val o = v.copyOf()
                for (y in 0 until h) for (x in 0 until w) if (o[y * w + x] < 0) { var s = 0f; var n = 0; for (d in -1..1) for (e in -1..1) { val a = y + d; val b = x + e; if (a in 0 until h && b in 0 until w && o[a * w + b] >= 0) { s += o[a * w + b]; n++ } }; if (n > 0) { v[y * w + x] = s / n; left-- } }
            }
            val out = ByteArray(v.size)
            for (y in 0 until h) for (x in 0 until w) { var s = 0f; var n = 0; for (d in -1..1) for (e in -1..1) { val a = y + d; val b = x + e; if (a in 0 until h && b in 0 until w) { val q = v[a * w + b]; s += if (q < 0) paper.toFloat() else q; n++ } }; out[y * w + x] = (s / n + 0.5f).toInt().coerceIn(1, 255).toByte() }
            return Shade(w, h, out, tint)
        }
    }
}
