package app.zhanjuan.reader.pdf

import android.content.Context
import app.zhanjuan.reader.Logs
import java.io.File
import java.io.RandomAccessFile
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel

/**
 * 坏页保护。PDF 引擎是原生代码，个别残缺文件可能让整个应用直接退出，来不及写日志。
 * 所以每次调用引擎之前，先在一小块映射内存里记下正在处理哪份文件的哪一页；应用被带倒以后，这几个数字还在。
 * 下次启动看到没清掉的记号，就把那一页记成坏页，以后跳过。
 */
object Guard {
    private var map: MappedByteBuffer? = null
    private lateinit var list: File
    private val bad: MutableSet<String> = java.util.Collections.synchronizedSet(HashSet<String>())
    /** 每个线程正在读的文件。 */
    private val book = ThreadLocal<Long>()

    fun init(c: Context) {
        list = File(c.filesDir, "bad.txt")
        try {
            if (list.exists()) bad.addAll(list.readLines().filter { it.isNotBlank() })
            val m = RandomAccessFile(File(c.filesDir, "guard.bin"), "rw").use { it.setLength(SLOTS * 16L); it.channel.map(FileChannel.MapMode.READ_WRITE, 0, SLOTS * 16L) }
            for (s in 0 until SLOTS) { val b = m.getLong(s * 16); val p = m.getInt(s * 16 + 8); if (p != 0) { m.putInt(s * 16 + 8, 0); if (b > 0) { val k = "$b:${p - 10}"; Logs.e("上次在文件 $b 第 ${p - 9} 页意外退出，这一页以后跳过"); if (bad.add(k)) list.appendText(k + "\n") } } }
            map = m
        } catch (e: Exception) { Logs.e("坏页保护没有启用", e) }
    }

    private const val SLOTS = 8
    private val slots = java.util.concurrent.ConcurrentHashMap<Long, Int>()
    private fun slot(): Int { val t = Thread.currentThread().id; return slots.getOrPut(t) { (t % SLOTS).toInt() } }

    /** 这个线程接下来处理的是哪份文件。 */
    fun use(id: Long) { book.set(id) }
    /** [page] 从 0 起；-2 表示打开文件本身。 */
    fun enter(page: Int) { val m = map ?: return; val s = slot() * 16; m.putLong(s, book.get() ?: 0L); m.putInt(s + 8, page + 10) }
    fun leave() { map?.putInt(slot() * 16 + 8, 0) }

    fun isBad(id: Long, page: Int) = "$id:$page" in bad
    fun forget(id: Long) { synchronized(bad) { if (bad.removeAll { it.startsWith("$id:") }) try { list.writeText(bad.joinToString("") { it + "\n" }) } catch (_: Exception) {} } }

    /** 线程 [t] 卡在引擎里出不来：把它正在处理的那一页记成坏页，下次跳过。返回页号（从 0 起），不知道是哪一页时返回 null。 */
    fun stuck(t: Thread): Int? {
        val m = map ?: return null; val s = (slots[t.id] ?: return null) * 16
        val b = m.getLong(s); val p = m.getInt(s + 8); if (p == 0 || b <= 0) return null
        Logs.e("文件 $b 第 ${p - 9} 页让引擎卡住了，这一页以后跳过")
        val k = "$b:${p - 10}"; synchronized(bad) { if (bad.add(k)) try { list.appendText(k + "\n") } catch (_: Exception) {} }
        return p - 10
    }
}
