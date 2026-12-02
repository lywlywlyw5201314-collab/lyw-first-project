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
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 自动更新（0.4.0 引入；0.6.10 修正仓库地址；0.7.0 完成「打开就能更新」闭环）
 *
 * 流程：
 *  - 启动 / 回前台时 [autoCheck] 后台 GET GitHub 最新 release 的 tag_name，与本地
 *    BuildConfig.VERSION_NAME 逐段 Int 比较（0.7.1 > 0.7.0 > 0.6.10）。
 *    每 6 小时最多查一次（SharedPreferences "updater"/"last_check_ms"），避免频繁请求。
 *  - 远端更新且该 tag 未被本机「稍后」忽略（"dismissed_tag"）→ 弹窗：立即更新 / 稍后。
 *  - 立即更新：先确认「安装未知应用」权限；DownloadManager 下载 release 里第一个 .apk
 *    到公共 Downloads，完成后经 FileProvider 交给系统安装器覆盖安装（数据保留）。
 *  - 设置页「检查是否最新版」走 [checkNow]，忽略「稍后」记录并返回明确的检查结果。
 *  - 网络失败 / 无 release / 已忽略：静默，不打扰用户（不影响记账）。
 *
 * 发布新版本：在仓库 https://github.com/lywlywlyw5201314-collab/lyw-first-project
 * 发 Release，tag 形如 v0.7.1，上传 .apk 附件即可。
 */
object Updater {

    private const val TAG = "NotifyLedgerUpdater"

    private const val REPO = "lywlywlyw5201314-collab/lyw-first-project"
    private const val LATEST_URL = "https://api.github.com/repos/$REPO/releases/latest"
    private const val PREFS = "updater"
    private const val KEY_DISMISSED = "dismissed_tag"
    private const val KEY_DOWNLOAD_ID = "download_id"
    private const val KEY_LAST_CHECK = "last_check_ms"

    /** 自动检查间隔：6 小时。手动检查不受限制。 */
    private const val CHECK_INTERVAL_MS = 6 * 60 * 60 * 1000L

    private val checkInFlight = AtomicBoolean(false)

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
                    if (canInstallPackages(ctx)) {
                        startDownload(activity, dm, downloadUrl, tag)
                    } else {
                        showInstallPermissionDialog(activity)
                    }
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

    private fun startDownload(activity: Activity, dm: DownloadManager, apkUrl: String, tag: String) {
        val ctx = activity.applicationContext
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val previous = prefs.getString(KEY_DOWNLOAD_ID, null)?.toLongOrNull()
        previous?.let { dm.remove(it) }

        val request = DownloadManager.Request(Uri.parse(apkUrl)).apply {
            setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "app-lyw.apk")
            setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            setAllowedNetworkTypes(DownloadManager.Request.NETWORK_WIFI or DownloadManager.Request.NETWORK_MOBILE)
        }
        val id = dm.enqueue(request)
        prefs.edit().putString(KEY_DOWNLOAD_ID, id.toString()).apply()
        Toast.makeText(ctx, R.string.update_downloading, Toast.LENGTH_SHORT).show()

        val onResult = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                val downloadedId = intent?.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L) ?: -1L
                if (downloadedId != id) return

                // 0.7.0: 下载完成后再兜一次「安装未知应用」权限，避免用户中途撤销
                if (!canInstallPackages(ctx)) {
                    showInstallPermissionDialog(activity)
                    context?.unregisterReceiver(this)
                    return
                }

                // 触发安装: 公共 Downloads/app-lyw.apk 经 FileProvider 授予 URI 权限后交系统安装器
                val apkFile =
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                        ?.resolve("app-lyw.apk")
                val providerUri = apkFile?.let {
                    FileProvider.getUriForFile(ctx, "com.example.notifyledger.fileprovider", it)
                }
                if (providerUri != null) {
                    val install = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(providerUri, "application/vnd.android.package-archive")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    try {
                        ctx.startActivity(install.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    } catch (e: Exception) {
                        Log.w(TAG, "install intent failed: ${e.message}")
                        Toast.makeText(ctx, R.string.update_install_desc, Toast.LENGTH_LONG).show()
                    }
                } else {
                    Log.w(TAG, "install uri unavailable (apkFile=$apkFile)")
                }
                context?.unregisterReceiver(this)
            }
        }
        ContextCompat.registerReceiver(
            ctx,
            onResult,
            IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE),
            Context.RECEIVER_NOT_EXPORTED
        )
        Log.i(TAG, "update download started id=$id tag=$tag")
    }
}