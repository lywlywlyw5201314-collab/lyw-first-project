package com.example.notifyledger.util

import android.app.Activity
import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.example.notifyledger.BuildConfig
import com.example.notifyledger.R
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 自动更新（0.4.0 引入；0.6.10 修正仓库地址；0.7.0 完成「打开就能更新」闭环；0.7.4 修「进度条反复」）
 *
 * 流程：
 *  - 启动 / 回前台时 [autoCheck] 后台 GET GitHub 最新 release 的 tag_name，与本地
 *    BuildConfig.VERSION_NAME 逐段 Int 比较（0.7.2 > 0.7.1 > 0.7.0 > 0.6.10）。
 *    每 6 小时最多查一次（SharedPreferences "updater"/"last_check_ms"），避免频繁请求。
 *  - 远端更新且该 tag 未被本机「稍后」忽略（"dismissed_tag"）→ 弹窗：立即更新 / 稍后。
 *  - 立即更新：先确认「安装未知应用」权限；DownloadManager 下载 release 里第一个 .apk
 *    到公共 Downloads，完成后经 FileProvider 交给系统安装器覆盖安装（数据保留）。
 *  - 0.7.4 修复「有更新，但进度条一直反反复复/从头再来」：
 *      1. 再次弹窗时如果上一次的下载任务还在跑，直接提示「正在下载…」，不再 remove + 重新入队；
 *      2. 如果上一次已经下载完成，直接拉起系统安装器，不再重复下载同一个包；
 *      3. 下载看门狗：[watchDownload] 每 5 秒采样，连续 90 秒没有新字节或任务失败，
 *         就取消任务并弹出兜底（用国内镜像重试 / 用浏览器打开镜像链接下载）；
 *      4. 兜底对话框只弹一次（同一次下载不会重复刷屏），镜像下载失败后不再提供镜像选项。
 *  - 设置页「检查是否最新版」走 [checkNow]，忽略「稍后」记录并返回明确的检查结果。
 *  - 网络失败 / 无 release / 已忽略：静默，不打扰用户（不影响记账）。
 *
 * 发布新版本：在仓库 https://github.com/lywlywlyw5201314-collab/lyw-first-project
 * 发 Release，tag 形如 v0.7.4，上传 .apk 附件即可。
 */
object Updater {

    private const val TAG = "NotifyLedgerUpdater"

    private const val REPO = "lywlywlyw5201314-collab/lyw-first-project"
    private const val LATEST_URL = "https://api.github.com/repos/$REPO/releases/latest"
    private const val PREFS = "updater"
    private const val KEY_DISMISSED = "dismissed_tag"
    private const val KEY_DOWNLOAD_ID = "download_id"

    /** 0.7.5: 记住「这个下载任务是给哪个 tag 下的」，避免新版发布后拿旧安装包去装。 */
    private const val KEY_DOWNLOAD_TAG = "download_tag"
    private const val KEY_LAST_CHECK = "last_check_ms"

    /** 自动检查间隔：6 小时。手动检查不受限制。 */
    private const val CHECK_INTERVAL_MS = 6 * 60 * 60 * 1000L

    /** 0.7.4: GitHub 在部分网络下很慢/被拦，提供镜像前缀作为备选（仅用户手动点「用镜像重试」）。 */
    private const val MIRROR_PREFIX = "https://ghproxy.net/"

    /** 下载目标文件（公共 Downloads 目录下，固定文件名便于「下载完直接安装」判断）。 */
    private const val APK_FILE_NAME = "app-lyw.apk"

    /** 看门狗采样：每 5 秒一次，最多看 15 分钟。 */
    private const val WATCH_MAX_SAMPLES = 180

    /** 连续 90 秒没有新字节即判定「卡住」。 */
    private const val WATCH_STALL_SAMPLES = 18

    private val checkInFlight = AtomicBoolean(false)

    /** 正在被看门狗观察的下载任务 id，避免对话框被点多次时起多个看门狗线程。 */
    private val watchedIds: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    /** 当前这次下载的完成广播接收器（同一时刻只保留一个，避免反复重试后堆积）。 */
    @Volatile
    private var downloadReceiver: BroadcastReceiver? = null

