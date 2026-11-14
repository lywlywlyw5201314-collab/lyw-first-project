package com.example.notifyledger

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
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
import com.example.notifyledger.util.DiagLog
import com.example.notifyledger.util.MonitorLog
import com.example.notifyledger.util.SelfTestFlag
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
    // 0.5.4: 自检结果反馈行 + 最近去向(诊断行) —— 手机侧"弹窗被识别了吗"一眼可见
    private lateinit var tvMonitorSelfTestResult: TextView
    private lateinit var tvMonitorDiag: TextView
    private val selfTestHandler = Handler(Looper.getMainLooper())
    // 0.5.5: 一键重连按钮 + 重连提示行 —— 服务「未启动/已断开」时的自愈入口
    private lateinit var btnMonitorReconnect: Button
    private lateinit var tvMonitorReconnectHint: TextView
    // 0.5.7: 自检开关按钮 — 用户可关闭自检, 需手动再开才恢复
    private lateinit var btnSelfTestToggle: Button
    private val selfHealHandler = Handler(Looper.getMainLooper())
    private var selfTestPending = false
    private var selfTestBaseline: Set<String> = emptySet()
    // 0.5.8: 自检未捕获自动重试轮次(最多 3 轮)
    private var selfTestRetries = 0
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

        // 0.5.5: 打开 app 自愈 — 自动拉起后台保活前台服务, 让通知监听器进程常驻(修复 ROM 杀后台导致的「服务未启动/已断开」)
        KeepAliveService.ensureStarted(this)

        // 自动检查更新: 启动时静默比对 GitHub release, 发现新版弹窗"立即更新"(0.4.0 新增)
        Updater.autoCheck(this)
    }

    override fun onResume() {
        super.onResume()
        bookFragment.hostResume()
        refreshAll()
        refreshMonitorPanel()
        updateMonitorAuthState()
        // 0.5.5: 每次回到前台都自愈一次 — 「已授权但未连接」自动拉起保活, 4 秒后复查并给提示
        selfHealListener()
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
        // 0.5.4: 自检结果反馈行 + 最近去向(诊断行)
        tvMonitorSelfTestResult = findViewById(R.id.tvMonitorSelfTestResult)
        tvMonitorDiag = findViewById(R.id.tvMonitorDiag)
        // 0.5.5: 一键重连按钮 + 重连提示行
        btnMonitorReconnect = findViewById(R.id.btnMonitorReconnect)
        tvMonitorReconnectHint = findViewById(R.id.tvMonitorReconnectHint)
        // 0.5.7: 自检开关按钮(「开自检/关自检」)
        btnSelfTestToggle = findViewById(R.id.btnSelfTestToggle)
        refreshSelfTestToggle()
        monitorAdapter = MonitorAdapter()
        monitorRv.layoutManager = LinearLayoutManager(this)
        monitorRv.adapter = monitorAdapter
        monitorClear.setOnClickListener {
            MonitorLog.clear(this)
            refreshMonitorPanel()
        }
        // 0.5.3 自检: app 自发一条测试通知, 监控列表立刻出现该条 = 链路通
        btnMonitorSelfTest.setOnClickListener { runMonitorSelfTest() }
        // 0.5.5: 一键重连 — 未授权跳系统设置; 已授权拉保活服务等系统重绑, 仍失败自动打开「通知使用权」页
        btnMonitorReconnect.setOnClickListener { reconnectListener() }
        // 0.5.7: 自检开关 — 点一下自动关闭自检(结果行清除), 需手动「开自检」才能再自检
        btnSelfTestToggle.setOnClickListener {
            SelfTestFlag.setOn(this, !SelfTestFlag.isOn(this))
            if (!SelfTestFlag.isOn(this)) {
                tvMonitorSelfTestResult.visibility = View.GONE
            }
            refreshSelfTestToggle()
        }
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
        // 0.5.4: 最近去向(诊断行) — 让用户看到微信等弹窗实际去哪了(如"入口门拦截(非支付) 未入账")
        val diagLines = DiagLog.recent(this).take(3)
        if (diagLines.isEmpty()) {
            tvMonitorDiag.visibility = View.GONE
        } else {
            tvMonitorDiag.visibility = View.VISIBLE
            tvMonitorDiag.text = "最近去向(最多 3 条):\n" +
                diagLines.joinToString("\n") { friendlyDiagLine(it) }
        }
        // 0.5.5: 状态行变绿(已连接)后自动清除「重连」提示行 — 保留成功文案, 其余自动消失
        // 0.5.6: 常驻监控关闭时优先显示专属提示(服务已自动断开, 选择权在用户)
        if (!KeepAliveService.isOn(this)) {
            tvMonitorReconnectHint.visibility = View.VISIBLE
            tvMonitorReconnectHint.setTextColor(0xFFB00020.toInt())
            tvMonitorReconnectHint.text =
                "常驻监控已关闭(监控服务已自动断开, 删后台后弹窗不再被识别)" +
                " — 到 设置页 开启「常驻监控」, 弹窗识别将在删掉本应用后台后继续生效"
        } else if (MonitorLog.statusIsConnected(this) && !tvMonitorReconnectHint.text.contains("重连 ✓")) {
            tvMonitorReconnectHint.visibility = View.GONE
        }
    }

    /** 0.5.3 自检: app 自发一条非支付测试通知(不入账)。监控列表立刻出现「神迹账自检」即链路通;
     *  0.5.4: 点按后 3 秒自动判定并显示结果反馈行:
     *  ✓ 已捕获 = 监听服务链路正常; ✗ 未捕获 → 给出分因提示(服务未连接/电池优化/旧版本) */
    private fun runMonitorSelfTest() {
        if (!monitorReady || selfTestPending) return
        selfTestRetries = 0
        // 0.5.7: 自检被用户关闭时不执行 — 显示提示, 需手动点「开自检」重新启用
        if (!SelfTestFlag.isOn(this)) {
            tvMonitorSelfTestResult.visibility = View.VISIBLE
            tvMonitorSelfTestResult.setTextColor(0xFFB00020.toInt())
            tvMonitorSelfTestResult.text = "自检已关闭 — 点「自检」旁的「开自检」按钮重新启用后再自检"
            return
        }
        // 0.5.7: 监听未连接(删后台影响) → 先重连常驻监控, 3.5s 后自动发自检(删后台也能识别)
        if (!MonitorLog.statusIsConnected(this)) {
            KeepAliveService.ensureStarted(this)
            tvMonitorSelfTestResult.visibility = View.VISIBLE
            tvMonitorSelfTestResult.setTextColor(0xFF929B94.toInt())
            tvMonitorSelfTestResult.text = "监听未连接(可能删后台影响): 正在重连常驻监控, 3.5 秒后自动发自检…"
            selfHealHandler.postDelayed(selfTestReconnectTask, 3500)
            return
        }
        postSelfTestNotification()
    }

    /** 0.5.7: 自检主体(原 runMonitorSelfTest 的基线+发通知+3s 判定), 抽成 helper 供「重连后自动自检」复用 */
    private fun postSelfTestNotification() {
        // 基线: 已有"链路测试"条目的 id 集合, 防止旧条目造成误判(重复点自检)
        selfTestBaseline = MonitorLog.list(this)
            .filter { it.pkg == packageName && it.raw.contains("链路测试") }
            .map { it.id }
            .toSet()
        TestHelper.postTestNotification(
            this,
            "神迹账自检",
            "链路测试: 本条由 app 自己发出。若监控列表出现它, 说明通知监听链路正常"
        )
        tvMonitorSelfTestResult.visibility = View.VISIBLE
        tvMonitorSelfTestResult.setTextColor(0xFF929B94.toInt())
        // 0.5.8: 未捕获时自动重试(最多 3 轮) — 重试轮次灰字提示
        tvMonitorSelfTestResult.text = if (selfTestRetries == 0) {
            "自检中: 已发出测试通知, 正在等待监听服务捕获(3 秒)…"
        } else {
            "自检未捕获, 正在自动重试(第 $selfTestRetries/3 轮)…"
        }
        selfTestPending = true
        selfTestHandler.removeCallbacks(selfTestChecker)
        selfTestHandler.postDelayed(selfTestChecker, 3000)
    }

    /** 0.5.7: 删后台后点自检 → 重连 3.5s 到点: 已连接则自动发自检, 仍未连接则红字引导 */
    private val selfTestReconnectTask: Runnable = Runnable {
        if (MonitorLog.statusIsConnected(this)) {
            postSelfTestNotification()
        } else {
            tvMonitorSelfTestResult.setTextColor(0xFFB00020.toInt())
            tvMonitorSelfTestResult.text = "自动重连后监听仍未连接 — 点「重连」, 或到系统「通知使用权」把本应用开关关一次再开一次后自检"
        }
    }

    /** 0.5.7: 刷新「开/关 自检」按钮文字(开=「关自检」/ 关=「开自检」) */
    private fun refreshSelfTestToggle() {
        btnSelfTestToggle.text = if (SelfTestFlag.isOn(this)) "关自检" else "开自检"
    }

    /** 0.5.4: 自检结果判定(3 秒后) — 是否出现了基线之外的新"链路测试"条目 */
    private val selfTestChecker: Runnable = Runnable {
        selfTestPending = false
        val fresh = MonitorLog.list(this)
            .any { it.pkg == packageName && it.raw.contains("链路测试") && it.id !in selfTestBaseline }
        when {
            fresh -> {
                tvMonitorSelfTestResult.setTextColor(0xFF236B55.toInt())
                tvMonitorSelfTestResult.text =
                    "自检 ✓ 通过: 测试通知已被监听服务捕获(监控列表新增「神迹账自检」一条)。" +
                    " 若真实支付弹窗仍不入账, 请看下方「最近去向」确认原因(如: 弹窗不含支付关键词 → 入口门拦截, 不入账)"
            }
            else -> {
                // 0.5.8: 未捕获自动重试(最多 3 轮) — 先重发测试通知, 3s 后再判定; 全失败才显示强化引导
                if (selfTestRetries < 3) {
                    selfTestRetries++
                    postSelfTestNotification()
                } else {
                    tvMonitorSelfTestResult.setTextColor(0xFFB00020.toInt())
                    tvMonitorSelfTestResult.text =
                        "自检 ✗ 未捕获(已自动重试 3 轮仍失败): 最可能是状态行「已连接」是旧状态 — " +
                        "你曾在系统「通知使用权」页把本应用开关关过又开回, 系统不会自动重新绑定监听服务, " +
                        "所以状态显示「已连接」但实际收不到弹窗。修复: 到 设置页 →「服务显示已连接但自检不通过?」卡片, " +
                        "点「一键打开系统通知使用权」把本应用开关关一次再开一次, 回 app 点「重连」后自检。" +
                        " 其他原因: ① 状态行「未启动/已断开」→ 点监控区「重连」 ② 设置页「常驻监控」关闭 → 开启后再自检 " +
                        "③ 弹窗不含支付关键词属正常(入口门拦截, 不入账)"
                }
            }
        }
    }

    /** 0.5.5: 自愈 — 每次回前台调用: 「已授权但未连接(未启动/已断开)」时自动拉起常驻监控,
     *  0.5.6: 常驻监控关闭时跳过自愈(服务已断开, 选择权在用户), 给 4 秒重绑监听;
     *  仍未连 → 红色提示行引导点「重连」按钮。已连接/未授权时静默跳过。 */
    private fun selfHealListener() {
        if (!monitorReady) return
        if (MonitorLog.statusIsConnected(this)) {
            selfHealHandler.removeCallbacks(selfHealTask)
            return
        }
        if (!MonitorLog.isListenerGranted(this)) return
        if (!KeepAliveService.isOn(this)) {
            selfHealHandler.removeCallbacks(selfHealTask)
            return
        }
        KeepAliveService.ensureStarted(this)
        selfHealHandler.removeCallbacks(selfHealTask)
        selfHealHandler.postDelayed(selfHealTask, 4000)
    }

    /** 0.5.5: 自愈复查(4 秒后) — 仍未连接则显示提示行, 引导点「重连」 */
    private val selfHealTask: Runnable = Runnable {
        refreshMonitorPanel()
        if (!MonitorLog.statusIsConnected(this)) {
            tvMonitorReconnectHint.visibility = View.VISIBLE
            tvMonitorReconnectHint.setTextColor(0xFFB00020.toInt())
            tvMonitorReconnectHint.text =
                if (!KeepAliveService.isOn(this))
                    "常驻监控已关闭(监控服务已自动断开, 删后台后弹窗不再被识别) — 到 设置页 开启「常驻监控」"
                else
                    "服务未启动/已断开: 点上方「重连」按钮自动重连(拉起常驻监控服务, 仍失败会带你到系统「通知使用权」页)"
        }
    }

    /** 0.5.5: 一键重连 — 未授权→系统设置页; 已授权→拉保活服务, 4 秒复查, 仍未连自动打开「通知使用权」页(关一次再开一次) */
    private fun reconnectListener() {
        if (!MonitorLog.isListenerGranted(this)) {
            Toast.makeText(this, "通知使用权未开启, 正在打开系统设置…", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            return
        }
        KeepAliveService.ensureStarted(this)
        tvMonitorReconnectHint.visibility = View.VISIBLE
        tvMonitorReconnectHint.setTextColor(0xFF929B94.toInt())
        tvMonitorReconnectHint.text = "重连中: 已拉起常驻监控服务, 等待系统重新绑定监听(4 秒)…"
        selfHealHandler.removeCallbacks(selfReconnectTask)
        selfHealHandler.postDelayed(selfReconnectTask, 4000)
    }

    /** 0.5.5: 重连复查(4 秒后) — 已连 → 绿色成功; 仍未连 → 红色指引 + 自动打开「通知使用权」页;
     *  0.5.6: 常驻监控关闭时不跳系统页(那是用户主动断开, 引导回设置页开启) */
    private val selfReconnectTask: Runnable = Runnable {
        refreshMonitorPanel()
        if (MonitorLog.statusIsConnected(this)) {
            tvMonitorReconnectHint.setTextColor(0xFF236B55.toInt())
            tvMonitorReconnectHint.text = "重连 ✓ 通过: 通知监听器已连接, 弹窗将自动捕获"
        } else if (!KeepAliveService.isOn(this)) {
            tvMonitorReconnectHint.setTextColor(0xFFB00020.toInt())
            tvMonitorReconnectHint.text =
                "重连失败: 常驻监控已关闭(服务已断开) — 请到 设置页 开启「常驻监控」"
        } else {
            tvMonitorReconnectHint.setTextColor(0xFFB00020.toInt())
            tvMonitorReconnectHint.text =
                "仍未连接: 请到下方「通知使用权」页, 将本应用开关关一次再开一次(系统重新绑定监听)"
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
    }

    /** 0.5.4: DiagLog 行 "MM-dd HH:mm|pkg|verdict|via|reason" → 用户友好的紧凑展示 */
    private fun friendlyDiagLine(line: String): String {
        val p = line.split("|")
        if (p.size < 5) return line.replace("|", " / ")
        val result = when (p[2]) {
            "KEEP" -> p[4]                                   // reason 已含"入账 金额 商户 → 分类"
            "DISCARD" -> "丢弃(${p[4]}) 未入账"
            "DROP_GATE", "GATE_DROP" -> "入口门拦截(非支付) 未入账"
            "ABSTAIN" -> "未判定 未入账"
            else -> "${p[2]} ${p[4]}"
        }
        return "${p[0]} ${friendlyPkg(p[1])} → $result"
    }

    private fun friendlyPkg(pkg: String): String = when (pkg) {
        "com.tencent.mm" -> "微信"
        "com.eg.android.AlipayGphone" -> "支付宝"
        "com.example.notifyledger" -> "本应用"
        else -> pkg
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
