package com.example.notifyledger.util

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 0.7.7: 自带 APK 下载器。
 *
 * 0.7.6 及以前依赖系统 DownloadManager：它把下载交给系统服务，界面上只有一个「正在下载…」的
 * Toast，用户看不到进度；国内直连 GitHub 经常连上就断，表现就是「点了更新，半天没反应」。
 *
 * 现在改成 App 内下载：
 *  - 多源自动切换：jsDelivr 各 CDN 边缘（文件随仓库 lyw.apk 走静态 CDN） → ghproxy 系镜像 →
 *    GitHub 原始 release 地址；某个源连不上/读超时/下到的包不是更新版本，就自动换下一个；
 *  - 有进度回调（已下载 / 总大小 / 速度），由 [Updater] 显示进度框；
 *  - 下载完先校验：文件够大、ZIP 头、"PK"、解析出的 versionName 必须比本机新，
 *    以免 CDN 缓存旧包把自己覆盖成旧版（0.7.5 同类问题的延伸）。
 */
object ApkDownloader {

    private const val TAG = "NotifyLedgerUpdater"

    private const val CONNECT_TIMEOUT_MS = 6_000
    private const val READ_TIMEOUT_MS = 12_000
    private const val MIN_APK_BYTES = 1L * 1024 * 1024
    private const val PROGRESS_STEP_MS = 250L

    /** 一个下载源：name 只用于日志/提示，url 是真正的 APK 地址。 */
    data class Source(val name: String, val url: String)

    /** 可取消句柄。 */
    class Task internal constructor(private val canceller: () -> Unit) {
        fun cancel() = canceller()
    }

    /** 下载落盘位置：App 专属外部目录（FileProvider 的 external-files-path 已映射）。 */
    fun apkFile(ctx: Context): File {
        val dir = ctx.getExternalFilesDir("update") ?: File(ctx.filesDir, "update")
        return File(dir, "app-lyw.apk")
    }

    /**
     * 下载源列表（按顺序尝试）。jsDelivr 直接读仓库根目录的 lyw.apk，
     * 因此发布新版本时务必先提交 lyw.apk，再打 tag / 发 release。
     */
    fun sources(repo: String, tag: String, releaseUrl: String): List<Source> {
        fun jsdelivr(host: String) =
            Source(host, "https://$host/gh/$repo@$tag/lyw.apk")
        return listOf(
            jsdelivr("gcore.jsdelivr.net"),
            jsdelivr("cdn.jsdelivr.net"),
            jsdelivr("fastly.jsdelivr.net"),
            Source("ghproxy.net", "https://ghproxy.net/$releaseUrl"),
            Source("ghfast.top", "https://ghfast.top/$releaseUrl"),
            Source("gh-proxy.com", "https://gh-proxy.com/$releaseUrl"),
            Source("github", releaseUrl),
        )
    }

    /**
     * 开始下载。
     *
     * @param minVersion 本机当前版本名；下到的包必须比它新，否则视为无效源（CDN 缓存了旧包）。
     */
    fun start(
        ctx: Context,
        tag: String,
        repo: String,
        releaseUrl: String,
        minVersion: String,
        onProgress: (downloaded: Long, total: Long, bytesPerSec: Long) -> Unit,
        onDone: (File) -> Unit,
        onFailed: (reason: String) -> Unit,
    ): Task {
        val main = Handler(Looper.getMainLooper())
        val cancelled = AtomicBoolean(false)
        val activeConn = java.util.concurrent.atomic.AtomicReference<HttpURLConnection?>(null)
        val target = apkFile(ctx)
        val part = File(target.parentFile, target.name + ".part")

        val thread = Thread {
            var lastError = "未知错误"
            for (src in sources(repo, tag, releaseUrl)) {
                if (cancelled.get()) return@Thread
                try {
                    Log.i(TAG, "download try ${src.name} ${src.url}")
                    val ok = downloadOne(ctx, src, part, cancelled, main, onProgress) { c -> activeConn.set(c) }
                    if (cancelled.get()) return@Thread
                    if (!ok) { lastError = "${src.name}: 连接失败"; continue }
                    if (!verify(ctx, part, minVersion)) {
                        Log.w(TAG, "downloaded file from ${src.name} is not a newer apk")
                        part.delete()
                        lastError = "${src.name}: 下载到的不是新版本安装包"
                        continue
                    }
                    target.delete()
                    val moved = part.renameTo(target)
                    if (!moved) {
                        part.copyTo(target, overwrite = true)
                        part.delete()
                    }
                    Log.i(TAG, "download ok from ${src.name}, ${target.length()} bytes")
                    main.post { onDone(target) }
                    return@Thread
                } catch (e: Exception) {
                    lastError = "${src.name}: ${e.message ?: e.javaClass.simpleName}"
                    Log.w(TAG, "download source ${src.name} failed: ${e.message}")
                    part.delete()
                }
            }
            if (!cancelled.get()) main.post { onFailed(lastError) }
        }
        thread.isDaemon = true
        thread.start()
        return Task {
            cancelled.set(true)
            try {
                activeConn.get()?.disconnect()
            } catch (_: Exception) {
            }
        }
    }

