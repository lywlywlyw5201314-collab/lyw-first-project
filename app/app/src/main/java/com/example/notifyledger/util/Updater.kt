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
import android.util.Log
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
 * 自动更新 (0.4.0)
 *
 * 设计:
 *  - 打开 app 时 [autoCheck] 在后台线程 GET GitHub 最新 release 的 tag_name, 与本地
 *    BuildConfig.VERSION_NAME 逐段 Int 比较 (0.4.0 > 0.3.0 > 0.2.0)。
 *  - 远端更新 且 该 tag 未在本机被"稍后"忽略 (prefs "updater" 的 "dismissed_tag") →
 *    弹 AlertDialog: 立即更新 / 稍后。
 *  - 立即更新: DownloadManager 下载 release 的 .apk asset 到公共 Downloads 目录;
 *    完成广播 ACTION_DOWNLOAD_COMPLETE 监听一次, 经 FileProvider(com.example.notifyledger.fileprovider)
 *    授予 URI 权限, ACTION_VIEW application/vnd.android.package-archive 交给系统安装器。
 *  - 稍后: 把该 tag 存入 dismissed_tag, 之后打开不再弹 (下次发布新 tag 时会再次提示)。
 *  - 网络失败 / 无 release / 已忽略: 静默, 不打扰用户。
 */
object Updater {

    private const val TAG = "NotifyLedgerUpdater"

    /**
     * 0.6.10: 修正更新源地址。
     * 之前误写成 `lywlywlyw5201314/collab`（该账号/仓库不存在，接口 404 → 永远检测不到更新）。
     * 真实仓库: https://github.com/lywlywlyw5201314-collab/lyw-first-project
     */
    private const val REPO = "lywlywlyw5201314-collab/lyw-first-project"
    private const val LATEST_URL = "https://api.github.com/repos/$REPO/releases/latest"
    private const val PREFS = "updater"
    private const val KEY_DISMISSED = "dismissed_tag"
    private const val KEY_DOWNLOAD_ID = "download_id"

    private val checkInFlight = AtomicBoolean(false)

    /** 启动时调用: 一次进程生命周期只检查一次 (防 onCreate 重入)。 */
    fun autoCheck(activity: Activity) {
        if (!checkInFlight.compareAndSet(false, true)) return
        val ctx = activity.applicationContext
        Thread {
            try {
                val tag = fetchLatestTag()
                if (tag != null && isNewer(tag, BuildConfig.VERSION_NAME)) {
                    val dismissed = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                        .getString(KEY_DISMISSED, null)
                    if (dismissed != tag) {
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
                json.optString("tag_name").ifEmpty { null }?.trimStart('v', 'V')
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

    private fun showDialog(activity: Activity, tag: String, body: String) {
        val ctx = activity.applicationContext
        val dm = ctx.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val downloadUrl = fetchDownloadUrl(tag)
        if (downloadUrl.isNullOrEmpty()) {
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                AlertDialog.Builder(activity)
                    .setTitle(activity.getString(R.string.update_new_version, "v$tag"))
                    .setMessage(activity.getString(R.string.update_no_release))
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
            }
            return
        }

        activity.runOnUiThread {
            if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
            AlertDialog.Builder(activity)
                .setTitle(activity.getString(R.string.update_new_version, "v$tag"))
                .setMessage(if (body.isBlank()) null else body)
                .setPositiveButton(R.string.update_btn_now) { _, _ ->
                    startDownload(activity, dm, downloadUrl, tag)
                }
                .setNegativeButton(R.string.update_btn_later) { _, _ ->
                    ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                        .edit().putString(KEY_DISMISSED, tag).apply()
                }
                .setCancelable(false)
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

        val onResult = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                val downloadedId = intent?.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L) ?: -1L
                if (downloadedId != id) return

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
                    ctx.startActivity(install)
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
