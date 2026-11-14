package com.example.notifyledger

import android.content.Intent
import android.content.ActivityNotFoundException
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.notifyledger.judge.JudgeChain
import com.example.notifyledger.judge.RuleJudge
import com.example.notifyledger.judge.Verdict
import com.example.notifyledger.parser.PayNotifyParser
import com.example.notifyledger.util.DiagLog

/**
 * 设置页(分析页右上角齿轮进入):
 * ① 授权区: 通知使用权(读通知) 状态+去授权; POST_NOTIFICATIONS(发通知) 状态+授予
 * ② 关于区: 当前版本号 + 检查是否最新版(GitHub releases/latest 的 tag_name 与本地 versionName 比较)
 * ③ 诊断区: 最近判定留痕(不含原文) + 一键自检(解析器自测 + 样例判定链)
 */
class SettingsActivity : AppCompatActivity() {

    private lateinit var tvNotifyStatus: TextView
    private lateinit var tvPostStatus: TextView
    private lateinit var tvVersion: TextView
    private lateinit var tvUpdateResult: TextView
    private lateinit var tvDiagList: TextView
    private lateinit var tvDiagResult: TextView
    // 0.5.4: 电池优化豁免状态 + 申请按钮
    private lateinit var tvBatteryStatus: TextView
    private lateinit var btnBatteryOpt: Button
    // 0.5.5: 后台保活卡
    private lateinit var tvKeepAliveStatus: TextView
    private lateinit var btnKeepAliveToggle: Button
    private var checking = false
    private var diagRunning = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        tvNotifyStatus = findViewById(R.id.tvNotifyStatus)
        tvPostStatus = findViewById(R.id.tvPostStatus)
        tvVersion = findViewById(R.id.tvVersion)
        tvUpdateResult = findViewById(R.id.tvUpdateResult)
        tvDiagList = findViewById(R.id.tvDiagList)
        tvDiagResult = findViewById(R.id.tvDiagResult)
        tvBatteryStatus = findViewById(R.id.tvBatteryStatus)
        btnBatteryOpt = findViewById(R.id.btnBatteryOpt)
        tvKeepAliveStatus = findViewById(R.id.tvKeepAliveStatus)
        btnKeepAliveToggle = findViewById(R.id.btnKeepAliveToggle)

        findViewById<Button>(R.id.btnOpenListener).setOnClickListener {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        // 0.5.8: 排查卡「一键打开系统通知使用权页」按钮 — 自检未捕获时的快捷入口
        findViewById<Button>(R.id.btnOpenListenerSettings).setOnClickListener {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        findViewById<Button>(R.id.btnDiagnose).setOnClickListener { runSelfCheck() }
        findViewById<Button>(R.id.btnDiagClear).setOnClickListener {
            DiagLog.clear(this)
            refreshDiag()
            tvDiagResult.setText(R.string.diag_cleared)
            tvDiagResult.visibility = android.view.View.VISIBLE
        }
        refreshDiag()
        findViewById<Button>(R.id.btnGrantPost).setOnClickListener {
            if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED
            ) {
                requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 101)
            }
        }
        findViewById<Button>(R.id.btnCheckUpdate).setOnClickListener { checkUpdate() }

        // 0.5.4: 电池优化豁免
        findViewById<Button>(R.id.btnBatteryOpt).setOnClickListener {
            try {
                startActivity(
                    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                        .setData(Uri.parse("package:$packageName"))
                )
            } catch (e: ActivityNotFoundException) {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
            refreshBatteryStatus()
        }

        // 0.5.5: 后台保活开关 — 开=拉起保活 FGS(需通知使用权已授), 关=停止并移除常驻通知
        btnKeepAliveToggle.setOnClickListener {
            KeepAliveService.setEnabled(this, !KeepAliveService.isOn(this))
            refreshKeepAlive()
        }
        refreshKeepAlive()

        refreshVersion()
        refreshStatus()
        refreshBatteryStatus()
        refreshKeepAlive()
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
        refreshBatteryStatus()
        refreshKeepAlive()
    }

    /** 0.5.5: 后台保活卡状态刷新; 0.5.6: 语义改为「常驻监控」— 开=删后台仍在, 关=自动断开服务 */
    private fun refreshKeepAlive() {
        val on = KeepAliveService.isOn(this)
        val running = KeepAliveService.isRunning(this)
        tvKeepAliveStatus.text = if (on) {
            if (running) "✓ 常驻监控已开启 — :monitor 进程常驻(删掉本应用后台, 弹窗仍被识别、支付自动入账)"
            else "⚠ 常驻监控已开启但 :monitor 进程未运行 — 点下方按钮或重开 app 自愈"
        } else {
            "✗ 常驻监控已关闭 — 监控服务已自动断开, 删后台后弹窗不再被识别"
        }
        tvKeepAliveStatus.setTextColor(
            ContextCompat.getColor(this, if (on && running) R.color.accent_primary else R.color.danger_color)
        )
        btnKeepAliveToggle.text = if (on) "关闭 监控服务(自动断开)" else "开启 常驻监控"
    }