    /**
     * 启动 / 回前台调用。内部做 6 小时节流 + 单飞行保护（防 onCreate/onResume 重入）。
     */
    fun autoCheck(activity: Activity) {
        val ctx = activity.applicationContext
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val last = prefs.getLong(KEY_LAST_CHECK, 0L)
        if (System.currentTimeMillis() - last < CHECK_INTERVAL_MS) return
        if (!checkInFlight.compareAndSet(false, true)) return
        Thread {
            try {
                val tag = fetchLatestTag()
                if (tag != null) {
                    prefs.edit().putLong(KEY_LAST_CHECK, System.currentTimeMillis()).apply()
                    val dismissed = prefs.getString(KEY_DISMISSED, null)
                    if (isNewer(versionOf(tag), BuildConfig.VERSION_NAME) && dismissed != tag) {
                        val body = fetchBody(tag)
                        showDialog(activity, tag, body)
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "autoCheck failed (silent): ${e.message}")
            } finally {
                checkInFlight.set(false)
            }
        }.start()
    }

    /**
     * 设置页手动检查。结果通过 [onResult] 回主线程（用于页面上的文字提示）：
     * 「已是最新版本 vX」/「发现新版本 vX…」/「检查失败…」。
     */
    fun checkNow(activity: Activity, onResult: ((String) -> Unit)? = null) {
        val ctx = activity.applicationContext
        if (!checkInFlight.compareAndSet(false, true)) {
            onResult?.invoke("正在检查更新，请稍候…")
            return
        }
        Thread {
            var msg = "检查失败，请检查网络后重试"
            try {
                val tag = fetchLatestTag()
                if (tag == null) {
                    msg = "检查失败：无网络，或仓库还没有发布 Release"
                } else {
                    ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                        .edit().putLong(KEY_LAST_CHECK, System.currentTimeMillis()).apply()
                    msg = if (isNewer(versionOf(tag), BuildConfig.VERSION_NAME)) {
                        val body = fetchBody(tag)
                        showDialog(activity, tag, body)
                        "发现新版本 ${displayOf(tag)}，已弹出更新提示"
                    } else {
                        "已是最新版本 v${BuildConfig.VERSION_NAME}"
                    }
                }
            } catch (e: Exception) {
                // 详细原因只写日志，页面给用户看得懂的提示（GitHub 连不上/仓库还没发 Release 都归到此）
                Log.w(TAG, "checkNow failed: ${e.message}")
                msg = "检查失败：无网络，或仓库还没有发布 Release"
            } finally {
                checkInFlight.set(false)
            }
            onResult?.let { cb ->
                activity.runOnUiThread {
                    if (!activity.isFinishing && !activity.isDestroyed) cb(msg)
                }
            }
        }.start()
    }

    private fun fetchLatestTag(): String? {
        val conn = (URL(LATEST_URL).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10_000
            readTimeout = 10_000
            setRequestProperty("User-Agent", "notifyledger-app")
        }
        return try {
            if (conn.responseCode != 200) null else conn.inputStream.bufferedReader().use { rd ->
                val json = JSONObject(rd.readText())
                // 保留原始 tag(如 "v0.7.1"): 查询 release body / 下载附件时必须用原始 tag,
                // 去掉 v 后请求 /releases/tags/0.7.1 会 404 → 弹窗拿不到安装包(0.7.1 的 bug, 0.7.2 修复)。
                json.optString("tag_name").ifEmpty { null }?.trim()
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun fetchBody(tag: String): String {
        val conn = (URL("https://api.github.com/repos/$REPO/releases/tags/$tag")
            .openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10_000
            readTimeout = 10_000
            setRequestProperty("User-Agent", "notifyledger-app")
        }
        return try {
            if (conn.responseCode != 200) "" else conn.inputStream.bufferedReader().use {
                JSONObject(it.readText()).optString("body")
            }
        } finally {
            conn.disconnect()
        }
    }

    /** 逐段 Int 比较: "0.4.0" > "0.3.0"; 段数不同缺省 0。 */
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

    /** release tag → 纯版本号(去 v/V 前缀), 仅用于版本比较和显示。 */
    private fun versionOf(tag: String): String = tag.trim().removePrefix("v").removePrefix("V")

    /** release tag → 展示用(统一带 v)。 */
    private fun displayOf(tag: String): String = "v${versionOf(tag)}"

    /** 是否已允许本应用「安装未知应用」（Android 8+ 装上安装器前必须）。 */
    private fun canInstallPackages(ctx: Context): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            ctx.packageManager.canRequestPackageInstalls()
    }

    private fun showDialog(activity: Activity, tag: String, body: String) {
        val ctx = activity.applicationContext
        val dm = ctx.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val downloadUrl = fetchDownloadUrl(tag)
        if (downloadUrl.isNullOrEmpty()) {
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                AlertDialog.Builder(activity)
                    .setTitle(activity.getString(R.string.update_new_version, displayOf(tag)))
                    .setMessage(activity.getString(R.string.update_no_release))
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
            }
            return
        }

        activity.runOnUiThread {
            if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
            AlertDialog.Builder(activity)
                .setTitle(activity.getString(R.string.update_new_version, displayOf(tag)))
                .setMessage(
                    buildString {
                        if (body.isNotBlank()) append(body.trim()).append("\n\n")
                        append(activity.getString(R.string.update_install_hint))
                    }
                )
                .setPositiveButton(R.string.update_btn_now) { _, _ ->
                    onUpdateNowClicked(activity, dm, downloadUrl, tag)
                }
                .setNegativeButton(R.string.update_btn_later) { _, _ ->
                    ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                        .edit().putString(KEY_DISMISSED, tag).apply()
                }
                .setCancelable(false)
                .show()
        }
    }

    /**
     * 0.7.4: 「立即更新」的三条分支，杜绝「进度条反复从 0 开始」。
     *  - 上一次已下载完成 → 直接拉起安装器；
     *  - 上一次还在下载 → 只提示「正在下载…」，并把看门狗补挂上（进程重启后也能兜底）；
     *  - 其它情况 → 取消旧任务（可能是失败的残骸）后重新入队。
     */
    private fun onUpdateNowClicked(activity: Activity, dm: DownloadManager, downloadUrl: String, tag: String) {
        val ctx = activity.applicationContext
        if (!canInstallPackages(ctx)) {
            showInstallPermissionDialog(activity)
            return
        }
        val id = rememberedDownloadId(ctx)
        val status = id?.let { downloadStatus(dm, it) }
        // 0.7.5: 记住的任务必须属于「当前这个新版本」，否则旧安装包会把新版覆盖成旧版。
        val sameTag = rememberedDownloadTag(ctx) == tag
        when {
            status == null -> {
                startDownload(activity, dm, downloadUrl, tag, allowMirror = true)
            }
            status == DownloadManager.STATUS_SUCCESSFUL -> {
                if (sameTag && apkFile()?.let { it.isFile && it.length() > 0L } == true) {
                    launchInstaller(ctx)
                } else {
                    // 下载记录还在但文件被删了，或下的是旧版本：重新下载当前版本
                    startDownload(activity, dm, downloadUrl, tag, allowMirror = true)
                }
            }
            status == DownloadManager.STATUS_RUNNING ||
                status == DownloadManager.STATUS_PENDING ||
                status == DownloadManager.STATUS_PAUSED -> {
                if (!sameTag) {
                    // 正在下的是旧版本：作废旧任务，改下当前版本（进度从 0 只发生这一次）
                    startDownload(activity, dm, downloadUrl, tag, allowMirror = true)
                } else {
                    Toast.makeText(ctx, R.string.update_downloading, Toast.LENGTH_SHORT).show()
                    id?.let { watchDownload(activity, dm, it, tag, downloadUrl, allowMirror = true) }
                }
            }
            else -> {
                // STATUS_FAILED 等：清掉残骸再重下
                startDownload(activity, dm, downloadUrl, tag, allowMirror = true)
            }
        }
    }

    /**
     * 未允许「安装未知应用」时的引导：直接跳到本应用的该权限页。
     * 用户开启后返回，再点一次「立即更新」即可（若已下载完会直接安装）。
     */
    private fun showInstallPermissionDialog(activity: Activity) {
        activity.runOnUiThread {
            if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
            AlertDialog.Builder(activity)
                .setTitle(R.string.update_need_install_title)
                .setMessage(R.string.update_need_install_desc)
                .setPositiveButton(R.string.update_btn_go_settings) { _, _ ->
                    val pkgUri = Uri.parse("package:${activity.packageName}")
                    val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, pkgUri)
                    try {
                        activity.startActivity(intent)
                    } catch (e: Exception) {
                        Log.w(TAG, "unknown sources page unavailable: ${e.message}")
                        try {
                            activity.startActivity(
                                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri)
                            )
                        } catch (e2: Exception) {
                            Toast.makeText(activity, R.string.update_need_install_desc, Toast.LENGTH_LONG).show()
                        }
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    private fun fetchDownloadUrl(tag: String): String? {
        val conn = (URL("https://api.github.com/repos/$REPO/releases/tags/$tag")
            .openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10_000
            readTimeout = 10_000
            setRequestProperty("User-Agent", "notifyledger-app")
        }
        return try {
            if (conn.responseCode != 200) null else conn.inputStream.bufferedReader().use { rd ->
                val arr = JSONObject(rd.readText()).getJSONArray("assets")
                for (i in 0 until arr.length()) {
                    val u = arr.getJSONObject(i).optString("browser_download_url")
                    if (u.endsWith(".apk")) return u
                }
                null
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun rememberedDownloadId(ctx: Context): Long? = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        .getString(KEY_DOWNLOAD_ID, null)?.toLongOrNull()

    private fun rememberedDownloadTag(ctx: Context): String? =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_DOWNLOAD_TAG, null)

    private fun clearDownloadId(ctx: Context) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().remove(KEY_DOWNLOAD_ID).remove(KEY_DOWNLOAD_TAG).apply()
    }

    /** 查询记住的下载任务状态；任务已被系统清掉时返回 null。 */
    private fun downloadStatus(dm: DownloadManager, id: Long): Int? {
        val cursor = dm.query(DownloadManager.Query().setFilterById(id)) ?: return null
        return cursor.use { c ->
            if (!c.moveToFirst()) null
            else c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
        }
    }

    private fun apkFile(): File? =
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)?.resolve(APK_FILE_NAME)

    private fun startDownload(
        activity: Activity,
        dm: DownloadManager,
        apkUrl: String,
        tag: String,
        allowMirror: Boolean
    ) {
        val ctx = activity.applicationContext
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

        stopDownloadReceiver(ctx)
        // 清掉上一次的失败残骸（任务 / 半截文件），再入队，保证进度从 0 开始只发生这一次
        rememberedDownloadId(ctx)?.let { previous ->
            try {
                dm.remove(previous)
            } catch (e: Exception) {
                Log.w(TAG, "remove previous download failed: ${e.message}")
            }
        }

        val request = DownloadManager.Request(Uri.parse(apkUrl)).apply {
            setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, APK_FILE_NAME)
            setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            setAllowedNetworkTypes(DownloadManager.Request.NETWORK_WIFI or DownloadManager.Request.NETWORK_MOBILE)
            setTitle("神记账 v${versionOf(tag)}")
            setDescription("正在下载新版本")
        }
        val id = dm.enqueue(request)
        prefs.edit().putString(KEY_DOWNLOAD_ID, id.toString()).putString(KEY_DOWNLOAD_TAG, tag).apply()
        Toast.makeText(ctx, R.string.update_downloading, Toast.LENGTH_SHORT).show()
        registerDownloadReceiver(ctx, activity, id)
        watchDownload(activity, dm, id, tag, apkUrl, allowMirror)
        Log.i(TAG, "update download started id=$id tag=$tag url=$apkUrl")
    }

    /** 下载完成广播：权限还在就直接拉起系统安装器。 */
    private fun registerDownloadReceiver(ctx: Context, activity: Activity, id: Long) {
        val rx = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                val downloadedId = intent?.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L) ?: -1L
                if (downloadedId != id) return
                stopDownloadReceiver(ctx)

                if (!canInstallPackages(ctx)) {
                    if (activity.isFinishing || activity.isDestroyed) {
                        Toast.makeText(ctx, R.string.update_need_install_desc, Toast.LENGTH_LONG).show()
                    } else {
                        showInstallPermissionDialog(activity)
                    }
                    return
                }
                launchInstaller(ctx)
            }
        }
        downloadReceiver = rx
        try {
            ContextCompat.registerReceiver(
                ctx,
                rx,
                IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE),
                Context.RECEIVER_NOT_EXPORTED
            )
        } catch (e: Exception) {
            Log.w(TAG, "register receiver failed: ${e.message}")
            downloadReceiver = null
        }
    }

    private fun stopDownloadReceiver(ctx: Context) {
        val rx = downloadReceiver ?: return
        downloadReceiver = null
        try {
            ctx.unregisterReceiver(rx)
        } catch (e: Exception) {
            // 未注册/已注销：忽略
        }
    }

    /** 用公共 Downloads 里的安装包拉起系统安装器（覆盖安装，数据保留）。 */
    private fun launchInstaller(ctx: Context) {
        val apk = apkFile()
        if (apk == null || !apk.isFile || apk.length() <= 0L) {
            Log.w(TAG, "apk file unavailable: $apk")
            Toast.makeText(ctx, R.string.update_download_fail, Toast.LENGTH_LONG).show()
            return
        }
        val providerUri = try {
            FileProvider.getUriForFile(ctx, "com.example.notifyledger.fileprovider", apk)
        } catch (e: Exception) {
            Log.w(TAG, "install uri failed: ${e.message}")
            null
        }
        if (providerUri == null) {
            Toast.makeText(ctx, R.string.update_install_desc, Toast.LENGTH_LONG).show()
            return
        }
        val install = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(providerUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            ctx.startActivity(install)
        } catch (e: Exception) {
            Log.w(TAG, "install intent failed: ${e.message}")
            Toast.makeText(ctx, R.string.update_install_desc, Toast.LENGTH_LONG).show()
        }
    }

    /**
     * 0.7.4: 下载看门狗。GitHub 在国内网络常出现「连上又断、进度回到 0」，DownloadManager 自己
     * 不会放弃。这里连续 90 秒没有新字节、或任务直接失败，就取消任务并给出「用镜像重试 / 浏览器打开」两条路。
     *
     * [watchedIds] 保证同一个任务 id 只挂一条看门狗（弹窗被点多次也不会重复弹兜底框）。
     */
    private fun watchDownload(
        activity: Activity,
        dm: DownloadManager,
        id: Long,
        tag: String,
        originalUrl: String,
        allowMirror: Boolean
    ) {
        if (!watchedIds.add(id)) return
        Thread {
            var lastBytes = -1L
            var stalled = 0
            var aborted = false
            try {
                for (i in 0 until WATCH_MAX_SAMPLES) {
                    Thread.sleep(5_000)
                    val cursor = dm.query(DownloadManager.Query().setFilterById(id))
                    if (cursor == null) {
                        aborted = true
                        break
                    }
                    var status = -1
                    var done = -1L
                    cursor.use { c ->
                        if (c.moveToFirst()) {
                            status = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                            done = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                        }
                    }
                    if (status == -1) {
                        // 任务已被系统清掉
                        aborted = true
                        break
                    }
                    if (status == DownloadManager.STATUS_SUCCESSFUL) break
                    if (status == DownloadManager.STATUS_FAILED) {
                        aborted = true
                        break
                    }
                    if (done > lastBytes) {
                        lastBytes = done
                        stalled = 0
                    } else {
                        stalled++
                    }
                    if (stalled >= WATCH_STALL_SAMPLES) { // 90 秒没有新字节 → 判定卡死
                        aborted = true
                        break
                    }
                }
                if (aborted) {
                    Log.w(TAG, "update download stalled/failed id=$id, falling back")
                    stopDownloadReceiver(activity.applicationContext)
                    try {
                        dm.remove(id)
                    } catch (e: Exception) {
                        Log.w(TAG, "remove stalled download failed: ${e.message}")
                    }
                    clearDownloadId(activity.applicationContext)
                    showDownloadFallback(activity, tag, originalUrl, allowMirror)
                }
            } catch (e: Exception) {
                Log.w(TAG, "watchDownload failed: ${e.message}")
            } finally {
                watchedIds.remove(id)
            }
        }.start()
    }

    /**
     * 下载失败/太慢的兜底：
     *  - 用镜像重试（ghproxy.net 前缀，只重试一次，镜像也失败就只给浏览器方案）；
     *  - 浏览器打开镜像下载链接，手动下载安装包。
     */
    private fun showDownloadFallback(
        activity: Activity,
        tag: String,
        originalUrl: String,
        allowMirror: Boolean
    ) {
        activity.runOnUiThread {
            if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
            val ctx = activity.applicationContext
            val builder = AlertDialog.Builder(activity)
                .setTitle(R.string.update_slow_title)
                .setMessage(R.string.update_slow_desc)
                .setNegativeButton(R.string.update_btn_browser) { _, _ ->
                    val url = if (allowMirror) MIRROR_PREFIX + originalUrl
                    else "https://github.com/$REPO/releases/tag/$tag"
                    try {
                        activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    } catch (e: Exception) {
                        Log.w(TAG, "browser intent failed: ${e.message}")
                    }
                }
                .setPositiveButton(android.R.string.cancel, null)
            if (allowMirror) {
                builder.setNeutralButton(R.string.update_btn_mirror) { _, _ ->
                    val dm2 = ctx.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
                    startDownload(activity, dm2, MIRROR_PREFIX + originalUrl, tag, allowMirror = false)
                }
            }
            builder.show()
        }
    }
}