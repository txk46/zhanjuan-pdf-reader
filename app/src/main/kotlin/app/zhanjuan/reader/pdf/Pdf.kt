package app.zhanjuan.reader.pdf

import android.graphics.Bitmap
import app.zhanjuan.core.*
import app.zhanjuan.reader.Logs
import com.artifex.mupdf.fitz.*
import com.artifex.mupdf.fitz.android.AndroidDrawDevice
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** 给人看的错误说明。 */
open class BookException(msg: String) : Exception(msg)
/** 文件加了密码，需要输入。[wrong] 表示刚才那个不对。 */
class LockedException(val wrong: Boolean) : BookException(if (wrong) "密码不对" else "这份文件设了密码")

/** 一页上的文字。坐标是转正以后的页面坐标（磅）。 */
class PageText(
    /** 按阅读顺序排好的全文，行尾加了换行。 */ @JvmField val text: CharArray,
    /** 每个字符的外框，四个一组。 */ @JvmField val rects: FloatArray,
    /** 每一行的外框和起止字符。 */ @JvmField val lines: List<TextLine>,
    /** 图片的外框。 */ @JvmField val images: List<Box>,
    /** 看得见的字符数（扫描件识别出来的文字是隐形的，不算）。 */ @JvmField val visible: Int,
    /** 正文字号。 */ @JvmField val size: Float,
)
class TextLine(@JvmField val box: Box, @JvmField val a: Int, @JvmField val b: Int, @JvmField val size: Float)

/** 一页上的链接。站内的给出页码和页内的位置，外部的给出网址。 */
class PageLink(@JvmField val box: Box, @JvmField val page: Int, @JvmField val x: Float, @JvmField val y: Float, @JvmField val url: String?)

/** 平面变换：x' = a·x + c·y + e，y' = b·x + d·y + f。 */
class Mat(@JvmField val a: Float, @JvmField val b: Float, @JvmField val c: Float, @JvmField val d: Float, @JvmField val e: Float, @JvmField val f: Float) {
    /** 先做自己，再做 [n]。 */
    fun then(n: Mat) = Mat(a * n.a + b * n.c, a * n.b + b * n.d, c * n.a + d * n.c, c * n.b + d * n.d, e * n.a + f * n.c + n.e, e * n.b + f * n.d + n.f)
    fun x(px: Float, py: Float) = a * px + c * py + e
    fun y(px: Float, py: Float) = b * px + d * py + f
    fun box(x0: Float, y0: Float, x1: Float, y1: Float): Box {
        val xs = floatArrayOf(x(x0, y0), x(x1, y0), x(x0, y1), x(x1, y1)); val ys = floatArrayOf(y(x0, y0), y(x1, y0), y(x0, y1), y(x1, y1))
        return Box(xs.min(), ys.min(), xs.max(), ys.max())
    }
    fun fitz() = Matrix(a, b, c, d, e, f)
}

/**
 * 一份打开的 PDF。引擎规定同一份文件只能在一个线程里用，所以每个线程各开各的。
 * [turn] 是用户指定的旋转角度，0、90、180 或 270。
 */
/**
 * 叫停一次绘制。引擎的 Cookie 被叫停后并不标记“没画完”，所以自己记一笔：
 * 不然录了一半的页面会被当成完整的留在缓存里，之后再画这一页就缺内容。
 */
class Halt {
    val cookie = Cookie()
    @Volatile var stopped = false; private set
    fun stop() { stopped = true; cookie.abort() }
    val cut get() = stopped || cookie.incomplete
    fun destroy() = cookie.destroy()
}

class Pdf private constructor(private val doc: Document, turn: Int) {
    @JvmField val count = doc.countPages()
    var turn = turn; private set
    @Volatile private var closed = false

    private class Loaded(val page: Page, val base: Mat, val w: Float, val h: Float) { var list: DisplayList? = null; var text: PageText? = null }
    private val pages = object : LinkedHashMap<Int, Loaded>(6, 0.75f, true) { override fun removeEldestEntry(e: MutableMap.MutableEntry<Int, Loaded>): Boolean { if (size <= 4) return false; free(e.value); return true } }
    private fun free(l: Loaded) { l.list?.destroy(); l.page.destroy() }

