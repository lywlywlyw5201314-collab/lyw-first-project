package com.example.notifyledger

import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.notifyledger.util.MonitorLog
import com.example.notifyledger.util.Updater

/**
 * 宿主: 只负责 Fragment 容器 + 底部 4 个页签 + 通知权限申请。
 *
 * 0.6.0(用户要求): 原「弹窗监控」小窗、自检/重连按钮、监控页签全部移除 ——
 * 但监听服务、常驻保活、回前台自愈仍在后台照常运行(删掉后台也能识别弹窗);
 * 自检与重连入口搬到 设置页 →「通知链路自检」, 弹窗记录在规则页查看(最近 8 条)。
 */
class MainActivity : AppCompatActivity() {

    companion object {
        const val TAG_BOOK = "book"
        const val TAG_BILL = "bill"
        const val TAG_RULES = "rules"
        const val TAG_STATS = "stats"
    }

    private lateinit var bookFragment: BookFragment
    private lateinit var billFragment: BillFragment
    private lateinit var rulesFragment: RulesFragment
    private lateinit var statsFragment: StatsFragment

    /** 服务广播: ENTRY_ADDED=入账成功(刷新各页签), MONITOR_UPDATED=服务连接状态变化(规则页状态行轻量刷新) */
    private val monitorFilter = IntentFilter().apply {
        addAction(NotificationLedgerService.ACTION_ENTRY_ADDED)
        addAction(NotificationLedgerService.ACTION_MONITOR_UPDATED)
    }
    private var monitorReceiver: BroadcastReceiver? = null

