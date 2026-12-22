package app.zhanjuan.reader.reader

import android.graphics.Canvas
import android.os.SystemClock
import app.zhanjuan.core.Mode
import app.zhanjuan.reader.App
import app.zhanjuan.reader.data.*
import app.zhanjuan.reader.shelf.AboutLayer
import app.zhanjuan.reader.shelf.BookInfoLayer
import app.zhanjuan.reader.shelf.StatsLayer
import app.zhanjuan.reader.ui.*

/** 右侧的各个设置面板。 */
object Panels {
    private fun stepInt(a: IntArray, v: Int, d: Int): Int { var i = a.indexOf(v); if (i < 0) i = a.indexOfFirst { it >= v }.let { if (it < 0) a.size - 2 else it }; return a[(i + d).coerceIn(0, a.size - 1)] }
    val MODES = listOf(Mode.FLOW to "放大分屏", Mode.HALVES to "半页并排", Mode.PAGE to "整页", Mode.SPREAD to "双页")

    /** 显示面板：改一下，左边的页面立刻重新分屏。每份文件各记各的。 */
    fun look(r: ReaderLayer): Layer {
        val st = r.stage; val e = r.engine
        fun set(f: (Look) -> Look, delay: Long = 0) { e.setLook(f(e.look), delay) }
        val scanned = { e.stats?.scanned == true || (r.cur?.stop?.pieces?.any { e.info(it.page)?.scanned == true } == true) }
        val flow = { e.mode == Mode.FLOW }
        val rows = listOf(
            Row.pick("显示方式", MODES, { e.mode }) { m -> set({ it.copy(mode = m) }) },
            Row("字的大小", { val v = e.look.size(); val m = e.shownEm(); if (v > 0 && m != null && m < v - 1) "${Prefs.sizeName(v)}（这份最大 $m）" else Prefs.sizeName(v) }, { d -> val v = stepInt(Prefs.SIZES, e.look.size(), d); set({ it.copy(em = v) }, 160) }, show = flow),
            Row.action("其他文件也用这个大小", show = { flow() && e.look.em >= 0 && e.look.em != Prefs.em }) { Prefs.em = e.look.size(); set({ it.copy(em = -1) }); st.toast("以后打开的文件都用 ${Prefs.sizeName(Prefs.em)}") },
            Row.toggle("裁掉白边", { e.look.crop }) { v -> set({ it.copy(crop = v) }) },
            Row.pick("左右两栏", listOf(0 to "自动", 1 to "先左后右", 2 to "当一栏看"), { e.look.cols }, show = flow) { v -> set({ it.copy(cols = v) }) },
            Row.pick("翻页方向", listOf(false to "从左往右", true to "从右往左"), { e.rtl }) { v -> set({ it.copy(rtl = if (v) 1 else 0) }) },
            Row.toggle("第一页单独放", { e.look.single }, show = { e.mode == Mode.SPREAD }) { v -> set({ it.copy(single = v) }) },
            Row("扫描页", head = true, show = scanned),
            Row.pick("去灰底", listOf(0 to "关", 1 to "标准", 2 to "加深"), { e.look.clean }, show = scanned) { v -> set({ it.copy(clean = v) }) },
            Row.toggle("扶正歪的页", { e.look.deskew }, show = scanned) { v -> set({ it.copy(deskew = v) }) },
            Row.head("其他"),
            Row.pick("旋转页面", listOf(0 to "不转", 90 to "向右转", 180 to "倒过来", 270 to "向左转"), { e.look.turn }) { v -> set({ it.copy(turn = v) }) },
            Row.pick("翻页动画", listOf(0 to "无", 1 to "淡入", 2 to "平移", 3 to "覆盖"), { Prefs.anim }) { Prefs.anim = it },
            Row.pick("页脚", listOf(1 to "页码", 2 to "百分比", 3 to "本章剩余", 0 to "不显示"), { Prefs.footer }) { Prefs.footer = it; e.restyle() },
            Row.toggle("页脚时钟", { Prefs.clock }) { Prefs.clock = it; e.restyle() },
            Row.action("这份文件恢复默认") { e.setLook(Look()); st.toast("已恢复默认显示") },
        )
        return PanelLayer(st, "显示", rows, "左右键调整，左边的页面马上变")
    }

