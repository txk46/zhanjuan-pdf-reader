package app.zhanjuan.reader.reader

import android.graphics.Typeface
import app.zhanjuan.reader.App
import app.zhanjuan.reader.Logs

/** 界面用的字体。内置字体在安装包里不压缩存放，系统直接映射读取，不占多少内存。 */
object Faces {
    private val cache = HashMap<Int, Typeface>()

    @Synchronized fun ui(weight: Int): Typeface {
        val w = weight.coerceIn(100, 900) / 10 * 10
        return cache.getOrPut(w) {
            try { Typeface.Builder(App.ctx.assets, "fonts/NotoSansSC.ttf").setFontVariationSettings("'wght' $w").build() ?: throw IllegalStateException("字体无法载入") }
            catch (e: Throwable) { Logs.e("界面字体载入失败", e); Typeface.create(Typeface.SANS_SERIF, if (w >= 600) Typeface.BOLD else Typeface.NORMAL) }
        }
    }
}
