package app.zhanjuan.reader.pdf

import app.zhanjuan.reader.App
import app.zhanjuan.reader.Logs
import com.artifex.mupdf.fitz.Font
import org.xmlpull.v1.XmlPullParser
import java.io.File

/**
 * 有些 PDF 没有把中文字体放进文件里，要靠看的人机器上有。
 * 装上这个加载器以后，引擎自己找系统字体的那一套就不用了，所以这里先找系统的中文字体，
 * 按文件要的是简体、繁体、日文还是韩文选对应的那一款，宋体、仿宋、楷体用衬线字体；精简过的系统没有中文字体时，用界面用的思源黑体顶上，免得整页空白或乱码。
 *
 * 引擎把字体名交给 Java 时不管编码，GBK 写的“黑体”这类名字在开了 JNI 严格检查的系统上会让应用直接退出，
 * 所以严格检查开着时（调试版应用、调试版系统）不装加载器，交给引擎自己找系统字体，只是宋体也会显示成黑体。
 */
object Fallback {
    /** 测试用：当作系统里没有中文字体。 */
    @JvmField var force = false
    /** 测试用：不装加载器，让引擎自己找系统字体。 */
    @JvmField var off = false
    private val asked = HashSet<String>()
    private val fonts = HashMap<String, Font?>()

    fun install() {
        if (strict()) { Logs.i("系统开着 JNI 严格检查，没内嵌的中文字体交给引擎自己找"); return }
        try { Font.installFontLoader { name, script, bold, italic -> load(name ?: "", script ?: "", bold, italic) } } catch (e: Throwable) { Logs.e("中文字体兜底没有启用", e) }
    }

