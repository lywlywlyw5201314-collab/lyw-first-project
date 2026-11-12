package com.example.notifyledger

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.notifyledger.util.MonitorLog
import com.example.notifyledger.util.Updater

/**
 * 宿主(评审 §2.6): 只负责 Fragment 容器 + 底部 Tab 导航 + 通知权限申请。
 * 各页签的界面与逻辑已拆入 [BookFragment] / [BillFragment] / [RulesFragment] / [StatsFragment]
 * 及各自 ViewModel, 数据经应用级 [com.example.notifyledger.judge.JudgeProvider] 共享。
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

    // 0.5.0 测试版 弹窗监控小窗
    private lateinit var monitorPanel: View
    private lateinit var monitorRv: RecyclerView
    private lateinit var monitorEmpty: TextView
    private lateinit var monitorCount: TextView
    private lateinit var monitorClear: Button
    private lateinit var monitorAdapter: MonitorAdapter
    private lateinit var monitorAuthWarn: LinearLayout
    private lateinit var monitorAuthBtn: Button
    private lateinit var monitorStatus: TextView
    private lateinit var btnMonitorSelfTest: Button
    private var monitorReady = false

    /** 服务广播: ENTRY_ADDED=入账成功(刷新各页签), MONITOR_UPDATED=每条监控判定(实时刷新小窗) */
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
                        // 0.5.0: 每条监控判定(含非支付)都实时刷新小窗, 不需要重新打开 app
                        // 0.5.3: 服务连接/断开也会触发本广播 —— 规则页状态行轻量刷新(不全量重建)
                        NotificationLedgerService.ACTION_MONITOR_UPDATED ->
                        rulesFragment.refreshServiceStatus()
                    }
                    refreshMonitorPanel()
                }
            }
            // targetSdk34: 隐式广播(仅带 action)必须用 RECEIVER_EXPORTED 才能被 context 注册的接收器收到;
            // RECEIVER_NOT_EXPORTED 只能收显式广播 → 小窗/账单页签的实时刷新会全部失效(2026-11-11 实测修复)。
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

        // 导航
        findViewById<Button>(R.id.tabBook).setOnClickListener { goPage(0) }
        findViewById<Button>(R.id.tabBill).setOnClickListener { goPage(1) }
        findViewById<Button>(R.id.tabRules).setOnClickListener { goPage(2) }
        findViewById<Button>(R.id.tabStats).setOnClickListener { goPage(3) }

        requestPostNotificationPermission()
        goPage(2)

        // 0.5.0 测试版 弹窗监控小窗: 底部面板 + 第 5 个 tab 开关; 打开 app 自动展开(测试版专用, 正式发布前删除)
        setupMonitorPanel()
        if (savedInstanceState == null) {
            showMonitorPanel()
        }

        // 自动检查更新: 启动时静默比对 GitHub release, 发现新版弹窗"立即更新"(0.4.0 新增)
        Updater.autoCheck(this)
    }

    override fun onResume() {
        super.onResume()
        bookFragment.hostResume()
        refreshAll()
        refreshMonitorPanel()
        updateMonitorAuthState()
    }

    /** 0.5.0 监控小窗初始化: 列表 + 清空 + tab 开关 + 授权横幅 */
    private fun setupMonitorPanel() {
        monitorPanel = findViewById(R.id.monitorPanel)
        monitorRv = findViewById(R.id.rvMonitor)
        monitorEmpty = findViewById(R.id.tvMonitorEmpty)
        monitorCount = findViewById(R.id.tvMonitorCount)
        monitorClear = findViewById(R.id.btnMonitorClear)
        monitorAuthWarn = findViewById(R.id.monitorAuthWarn)
        monitorAuthBtn = findViewById(R.id.btnMonitorAuth)
        monitorStatus = findViewById(R.id.tvMonitorServiceStatus)
        btnMonitorSelfTest = findViewById(R.id.btnMonitorSelfTest)
        monitorAdapter = MonitorAdapter()
        monitorRv.layoutManager = LinearLayoutManager(this)
        monitorRv.adapter = monitorAdapter
        monitorClear.setOnClickListener {
            MonitorLog.clear(this)
            refreshMonitorPanel()
        }
        // 0.5.3 自检: app 自发一条测试通知, 监控列表立刻出现该条 = 链路通
        btnMonitorSelfTest.setOnClickListener { runMonitorSelfTest() }
        findViewById<Button>(R.id.tabMonitor).setOnClickListener { toggleMonitorPanel() }
        // 通知使用权未开启时点「去开启」直接跳系统设置页
        monitorAuthBtn.setOnClickListener {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        monitorReady = true
        updateMonitorAuthState()
    }

    /** 0.5.0: 检查通知使用权是否已授予, 未授予则显示监控小窗内的警示横幅 */
    private fun updateMonitorAuthState() {
        if (!monitorReady) return
        val granted = NotificationManagerCompat.getEnabledListenerPackages(this)
            .any { it == packageName }
        monitorAuthWarn.visibility = if (granted) View.GONE else View.VISIBLE
    }

    /** 0.5.0 刷新监控小窗: 拉 MonitorLog 条目(最新在前), 更新计数/空态/列表 */
    private fun refreshMonitorPanel() {
        if (!monitorReady) return
        val entries = MonitorLog.list(this)
        monitorCount.text = "共 ${entries.size} 条"
        monitorEmpty.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE
        monitorAdapter.submit(entries)
        // 0.5.3: 服务状态行(已连接/已断开 + 最近变化时间), 与规则页同源 MonitorLog.status
        monitorStatus.text = MonitorLog.statusLine(this)
        monitorStatus.setTextColor(
            if (MonitorLog.statusIsConnected(this)) 0xFF236B55.toInt() else 0xFFB00020.toInt()
        )
    }

    /** 0.5.3 自检: app 自发一条非支付测试通知(不入账)。监控列表立刻出现「神迹账自检」即链路通;
     *  若没出现, 说明监听服务未生效(状态行会显示 未连接/已断开, 需重新授权通知使用权) */
    private fun runMonitorSelfTest() {
        if (!monitorReady) return
        TestHelper.postTestNotification(
            this,
            "神迹账自检",
            "链路测试: 本条由 app 自己发出。若监控列表出现它, 说明通知监听链路正常"
        )
        Toast.makeText(this, "已发自检通知, 几秒内请看监控列表是否出现「神迹账自检」", Toast.LENGTH_LONG).show()
    }

    private fun showMonitorPanel() {
        if (monitorReady) monitorPanel.visibility = View.VISIBLE
        refreshMonitorPanel()
    }

    private fun hideMonitorPanel() {
        if (monitorReady) monitorPanel.visibility = View.GONE
    }

    private fun toggleMonitorPanel() {
        if (!monitorReady) return
        if (monitorPanel.visibility == View.VISIBLE) hideMonitorPanel() else showMonitorPanel()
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
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 100)
            }
        }
    }
}
