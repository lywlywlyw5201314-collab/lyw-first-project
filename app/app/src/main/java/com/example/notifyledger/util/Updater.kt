package com.example.notifyledger.util

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import android.util.TypedValue
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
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
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 自动更新（0.4.0 引入；0.6.10 修正仓库地址；0.7.0 完成「打开就能更新」闭环；0.7.4 修「进度条反复」；
 * 0.7.7 改为 App 内多源下载 + 进度框，弹窗只报版本号）
 *
 * 流程：
 *  - 启动 / 回前台时 [autoCheck] 后台 GET GitHub 最新 release 的 tag_name，与本地
 *    BuildConfig.VERSION_NAME 逐段 Int 比较（0.7.7 > 0.7.6 > 0.7.5）。
 *    每 6 小时最多查一次（SharedPreferences "updater"/"last_check_ms"），避免频繁请求。
 *  - 远端更新且该 tag 未被本机「稍后」忽略（"dismissed_tag"）→ 弹窗：只有「发现新版本 vX」+ 立即更新 / 稍后。
 *  - 立即更新：先确认「安装未知应用」权限 → [ApkDownloader] 多源下载（jsDelivr → ghproxy 镜像 → GitHub 直连），
 *    进度框显示百分比 / 已下载 / 速度；下载完校验版本号后交给系统安装器覆盖安装（数据保留）。
 *  - 下载所有源都失败：兜底框给「浏览器下载 / 重试」。
 *  - 设置页「检查是否最新版」走 [checkNow]，结果只给版本号（「已是最新版本 0.7.7」/「发现新版本 0.7.8」）。
 *  - 网络失败 / 无 release / 已忽略：静默，不打扰用户（不影响记账）。
 *
 * 发布新版本：先把新 APK 覆盖到仓库根目录 lyw.apk 并提交（jsDelivr 静态源依赖它），
 * 再发 Release（tag 形如 v0.7.7）、上传 .apk 附件，最后让这个提交成为 tag 指向的提交。
 */
object Updater {

    private const val TAG = "NotifyLedgerUpdater"

    private const val REPO = "lywlywlyw5201314-collab/lyw-first-project"
    private const val LATEST_URL = "https://api.github.com/repos/$REPO/releases/latest"
    private const val PREFS = "updater"
    private const val KEY_DISMISSED = "dismissed_tag"
    private const val KEY_LAST_CHECK = "last_check_ms"

    /** 自动检查间隔：6 小时。手动检查不受限制。 */
    private const val CHECK_INTERVAL_MS = 6 * 60 * 60 * 1000L

    private val checkInFlight = AtomicBoolean(false)

    /** 当前正在跑的下载（同一时刻只允许一个；再次点「立即更新」时先取消旧的）。 */
    @Volatile
    private var currentTask: ApkDownloader.Task? = null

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
                        showDialog(activity, tag)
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
     * 设置页手动检查。结果通过 [onResult] 回主线程，只报版本号：
     * 「已是最新版本 0.7.7」/「发现新版本 0.7.8」/「检查失败，请稍后再试」。
     */
    fun checkNow(activity: Activity, onResult: ((String) -> Unit)? = null) {
        val ctx = activity.applicationContext
        if (!checkInFlight.compareAndSet(false, true)) {
            onResult?.invoke("正在检查…")
            return
        }
        Thread {
            var msg = "检查失败，请稍后再试"
            try {
                val tag = fetchLatestTag()
                if (tag != null) {
                    ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                        .edit().putLong(KEY_LAST_CHECK, System.currentTimeMillis()).apply()
                    msg = if (isNewer(versionOf(tag), BuildConfig.VERSION_NAME)) {
                        showDialog(activity, tag)
                        "发现新版本 ${displayOf(tag)}"
                    } else {
                        "已是最新版本 ${BuildConfig.VERSION_NAME}"
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "checkNow failed: ${e.message}")
                msg = "检查失败，请稍后再试"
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
                // 保留原始 tag(如 "v0.7.1"): 查询 release / 下载附件时必须用原始 tag
                json.optString("tag_name").ifEmpty { null }?.trim()
            }
        } finally {
            conn.disconnect()
        }
    }

    /** 逐段 Int 比较: "0.7.7" > "0.7.6"; 段数不同缺省 0。 */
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

    /** release tag → 纯版本号(去 v/V 前缀)。 */
    private fun versionOf(tag: String): String = tag.trim().removePrefix("v").removePrefix("V")

    /** release tag → 展示用(统一带 v)。 */
    private fun displayOf(tag: String): String = "v${versionOf(tag)}"

    /** 是否已允许本应用「安装未知应用」（Android 8+ 拉起安装器前必须）。 */
    private fun canInstallPackages(ctx: Context): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            ctx.packageManager.canRequestPackageInstalls()
    }

