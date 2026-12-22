package app.zhanjuan.reader

import android.app.Application
import android.os.Handler
import android.os.Looper
import android.os.Process
import app.zhanjuan.reader.data.Library
import app.zhanjuan.reader.data.Prefs
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class App : Application() {
    companion object {
        lateinit var ctx: App private set
        val main = Handler(Looper.getMainLooper())
        /** 数据库写入、封面读取等零碎后台工作。 */
        val io: ExecutorService = Executors.newFixedThreadPool(2) { r -> Thread({ Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND); r.run() }, "io") }
        /** 必须按顺序执行的写入。 */
        val writer: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread({ Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND); r.run() }, "writer") }

        fun ui(f: () -> Unit) { main.post(f) }
        fun write(f: () -> Unit) { writer.execute { try { f() } catch (e: Throwable) { Logs.e("后台写入失败", e) } } }
        fun bg(f: () -> Unit) { io.execute { try { f() } catch (e: Throwable) { Logs.e("后台任务失败", e) } } }
    }

    override fun onCreate() {
        super.onCreate()
        ctx = this
        Logs.init(this)
        Prefs.init(this)
        Library.init(this)
        app.zhanjuan.reader.pdf.Guard.init(this)
        // 测试包：外部目录里放一个 force_fallback 文件，就当作系统没有中文字体，用来测兜底字体
        if (BuildConfig.BUILD_TYPE == "bench") app.zhanjuan.reader.pdf.Fallback.force = java.io.File(getExternalFilesDir(null), "force_fallback").exists()
        if (BuildConfig.BUILD_TYPE == "bench") app.zhanjuan.reader.pdf.Fallback.off = java.io.File(getExternalFilesDir(null), "no_loader").exists()
    }
}
