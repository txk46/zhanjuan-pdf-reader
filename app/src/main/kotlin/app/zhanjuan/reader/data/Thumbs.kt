package app.zhanjuan.reader.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import app.zhanjuan.reader.App
import java.io.File

/** 页面小图：内存里留最近的，其余存在缓存目录，系统空间紧张时可以随时清掉。 */
object Thumbs {
    /** 小图的高度。 */
    const val H = 480
    private const val DISK = 220L shl 20
    private val mem = object : LruCache<Long, Bitmap>(26 shl 20) { override fun sizeOf(k: Long, v: Bitmap) = v.byteCount }
    private fun key(book: Long, kind: Int, page: Int) = (book shl 28) or ((kind and 15).toLong() shl 24) or page.toLong()
    private fun dir(book: Long) = File(App.ctx.cacheDir, "thumbs/$book")
    private fun file(book: Long, kind: Int, page: Int) = File(dir(book), "${kind / 2}-$page.jpg")

    fun get(book: Long, kind: Int, page: Int): Bitmap? = mem.get(key(book, kind / 2, page))
    fun has(book: Long, kind: Int, page: Int) = mem.get(key(book, kind / 2, page)) != null || file(book, kind, page).exists()
    /** 从缓存目录读，没有返回 null。在后台线程调用。 */
    fun load(book: Long, kind: Int, page: Int): Bitmap? {
        get(book, kind, page)?.let { return it }
        val f = file(book, kind, page); if (!f.exists()) return null
        val o = BitmapFactory.Options(); o.inPreferredConfig = Bitmap.Config.RGB_565
        return BitmapFactory.decodeFile(f.path, o)?.also { mem.put(key(book, kind / 2, page), it) }
    }
    fun put(book: Long, kind: Int, page: Int, b: Bitmap) {
        mem.put(key(book, kind / 2, page), b)
        try { dir(book).mkdirs(); val f = file(book, kind, page); val t = File(f.path + ".tmp"); t.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 82, it) }; t.renameTo(f) } catch (_: java.io.IOException) {}
    }
    /** 存得太多时，从最久没看的文件清起。 */
    fun sweep(keep: Long) {
        val ds = File(App.ctx.cacheDir, "thumbs").listFiles() ?: return; val sz = ds.associateWith { d -> d.listFiles()?.sumOf { it.length() } ?: 0L }; var n = sz.values.sum()
        for (d in ds.sortedBy { it.lastModified() }) { if (n <= DISK) return; if (d.name == keep.toString()) continue; n -= sz[d]!!; d.deleteRecursively() }
    }
    fun forget(book: Long) { dir(book).deleteRecursively(); mem.evictAll() }
    fun trim() = mem.evictAll()
}