    private fun load(i: Int): Loaded = pages[i] ?: run {
        Guard.enter(i)
        val p = doc.loadPage(i); var b = p.bounds
        if (b.x1 - b.x0 < 1f || b.y1 - b.y0 < 1f || !(b.x1 - b.x0 < 1e6f)) b = Rect(0f, 0f, 595f, 842f)
        val w = b.x1 - b.x0; val h = b.y1 - b.y0; val o = Mat(1f, 0f, 0f, 1f, -b.x0, -b.y0)
        val m = when (turn) { 90 -> o.then(Mat(0f, 1f, -1f, 0f, h, 0f)); 180 -> o.then(Mat(-1f, 0f, 0f, -1f, w, h)); 270 -> o.then(Mat(0f, -1f, 1f, 0f, 0f, w)); else -> o }
        Guard.leave()
        Loaded(p, m, if (turn % 180 == 0) w else h, if (turn % 180 == 0) h else w).also { pages[i] = it }
    }

    /** 换一个旋转角度。 */
    fun rotate(t: Int) { if (t != turn) { trim(); turn = t } }

    fun width(i: Int) = load(i).w
    fun height(i: Int) = load(i).h
    fun label(i: Int): String = try { load(i).page.label ?: "" } catch (_: RuntimeException) { "" }

    /** 扶正：和页面分析里用的是同一个小角度旋转。 */
    fun straight(deg: Float, w: Float, h: Float): Mat { if (deg == 0f) return Mat(1f, 0f, 0f, 1f, 0f, 0f); val t = Math.tan(Math.toRadians(deg.toDouble())).toFloat(); return Mat(1f, -t, t, 1f, -t * h / 2, t * w / 2) }

    /**
     * 把第 [i] 页画到 [bmp] 的 [x0, x1)×[y0, y1)：页面上的 (sx, sy) 落在 (x0, y0)，放大 [scale] 倍，先扶正 [skew] 度。
     * 画好返回 true；中途被叫停返回 false。
     */
    fun draw(i: Int, bmp: Bitmap, x0: Int, y0: Int, x1: Int, y1: Int, sx: Float, sy: Float, scale: Float, skew: Float, halt: Halt?): Boolean {
        if (x1 <= x0 || y1 <= y0 || heavy(i) != null) return true
        val l = load(i); val m = l.base.then(straight(skew, l.w, l.h)).then(Mat(scale, 0f, 0f, scale, x0 - sx * scale, y0 - sy * scale)).fitz()
        Guard.enter(i)
        try {
            val list = l.list ?: record(l.page, halt)?.also { l.list = it } ?: return false
            val dev = AndroidDrawDevice(bmp, 0, 0, x0, y0, x1, y1, false)
            try { list.run(dev, m, Rect(x0.toFloat(), y0.toFloat(), x1.toFloat(), y1.toFloat()), halt?.cookie); dev.close() } finally { dev.destroy() }
        } finally { Guard.leave() }
        return halt == null || !halt.cut
    }

    /** 先把一页的绘制指令录下来，同一页分几屏画时就不用每次从头解读。中途被叫停返回 null，录了一半的不能留着。 */
    private fun record(p: Page, halt: Halt?): DisplayList? {
        val l = DisplayList(p.bounds); val d = DisplayListDevice(l)
        try { p.run(d, Matrix(), halt?.cookie); d.close() } catch (e: Throwable) { l.destroy(); throw e } finally { d.destroy() }
        if (halt != null && halt.cut) { l.destroy(); return null }
        return l
    }

    // ---------- 文字、图片、链接 ----------

    fun text(i: Int): PageText {
        val l = load(i); l.text?.let { return it }
        val w = Collect(l.base, l.w, l.h); if (heavy(i) != null) return w.done().also { l.text = it }
        Guard.enter(i)
        try { val st = l.page.toStructuredText("preserve-images"); try { st.walk(w) } finally { st.destroy() } } catch (e: RuntimeException) { Logs.i("第 ${i + 1} 页文字读取失败 ${e.message}") } finally { Guard.leave() }
        return w.done().also { l.text = it }
    }

