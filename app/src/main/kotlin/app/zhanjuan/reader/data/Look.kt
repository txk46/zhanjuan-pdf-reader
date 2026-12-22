package app.zhanjuan.reader.data

import app.zhanjuan.core.DocStats
import app.zhanjuan.core.Mode
import org.json.JSONObject

/** 一份文件自己的显示设置，每份文件各记各的。-1 表示没改过，跟着默认走。 */
data class Look(
    /** 显示方式，见 [Mode]。 */ val mode: Int = -1,
    /** 字的大小，0 是占满屏宽。 */ val em: Int = -1,
    val crop: Boolean = true,
    /** 左右分栏：0 自动 1 分开读 2 不分。 */ val cols: Int = 0,
    /** 从右往左翻：0 否 1 是。 */ val rtl: Int = -1,
    /** 双页时第一页单独放。 */ val single: Boolean = true,
    /** 去灰底：0 关 1 标准 2 加深。 */ val clean: Int = 1,
    val deskew: Boolean = true,
    /** 旋转角度。 */ val turn: Int = 0,
) {
    fun mode(d: DocStats) = if (mode >= 0) mode else auto(d)
    fun size() = if (em >= 0) em else Prefs.em
    fun rtl(d: DocStats) = if (rtl >= 0) rtl == 1 else d.vertical

    /** 分析结果跟旋转和扶正有关，换了要重新分析。 */
    val kind get() = turn / 90 * 2 + (if (deskew) 1 else 0)

    fun json(): String {
        val o = JSONObject(); val d = Look()
        if (mode != d.mode) o.put("mode", mode); if (em != d.em) o.put("em", em); if (crop != d.crop) o.put("crop", crop); if (cols != d.cols) o.put("cols", cols); if (rtl != d.rtl) o.put("rtl", rtl)
        if (single != d.single) o.put("single", single); if (clean != d.clean) o.put("clean", clean); if (deskew != d.deskew) o.put("deskew", deskew); if (turn != d.turn) o.put("turn", turn)
        return if (o.length() == 0) "" else o.toString()
    }

    companion object {
        /** 没指定时用哪种显示方式：竖排旧书双页；横版整页；左右两页扫在一起的、竖版的，放大分屏。 */
        fun auto(d: DocStats) = if (d.vertical) (if (d.landscape) Mode.PAGE else Mode.SPREAD) else if (d.landscape && !(d.twoCols && d.scanned)) Mode.PAGE else Mode.FLOW

        fun of(s: String): Look = try {
            if (s.isEmpty()) Look() else JSONObject(s).run { val d = Look(); Look(optInt("mode", d.mode).coerceIn(-1, 3), optInt("em", d.em).coerceIn(-1, 120), optBoolean("crop", d.crop), optInt("cols", d.cols).coerceIn(0, 2), optInt("rtl", d.rtl).coerceIn(-1, 1), optBoolean("single", d.single), optInt("clean", d.clean).coerceIn(0, 2), optBoolean("deskew", d.deskew), optInt("turn", 0) / 90 * 90 % 360) }
        } catch (_: org.json.JSONException) { Look() }
    }
}
