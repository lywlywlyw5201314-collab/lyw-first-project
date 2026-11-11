package com.example.notifyledger

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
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
    private var monitorReady = false

    /** 服务入账后广播(ACTION_ENTRY_ADDED): 前台静默刷新列表, 用户切页即见新订单 */
    private val entryAddedFilter = IntentFilter(NotificationLedgerService.ACTION_ENTRY_ADDED)
    private var entryAddedReceiver: BroadcastReceiver? = null

    override fun onStart() {
        super.onStart()
        if (entryAddedReceiver == null) {
            entryAddedReceiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    refreshAll()
                    // 0.5.0 入账后同步刷新监控小窗
                    refreshMonitorPanel()
                }
            }
            // targetSdk34: 必须带 RECEIVER_NOT_EXPORTED(仅本应用内广播), 否则 IllegalArgumentException
            ContextCompat.registerReceiver(
                this, entryAddedReceiver, entryAddedFilter, Context.RECEIVER_NOT_EXPORTED
            )
        }
    }

    override fun onStop() {
        super.onStop()
        entryAddedReceiver?.let { unregisterReceiver(it) }
        entryAddedReceiver = null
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
                .hide(billFragment)
                .hide(rulesFragment)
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
        goPage(0)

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
    }

    /** 0.5.0 监控小窗初始化: 列表 + 清空 + tab 开关 */
    private fun setupMonitorPanel() {
        monitorPanel = findViewById(R.id.monitorPanel)
        monitorRv = findViewById(R.id.rvMonitor)
        monitorEmpty = findViewById(R.id.tvMonitorEmpty)
        monitorCount = findViewById(R.id.tvMonitorCount)
        monitorClear = findViewById(R.id.btnMonitorClear)
        monitorAdapter = MonitorAdapter()
        monitorRv.layoutManager = LinearLayoutManager(this)
        monitorRv.adapter = monitorAdapter
        monitorClear.setOnClickListener {
            MonitorLog.clear(this)
            refreshMonitorPanel()
        }
        findViewById<Button>(R.id.tabMonitor).setOnClickListener { toggleMonitorPanel() }
        monitorReady = true
    }

    /** 0.5.0 刷新监控小窗: 拉 MonitorLog 条目(最新在前), 更新计数/空态/列表 */
    private fun refreshMonitorPanel() {
        if (!monitorReady) return
        val entries = MonitorLog.list(this)
        monitorCount.text = "共 ${entries.size} 条"
        monitorEmpty.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE
        monitorAdapter.submit(entries)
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
