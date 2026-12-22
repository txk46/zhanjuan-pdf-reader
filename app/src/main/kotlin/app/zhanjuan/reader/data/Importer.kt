package app.zhanjuan.reader.data

import android.graphics.Bitmap
import app.zhanjuan.reader.App
import app.zhanjuan.reader.Logs
import app.zhanjuan.reader.pdf.BookException
import app.zhanjuan.reader.pdf.Guard
import app.zhanjuan.reader.pdf.LockedException
import app.zhanjuan.reader.pdf.Pdf
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest

/** 把外面的 PDF 收进书库。全部在后台线程执行。 */
object Importer {
    class Result(val id: Long, val title: String, val dup: Boolean)

    val tmpDir: File get() = File(App.ctx.cacheDir, "upload").apply { mkdirs() }

    /** 导入一个文件。[move] 为真时直接挪走源文件。失败抛出带中文说明的异常。 */
    @Synchronized fun import(src: File, name: String = src.name, move: Boolean = false): Result {
        val t0 = System.nanoTime(); val tmp = File(tmpDir, "in-${System.nanoTime()}.pdf"); Guard.use(0)
        try {
            if (!move || !src.renameTo(tmp)) {
                if (src.length() > App.ctx.filesDir.usableSpace - (50L shl 20)) throw BookException("存储空间不够")
                src.inputStream().use { i -> tmp.outputStream().use { i.copyTo(it, 1 shl 16) } }; if (move) src.delete()
            }
            if (tmp.length() == 0L) throw BookException("文件是空的")
            val hash = hash(tmp); Library.byHash(hash)?.let { return Result(it.id, it.title, true) }
            val title = name.replace(Regex("\\.pdf$", RegexOption.IGNORE_CASE), "").trim().ifEmpty { "未命名" }
            var count = 0; var locked = false; var cover: Bitmap? = null
            try {
                val d = Pdf.open(tmp)
                try { count = d.count; cover = try { d.small(0, 560) } catch (e: Throwable) { Logs.e("封面处理失败", e); null } } finally { d.close() }
            } catch (e: LockedException) { locked = true }
            val file = "$hash.pdf"; val dst = File(Library.books, file)
            if (!tmp.renameTo(dst)) { tmp.copyTo(dst, true); tmp.delete() }
            val id = Library.insert(file, title, dst.length(), hash, count, locked)
            if (cover != null) { saveCover(id, cover); cover.recycle() }
            Library.adopt(hash)
            Logs.i("导入 $id ${dst.length() shr 10}KB $count 页${if (locked) " 有密码" else ""} 用时 ${(System.nanoTime() - t0) / 1_000_000}ms")
            app.zhanjuan.reader.reader.Survey.soon()
            return Result(id, title, false)
        } catch (e: BookException) { Logs.i("导入失败：${e.message}"); throw e }
        catch (e: OutOfMemoryError) { Logs.e("导入时内存不足", e); throw BookException("文件太大，内存不够") }
        catch (e: Exception) { Logs.e("导入出错", e); throw BookException(if (e.message?.contains("ENOSPC") == true) "存储空间不够" else if (e is java.io.IOException) "文件读取出错" else "这份文件的格式有问题") }
        finally { tmp.delete() }
    }

    fun saveCover(id: Long, b: Bitmap) { File(Library.covers, "$id.jpg").outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 90, it) }; Library.setCover(id) }

    /** 认出重复文件用的指纹：文件大小，加上开头和结尾各一兆的内容。 */
    private fun hash(f: File): String {
        val md = MessageDigest.getInstance("SHA-256"); val mb = 1 shl 20
        RandomAccessFile(f, "r").use { r ->
            md.update(f.length().toString().toByteArray())
            val a = ByteArray(minOf(f.length(), mb.toLong()).toInt()); r.readFully(a); md.update(a)
            if (f.length() > mb) { val n = minOf(f.length() - mb, mb.toLong()).toInt(); val z = ByteArray(n); r.seek(f.length() - n); r.readFully(z); md.update(z) }
        }
        return md.digest().take(16).joinToString("") { "%02x".format(it) }
    }
}