    /** JNI 严格检查开着没有。 */
    private fun strict(): Boolean {
        try { val vm = Class.forName("dalvik.system.VMRuntime"); val rt = vm.getMethod("getRuntime").invoke(null); return vm.getMethod("isCheckJniEnabled").invoke(rt) as Boolean } catch (_: Throwable) {}
        if (App.ctx.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) return true
        return listOf("debug.checkjni", "ro.kernel.android.checkjni", "dalvik.vm.checkjni").any { prop(it).let { v -> v == "1" || v == "true" } }
    }
    private fun prop(k: String): String = try { Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, k) as String } catch (_: Throwable) {
        try { Runtime.getRuntime().exec(arrayOf("getprop", k)).inputStream.bufferedReader().use { it.readLine()?.trim() ?: "" } } catch (_: Throwable) { "" }
    }

    @Synchronized private fun load(name: String, script: String, bold: Boolean, italic: Boolean): Font? {
        val first = asked.add("$name/$script/$bold/$italic") && asked.size < 40
        if (script !in CJK) { if (first) Logs.i("文件没有内嵌字体 $name $script，交给引擎"); return null }
        val serif = Regex("song|sun|ming|serif|mincho|batang|fang|kai|宋|明|仿|楷", RegexOption.IGNORE_CASE).containsMatchIn(name)
        val lang = when (script) { "TC", "Hant", "TW" -> 3; "JP", "Jpan" -> 0; "KR", "Kore" -> 1; else -> 2 }
        val (key, f) = (if (force) null else system(serif, lang)) ?: bundled(serif, bold)
        if (first) Logs.i("文件没有内嵌字体 $name $script 粗=$bold，用 $key")
        return f
    }

    /** 系统字体表里各语言用的字体：文件、ttc 里的编号、是不是宋体（衬线）。 */
    private class Face(val file: File, val index: Int, val serif: Boolean)
    private val table: Map<Int, List<Face>> by lazy {
        val out = HashMap<Int, MutableList<Face>>()
        try {
            File("/system/etc/fonts.xml").inputStream().use { input ->
                val x = android.util.Xml.newPullParser(); x.setInput(input, null)
                var lang = -1; var font: Pair<Int, Boolean>? = null; val name = StringBuilder()
                while (true) {
                    when (x.next()) {
                        XmlPullParser.END_DOCUMENT -> break
                        XmlPullParser.START_TAG -> when (x.name) {
                            "family" -> lang = langOf(x.getAttributeValue(null, "lang") ?: "")
                            "font" -> if (lang >= 0 && (x.getAttributeValue(null, "weight")?.toIntOrNull() ?: 400) == 400 && x.getAttributeValue(null, "style") != "italic") {
                                font = (x.getAttributeValue(null, "index")?.toIntOrNull() ?: 0) to (x.getAttributeValue(null, "fallbackFor") == "serif"); name.setLength(0)
                            }
                        }
                        XmlPullParser.TEXT -> if (font != null) name.append(x.text)
                        XmlPullParser.END_TAG -> when (x.name) {
                            "font" -> { val f = font; font = null; val file = File("/system/fonts", name.toString().trim()); if (f != null && file.isFile) out.getOrPut(lang) { ArrayList() }.add(Face(file, f.first, f.second)) }
                            "family" -> lang = -1
                        }
                    }
                }
            }
        } catch (e: Exception) { Logs.e("读系统字体表失败", e) }
        if (out.isNotEmpty()) Logs.i("系统中文字体：" + out.entries.sortedBy { it.key }.joinToString("；") { (k, l) -> "${LANGS[k]} " + l.joinToString(" ") { "${it.file.name}#${it.index}${if (it.serif) "宋" else ""}" } })
        out
    }
    private val LANGS = listOf("日", "韩", "简", "繁")
    private fun langOf(l: String): Int {
        val ls = l.split(' ', ',').map { it.trim() }
        return when {
            ls.any { it.startsWith("zh-Hans") || it == "zh-CN" || it == "zh-SG" } -> 2
            ls.any { it.startsWith("zh-Hant") || it == "zh-TW" || it == "zh-HK" } -> 3
            ls.any { it == "ja" || it.startsWith("ja-") } -> 0
            ls.any { it == "ko" || it.startsWith("ko-") } -> 1
            else -> -1
        }
    }

    /** 系统字体：先按字体表找对应语言的，再按常见文件名找。几款中文字体合在一个 ttc 里时，编号依次是日、韩、简、繁。 */
    private fun system(serif: Boolean, lang: Int): Pair<String, Font>? {
        val faces = table[lang] ?: table[2] ?: table[3] ?: table.values.firstOrNull()
        val l = ArrayList<Pair<File, Int>>()
        if (faces != null) { if (serif) faces.filter { it.serif }.forEach { l.add(it.file to it.index) }; faces.filter { !it.serif }.forEach { l.add(it.file to it.index) } }
        if (serif) l.add(File("/system/fonts/NotoSerifCJK-Regular.ttc") to lang)
        for (n in listOf("NotoSansCJK-Regular.ttc" to lang, "NotoSansCJKsc-Regular.otf" to 0, "NotoSansSC-Regular.otf" to 0, "DroidSansFallbackFull.ttf" to 0, "DroidSansFallback.ttf" to 0)) l.add(File("/system/fonts/${n.first}") to n.second)
        for ((file, i) in l) {
            if (!file.isFile) continue
            val key = "${file.name}#$i"; val f = fonts.getOrPut(key) { try { Font(file.path, i) } catch (e: Throwable) { Logs.e("系统字体 ${file.name} 载入失败", e); null } } ?: continue
            return key to f
        }
        return null
    }

    /** 最后的办法：界面用的思源黑体。引擎不认可变字体的粗细，显示出来偏细，只在系统完全没有中文字体时才用。 */
    private fun bundled(@Suppress("UNUSED_PARAMETER") serif: Boolean, bold: Boolean): Pair<String, Font?> {
        val n = "NotoSansSC.ttf"; val key = "$n${if (bold) " 粗" else ""}"
        return key to fonts.getOrPut(key) { try { Font(file(n).path, weight(bold)) } catch (e: Throwable) { Logs.e("兜底字体 $n 载入失败", e); null } }
    }
    private val CJK = setOf("SC", "TC", "JP", "KR", "Hans", "Hant", "Hani", "Jpan", "Kore", "CN", "TW")

    /** 可变字体里预设的几种粗细用编号选：常规是第 4 个，粗体是第 7 个。 */
    private fun weight(bold: Boolean) = (if (bold) 7 else 4) shl 16

    /** 引擎只认磁盘上的文件，第一次用到时从安装包里取出来。 */
    private fun file(n: String): File {
        val d = File(App.ctx.filesDir, "fallback").apply { mkdirs() }; val f = File(d, n)
        if (!f.exists()) { val t = File(d, "$n.tmp"); App.ctx.assets.open("fonts/$n").use { a -> t.outputStream().use { a.copyTo(it, 1 shl 16) } }; t.renameTo(f) }
        return f
    }
}
