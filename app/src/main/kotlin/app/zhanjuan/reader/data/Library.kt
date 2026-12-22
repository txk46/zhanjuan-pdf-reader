package app.zhanjuan.reader.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import app.zhanjuan.core.Codec
import app.zhanjuan.core.DocStats
import app.zhanjuan.core.PageInfo
import app.zhanjuan.reader.App
import app.zhanjuan.reader.Logs
import app.zhanjuan.reader.pdf.Guard
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.Collator
import java.time.LocalDate
import java.util.Locale

/** 书架上的一份文件。 */
class BookRow(
    @JvmField val id: Long, @JvmField val file: String, @JvmField val title: String, @JvmField val added: Long, @JvmField var opened: Long,
    /** 读到第几页（从 0 起）和页内位置。 */ @JvmField var page: Int, @JvmField var at: Int, @JvmField var progress: Float, @JvmField var state: Int, @JvmField var fav: Boolean,
    @JvmField val size: Long, @JvmField val seconds: Long, @JvmField val hash: String, @JvmField val count: Int, @JvmField val look: String,
    @JvmField val hasCover: Boolean, @JvmField val pass: String, /** 加了密码。 */ @JvmField val locked: Boolean,
) {
    val path get() = File(Library.books, file)
    val cover get() = File(Library.covers, "$id.jpg")
    /** 书架上显示的名字：去掉书名号和多余的下划线。 */
    val short: String by lazy { title.replace('_', ' ').replace(Regex("\\s+"), " ").trim().trim('\u300A', '\u300B').ifEmpty { title } }
    val key: String by lazy { Pinyin.key(title) }

    companion object { const val NEW = 0; const val READING = 1; const val DONE = 2 }
}

class Bookmark(@JvmField val id: Long, @JvmField val book: Long, @JvmField val page: Int, @JvmField val at: Int, @JvmField val text: String, @JvmField val time: Long)