    override fun onStart() {
        super.onStart()
        if (monitorReceiver == null) {
            monitorReceiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    when (intent?.action) {
                        // 入账成功: 账单/规则/分析都是同源仓库, 全刷一遍等价局部刷新; 不弹"入账成功"toast(静默)
                        NotificationLedgerService.ACTION_ENTRY_ADDED -> refreshAll()
                        // 0.6.0: 监控小窗已移除, 只轻量刷新规则页顶部的服务状态行(不全量重建)
                        NotificationLedgerService.ACTION_MONITOR_UPDATED ->
                        rulesFragment.refreshServiceStatus()
                    }
                }
            }
            // targetSdk34: 隐式广播(仅带 action)必须用 RECEIVER_EXPORTED 才能被 context 注册的接收器收到;
            // 两个 action 均为本应用私有(触发后只刷新 UI 读本地数据), 被其他应用伪造无副作用。
            ContextCompat.registerReceiver(
                this, monitorReceiver, monitorFilter, Context.RECEIVER_EXPORTED
            )
        }
    }

    override fun onStop() {
        super.onStop()
        monitorReceiver?.let { unregisterReceiver(it) }
        monitorReceiver = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        if (savedInstanceState == null) {
            bookFragment = BookFragment()
            billFragment = BillFragment()
            rulesFragment = RulesFragment()
            statsFragment = StatsFragment()
            supportFragmentManager.beginTransaction()
                .add(R.id.fragmentContainer, bookFragment, TAG_BOOK)
                .add(R.id.fragmentContainer, billFragment, TAG_BILL)
                .add(R.id.fragmentContainer, rulesFragment, TAG_RULES)
                .add(R.id.fragmentContainer, statsFragment, TAG_STATS)
                .hide(bookFragment)
                .hide(billFragment)
                .hide(statsFragment)
                .commit()
        } else {
            bookFragment = supportFragmentManager.findFragmentByTag(TAG_BOOK) as BookFragment
            billFragment = supportFragmentManager.findFragmentByTag(TAG_BILL) as BillFragment
            rulesFragment = supportFragmentManager.findFragmentByTag(TAG_RULES) as RulesFragment
            statsFragment = supportFragmentManager.findFragmentByTag(TAG_STATS) as StatsFragment
        }

        // 导航(0.6.0: 只剩 4 个页签, 监控页签已删除)
        findViewById<Button>(R.id.tabBook).setOnClickListener { goPage(0) }
        findViewById<Button>(R.id.tabBill).setOnClickListener { goPage(1) }
        findViewById<Button>(R.id.tabRules).setOnClickListener { goPage(2) }
        findViewById<Button>(R.id.tabStats).setOnClickListener { goPage(3) }

        requestPostNotificationPermission()
        goPage(2)

        // 0.5.5: 打开 app 自愈 — 自动拉起后台保活前台服务, 让通知监听器进程常驻(修复 ROM 杀后台导致的「服务未启动/已断开」)
        KeepAliveService.ensureStarted(this)

        // 自动检查更新: 启动时静默比对 GitHub release, 发现新版弹窗"立即更新"(0.4.0 新增)
        Updater.autoCheck(this)
    }

    override fun onResume() {
        super.onResume()
        bookFragment.hostResume()
        refreshAll()
        ensureListenerAlive()
        // 0.7.0: 回前台也查一次更新(Updater 内部 6 小时节流, 不会频繁请求)
        Updater.autoCheck(this)
    }

    /**
     * 0.6.0: 回前台自愈(无界面)—— 已授权但监听未连接(未启动/已断开)时自动拉起常驻监控;
     * 常驻监控被用户关闭或未授权时静默跳过。自检/重连等操作入口在设置页。
     */
    private fun ensureListenerAlive() {
        if (MonitorLog.statusIsConnected(this)) return
        if (!KeepAliveService.isOn(this)) return
        if (!MonitorLog.isListenerGranted(this)) return
        KeepAliveService.ensureStarted(this)
    }

    /** 各页数据变更后统一刷新(替代原 MainActivity.reload()) */
    fun refreshAll() {
        billFragment.refresh()
        rulesFragment.refresh()
        statsFragment.refresh()
    }

    /** Tab 切换: show/hide 事务 + 底部按钮样式(原 MainActivity.goPage 逐行保留) */
    private fun goPage(index: Int) {
        val tx = supportFragmentManager.beginTransaction()
        when (index) {
            0 -> tx.show(bookFragment).hide(billFragment).hide(rulesFragment).hide(statsFragment)
            1 -> tx.show(billFragment).hide(bookFragment).hide(rulesFragment).hide(statsFragment)
            2 -> tx.show(rulesFragment).hide(bookFragment).hide(billFragment).hide(statsFragment)
            3 -> tx.show(statsFragment).hide(bookFragment).hide(billFragment).hide(rulesFragment)
        }
        tx.commit()

        val tabs = listOf(
            findViewById<Button>(R.id.tabBook),
            findViewById<Button>(R.id.tabBill),
            findViewById<Button>(R.id.tabRules),
            findViewById<Button>(R.id.tabStats)
        )
        val tabIcons = listOf(R.drawable.ic_tab_book, R.drawable.ic_tab_bill, R.drawable.ic_tab_rules, R.drawable.ic_tab_stats)
        tabs.forEachIndexed { i, btn ->
            btn.setAllCaps(false)
            btn.setTextColor(
                if (i == index) 0xFF236B55.toInt() else 0xFF929B94.toInt()
            )
            val icon = androidx.core.content.ContextCompat.getDrawable(this, tabIcons[i])
            if (icon != null) {
                val tint = if (i == index) 0xFF236B55.toInt() else 0xFF929B94.toInt()
                val filtered = androidx.core.graphics.drawable.DrawableCompat.wrap(icon)
                androidx.core.graphics.drawable.DrawableCompat.setTint(filtered, tint)
                btn.setCompoundDrawablesWithIntrinsicBounds(filtered, null, null, null)
                btn.compoundDrawablePadding = (6 * resources.displayMetrics.density).toInt()
            }
        }

        if (index == 1) refreshAll()
        if (index == 2) rulesFragment.refresh()
        if (index == 3) statsFragment.refresh()
    }

    private fun requestPostNotificationPermission() {
        if (android.os.Build.VERSION.SDK_INT < 33) return
        val granted = checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) return
        // 0.6.2: 只在首次安装问一次。被 ROM 限制授权时反复弹系统框没意义, 改为引导「解除限制」。
        val prefs = getSharedPreferences("firstrun", MODE_PRIVATE)
        if (!prefs.getBoolean("post_asked", false)) {
            prefs.edit().putBoolean("post_asked", true).apply()
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 100)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 100 &&
            !NotificationManagerCompat.from(this).areNotificationsEnabled()
        ) {
            showRestrictedNotificationDialog()
        }
    }

    /** 0.6.2: 国产 ROM 限制第三方安装包通知授权时的引导 */
    private fun showRestrictedNotificationDialog() {
        AlertDialog.Builder(this)
            .setTitle("通知授权被系统限制")
            .setMessage(
                "系统提示「已限制向此应用授权」, 直接授予会被拦住。请到: 设置 → 应用管理 → 神记账 → " +
                    "权限管理 → 右上角 ⋮ → 解除所有授权限制, 再回来授予。\n\n" +
                    "通知使用权(读弹窗自动记账)不受影响, 可以正常使用。"
            )
            .setPositiveButton("打开应用信息页") { _, _ ->
                startActivity(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:$packageName")
                    )
                )
            }
            .setNegativeButton("知道了", null)
            .show()
    }
}