    private fun hour(h: Int) = "$h:00"

    fun palette(st: Stage): Layer {
        fun apply() { Theme.refresh(); st.themeChanged() }
        val rows = ArrayList<Row>()
        for (q in Theme.all) rows.add(Row(q.name, swatch = q, on = { Theme.p === q }, ok = { Theme.choose(q.id); st.themeChanged() }))
        rows.add(Row.head("画面"))
        rows.add(Row("调暗", { if (Prefs.dim == 0) "不调" else "${Prefs.dim}%" }, { d -> Prefs.dim = (Prefs.dim + d * 5).coerceIn(0, 70); st.applyFilter() }))
        rows.add(Row("暖色", { if (Prefs.warm == 0) "不调" else "${Prefs.warm}%" }, { d -> Prefs.warm = (Prefs.warm + d * 10).coerceIn(0, 100); st.applyFilter() }))
        rows.add(Row.head("日夜"))
        rows.add(Row.toggle("按时间自动切换", { Prefs.autoNight }) { Prefs.autoNight = it; apply() })
        rows.add(Row.pick("白天配色", Theme.all.map { it.id to it.name }, { Prefs.palette }, show = { Prefs.autoNight }) { Prefs.palette = it; apply() })
        rows.add(Row.pick("夜间配色", Theme.all.map { it.id to it.name }, { Prefs.nightPalette }, show = { Prefs.autoNight }) { Prefs.nightPalette = it; apply() })
        rows.add(Row("白天从", { hour(Prefs.dayFrom) }, { d -> Prefs.dayFrom = (Prefs.dayFrom + d + 24) % 24; apply() }, show = { Prefs.autoNight }))
        rows.add(Row("夜间从", { hour(Prefs.nightFrom) }, { d -> Prefs.nightFrom = (Prefs.nightFrom + d + 24) % 24; apply() }, show = { Prefs.autoNight }))
        return PanelLayer(st, "配色", rows, "深色配色下，照片和彩图保持原色", Theme.all.indexOf(Theme.p))
    }

    private val UPDOWN = listOf(0 to "翻一屏", 1 to "翻整页", 2 to "跳章节")

    fun more(r: ReaderLayer): Layer {
        val st = r.stage; val mins = listOf(0, 15, 30, 45, 60, 90)
        fun left(): Int = if (r.sleepAt == 0L) 0 else ((r.sleepAt - SystemClock.elapsedRealtime()) / 60_000 + 1).toInt()
        var set = 0
        val rows = listOf(
            Row("定时休息", { if (r.sleepAt == 0L) "关" else "${left()} 分钟后" }, { d -> val i = (if (r.sleepAt == 0L) 0 else mins.indexOf(set).coerceAtLeast(0)) + d; set = mins[(i + mins.size) % mins.size]; r.setSleep(set) }),
            Row.action("阅读统计") { st.push(StatsLayer(st)) },
            Row.action("文件信息", show = { r.row.id > 0 }) { st.push(BookInfoLayer(st, r.row.id, true)) },
            Row.head("遥控器"),
            Row.pick("上下键", UPDOWN, { Prefs.upDown }) { Prefs.upDown = it },
            Row.toggle("音量键翻页", { Prefs.volumeTurn }) { Prefs.volumeTurn = it },
            Row("自动翻页", { "满屏停 ${Prefs.autoSec} 秒" }, { d -> Prefs.autoSec = (Prefs.autoSec + d * 5).coerceIn(10, 300) }),
            Row.head("启动"),
            Row.toggle("打开应用直接续读", { Prefs.resume }) { Prefs.resume = it },
            Row.action("按键说明") { st.push(KeysLayer(st)) },
        )
        return PanelLayer(st, "更多", rows)
    }