/** 书库：书目、进度、书签、页面分析结果、阅读时长，以及备份和恢复。 */
object Library {
    private class Db(c: Context) : SQLiteOpenHelper(c, "library.db", null, 1) {
        override fun onConfigure(db: SQLiteDatabase) { db.enableWriteAheadLogging() }
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE books(id INTEGER PRIMARY KEY AUTOINCREMENT, file TEXT NOT NULL, title TEXT NOT NULL, added INTEGER NOT NULL, opened INTEGER NOT NULL DEFAULT 0, page INTEGER NOT NULL DEFAULT 0, at INTEGER NOT NULL DEFAULT 0, progress REAL NOT NULL DEFAULT 0, state INTEGER NOT NULL DEFAULT 0, fav INTEGER NOT NULL DEFAULT 0, size INTEGER NOT NULL, seconds INTEGER NOT NULL DEFAULT 0, hash TEXT NOT NULL, count INTEGER NOT NULL DEFAULT 0, look TEXT NOT NULL DEFAULT '', cover INTEGER NOT NULL DEFAULT 0, pass TEXT NOT NULL DEFAULT '', locked INTEGER NOT NULL DEFAULT 0)")
            db.execSQL("CREATE INDEX books_hash ON books(hash)")
            db.execSQL("CREATE TABLE bookmarks(id INTEGER PRIMARY KEY AUTOINCREMENT, book INTEGER NOT NULL, page INTEGER NOT NULL, at INTEGER NOT NULL, text TEXT NOT NULL, time INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE reading(day TEXT NOT NULL, book INTEGER NOT NULL, seconds INTEGER NOT NULL, pages INTEGER NOT NULL, PRIMARY KEY(day, book))")
            db.execSQL("CREATE TABLE pages(book INTEGER NOT NULL, kind INTEGER NOT NULL, page INTEGER NOT NULL, info BLOB NOT NULL, PRIMARY KEY(book, kind, page)) WITHOUT ROWID")
            db.execSQL("CREATE TABLE stats(book INTEGER NOT NULL, kind INTEGER NOT NULL, data BLOB NOT NULL, PRIMARY KEY(book, kind))")
        }
        override fun onUpgrade(db: SQLiteDatabase, o: Int, n: Int) {}
    }

    private lateinit var helper: Db
    private val db get() = helper.writableDatabase
    lateinit var books: File private set
    lateinit var covers: File private set
    /** 书目有变化时加一，书架据此刷新。 */
    @Volatile var version = 0; private set
    private fun changed() { version++ }

    fun init(c: Context) {
        books = File(c.filesDir, "books").apply { mkdirs() }; covers = File(c.filesDir, "covers").apply { mkdirs() }
        helper = Db(c)
        App.bg { File(c.cacheDir, "upload").deleteRecursively() }
    }

    private const val COLS = "id,file,title,added,opened,page,at,progress,state,fav,size,seconds,hash,count,look,cover,pass,locked"
    private fun row(c: Cursor) = BookRow(c.getLong(0), c.getString(1), c.getString(2), c.getLong(3), c.getLong(4), c.getInt(5), c.getInt(6), c.getFloat(7), c.getInt(8), c.getInt(9) != 0, c.getLong(10), c.getLong(11), c.getString(12), c.getInt(13), c.getString(14), c.getInt(15) != 0, c.getString(16), c.getInt(17) != 0)
    private fun <T> query(sql: String, vararg a: Any, f: (Cursor) -> T): List<T> = db.rawQuery(sql, Array(a.size) { a[it].toString() }).use { c -> val l = ArrayList<T>(c.count); while (c.moveToNext()) l.add(f(c)); l }

    // ---------- 书目 ----------

    fun all(): List<BookRow> = query("SELECT $COLS FROM books") { row(it) }
    fun get(id: Long): BookRow? = query("SELECT $COLS FROM books WHERE id=?", id) { row(it) }.firstOrNull()
    fun byHash(h: String): BookRow? = query("SELECT $COLS FROM books WHERE hash=?", h) { row(it) }.firstOrNull()
    fun count(): Int = query("SELECT COUNT(*) FROM books") { it.getInt(0) }.first()
    fun lastRead(): BookRow? = query("SELECT $COLS FROM books WHERE opened>0 ORDER BY opened DESC LIMIT 1") { row(it) }.firstOrNull()

    val FILTERS = listOf("全部", "在读", "未读", "读完", "收藏")
    val SORTS = listOf("最近", "名称", "大小")

    fun list(filter: Int, sort: Int): List<BookRow> {
        val l = all().filter { when (filter) { 1 -> it.state == BookRow.READING; 2 -> it.state == BookRow.NEW; 3 -> it.state == BookRow.DONE; 4 -> it.fav; else -> true } }
        return when (sort) {
            1 -> { val co = Collator.getInstance(Locale.CHINA); val k = l.associate { it.id to co.getCollationKey(it.short.trimStart { c -> !c.isLetterOrDigit() }) }; l.sortedBy { k[it.id] } }
            2 -> l.sortedByDescending { it.size }
            else -> l.sortedByDescending { maxOf(it.opened, it.added) }
        }
    }

    fun insert(file: String, title: String, size: Long, hash: String, count: Int, locked: Boolean): Long {
        val v = ContentValues(); v.put("file", file); v.put("title", title); v.put("added", System.currentTimeMillis()); v.put("size", size); v.put("hash", hash); v.put("count", count); v.put("locked", if (locked) 1 else 0)
        return db.insertOrThrow("books", null, v).also { changed() }
    }
    fun setCover(id: Long) { db.execSQL("UPDATE books SET cover=1 WHERE id=$id"); changed() }
    /** 记住打开加密文件的密码，只存在应用自己的数据库里。 */
    fun setPass(id: Long, pass: String, count: Int) { db.execSQL("UPDATE books SET pass=?,count=? WHERE id=?", arrayOf<Any>(pass, count, id)); changed() }
    fun setCount(id: Long, count: Int) { db.execSQL("UPDATE books SET count=$count WHERE id=$id"); changed() }
    fun setLook(id: Long, look: String) = App.write { db.execSQL("UPDATE books SET look=? WHERE id=?", arrayOf<Any>(look, id)) }

    fun saveProgress(id: Long, page: Int, at: Int, progress: Float, touch: Boolean = true) = App.write {
        db.execSQL("UPDATE books SET page=?,at=?,progress=?,state=CASE WHEN state=0 THEN 1 ELSE state END" + (if (touch) ",opened=${System.currentTimeMillis()}" else "") + " WHERE id=?", arrayOf<Any>(page, at, progress, id)); changed()
    }
    fun setState(id: Long, s: Int) { db.execSQL("UPDATE books SET state=$s" + (if (s == BookRow.NEW) ",page=0,at=0,progress=0,opened=0" else "") + " WHERE id=$id"); changed() }
    fun setFav(id: Long, f: Boolean) { db.execSQL("UPDATE books SET fav=${if (f) 1 else 0} WHERE id=$id"); changed() }

    fun delete(b: BookRow) {
        db.beginTransaction()
        try { for (t in listOf("bookmarks", "pages", "stats")) db.delete(t, "book=?", arrayOf(b.id.toString())); db.delete("books", "id=?", arrayOf(b.id.toString())); db.setTransactionSuccessful() } finally { db.endTransaction() }
        b.path.delete(); b.cover.delete(); Thumbs.forget(b.id); Guard.forget(b.id); if (Prefs.lastBook == b.id) Prefs.lastBook = -1
        changed(); Logs.i("删除文件 ${b.id}")
    }

    // ---------- 页面分析结果 ----------

    fun page(book: Long, kind: Int, page: Int): PageInfo? = query("SELECT info FROM pages WHERE book=? AND kind=? AND page=?", book, kind, page) { it.getBlob(0) }.firstOrNull()?.let { Codec.page(it) }
    fun savePage(book: Long, kind: Int, page: Int, p: PageInfo) { val b = Codec.pack(p); App.write { db.execSQL("INSERT OR REPLACE INTO pages(book,kind,page,info) VALUES(?,?,?,?)", arrayOf<Any>(book, kind, page, b)) } }
    fun stats(book: Long, kind: Int): DocStats? = query("SELECT data FROM stats WHERE book=? AND kind=?", book, kind) { it.getBlob(0) }.firstOrNull()?.let { Codec.stats(it) }
    fun saveStats(book: Long, kind: Int, d: DocStats) { val b = Codec.pack(d); App.write { db.execSQL("INSERT OR REPLACE INTO stats(book,kind,data) VALUES(?,?,?)", arrayOf<Any>(book, kind, b)) } }

    // ---------- 书签 ----------

    fun bookmarks(book: Long): List<Bookmark> = query("SELECT id,book,page,at,text,time FROM bookmarks WHERE book=? ORDER BY page,at", book) { Bookmark(it.getLong(0), it.getLong(1), it.getInt(2), it.getInt(3), it.getString(4), it.getLong(5)) }
    fun addBookmark(book: Long, page: Int, at: Int, text: String, time: Long = System.currentTimeMillis()) { val v = ContentValues(); v.put("book", book); v.put("page", page); v.put("at", at); v.put("text", text); v.put("time", time); db.insert("bookmarks", null, v) }
    fun deleteBookmark(id: Long) { db.delete("bookmarks", "id=?", arrayOf(id.toString())) }

    // ---------- 阅读统计 ----------

    fun addReading(book: Long, seconds: Int, pages: Int) = App.write {
        val day = LocalDate.now().toString()
        db.execSQL("INSERT OR IGNORE INTO reading(day,book,seconds,pages) VALUES(?,?,0,0)", arrayOf<Any>(day, book))
        db.execSQL("UPDATE reading SET seconds=seconds+?,pages=pages+? WHERE day=? AND book=?", arrayOf<Any>(seconds, pages, day, book))
        db.execSQL("UPDATE books SET seconds=seconds+? WHERE id=?", arrayOf<Any>(seconds, book))
    }
    /** 每天的阅读秒数。 */
    fun days(): Map<String, Int> = query("SELECT day,SUM(seconds) FROM reading GROUP BY day") { it.getString(0) to it.getInt(1) }.toMap()
    fun topBooks(n: Int): List<Pair<BookRow, Int>> = all().filter { it.seconds >= 60 }.sortedByDescending { it.seconds }.take(n).map { it to it.seconds.toInt() }

    // ---------- 备份 ----------

    /** 阅读数据备份（不含文件本身和密码）。恢复时按内容指纹找到对应的文件。 */
    fun backup(): String {
        val o = JSONObject(); o.put("app", "zhanjuan"); o.put("version", 1); o.put("time", System.currentTimeMillis()); o.put("settings", Prefs.toJson())
        val a = JSONArray()
        for (b in all()) {
            val j = JSONObject(); j.put("hash", b.hash); j.put("title", b.title); j.put("page", b.page); j.put("at", b.at); j.put("progress", b.progress.toDouble()); j.put("state", b.state); j.put("fav", b.fav); j.put("opened", b.opened); j.put("seconds", b.seconds); j.put("look", b.look)
            val k = JSONArray(); for (x in bookmarks(b.id)) k.put(JSONObject().put("page", x.page).put("at", x.at).put("text", x.text).put("time", x.time)); j.put("bookmarks", k)
            val d = JSONArray(); for (x in query("SELECT day,seconds,pages FROM reading WHERE book=?", b.id) { Triple(it.getString(0), it.getInt(1), it.getInt(2)) }) d.put(JSONArray().put(x.first).put(x.second).put(x.third)); j.put("days", d)
            a.put(j)
        }
        o.put("books", a)
        // 文件还没传上来时，先把对应的记录留着，等文件到了再接上
        pendingFile.takeIf { it.exists() }?.let { o.put("pending", JSONArray(it.readText())) }
        return o.toString()
    }

    private val pendingFile get() = File(App.ctx.filesDir, "pending.json")

    /** 恢复备份。返回 已接上的文件数 to 等待传来的文件数。 */
    fun restore(text: String): Pair<Int, Int> {
        val o = JSONObject(text); val app = o.optString("app"); if (app != "zhanjuan") throw IllegalArgumentException(if (app == "dengxia") "这是灯下的备份，展卷用不了" else "这不是展卷的备份文件")
        o.optJSONObject("settings")?.let { Prefs.fromJson(it) }
        var ok = 0; val rest = JSONArray()
        for (key in listOf("books", "pending")) { val a = o.optJSONArray(key) ?: continue; for (i in 0 until a.length()) { val j = a.getJSONObject(i); if (apply(j)) ok++ else rest.put(j) } }
        if (rest.length() > 0) pendingFile.writeText(rest.toString()) else pendingFile.delete()
        changed(); Logs.i("恢复备份：接上 $ok 份，等待 ${rest.length()} 份"); return ok to rest.length()
    }

    /** 新文件导入后，看看备份里有没有它的记录。 */
    fun adopt(hash: String) {
        if (!pendingFile.exists()) return
        try {
            val a = JSONArray(pendingFile.readText()); val rest = JSONArray()
            for (i in 0 until a.length()) { val j = a.getJSONObject(i); if (j.optString("hash") != hash || !apply(j)) rest.put(j) }
            if (rest.length() > 0) pendingFile.writeText(rest.toString()) else pendingFile.delete()
        } catch (e: Exception) { Logs.e("读取待恢复记录失败", e) }
    }

    private fun apply(j: JSONObject): Boolean {
        val b = byHash(j.optString("hash")) ?: return false; val id = b.id
        db.beginTransaction()
        try {
            if (j.optLong("opened") >= b.opened) db.execSQL("UPDATE books SET page=?,at=?,progress=?,state=?,opened=?,look=? WHERE id=?", arrayOf<Any>(j.optInt("page"), j.optInt("at"), j.optDouble("progress", 0.0), j.optInt("state"), j.optLong("opened"), Look.of(j.optString("look")).json(), id))
            db.execSQL("UPDATE books SET fav=MAX(fav,?),seconds=MAX(seconds,?) WHERE id=?", arrayOf<Any>(if (j.optBoolean("fav")) 1 else 0, j.optLong("seconds"), id))
            val hb = bookmarks(id); val bs = j.optJSONArray("bookmarks") ?: JSONArray()
            for (i in 0 until bs.length()) { val m = bs.getJSONObject(i); if (hb.none { it.page == m.getInt("page") && it.at == m.getInt("at") }) addBookmark(id, m.getInt("page"), m.getInt("at"), m.getString("text"), m.optLong("time", System.currentTimeMillis())) }
            val ds = j.optJSONArray("days") ?: JSONArray()
            for (i in 0 until ds.length()) { val d = ds.getJSONArray(i); db.execSQL("INSERT OR IGNORE INTO reading(day,book,seconds,pages) VALUES(?,?,0,0)", arrayOf<Any>(d.getString(0), id)); db.execSQL("UPDATE reading SET seconds=MAX(seconds,?),pages=MAX(pages,?) WHERE day=? AND book=?", arrayOf<Any>(d.getInt(1), d.getInt(2), d.getString(0), id)) }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        return true
    }
}
