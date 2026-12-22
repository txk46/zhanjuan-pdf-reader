package app.zhanjuan.reader.data

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

/** 全部设置项。遥控器改动即时生效并保存。 */
object Prefs {
    lateinit var sp: SharedPreferences private set
    fun init(c: Context) { sp = c.getSharedPreferences("settings", Context.MODE_PRIVATE) }

    private class P<T>(val key: String, val def: T) : ReadWriteProperty<Any?, T> {
        @Suppress("UNCHECKED_CAST")
        override fun getValue(thisRef: Any?, property: KProperty<*>): T = when (def) {
            is Int -> sp.getInt(key, def); is Boolean -> sp.getBoolean(key, def); is Long -> sp.getLong(key, def); is Float -> sp.getFloat(key, def); else -> sp.getString(key, def as String)
        } as T
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: T) {
            val e = sp.edit()
            when (value) { is Int -> e.putInt(key, value); is Boolean -> e.putBoolean(key, value); is Long -> e.putLong(key, value); is Float -> e.putFloat(key, value); else -> e.putString(key, value as String) }
            e.apply()
        }
    }

    /** 字的大小可选的几档，0 是占满屏宽。 */
    val SIZES = intArrayOf(28, 32, 36, 40, 44, 48, 54, 60, 68, 0)
    fun sizeName(v: Int) = if (v == 0) "占满屏宽" else "$v"

    // 显示
    var em by P("em", 40)
    var anim by P("anim", 1)
    var footer by P("footer", 1)           // 0 不显示 1 页码 2 百分比 3 本章剩余
    var clock by P("clock", false)

    // 配色
    var palette by P("palette", "white")
    var nightPalette by P("nightPalette", "night")
    var autoNight by P("autoNight", false)
    var dayFrom by P("dayFrom", 7)
    var nightFrom by P("nightFrom", 20)
    var dim by P("dim", 0)                 // 0–70
    var warm by P("warm", 0)               // 0–100

    // 按键与行为
    var upDown by P("upDown", 0)           // 0 翻一屏 1 翻整页 2 跳章节
    var volumeTurn by P("volumeTurn", false)
    var resume by P("resume", false)
    var autoSec by P("autoSec", 45)        // 满满一屏停留的秒数
    var sleepMin by P("sleepMin", 30)

    // 状态
    var onboarded by P("onboarded", false)
    var filter by P("filter", 0)
    var sort by P("sort", 0)
    var lastBook by P("lastBook", -1L)
    var hintKeys by P("hintKeys", 0)

    private val TRANSIENT = setOf("lastBook", "onboarded", "hintKeys")
    fun toJson(): JSONObject { val o = JSONObject(); for ((k, v) in sp.all) if (k !in TRANSIENT) o.put(k, v); return o }
    fun fromJson(o: JSONObject) {
        val e = sp.edit()
        for (k in o.keys()) {
            if (k in TRANSIENT) continue
            when (val cur = sp.all[k] ?: defaults[k]) {
                is Int -> e.putInt(k, o.optInt(k, cur)); is Boolean -> e.putBoolean(k, o.optBoolean(k, cur)); is Float -> e.putFloat(k, o.optDouble(k, cur.toDouble()).toFloat())
                is Long -> e.putLong(k, o.optLong(k, cur)); is String -> e.putString(k, o.optString(k, cur)); else -> {}
            }
        }
        e.apply()
    }
    private val defaults: Map<String, Any> = mapOf("em" to 40, "anim" to 1, "footer" to 1, "clock" to false, "palette" to "white", "nightPalette" to "night", "autoNight" to false, "dayFrom" to 7, "nightFrom" to 20, "dim" to 0, "warm" to 0,
        "upDown" to 0, "volumeTurn" to false, "resume" to false, "autoSec" to 45, "sleepMin" to 30, "filter" to 0, "sort" to 0)
}
