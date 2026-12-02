package com.example.notifyledger

import android.app.AlertDialog
import android.content.Intent
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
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
import com.example.notifyledger.util.MonitorLog
import com.example.notifyledger.util.SelfTestFlag
import com.example.notifyledger.util.SetupState
import com.example.notifyledger.util.Updater

/**
 * 设置页(分析页右上角齿轮进入)。0.6.0 按用户要求重排并补全「每个功能干什么」的说明:
 * ⓪ 一键设置(0.6.1): 第 1 步直达系统「通知使用权」页, 第 2 步回来一键自检 —— 新手不用自己找菜单
 * ① 使用方法: 3 步上手(授权 → 收弹窗自动记账 → 规则页改类型)
 * ② 授权与权限: 通知使用权(读弹窗) / 发通知权限(自检+常驻通知)
 * ③ 后台稳定: 电池优化豁免 / 常驻监控(删后台仍识别, 可关)
 * ④ 自检与排查: 通知链路自检(原首页监控小窗的自检/开-关自检/重连, 0.6.0 搬到这里)
 *    + 「已连接但自检不通过」排查卡 + 微信弹窗收不到 5 项排查
 * ⑤ 诊断: 最近判定留痕 + 解析与判定自检(内置 20 条样例 + 样例判定链, 纯本地)
 * ⑥ 关于: 版本号 + 检查更新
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
    // 0.6.2: 通知授权被 ROM 限制时的引导(「解除所有授权限制」快捷入口)
    private lateinit var cardPostRestrict: LinearLayout
    private lateinit var btnOpenAppInfo: Button
    private lateinit var btnOpenVendorPerm: Button
    private lateinit var btnOpenAppList: Button
    // 0.6.0: 通知链路自检(从首页监控小窗搬迁) — 状态行/结果行/自检/开关自检/重连
    private lateinit var tvSelfTestStatus: TextView
    private lateinit var tvSelfTestResult: TextView
    private lateinit var btnSelfTest: Button
    private lateinit var btnSelfTestToggle: Button
    private lateinit var btnReconnect: Button
    // 0.6.1: 一键设置(新手引导) — 直达系统通知使用权页 + 回来自检
    private lateinit var tvQuickStatus: TextView
    private lateinit var btnQuickGrant: Button
    private lateinit var btnQuickSelfTest: Button
    private var quickGrantPending = false
    // 0.7.6: 精简设置页 — 新手引导完成后收起, 排查清单/诊断默认折叠
    private lateinit var sectionOnboarding: LinearLayout
    private lateinit var tvShowOnboarding: TextView
    private lateinit var btnHideOnboarding: TextView
    private lateinit var tvToggleTrouble: TextView
    private lateinit var sectionTrouble: LinearLayout
    private lateinit var tvToggleDiag: TextView
    private lateinit var sectionDiag: LinearLayout
    /** 本次进入设置页时用户手点了「重新查看引导」 — 期间不被自动收起 */
    private var onboardingForcedOpen = false
    private val selfTestHandler = Handler(Looper.getMainLooper())
    private var selfTestPending = false
    private var selfTestBaseline: Set<String> = emptySet()
    private var selfTestRetries = 0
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
        tvSelfTestStatus = findViewById(R.id.tvSelfTestStatus)
        tvSelfTestResult = findViewById(R.id.tvSelfTestResult)
        btnSelfTest = findViewById(R.id.btnSelfTest)
        btnSelfTestToggle = findViewById(R.id.btnSelfTestToggle)
        btnReconnect = findViewById(R.id.btnReconnect)
        tvQuickStatus = findViewById(R.id.tvQuickStatus)
        btnQuickGrant = findViewById(R.id.btnQuickGrant)
        btnQuickSelfTest = findViewById(R.id.btnQuickSelfTest)
        sectionOnboarding = findViewById(R.id.sectionOnboarding)
        tvShowOnboarding = findViewById(R.id.tvShowOnboarding)
        btnHideOnboarding = findViewById(R.id.btnHideOnboarding)
        tvToggleTrouble = findViewById(R.id.tvToggleTrouble)
        sectionTrouble = findViewById(R.id.sectionTrouble)
        tvToggleDiag = findViewById(R.id.tvToggleDiag)
        sectionDiag = findViewById(R.id.sectionDiag)
        cardPostRestrict = findViewById(R.id.cardPostRestrict)
        btnOpenAppInfo = findViewById(R.id.btnOpenAppInfo)
        btnOpenVendorPerm = findViewById(R.id.btnOpenVendorPerm)
        btnOpenAppList = findViewById(R.id.btnOpenAppList)
        btnOpenAppInfo.setOnClickListener { openAppDetails() }
        btnOpenVendorPerm.setOnClickListener { openPermissionManager() }
        btnOpenAppList.setOnClickListener { openAppManagement() }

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
            tvDiagResult.visibility = View.VISIBLE
        }
        refreshDiag()
        findViewById<Button>(R.id.btnGrantPost).setOnClickListener {
            if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED
            ) {
                requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 101)
            } else if (!NotificationManagerCompat.from(this).areNotificationsEnabled()) {
                // 0.6.2: 权限已给但系统仍限制通知 —— 弹引导, 不再"点了没反应"
                showRestrictedNotificationDialog()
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

        // 0.6.0: 通知链路自检 — 自检 / 开-关自检 / 重连
        btnSelfTest.setOnClickListener { runMonitorSelfTest() }
        btnSelfTestToggle.setOnClickListener {
            SelfTestFlag.setOn(this, !SelfTestFlag.isOn(this))
            refreshSelfTestToggle()
            if (SelfTestFlag.isOn(this)) {
                showSelfTestResult("自检已开启 — 点「自检」开始测试。", R.color.text_secondary)
            } else {
                showSelfTestResult(
                    "自检已关闭 — 点「开自检」恢复。关闭自检不影响弹窗识别与自动记账, 只是不再执行这个测试。",
                    R.color.text_secondary
                )
            }
        }
        btnReconnect.setOnClickListener { reconnectListener() }

        // 0.6.1: 一键设置 — ① 直达系统「通知使用权」页; ② 回来一键自检
        btnQuickGrant.setOnClickListener {
            quickGrantPending = true
            tvQuickStatus.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
            tvQuickStatus.text = "已打开系统设置 —— 找到「神记账」, 把右侧「通知使用权」开关打开; 返回本页后点「② 已开启, 点这里自检」。"
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        btnQuickSelfTest.setOnClickListener {
            if (!MonitorLog.isListenerGranted(this)) {
                tvQuickStatus.setTextColor(ContextCompat.getColor(this, R.color.danger_color))
                tvQuickStatus.text = "通知使用权还没开启 —— 先点上方「① 去开启通知使用权」, 打开开关后再回来点这里。"
                Toast.makeText(this, "还没开启通知使用权, 先点第 1 步", Toast.LENGTH_LONG).show()
            } else {
                tvQuickStatus.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
                tvQuickStatus.text = "正在自检 —— 已滚动到下方「通知链路自检」, 6 秒内显示结果。"
                scrollToSelfTestCard()
                runMonitorSelfTest()
            }
        }

        // 0.7.6: 精简设置页 — 引导一键收起/重新查看, 排查清单与诊断默认折叠
        btnHideOnboarding.setOnClickListener {
            SetupState.setDone(this, true)
            onboardingForcedOpen = false
            applyCompactLayout()
            Toast.makeText(this, "已收起新手引导 —— 需要时点「重新查看」即可", Toast.LENGTH_SHORT).show()
        }
        tvShowOnboarding.setOnClickListener {
            onboardingForcedOpen = true
            applyCompactLayout()
            findViewById<android.widget.ScrollView>(R.id.settingsScroll).smoothScrollTo(0, 0)
        }
        tvToggleTrouble.setOnClickListener {
            val show = sectionTrouble.visibility != View.VISIBLE
            sectionTrouble.visibility = if (show) View.VISIBLE else View.GONE
            tvToggleTrouble.text = if (show) "收起排查清单 ▴" else "遇到问题? 查看排查清单 ▸"
        }
        tvToggleDiag.setOnClickListener {
            val show = sectionDiag.visibility != View.VISIBLE
            sectionDiag.visibility = if (show) View.VISIBLE else View.GONE
            tvToggleDiag.text = if (show) "收起高级诊断 ▴" else "高级诊断(本地自检) ▸"
        }
        // 本版首次打开: 从旧版升级上来的用户(通知使用权已开)视为引导已完成, 不再显示教程
        if (!SetupState.isChecked(this)) {
            if (MonitorLog.isListenerGranted(this)) SetupState.setDone(this, true)
            SetupState.markChecked(this)
        }

        refreshSelfTestToggle()
        refreshVersion()
        refreshStatus()
        refreshBatteryStatus()
        refreshKeepAlive()
        refreshSelfTestStatus()
        refreshQuickStatus()
        applyCompactLayout()
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
        refreshBatteryStatus()
        refreshKeepAlive()
        refreshSelfTestStatus()
        refreshQuickStatus()
        applyCompactLayout()
    }

    override fun onDestroy() {
        selfTestHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    /* ================= 0.6.1: 一键设置(新手引导) ================= */

    /**
     * 0.7.6: 设置页精简 —— 引导已完成(自检通过/用户隐藏/升级用户)后收起「新手引导 + 使用方法」两节,
     * 只在页面上留一行「新手引导已收起 · 点这里重新查看」, 避免教程长期占位置。
     */
    private fun applyCompactLayout() {
        val showOnboarding = !SetupState.isDone(this) || onboardingForcedOpen
        sectionOnboarding.visibility = if (showOnboarding) View.VISIBLE else View.GONE
        tvShowOnboarding.visibility = if (showOnboarding) View.GONE else View.VISIBLE
    }

    /** 一键设置卡状态: 未授权=红字提示第 1 步; 已授权=绿字「第 1 步完成」并提示第 2 步 */
    private fun refreshQuickStatus() {
        val granted = MonitorLog.isListenerGranted(this)
        tvQuickStatus.text = if (granted) {
            "✓ 第 1 步已完成: 通知使用权已开启 —— 点下方「② 已开启, 点这里自检」验证链路。"
        } else {
            "① 还没开启通知使用权 —— 点下方蓝色按钮直达系统页, 找到「神记账」打开开关。"
        }
        tvQuickStatus.setTextColor(
            ContextCompat.getColor(this, if (granted) R.color.accent_primary else R.color.danger_color)
        )
        btnQuickGrant.text = if (granted) "① 重新打开系统通知使用权页"
        else "① 去开启通知使用权(直达系统页)"
        // 从系统页返回后第一次看到已授权: 明确提示下一步
        if (quickGrantPending && granted) {
            quickGrantPending = false
            Toast.makeText(this, "已检测到通知使用权已开启 — 点「② 已开启, 点这里自检」继续", Toast.LENGTH_LONG).show()
        }
    }

    /** 滚到下方「通知链路自检」卡, 让一键自检的结果就在眼前 */
    private fun scrollToSelfTestCard() {
        val sv = findViewById<android.widget.ScrollView>(R.id.settingsScroll)
        var y = 0
        var v: View? = tvSelfTestStatus
        while (v != null && v.id != R.id.settingsScroll) {
            y += v.top
            v = v.parent as? View
        }
        sv.post {
            sv.smoothScrollTo(0, (y - (24 * resources.displayMetrics.density).toInt()).coerceAtLeast(0))
        }
    }

    /* ================= 0.6.0: 通知链路自检(原首页监控小窗搬迁) ================= */

    /** 自检卡的状态行: 与规则页/后台同源 MonitorLog.status(已连接/已断开/服务未启动/未授权) */
    private fun refreshSelfTestStatus() {
        tvSelfTestStatus.text = "监听服务: " + MonitorLog.statusLine(this)
        tvSelfTestStatus.setTextColor(ContextCompat.getColor(
            this,
            if (MonitorLog.statusIsConnected(this)) R.color.accent_primary else R.color.danger_color
        ))
    }

    private fun showSelfTestResult(text: String, colorRes: Int) {
        tvSelfTestResult.visibility = View.VISIBLE
        tvSelfTestResult.setTextColor(ContextCompat.getColor(this, colorRes))
        tvSelfTestResult.text = text
    }

    /**
     * 自检: 应用自己发一条测试通知(不入账), 看监听服务能否捕获它。
     * 结果: ✓ 已捕获 = 弹窗链路正常; ✗ 未捕获 = 自动重试最多 3 轮, 仍失败给出处理步骤。
     */
    private fun runMonitorSelfTest() {
        if (selfTestPending) return
        refreshSelfTestStatus()
        if (!SelfTestFlag.isOn(this)) {
            showSelfTestResult("自检已关闭 — 点「开自检」恢复后再自检。", R.color.danger_color)
            return
        }
        if (!MonitorLog.isListenerGranted(this)) {
            showSelfTestResult(
                "通知使用权未开启 — 先点上方「去授权」开启本应用, 否则收不到任何弹窗, 自检也无法通过。",
                R.color.danger_color
            )
            return
        }
        selfTestRetries = 0
        if (!MonitorLog.statusIsConnected(this)) {
            if (!KeepAliveService.isOn(this)) {
                showSelfTestResult(
                    "监听未连接, 且「常驻监控」已关闭 — 先到上方开启常驻监控, 再点自检/重连。",
                    R.color.danger_color
                )
                return
            }
            KeepAliveService.ensureStarted(this)
            showSelfTestResult("监听未连接(可能删后台影响): 正在重连常驻监控, 3.5 秒后自动发自检…", R.color.text_secondary)
            selfTestHandler.removeCallbacks(selfTestReconnectTask)
            selfTestHandler.postDelayed(selfTestReconnectTask, 3500)
            return
        }
        postSelfTestNotification()
    }

    /** 自检主体: 记基线 → 发测试通知 → 3 秒后判定(基线防重复点自检时旧条目误判) */
    private fun postSelfTestNotification() {
        selfTestBaseline = MonitorLog.list(this)
            .filter { it.pkg == packageName && it.raw.contains("链路测试") }
            .map { it.id }
            .toSet()
        TestHelper.postTestNotification(
            this,
            "神记账自检",
            "链路测试: 本条由应用自己发出。监听服务若捕获它, 说明通知监听链路正常(此条不入账)。"
        )
        showSelfTestResult(
            if (selfTestRetries == 0) "自检中: 已发出测试通知, 正在等待监听服务捕获(3 秒)…"
            else "自检未捕获, 正在自动重试(第 $selfTestRetries/3 轮)…",
            R.color.text_secondary
        )
        selfTestPending = true
        selfTestHandler.removeCallbacks(selfTestChecker)
        selfTestHandler.postDelayed(selfTestChecker, 3000)
    }

    /** 删后台后点自检 → 重连 3.5s 到点: 已连接则自动发自检, 仍未连接则红字引导 */
    private val selfTestReconnectTask: Runnable = Runnable {
        refreshSelfTestStatus()
        if (MonitorLog.statusIsConnected(this)) {
            postSelfTestNotification()
        } else {
            showSelfTestResult(
                "自动重连后监听仍未连接 — 点「重连」, 或到下方排查卡把系统「通知使用权」里本应用开关关一次再开一次后自检。",
                R.color.danger_color
            )
        }
    }

    /** 3 秒判定: 是否出现基线之外的新「链路测试」条目; 未捕获自动重试, 最多 3 轮 */
    private val selfTestChecker: Runnable = Runnable {
        selfTestPending = false
        refreshSelfTestStatus()
        val fresh = MonitorLog.list(this)
            .any { it.pkg == packageName && it.raw.contains("链路测试") && it.id !in selfTestBaseline }
        when {
            fresh -> {
                showSelfTestResult(
                    "自检 ✓ 通过: 测试通知已被监听服务捕获 —— 弹窗链路正常, 真实支付弹窗会被自动识别并记账。",
                    R.color.accent_primary
                )
                // 0.7.6: 链路已验证 = 引导完成, 自动收起教程(用户反馈: 更新后教程不该继续占位置)
                if (!SetupState.isDone(this)) {
                    SetupState.setDone(this, true)
                    applyCompactLayout()
                }
            }
            selfTestRetries < 3 -> {
                selfTestRetries++
                postSelfTestNotification()
            }
            else -> showSelfTestResult(
                "自检 ✗ 未捕获(已自动重试 3 轮): 监听链路断了, 按顺序处理: " +
                    "① 点「重连」; ② 到下方排查卡把系统「通知使用权」里本应用开关关一次再开一次(强制重绑); " +
                    "③ 确认「常驻监控」已开启、发通知权限已授予。",
                R.color.danger_color
            )
        }
    }

    /** 刷新「开/关 自检」按钮文字(开=「关自检」/ 关=「开自检」) */
    private fun refreshSelfTestToggle() {
        btnSelfTestToggle.text = if (SelfTestFlag.isOn(this)) "关自检" else "开自检"
    }

    /** 一键重连: 未授权→系统设置页; 已授权→拉保活服务, 4 秒复查, 仍未连自动打开「通知使用权」页 */
    private fun reconnectListener() {
        refreshSelfTestStatus()
        if (!MonitorLog.isListenerGranted(this)) {
            Toast.makeText(this, "通知使用权未开启, 正在打开系统设置…", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            return
        }
        if (!KeepAliveService.isOn(this)) {
            showSelfTestResult(
                "常驻监控已关闭 — 先到上方「常驻监控」卡开启, 再点重连(选择权在你, 关闭服务后删后台不再识别弹窗)。",
                R.color.danger_color
            )
            return
        }
        KeepAliveService.ensureStarted(this)
        showSelfTestResult("重连中: 已拉起常驻监控服务, 等待系统重新绑定监听(4 秒)…", R.color.text_secondary)
        selfTestHandler.removeCallbacks(selfReconnectTask)
        selfTestHandler.postDelayed(selfReconnectTask, 4000)
    }

    /** 重连复查(4 秒后) — 已连 → 绿色成功; 仍未连 → 红色指引 + 自动打开「通知使用权」页 */
    private val selfReconnectTask: Runnable = Runnable {
        refreshSelfTestStatus()
        if (MonitorLog.statusIsConnected(this)) {
            showSelfTestResult("重连 ✓ 通过: 通知监听器已连接, 弹窗将自动捕获。", R.color.accent_primary)
        } else {
            showSelfTestResult(
                "仍未连接: 正在打开系统「通知使用权」页 —— 把本应用开关关一次再开一次(强制重绑), 回来后点「自检」。",
                R.color.danger_color
            )
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
    }

    /* ================= 授权 / 后台 / 版本 / 诊断 ================= */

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
        // 0.6.2: 国产 ROM 会整体限制第三方安装包的通知授权 — 此时权限即使给了也发不出通知
        val notifEnabled = NotificationManagerCompat.from(this).areNotificationsEnabled()
        cardPostRestrict.visibility = if (notifEnabled) View.GONE else View.VISIBLE
        tvPostStatus.text = when {
            granted && notifEnabled -> "已授予 ✓"
            !granted -> "未授予 ✗(点下方按钮授权; 被系统拦住就按下方说明解除)"
            else -> "被系统限制 ✗(按下方两步解除)"
        }
        tvPostStatus.setTextColor(
            ContextCompat.getColor(
                this,
                if (granted && notifEnabled) R.color.accent_primary else R.color.danger_color
            )
        )
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 101) {
            refreshStatus()
            if (!NotificationManagerCompat.from(this).areNotificationsEnabled()) {
                showRestrictedNotificationDialog()
            }
        }
    }

    /** 0.6.2: 打开本应用信息页 — ROM 的「解除所有授权限制」从这里进 */
    private fun openAppDetails() {
        startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
        )
    }

    /** 0.6.2: 尝试直达各 ROM 的权限管理页; 找不到就回退应用信息页并给步骤提示 */
    private fun openPermissionManager() {
        val candidates = listOf(
            ComponentName("com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity"),
            ComponentName("com.miui.securitycenter", "com.miui.permcenter.permissions.AppPermissionsEditorActivity"),
            ComponentName("com.huawei.systemmanager", "com.huawei.permissionmanager.ui.MainActivity"),
            ComponentName("com.hihonor.systemmanager", "com.hihonor.permissionmanager.ui.MainActivity"),
            ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.PermissionManagerActivity"),
            ComponentName("com.oppo.safe", "com.oppo.safe.permission.PermissionSettingsActivity"),
            ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.PurviewTabActivity")
        )
        for (cn in candidates) {
            val intent = Intent().setComponent(cn)
                .putExtra("extra_pkgname", packageName)
                .putExtra("pkg_name", packageName)
                .putExtra("package_name", packageName)
            if (packageManager.resolveActivity(intent, 0) != null) {
                try {
                    startActivity(intent)
                    return
                } catch (e: Exception) {
                    // 继续尝试下一个
                }
            }
        }
        Toast.makeText(
            this,
            "本机没有可直达的权限管理页, 已打开应用信息页 —— 点「权限」, 右上角 ⋮ 可解除限制。",
            Toast.LENGTH_LONG
        ).show()
        openAppDetails()
    }

    /** 0.6.3: 直达「应用管理」应用列表 — 用户路径的起点(应用管理 → 神记账 → 权限管理 → 右上角 ⋮) */
    private fun openAppManagement() {
        val intent = Intent(Settings.ACTION_APPLICATION_SETTINGS)
        if (packageManager.resolveActivity(intent, 0) == null) {
            Toast.makeText(this, "本机没有独立的应用管理页, 已打开应用信息页。", Toast.LENGTH_LONG).show()
            openAppDetails()
            return
        }
        try {
            startActivity(intent)
            Toast.makeText(this, "在列表里找到「神记账」→ 权限管理 → 右上角 ⋮ → 解除所有授权限制", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            openAppDetails()
        }
    }

    /** 0.6.2: 系统限制通知授权时的引导弹窗 */
    private fun showRestrictedNotificationDialog() {
        AlertDialog.Builder(this)
            .setTitle("通知授权被系统限制")
            .setMessage(
                "系统提示「已限制向此应用授权」。请到: 设置 → 应用管理 → 神记账 → 权限管理 → " +
                    "右上角 ⋮ → 解除所有授权限制, 再回来授予发通知权限。\n\n" +
                    "说明: 只影响常驻通知与自检的测试通知, 不影响通知使用权和自动记账。"
            )
            .setPositiveButton("打开应用信息页") { _, _ -> openAppDetails() }
            .setNegativeButton("知道了", null)
            .show()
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

    /** 解析与判定自检(纯本地, 不依赖系统权限): 20 条解析样例 + 样例判定链 + 监听权限检查 */
    private fun runSelfCheck() {
        if (diagRunning) return
        diagRunning = true
        tvDiagResult.visibility = View.VISIBLE
        tvDiagResult.setText(R.string.diag_running)
        Thread {
            val sb = StringBuilder()
            // ① 解析器自检(20 条样例, 含纯数字/零元应丢弃, 带动词数字应入账)
            try {
                val st = PayNotifyParser.selfTest()
                val failed = st.filter { !it.ok }
                sb.append("解析器: ")
                if (failed.isEmpty()) sb.append("${st.size}/${st.size} 通过 ✓\n")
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
                tvDiagResult.visibility = View.VISIBLE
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
        tvUpdateResult.visibility = View.VISIBLE
        // 0.7.0: 统一走 Updater.checkNow —— 与启动自动检查同一套仓库地址与比较逻辑,
        // 并忽略「稍后」记录(用户主动检查时应看到结果/弹窗)。
        Updater.checkNow(this) { msg ->
            checking = false
            tvUpdateResult.visibility = View.VISIBLE
            tvUpdateResult.text = msg
            val ok = msg.startsWith("已是最新") || msg.startsWith("发现新版本")
            tvUpdateResult.setTextColor(
                ContextCompat.getColor(this, if (ok) R.color.accent_primary else R.color.text_secondary)
            )
        }
    }
}