    private fun downloadOne(
        ctx: Context,
        src: Source,
        part: File,
        cancelled: AtomicBoolean,
        main: Handler,
        onProgress: (Long, Long, Long) -> Unit,
        registerConn: (HttpURLConnection) -> Unit,
    ): Boolean {
        val conn = (URL(src.url).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            requestMethod = "GET"
            setRequestProperty("User-Agent", "notifyledger-app")
            setRequestProperty("Accept", "*/*")
            setRequestProperty("Accept-Encoding", "identity")
        }
        registerConn(conn)
        try {
            val code = conn.responseCode
            if (code != 200 && code != 206) {
                Log.w(TAG, "${src.name} http=$code")
                return false
            }
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: -1L
            if (total in 1 until MIN_APK_BYTES) {
                Log.w(TAG, "${src.name} content-length too small: $total")
                return false
            }
            part.parentFile?.mkdirs()
            var done = 0L
            var lastEmit = 0L
            var windowStart = System.currentTimeMillis()
            var windowBytes = 0L
            var speed = 0L
            conn.inputStream.use { input ->
                FileOutputStream(part).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        if (cancelled.get()) return false
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        windowBytes += n
                        val now = System.currentTimeMillis()
                        val elapsed = now - windowStart
                        if (elapsed >= 1_000) {
                            speed = windowBytes * 1_000 / elapsed
                            windowStart = now
                            windowBytes = 0
                        }
                        if (now - lastEmit >= PROGRESS_STEP_MS) {
                            lastEmit = now
                            val d = done
                            val t = total
                            val s = speed
                            main.post { onProgress(d, t, s) }
                        }
                    }
                }
            }
            if (done <= 0L) return false
            if (total > 0 && done < total) {
                // 连接被提前掐断：Content-Length 对不上，当作这个源失败
                Log.w(TAG, "${src.name} truncated: $done/$total")
                return false
            }
            main.post { onProgress(done, if (total > 0) total else done, speed) }
            return true
        } finally {
            try {
                conn.disconnect()
            } catch (_: Exception) {
            }
        }
    }

    /** 校验：ZIP 头 + 包大小 + 解析出的 versionName 必须比本机新。 */
    private fun verify(ctx: Context, file: File, minVersion: String): Boolean {
        if (!file.isFile || file.length() < MIN_APK_BYTES) {
            Log.w(TAG, "verify: file too small (${file.length()})")
            return false
        }
        val magic = ByteArray(2)
        FileInputStream(file).use { it.read(magic) }
        if (magic[0] != 'P'.code.toByte() || magic[1] != 'K'.code.toByte()) {
            Log.w(TAG, "verify: not a zip")
            return false
        }
        val info = try {
            ctx.packageManager.getPackageArchiveInfo(file.absolutePath, 0)
        } catch (e: Exception) {
            null
        }
        val remote = info?.versionName
        if (remote.isNullOrBlank()) {
            Log.w(TAG, "verify: cannot parse package info")
            return false
        }
        val newer = isNewer(remote, minVersion)
        Log.i(TAG, "verify: apk version=$remote local=$minVersion newer=$newer")
        return newer
    }

    /** 逐段 Int 比较（与 Updater 的规则一致）："0.7.7" > "0.7.6"。 */
    private fun isNewer(remote: String, local: String): Boolean {
        val r = remote.split(".")
        val l = local.split(".")
        val n = maxOf(r.size, l.size)
        for (i in 0 until n) {
            val a = r.getOrNull(i)?.toIntOrNull() ?: 0
            val b = l.getOrNull(i)?.toIntOrNull() ?: 0
            if (a != b) return a > b
        }
        return false
    }
}