    private class Collect(val m: Mat, val w: Float, val h: Float) : StructuredTextWalker {
        val chars = StringBuilder(); val rects = ArrayList<Float>(); val lines = ArrayList<TextLine>(); val images = ArrayList<Box>(); var visible = 0; val sizes = HashMap<Int, Int>()
        private var a = 0; private var lineBox: Box? = null; private var big = 0f
        override fun onImageBlock(b: Rect, t: Matrix, img: Image) { images.add(m.box(b.x0, b.y0, b.x1, b.y1)) }
        override fun beginTextBlock(b: Rect, f: Int) {}
        override fun endTextBlock() {}
        override fun beginLine(b: Rect, mode: Int, d: Point) { a = chars.length; lineBox = m.box(b.x0, b.y0, b.x1, b.y1); big = 0f }
        override fun endLine() {
            if (chars.length > a) { lines.add(TextLine(lineBox!!, a, chars.length, big)); chars.append('\n'); repeat(4) { rects.add(0f) } }
        }
        override fun onChar(c: Int, o: Point, f: Font, size: Float, q: Quad, argb: Int, flags: Int, bidi: Int) {
            val x0 = min(min(q.ul_x, q.ur_x), min(q.ll_x, q.lr_x)); val x1 = max(max(q.ul_x, q.ur_x), max(q.ll_x, q.lr_x)); val y0 = min(min(q.ul_y, q.ur_y), min(q.ll_y, q.lr_y)); val y1 = max(max(q.ul_y, q.ur_y), max(q.ll_y, q.lr_y))
            val b = m.box(x0, y0, x1, y1); val s = Character.toChars(if (c in 1..0x10FFFF) c else 0xFFFD)
            for (ch in s) { chars.append(ch); rects.add(b.x0); rects.add(b.y0); rects.add(b.x1); rects.add(b.y1) }
            // 字号以字框高度为准：有些文件靠放大坐标来写字，标的字号不可信
            if (c > 32) { val hgt = abs(size); big = max(big, hgt); if (flags and (StructuredText.CHAR_FLAGS_FILLED or StructuredText.CHAR_FLAGS_STROKED) != 0 && b.x1 > 0 && b.x0 < w && b.y1 > 0 && b.y0 < h) { visible++; val k = (hgt * 4).toInt(); sizes[k] = (sizes[k] ?: 0) + 1 } }
        }
        override fun beginStruct(a: String?, b: String?, c: Int) {}
        override fun endStruct() {}
        override fun onVector(r: Rect, i: StructuredTextWalker.VectorInfo, c: Int) {}
        fun done(): PageText {
            var n = 0; var sz = 0f; for (k in sizes.keys.sorted()) { n += sizes[k]!!; if (n * 2 >= visible) { sz = k / 4f; break } }
            val t = CharArray(chars.length); chars.getChars(0, chars.length, t, 0)
            return PageText(t, rects.toFloatArray(), lines, images, visible, sz)
        }
    }

    /** 扫描页：图片铺满了大半页，没有几个看得见的字。 */
    private fun scanned(t: PageText, w: Float, h: Float): Boolean {
        if (t.images.isEmpty() || t.visible > 60) return false
        val n = 20; var hit = 0
        for (y in 0 until n) for (x in 0 until n) { val px = (x + 0.5f) * w / n; val py = (y + 0.5f) * h / n; if (t.images.any { px >= it.x0 && px <= it.x1 && py >= it.y0 && py <= it.y1 }) hit++ }
        return hit >= n * n * 0.72f
    }

