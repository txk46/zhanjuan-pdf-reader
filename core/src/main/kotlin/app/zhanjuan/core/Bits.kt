package app.zhanjuan.core

import kotlin.math.max
import kotlin.math.min

/** 灰度图，0 黑 255 白，按行存放。 */
class Gray(@JvmField val w: Int, @JvmField val h: Int, @JvmField val px: ByteArray) {
    operator fun get(x: Int, y: Int) = px[y * w + x].toInt() and 255
}

/** 黑白点阵：一位一个像素，1 表示有墨。成行的判断靠整字运算，很快。 */
class Bits(@JvmField val w: Int, @JvmField val h: Int) {
    @JvmField val n = (w + 63) shr 6
    @JvmField val a = LongArray(n * h)
    /** 每行最后一个字里有效的位。 */
    private val last = if (w and 63 == 0) -1L else (1L shl (w and 63)) - 1

    fun get(x: Int, y: Int) = (a[y * n + (x shr 6)] ushr (x and 63)) and 1L != 0L
    fun set(x: Int, y: Int) { val i = y * n + (x shr 6); a[i] = a[i] or (1L shl (x and 63)) }

    /** 第 [y] 行在 [x0, x1) 之间有多少墨点。 */
    fun count(y: Int, x0: Int, x1: Int): Int {
        if (x1 <= x0) return 0
        val o = y * n; val i = x0 shr 6; val j = (x1 - 1) shr 6; val m0 = -1L shl (x0 and 63); val m1 = -1L ushr (63 - ((x1 - 1) and 63))
        if (i == j) return java.lang.Long.bitCount(a[o + i] and m0 and m1)
        var c = java.lang.Long.bitCount(a[o + i] and m0) + java.lang.Long.bitCount(a[o + j] and m1)
        for (k in i + 1 until j) c += java.lang.Long.bitCount(a[o + k])
        return c
    }
    fun empty(y: Int, x0: Int, x1: Int): Boolean {
        if (x1 <= x0) return true
        val o = y * n; val i = x0 shr 6; val j = (x1 - 1) shr 6; val m0 = -1L shl (x0 and 63); val m1 = -1L ushr (63 - ((x1 - 1) and 63))
        if (i == j) return a[o + i] and m0 and m1 == 0L
        if (a[o + i] and m0 != 0L || a[o + j] and m1 != 0L) return false
        for (k in i + 1 until j) if (a[o + k] != 0L) return false
        return true
    }

    /** 逐个走过所有墨点。 */
    inline fun each(y0: Int = 0, y1: Int = h, f: (Int, Int) -> Unit) {
        for (y in y0 until y1) for (i in 0 until n) { var v = a[y * n + i]; while (v != 0L) { f((i shl 6) + java.lang.Long.numberOfTrailingZeros(v), y); v = v and (v - 1) } }
    }

    /** 擦掉 x0 到 x1 之间的整条竖带。 */
    fun wipe(x0: Int, x1: Int) { for (y in 0 until h) for (x in max(0, x0) until min(w, x1)) { val i = y * n + (x shr 6); a[i] = a[i] and (1L shl (x and 63)).inv() } }

    /** 去掉孤零零的噪点：八个邻居里至少要有两个也是墨。 */
    fun despeckle(): Bits {
        val o = Bits(w, h)
        for (y in 0 until h) for (i in 0 until n) {
            val c = a[y * n + i]; if (c == 0L) continue
            var ones = 0L; var twos = 0L
            for (d in -1..1) {
                val yy = y + d; if (yy < 0 || yy >= h) continue
                val m = a[yy * n + i]; val l = if (i > 0) a[yy * n + i - 1] else 0L; val r = if (i < n - 1) a[yy * n + i + 1] else 0L
                val p = (m shl 1) or (l ushr 63); twos = twos or (ones and p); ones = ones xor p
                val q = (m ushr 1) or (r shl 63); twos = twos or (ones and q); ones = ones xor q
                if (d != 0) { twos = twos or (ones and m); ones = ones xor m }
            }
            o.a[y * n + i] = c and twos
        }
        return o
    }

    /** 左右各加宽一个像素。 */
    fun widen(): Bits {
        val o = Bits(w, h)
        for (y in 0 until h) for (i in 0 until n) {
            val m = a[y * n + i]; val l = if (i > 0) a[y * n + i - 1] else 0L; val r = if (i < n - 1) a[y * n + i + 1] else 0L
            o.a[y * n + i] = (m or (m shl 1) or (l ushr 63) or (m ushr 1) or (r shl 63)) and (if (i == n - 1) last else -1L)
        }
        return o
    }

    /** 只留下竖直方向连续不少于 [len] 行的墨：表格竖线、色块的边、大面积的图。 */
    fun tall(len: Int): Bits {
        // 先腐蚀（每次翻倍），再膨胀回来
        var e = a.copyOf(); var k = 1
        while (k < len) { val s = minOf(k, len - k); val t = LongArray(a.size); for (y in 0 until h - s) for (i in 0 until n) t[y * n + i] = e[y * n + i] and e[(y + s) * n + i]; e = t; k += s }
        k = 1
        while (k < len) { val s = minOf(k, len - k); val t = e.copyOf(); for (y in s until h) for (i in 0 until n) t[y * n + i] = t[y * n + i] or e[(y - s) * n + i]; e = t; k += s }
        val o = Bits(w, h); System.arraycopy(e, 0, o.a, 0, e.size); return o
    }

    /** 从自己里面减去 [b]。 */
    fun minus(b: Bits): Bits { val o = Bits(w, h); for (i in a.indices) o.a[i] = a[i] and b.a[i].inv(); return o }
}