    /** 书架上的设置。 */
    fun settings(st: Stage, transfer: () -> Unit, usb: () -> Unit, guide: () -> Unit, onboarding: () -> Unit): Layer {
        val rows = listOf(
            Row.action("用手机或电脑传文件") { transfer() },
            Row.action("从 U 盘导入") { usb() },
            Row.head("显示"),
            Row.action("配色", { Theme.p.name }) { st.push(palette(st)) },
            Row("字的大小", { Prefs.sizeName(Prefs.em) }, { d -> Prefs.em = stepInt(Prefs.SIZES, Prefs.em, d) }),
            Row.pick("翻页动画", listOf(0 to "无", 1 to "淡入", 2 to "平移", 3 to "覆盖"), { Prefs.anim }) { Prefs.anim = it },
            Row.head("阅读"),
            Row.toggle("打开应用直接续读", { Prefs.resume }) { Prefs.resume = it },
            Row.pick("上下键", UPDOWN, { Prefs.upDown }) { Prefs.upDown = it },
            Row.toggle("音量键翻页", { Prefs.volumeTurn }) { Prefs.volumeTurn = it },
            Row.action("阅读统计") { st.push(StatsLayer(st)) },
            Row.head("帮助"),
            Row.action("按键说明") { st.push(KeysLayer(st)) },
            Row.action("打开使用指南") { guide() },
            Row.action("重新选字的大小") { onboarding() },
            Row.action("关于展卷") { st.push(AboutLayer(st)) },
        )
        return PanelLayer(st, "设置", rows, "字的大小只管以后打开的文件；已经调过的文件按它自己的")
    }
}

/** 按键说明，整屏一张表。 */
class KeysLayer(stage: Stage) : Layer(stage) {
    private val rows = listOf(
        "右键 / 下键" to "下一屏，一页看完自动到下一页", "左键 / 上键" to "上一屏", "按住左右键" to "按页快翻，松手停下", "确定键" to "菜单：目录、总览、跳页、书签、搜索、显示、配色",
        "长按确定键" to "放大看局部：方向键移动，确定键再放大", "菜单键" to "显示面板：显示方式、字的大小、裁边、去灰底", "返回键" to "关闭菜单，或回到书架，进度自动保存", "播放键" to "自动翻页",
    )
    override fun draw(c: Canvas) {
        c.drawColor(p.bg); T.text(c, "按键说明", 240f, 190f, 52f, p.ink, 700)
        var y = 300f
        for ((a, b) in rows) { T.text(c, a, 240f, y, 32f, p.ink, 500); T.text(c, b, 640f, y, 32f, p.sub, 400, 0, W - 880); T.rect(c, 240f, y + 28, W - 240, y + 29.5f, p.line); y += 80 }
        T.text(c, "从右往左读的文件，左右键反过来。上下键可以在菜单「更多」里改成翻整页或跳章节。按返回键关闭。", 240f, 985f, 24f, p.sub, 400, 0, W - 480)
    }
    override fun key(e: Key): Boolean { if (e.repeat == 0 && (e.k == K.OK || e.k == K.BACK)) close(); return true }
    override fun tap(x: Float, y: Float) = close()
}

/** 全文搜索。左边键盘，右边先列出命中的词，再列出每一处。 */
class SearchLayer(private val r: ReaderLayer) : Layer(r.stage) {
    class State(val q: String, val found: List<Side.Found>, val word: String?, val at: Int)
    companion object { private var kept: Pair<Long, State>? = null }

    private val kb = Keyboard(this)
    private var found: List<Side.Found> = emptyList(); private var done = true; private var seen = 0
    private var words: List<Pair<String, Int>> = emptyList()
    private var word: String? = null
    private var shown: List<Side.Found> = emptyList()
    private var zone = 0; private var wi = 0
    private val list = Lister(this, 98f)
    override val typing get() = true