    fun links(i: Int): List<PageLink> {
        val l = load(i)
        return try { (l.page.links ?: emptyArray()).mapNotNull { k ->
            val b = k.bounds; val box = l.base.box(b.x0, b.y0, b.x1, b.y1); val uri = k.uri ?: return@mapNotNull null
            if (k.isExternal) PageLink(box, -1, 0f, 0f, uri) else dest(uri)?.let { PageLink(box, it.page, it.x, it.y, null) }
        } } catch (e: RuntimeException) { emptyList() }
    }
    /** 跳转的去处：第几页，以及页内的左右和高度，各从 0 到 1，没给出的为 0。 */
    private class Dest(val page: Int, val x: Float, val y: Float)
    private fun dest(uri: String): Dest? = try {
        val d = doc.resolveLinkDestination(uri); val p = if (d == null) -1 else doc.pageNumberFromLocation(d)
        if (p !in 0 until count) null else { val l = load(p); if (d.hasY()) spot(p, d, l.base, l.w, l.h) else Dest(p, 0f, 0f) }
    } catch (e: RuntimeException) { null }
    private fun spot(p: Int, d: LinkDestination, m: Mat, w: Float, h: Float): Dest {
        val x = if (d.hasX()) d.x else 0f
        return Dest(p, if (d.hasX() && x > 0f) (m.x(x, d.y) / w).coerceIn(0f, 0.999f) else 0f, (m.y(x, d.y) / h).coerceIn(0f, 0.999f))
    }

    // ---------- 目录和文件信息 ----------

    fun outline(): List<TocEntry> {
        val out = ArrayList<TocEntry>()
        fun walk(a: Array<Outline>?, level: Int) {
            for (o in a ?: return) {
                if (closed || out.size >= 6000) return
                val t = (o.title ?: "").replace(Regex("[\\s\\u0000-\\u001F]+"), " ").trim(); val u = o.uri; val d = if (u == null || Link.isExternal(u)) null else place(u)
                if (t.isNotEmpty()) out.add(TocEntry(t, level, d?.page ?: -1, d?.x ?: 0f, d?.y ?: 0f))
                if (level < 8) walk(o.down, level + 1)
            }
        }
        try { walk(doc.loadOutline(), 0) } catch (e: RuntimeException) { Logs.i("目录读取失败 ${e.message}") }
        // 有的条目自己没有去处，跟着它后面第一个有去处的走
        for (i in out.indices.reversed()) if (out[i].page < 0) out.getOrNull(i + 1)?.let { n -> if (n.page >= 0) out[i] = TocEntry(out[i].title, out[i].level, n.page, n.x, n.y) }
        return out.filter { it.page >= 0 }
    }
    /** 目录条目只要页码和大概位置，不去装载那一页，几千条也很快。 */
    private fun place(uri: String): Dest? = try {
        val d = doc.resolveLinkDestination(uri); val p = if (d == null) -1 else doc.pageNumberFromLocation(d)
        if (p !in 0 until count) null else if (!d.hasY() || turn != 0) Dest(p, 0f, 0f) else pages[p]?.let { spot(p, d, it.base, it.w, it.h) } ?: spot(p, d, SAME, usual.first, usual.second)
    } catch (e: RuntimeException) { null }
    private val usual: Pair<Float, Float> by lazy { try { load(min(count - 1, count / 2)).let { it.w to it.h } } catch (_: RuntimeException) { 595f to 842f } }

    fun meta(key: String): String = try { (doc.getMetaData(key) ?: "").replace('\u0000', ' ').trim() } catch (_: RuntimeException) { "" }

    // ---------- 页面分析 ----------

    /** 分析用的画面，反复使用。 */
    private var work: Bitmap? = null
    private var argb = IntArray(0)