    /**
     * 0.7.7: 更新弹窗只报版本号（不再粘 release 说明），点「立即更新」进入下载。
     */
    private fun showDialog(activity: Activity, tag: String) {
        val ctx = activity.applicationContext
        Thread {
            val downloadUrl = fetchDownloadUrl(tag)
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                if (downloadUrl.isNullOrEmpty()) {
                    AlertDialog.Builder(activity)
                        .setTitle(activity.getString(R.string.update_new_version, displayOf(tag)))
                        .setMessage(R.string.update_no_release)
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                    return@runOnUiThread
                }
                AlertDialog.Builder(activity)
                    .setTitle(activity.getString(R.string.update_new_version, displayOf(tag)))
                    .setPositiveButton(R.string.update_btn_now) { _, _ ->
                        onUpdateNowClicked(activity, downloadUrl, tag)
                    }
                    .setNegativeButton(R.string.update_btn_later) { _, _ ->
                        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                            .edit().putString(KEY_DISMISSED, tag).apply()
                    }
                    .setCancelable(false)
                    .show()
            }
        }.start()
    }

    private fun onUpdateNowClicked(activity: Activity, downloadUrl: String, tag: String) {
        val ctx = activity.applicationContext
        if (!canInstallPackages(ctx)) {
            showInstallPermissionDialog(activity)
            return
        }
        startDownloadWithDialog(activity, tag, downloadUrl)
    }

    /**
     * 未允许「安装未知应用」时的引导：直接跳到本应用的该权限页。
     * 用户开启后返回，再点一次「立即更新」即可。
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

    /**
     * 0.7.7: 带进度的下载框。多源自动切换由 [ApkDownloader] 负责；
     * 用户点「取消」或关掉对话框时取消任务，再点「立即更新」会重新开始。
     */
    private fun startDownloadWithDialog(activity: Activity, tag: String, downloadUrl: String) {
        val ctx = activity.applicationContext
        currentTask?.cancel()
        currentTask = null
        activity.runOnUiThread {
            if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread

            val bar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                progress = 0
            }
            val tv = TextView(activity).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(ContextCompat.getColor(activity, R.color.text_secondary))
                text = activity.getString(R.string.update_downloading)
            }
            val box = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                val padH = dp(activity, 24)
                setPadding(padH, dp(activity, 18), padH, 0)
                addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 6)))
                addView(tv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(activity, 10)
                })
            }

            var finished = false
            lateinit var dialog: AlertDialog
            dialog = AlertDialog.Builder(activity)
                .setTitle(activity.getString(R.string.update_progress_title, displayOf(tag)))
                .setView(box)
                .setNegativeButton(R.string.update_progress_cancel, null)
                .setCancelable(false)
                .create()
            dialog.setOnDismissListener {
                if (!finished) {
                    currentTask?.cancel()
                    currentTask = null
                }
            }

            currentTask = ApkDownloader.start(
                ctx = ctx,
                tag = tag,
                repo = REPO,
                releaseUrl = downloadUrl,
                minVersion = BuildConfig.VERSION_NAME,
                onProgress = { done, total, speed ->
                    if (!finished && !activity.isFinishing && !activity.isDestroyed) {
                        bar.progress = if (total > 0) ((done * 100) / total).toInt() else 0
                        val totalText = if (total > 0) fmtSize(total) else "?"
                        tv.text = activity.getString(
                            R.string.update_progress_detail,
                            fmtSize(done),
                            totalText,
                            fmtSpeed(speed)
                        )
                    }
                },
                onDone = { file ->
                    finished = true
                    if (dialog.isShowing) dialog.dismiss()
                    launchInstaller(ctx, file)
                },
                onFailed = { reason ->
                    finished = true
                    if (dialog.isShowing) dialog.dismiss()
                    Log.w(TAG, "all download sources failed: $reason")
                    showDownloadFallback(activity, tag, downloadUrl)
                }
            )
            dialog.show()
        }
    }

    /** 所有源都失败时的兜底：浏览器下载（CDN 直链）/ 重试。 */
    private fun showDownloadFallback(activity: Activity, tag: String, downloadUrl: String) {
        activity.runOnUiThread {
            if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
            val browserUrl = "https://gcore.jsdelivr.net/gh/$REPO@$tag/lyw.apk"
            AlertDialog.Builder(activity)
                .setTitle(R.string.update_download_fail_title)
                .setMessage(R.string.update_download_fail_desc)
                .setPositiveButton(R.string.update_btn_retry) { _, _ ->
                    startDownloadWithDialog(activity, tag, downloadUrl)
                }
                .setNeutralButton(R.string.update_btn_browser) { _, _ ->
                    openBrowser(activity, browserUrl)
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    private fun openBrowser(activity: Activity, url: String) {
        try {
            activity.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (e: Exception) {
            Log.w(TAG, "browser intent failed: ${e.message}")
            Toast.makeText(activity, R.string.update_download_fail, Toast.LENGTH_LONG).show()
        }
    }

    /** 用下载好的安装包拉起系统安装器（覆盖安装，数据保留）。 */
    private fun launchInstaller(ctx: Context, apk: File) {
        if (!apk.isFile || apk.length() <= 0L) {
            Log.w(TAG, "apk file unavailable: $apk")
            Toast.makeText(ctx, R.string.update_download_fail, Toast.LENGTH_LONG).show()
            return
        }
        if (!canInstallPackages(ctx)) {
            Toast.makeText(ctx, R.string.update_need_install_desc, Toast.LENGTH_LONG).show()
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

    private fun dp(ctx: Context, value: Int): Int =
        (value * ctx.resources.displayMetrics.density).toInt()

    private fun fmtSize(bytes: Long): String = when {
        bytes >= 1024L * 1024 -> String.format("%.1f MB", bytes / 1024.0 / 1024.0)
        bytes >= 1024L -> String.format("%.0f KB", bytes / 1024.0)
        else -> "$bytes B"
    }

    private fun fmtSpeed(bytesPerSec: Long): String = when {
        bytesPerSec >= 1024L * 1024 -> String.format("%.1f MB/s", bytesPerSec / 1024.0 / 1024.0)
        bytesPerSec > 0 -> String.format("%.0f KB/s", bytesPerSec / 1024.0)
        else -> "—"
    }
}