    private fun refreshBatteryStatus() {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        val exempt = pm.isIgnoringBatteryOptimizations(packageName)
        tvBatteryStatus.text = if (exempt) {
            "电池优化已豁免 ✓(后台服务不会被系统杀掉)"
        } else {
            "电池优化未豁免 ✗(后台时系统可能杀掉监听服务 → 微信弹窗收不到)"
        }
        tvBatteryStatus.setTextColor(
            ContextCompat.getColor(this, if (exempt) R.color.accent_primary else R.color.danger_color)
        )
    }

    private fun refreshStatus() {
        val listenerOn = NotificationManagerCompat.getEnabledListenerPackages(this)
            .contains(packageName)
        tvNotifyStatus.text = if (listenerOn) "已启用 ✓" else "未启用 ✗"
        tvNotifyStatus.setTextColor(
            ContextCompat.getColor(this, if (listenerOn) R.color.accent_primary else R.color.danger_color)
        )
        val granted = Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        tvPostStatus.text = if (granted) "已授予 ✓" else "未授予 ✗"
        tvPostStatus.setTextColor(
            ContextCompat.getColor(this, if (granted) R.color.accent_primary else R.color.danger_color)
        )
    }

    private fun refreshVersion() {
        val info = runCatching {
            packageManager.getPackageInfo(packageName, 0)
        }.getOrNull()
        tvVersion.text = info?.let { "v${it.versionName} (${it.versionCode})" } ?: "未知"
    }

    private fun refreshDiag() {
        val lines = DiagLog.recent(this)
        tvDiagList.text = if (lines.isEmpty()) {
            getString(R.string.diag_empty)
        } else {
            lines.joinToString("\n") { it.replace("|", " / ") }
        }
    }

    private fun runSelfCheck() {
        if (diagRunning) return
        diagRunning = true
        tvDiagResult.visibility = android.view.View.VISIBLE
        tvDiagResult.setText(R.string.diag_running)
        Thread {
            val sb = StringBuilder()
            // ① 解析器自检(10 条标准样例)
            try {
                val st = PayNotifyParser.selfTest()
                val failed = st.filter { !it.ok }
                sb.append("解析器: ")
                if (failed.isEmpty()) sb.append("10/10 通过 ✓\n")
                else sb.append("${st.size - failed.size}/${st.size} 通过 ✗ ${failed.joinToString("; ") { it.name }}\n")
            } catch (e: Exception) {
                sb.append("解析器自检异常: ${e.message}\n")
            }
            // ② 样例判定链: 模拟一条支付弹窗
            try {
                val chain = JudgeChain(listOf(RuleJudge { emptyList() }))
                val v = chain.judge("微信支付 支付成功 ¥23.50 XX便利店 12:47", "微信", emptyList())
                sb.append("样例判定: ")
                when (v) {
                    is Verdict.Keep -> sb.append("入账 ${v.entry.amount} ${v.entry.merchant} ✓\n")
                    else -> sb.append("未入账 ✗ (判定=${v::class.simpleName})\n")
                }
            } catch (e: Exception) {
                sb.append("样例判定异常: ${e.message}\n")
            }
            // ③ 监听权限
            val listenerOn = NotificationManagerCompat.getEnabledListenerPackages(this)
                .contains(packageName)
            sb.append("通知监听: ")
            sb.append(if (listenerOn) "已启用 ✓\n" else "未启用 ✗(点「去授权」开启, 否则无法自动记账)\n")

            val ok = sb.contains("✗")
            runOnUiThread {
                diagRunning = false
                tvDiagResult.visibility = android.view.View.VISIBLE
                tvDiagResult.text = sb.toString().trimEnd('\n')
                tvDiagResult.setTextColor(
                    ContextCompat.getColor(this, if (ok) R.color.danger_color else R.color.accent_primary)
                )
            }
        }.start()
    }

    private fun checkUpdate() {
        if (checking) return
        checking = true
        tvUpdateResult.text = "正在检查最新版本…"
        tvUpdateResult.visibility = android.view.View.VISIBLE
        val localName = runCatching {
            packageManager.getPackageInfo(packageName, 0).versionName
        }.getOrDefault("")
        Thread {
            val result = runCatching {
                val conn = java.net.URL("https://api.github.com/repos/lywlywlyw5201314/collab/releases/latest")
                    .openConnection() as java.net.HttpURLConnection
                conn.connectTimeout = 10000
                conn.readTimeout = 15000
                val body = if (conn.responseCode == 200)
                    conn.inputStream.bufferedReader().readText() else ""
                // 极简 JSON 取 tag_name: "tag_name" : "v0.3.0"(不引入 JSON 库)
                val rawTag = Regex("\"tag_name\"\\s*:\\s*\"([^\"]+)\"").find(body)?.groupValues?.get(1)
                val tag = rawTag?.trimStart('v')?.ifEmpty { null }
                if (tag.isNullOrBlank()) null else tag
            }.getOrElse { null }
            runOnUiThread {
                checking = false
                tvUpdateResult.visibility = android.view.View.VISIBLE
                tvUpdateResult.text = when {
                    result == null -> "检查失败: 无网络或暂无可获取的版本"
                    result == localName -> "已是最新版本 v$localName"
                    else -> "发现新版本 v$result, 请在 GitHub releases 下载后覆盖安装"
                }
            }
        }.start()
    }
}