    /** 看懂一页的版面。[thumb] 拿到画面，可以顺手存成小图。 */
    fun analyse(i: Int, deskew: Boolean, halt: Halt? = null, thumb: ((Bitmap, Int, Int) -> Unit)? = null): PageInfo? {
        val l = load(i); val w = min(1200f, sqrt(4_400_000f * l.w / l.h)).toInt().coerceAtLeast(64); val k = w / l.w; val h = (l.h * k).toInt().coerceIn(16, 16000)
        val b = work?.takeIf { it.width >= w && it.height >= h } ?: run { work?.recycle(); Bitmap.createBitmap(max(w, 1200), max(h, 1700), Bitmap.Config.ARGB_8888).also { it.setHasAlpha(false); work = it } }
        b.eraseColor(-1)
        if (!draw(i, b, 0, 0, w, h, 0f, 0f, k, 0f, halt)) return null
        val n = w * h; if (argb.size < n) argb = IntArray(n); b.getPixels(argb, 0, w, 0, 0, w, h)
        val g = ByteArray(n); var r = 0L; var gg = 0L; var bb = 0L; var m = 0
        for (j in 0 until n) { val c = argb[j]; val x = (c shr 16) and 255; val y = (c shr 8) and 255; val z = c and 255; g[j] = ((x * 77 + y * 150 + z * 29) shr 8).toByte(); if (j and 15 == 0 && y > 150) { r += x; gg += y; bb += z; m++ } }
        val t = text(i); val scan = scanned(t, l.w, l.h); val tint = if (m < n / 400) 0xFFFFFF else ((r / m).toInt() shl 16) or ((gg / m).toInt() shl 8) or (bb / m).toInt()
        val info = PageScan.scan(Gray(w, h, g), l.w, l.h, PageScan.Opt(scan, deskew, tint, if (scan) 0f else t.size * 0.9f))
        thumb?.invoke(b, w, h)
        return info
    }

    /** 画一张高 [h] 点以内的小图。 */
    fun small(i: Int, h: Int, halt: Halt? = null): Bitmap? {
        val l = load(i); val k = min(h / l.h, h * 1.8f / l.w); val w = (l.w * k).toInt().coerceAtLeast(8); val hh = (l.h * k).toInt().coerceAtLeast(8)
        val b = Bitmap.createBitmap(w, hh, Bitmap.Config.ARGB_8888); b.eraseColor(-1)
        if (!draw(i, b, 0, 0, w, hh, 0f, 0f, k, 0f, halt)) { b.recycle(); return null }
        return b.copy(Bitmap.Config.RGB_565, false).also { b.recycle() }
    }

    // ---------- 画不动的页 ----------

    private val heavyOf = java.util.concurrent.ConcurrentHashMap<Int, String>()

    /**
     * 这一页里有没有大到画不动的东西：解开要好几百兆内存的图片、铺满一页要画几百万次的小花纹。
     * 引擎碰上这些会把投影仪的内存吃光，或者埋头画上几个小时、叫也叫不停，所以画之前先查 PDF 对象（不解码）。没有返回 null。
     */
    fun heavy(i: Int): String? = heavyOf.getOrPut(i) { try { findHeavy(i) } catch (e: RuntimeException) { Logs.i("第 ${i + 1} 页检查失败 ${e.message}"); "" } }.ifEmpty { null }