    override fun onShow() {
        val k = kept
        if (k != null && k.first == r.row.id) { kb.text = k.second.q; kb.stale = true; found = k.second.found; word = k.second.word; seen = r.engine.count; group(); list.reset(shown.size, k.second.at); if (shown.isNotEmpty()) zone = 2 }
    }
    override fun onHide() { r.engine.stopSearch(); if (kb.text.isNotEmpty()) kept = r.row.id to State(kb.text, found, word, list.i) }

    private val run = Runnable { done = false; seen = 0; found = emptyList(); word = null; group(); r.engine.search(kb.text) { l, p, end -> found = l; seen = p; done = end; group(); redraw() }; redraw() }
    private fun changed() {
        App.main.removeCallbacks(run); r.engine.stopSearch(); wi = 0; word = null
        if (kb.text.isBlank()) { found = emptyList(); done = true; group() } else App.main.postDelayed(run, if (kb.text.length < 2) 700 else 350)
    }
    /** 一串拼音首字母会对上好几个词，按命中的原文归类，方便挑。 */
    private fun group() {
        val m = LinkedHashMap<String, Int>(); for (f in found) m.merge(key(f), 1, Int::plus)
        words = m.entries.sortedByDescending { it.value }.take(24).map { it.key to it.value }
        val w = word; shown = if (w == null) found else found.filter { key(it) == w }
        list.reset(shown.size, list.i)
    }

    /** 命中的原文去掉空白（跨行拆开的词）再归类。 */
    private fun key(f: Side.Found) = f.text.substring(f.from, minOf(f.to, f.text.length)).filterNot { it.isWhitespace() }.lowercase()

    private val rx = 800f
    private class Chip(val x: Float, val y: Float, val w: Float)
    private var chips = listOf<Chip>()
    private fun layoutChips(): Float {
        val out = ArrayList<Chip>(); var x = rx; var y = 150f
        for (k in 0..words.size) { val w = T.width(chip(k), 26f, 500) + 48; if (x + w > W - 90) { if (out.size > 0 && y > 200) break; x = rx; y += 66 }; out.add(Chip(x, y, w)); x += w + 12 }
        chips = out; return y + 66
    }
    private fun chip(k: Int) = if (k == 0) "全部 ${found.size}${if (found.size >= 800) "+" else ""}" else "${words[k - 1].first} ${words[k - 1].second}"

    /** 这条结果在哪一章。搜到页眉里的字时，紧跟在页眉下面的新标题也算。 */
    private fun chapterOf(f: Side.Found) = if (f.y < 0.08f) r.engine.tocAt(f.page, f.y, 0.3f) else r.engine.tocAt(f.page, f.y + 0.015f, 0f)