    private fun findHeavy(i: Int): String {
        val pd = doc.asPDF() ?: return ""
        val l = load(i); val area = max(1f, l.w * l.h)
        Guard.enter(i)
        try {
            val jpx = pd.newName("JPXDecode"); val seen = HashSet<Int>(); var out = ""; var n = 0
            fun at(o: PDFObject?, k: String): PDFObject = o?.get(k) ?: PDFObject.Null
            // 字典里的名字可能不是 UTF-8，不能交给 Java 转成字符串（调试版会直接退出），所以转成纯 ASCII 的文字，再从里面找对象编号
            fun refs(dict: PDFObject): List<PDFObject> = if (!dict.isDictionary) emptyList() else
                REF.findAll(dict.toString(true, true)).mapNotNull { m -> val num = m.groupValues[1].toInt(); if (seen.add(num)) pd.newIndirect(num, m.groupValues[2].toInt()) else null }.take(400).toList()
            fun isJpx(f: PDFObject) = if (f.isArray) (0 until min(f.size(), 8)).any { f.get(it)?.equals(jpx) == true } else f.equals(jpx)
            fun res(r: PDFObject, depth: Int) {
                if (out.isNotEmpty() || depth > 6 || !r.isDictionary || ++n > 300) return
                for (o in refs(at(r, "XObject"))) {
                    if (out.isNotEmpty()) return
                    val w = at(o, "Width"); val h = at(o, "Height")
                    if (w.isNumber && h.isNumber) {
                        // 估算解开以后占多少内存：一位的黑白图按一个字节算，其余按三个；JPEG2000 解码时还要四五倍的中间数据
                        val one = at(o, "ImageMask").asBoolean() || at(o, "BitsPerComponent").asInteger() == 1
                        val bytes = w.asFloat().toDouble() * h.asFloat() * (if (one) 1 else 3)
                        if (bytes > IMG_MAX || isJpx(at(o, "Filter")) && bytes * 5 > IMG_MAX) out = "这一页的图片太大（${w.asInteger()}×${h.asInteger()} 像素），投影仪内存不够，没有显示"
                    } else res(at(o, "Resources"), depth + 1)
                }
                for (o in refs(at(r, "Pattern"))) {
                    if (out.isNotEmpty()) return
                    if (at(o, "PatternType").asInteger() != 1) continue
                    val m = at(o, "Matrix"); val det = if (m.isArray && m.size() >= 4) abs(m.get(0).asFloat() * m.get(3).asFloat() - m.get(1).asFloat() * m.get(2).asFloat()) else 1f
                    val cell = abs(at(o, "XStep").asFloat() * at(o, "YStep").asFloat()) * det
                    // 没写步长的残缺花纹引擎会当成只画一格，不用管
                    if (cell > 0f && cell * TILES_MAX < area) out = "这一页的花纹太密，画一遍要很久，没有显示" else res(at(o, "Resources"), depth + 1)
                }
            }
            val page = pd.findPage(i)
            res(page.getInheritable("Resources") ?: PDFObject.Null, 0)
            val an = at(page, "Annots")
            if (an.isArray) for (k in 0 until min(an.size(), 200)) {
                val ap = at(at(an.get(k), "AP"), "N")
                if (ap.isStream) res(at(ap, "Resources"), 1) else for (s in refs(ap)) res(at(s, "Resources"), 1)
            }
            if (out.isNotEmpty()) Logs.i("第 ${i + 1} 页：$out")
            return out
        } finally { Guard.leave() }
    }

    fun trim() { for (l in pages.values) free(l); pages.clear(); work?.recycle(); work = null; argb = IntArray(0) }
    fun close() { if (closed) return; closed = true; trim(); doc.destroy() }

    companion object {
        private val SAME = Mat(1f, 0f, 0f, 1f, 0f, 0f)
        init { Context.init(); if (!Fallback.off) Fallback.install() }
        private val REF = Regex("""(\d+) (\d+) R""")
        /** 一张图解开后最多占多少字节。 */
        private const val IMG_MAX = 360e6
        /** 花纹最多铺多少格。 */
        private const val TILES_MAX = 4e6f

        /** 打开文件。需要密码时抛出 [LockedException]。 */
        fun open(f: File, password: String = "", turn: Int = 0): Pdf {
            if (!f.exists()) throw BookException("文件不见了")
            Guard.enter(-2)
            val d = try { Document.openDocument(f.path) } catch (e: RuntimeException) { Guard.leave(); Logs.i("打不开 ${e.message}"); throw BookException(why(f)) }
            try {
                if (d.needsPassword() && !d.authenticatePassword(password)) throw LockedException(password.isNotEmpty())
                val p = try { Pdf(d, turn) } catch (e: RuntimeException) { Logs.i("读不出页数 ${e.message}"); throw BookException(why(f)) }
                if (p.count <= 0) throw BookException("这份文件里没有页面")
                return p
            } catch (e: BookException) { d.destroy(); throw e } finally { Guard.leave() }
        }

        /** 打不开的原因，尽量说得具体。 */
        private fun why(f: File): String {
            val h = ByteArray(1024); val n = try { f.inputStream().use { it.read(h) } } catch (_: Exception) { 0 }; val s = String(h, 0, max(0, n), Charsets.ISO_8859_1)
            return when {
                n <= 0 -> "文件是空的"
                s.startsWith("PK") -> "这不是 PDF。EPUB 电子书请用灯下打开"
                s.startsWith("\u00D0\u00CF\u0011\u00E0") -> "这是 Word、Excel 这类文件，不是 PDF"
                "%PDF" !in s -> if (s.trimStart().startsWith("<")) "下载到的是网页，不是 PDF" else "这不是 PDF 文件"
                else -> "文件损坏，读不出来"
            }
        }
    }
}