    override fun draw(c: Canvas) {
        c.drawColor(p.bg)
        T.text(c, "搜索", 96f, 108f, 44f, p.ink, 700); T.text(c, "《${r.row.short}》", 210f, 106f, 26f, p.sub, 400, 0, 460f)
        val q = kb.text; if (q.isEmpty()) T.text(c, "输入拼音首字母，如 jsj", 96f, 196f, 30f, p.sub) else T.text(c, q, 96f, 198f, 40f, p.ink, 500, 0, 570f)
        T.rect(c, 96f, 224f, 672f, 226f, p.line)
        kb.draw(c, 96f, 262f, zone == 0)
        T.text(c, "搜汉字按拼音首字母，搜英文按单词开头", 96f, 1000f, 22f, p.sub)
        if (q.isBlank()) return
        if (!done) T.text(c, "正在搜索 $seen / ${r.engine.count} 页", W - 96, 106f, 24f, p.sub, 400, 2)
        if (found.isEmpty()) {
            if (done && seen < 0) { T.text(c, "这份文件里没有可以搜索的文字", rx, 198f, 30f, p.ink); T.text(c, "它是扫描的图片，要先在电脑上做文字识别（OCR）才能搜。", rx, 250f, 26f, p.sub, 400, 0, W - rx - 96) }
            else T.text(c, if (done) "没有找到" else "正在搜索…", rx, 198f, 30f, p.sub)
            return
        }
        val top = if (words.size > 1) layoutChips() else { chips = emptyList(); 160f }
        for ((k, h) in chips.withIndex()) {
            val on = zone == 1 && k == wi; val sel = if (k == 0) word == null else words[k - 1].first == word
            if (on) T.pill(c, h.x, h.y, h.x + h.w, h.y + 54, p.acc) else if (sel) T.ring(c, h.x, h.y, h.x + h.w, h.y + 54, 27f, 2f, p.acc) else T.ring(c, h.x, h.y, h.x + h.w, h.y + 54, 27f, 1.5f, p.line)
            T.text(c, chip(k), h.x + h.w / 2, h.y + 27 + 26 * .38f, 26f, if (on) p.onAcc else p.ink, if (sel) 500 else 400, 1); hit(h.x, h.y, h.x + h.w, h.y + 54) { zone = 1; wi = k; key(Key(K.OK)) }
        }
        val w = W - rx - 96
        list.draw(c, rx - 28, top + 6, w + 40, H - top - 40) { i, y, o ->
            val f = shown[i]; val on = o && zone == 2
            if (on) T.round(c, rx - 28, y + 4, rx + w + 12, y + 94, 26f, p.acc)
            val ink = if (on) p.onAcc else p.ink; val sub = if (on) Theme.mix(p.acc, p.onAcc, .72f) else p.sub
            var x = rx; val a = f.text.substring(0, f.from); val m = f.text.substring(f.from, minOf(f.to, f.text.length)); val z = f.text.substring(minOf(f.to, f.text.length))
            x += T.text(c, a, x, y + 44, 27f, sub); x += T.text(c, m, x, y + 44, 27f, ink, 700); T.text(c, z, x, y + 44, 27f, sub, 400, 0, maxOf(10f, rx + w - 10 - x))
            T.text(c, listOf("第 ${f.page + 1} 页", r.engine.toc.getOrNull(chapterOf(f))?.title ?: "").filter { it.isNotEmpty() }.joinToString(" · "), rx, y + 78, 20f, sub, 400, 0, w - 60)
        }
    }

    override fun key(e: Key): Boolean {
        if (e.k == K.BACK) return false
        if (e.k == K.CHAR || e.k == K.DEL) { zone = 0; if (kb.key(e) == 4) changed(); return true }
        when (zone) {
            0 -> when (kb.key(e)) { 1 -> if (shown.isNotEmpty()) zone = if (chips.isNotEmpty()) 1 else 2; 4 -> changed(); 5 -> TextInput.ask(stage, "搜索这份文件", kb.text) { kb.text = it.trim(); changed(); redraw() } }
            1 -> when (e.k) {
                K.LEFT -> if (wi > 0 && chips[wi - 1].y == chips[wi].y) wi-- else zone = 0
                K.RIGHT -> if (wi + 1 < chips.size) wi++
                K.UP -> { val h = chips[wi]; val k = chips.indices.filter { chips[it].y < h.y }.minByOrNull { Math.abs(chips[it].x - h.x) }; if (k != null) wi = k }
                K.DOWN -> { val h = chips[wi]; val k = chips.indices.filter { chips[it].y > h.y }.minByOrNull { Math.abs(chips[it].x - h.x) }; if (k != null) wi = k else if (shown.isNotEmpty()) zone = 2 }
                K.OK -> { word = if (wi == 0) null else words[wi - 1].first; list.i = 0; group(); if (shown.isNotEmpty()) zone = 2 }
                else -> {}
            }
            else -> when (e.k) {
                K.LEFT -> zone = 0
                K.UP -> if (!list.step(-1, e.repeat) && chips.isNotEmpty() && e.repeat == 0) zone = 1
                K.DOWN -> list.step(1, e.repeat)
                K.PREV -> list.move(-7); K.NEXT -> list.move(7)
                K.OK -> shown.getOrNull(list.i)?.let { f -> close(); r.flashAfter(f.page, f.a, f.b); r.mark { r.engine.jump(Pos.of(f.page, f.x, f.y)) } }
                else -> {}
            }
        }
        return true
    }
}
