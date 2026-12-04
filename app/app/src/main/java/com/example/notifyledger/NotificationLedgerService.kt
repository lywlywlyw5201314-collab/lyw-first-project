package com.example.notifyledger

import android.content.Context
import android.content.Intent
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import com.example.notifyledger.data.LedgerRepository
import com.example.notifyledger.judge.JudgeChain
import com.example.notifyledger.judge.JudgeProvider
import com.example.notifyledger.judge.Verdict
import com.example.notifyledger.parser.PayNotifyParser
import com.example.notifyledger.util.DiagLog
import com.example.notifyledger.util.MonitorLog
import java.util.concurrent.Executors

/**
 * 方向 B 的服务端: 监听系统通知(支付 App 的弹窗)。
 *
 * 流水线(与流程图 / web 原型一致):
 *   通知发布 → 合并 标题+内容
 *   → [关键词入口门] PayNotifyParser.isPaymentRelated:
 *        未命中(天气/短信/群消息/系统…) → 直接忽略, 不做任何记录
 *   → 判断链 JudgeChain( 忽略规则 → RuleJudge 本地规则学习 ):
 *        Keep    → 写入本地账本(LedgerRepository)
 *        Discard → 「其他信息」直接放弃, 不写库, 仅日志留痕
 *
 * 线程模型: 通知回调本身要快; 判断链在单线程执行器上执行,
 * 永不阻塞 NotificationListenerService 主线程。
 */
class NotificationLedgerService : NotificationListenerService() {

    private val repo: LedgerRepository by lazy { LedgerRepository(applicationContext) }

    /** 判断链: 延迟构建(首用), 避免服务启动即读 SharedPreferences/数据库 */
    private val chain: JudgeChain by lazy { JudgeProvider.chain(applicationContext) }

    /** 判断执行器: 单线程、daemon、命名 */
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "notify-ledger-judge").apply { isDaemon = true }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        // 0.5.6: 常驻监控开关(跨进程 flag 文件, 每次现读) — 关=监听器待机, 所有弹窗一律忽略
        // (不记录 / 不判定 / 不写库), 等效「服务已断开」。系统重绑监听服务会重拉 :monitor 进程,
        // 靠这道门保证关态绝不误记账(选择权在用户)。
        if (!KeepAliveService.isOn(this)) {
            Log.d(TAG, "常驻监控关, 忽略弹窗(不记录) pkg=${sbn.packageName}")
            return
        }
        Log.d(TAG, "onNotificationPosted pkg=" + sbn.packageName)
        val extras = sbn.notification?.extras ?: run { Log.d(TAG, "extras 空, 忽略"); return }
        val title = extras.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString().orEmpty()
        val body = extras.getCharSequence(android.app.Notification.EXTRA_TEXT)?.toString().orEmpty()
        val text = listOf(title, body).filter { it.isNotBlank() }.joinToString(" ").trim()
        if (text.isEmpty()) return

        // 0.5.0 测试版: 弹窗监控小窗 —— 记录这条弹窗的原文(不论支付/非支付)。
        // 只存本机 SharedPreferences, 绝不上传; 正式发布前删除 MonitorLog 及全部调用点。
        val monitorId = MonitorLog.record(this, sbn.packageName, text)

        // [纯数字门] 0.5.9(用户要求): 正文只有数字(「123」「12345」「321」)的通知一律不入账 ——
        // 有人给用户发一串数字, 之前会被当成一笔账记进去。先看正文: 标题里常带应用名(如「微信支付」),
        // 若只看合并后的文本, 「微信支付 123」会被 BARE_AMOUNT 当成"支付 123"入账, 所以正文单独判一次。
        // 这道门在入口门之前, 学习规则放行也救不回来; 「¥123」「123元」「打车用了100」带货币符号/文字, 不算纯数字。
        if ((body.isNotBlank() && PayNotifyParser.isBareNumberText(body)) || PayNotifyParser.isBareNumberText(text)) {
            Log.d(TAG, "纯数字通知, 不入账; 原文按隐私约定不落日志")
            DiagLog.record(this, "DROP_GATE", "纯数字门", "正文只有数字, 不入账", sbn.packageName)
            MonitorLog.mark(this, monitorId, MonitorLog.V_GATE_DROP)
            sendMonitorUpdated()
            return
        }

        // [资讯/推广门] 0.7.1(用户要求): 新闻资讯(「女子打车8元车费变成230元 平台进行回应」)、
        // 运营商/商家推广(「套餐优化30元」「话费券 20元 限时领取」)即使带支付词与金额, 也不是用户自己花的钱。
        // 这道门放在学习规则放行之前 —— 学过「中国移动」「打车」等商户名也不能把推广/新闻放进来。
        if (PayNotifyParser.isNoiseText(text)) {
            Log.d(TAG, "资讯/推广文案, 不入账; 原文按隐私约定不落日志")
            DiagLog.record(this, "DROP_GATE", "资讯/推广门", "资讯或推广文案, 不入账", sbn.packageName)
            MonitorLog.mark(this, monitorId, MonitorLog.V_GATE_DROP)
            sendMonitorUpdated()
            return
        }

        // [收入方向门] 0.7.8(用户实测): 「银行卡突然多了 289 块钱」这类**钱变多**的通知不能记成支出。
        // 银行短信常带「交易」「转账」等支付词, 金额也在, 靠下面的入口门拦不住;
        // 收入 / 存入 / 转入 / 入账 / 到账 / 退款 … 在这里直接丢弃, 连判断层都不进(学习规则也救不回来)。
        if (PayNotifyParser.isIncomeText(text)) {
            Log.d(TAG, "收入/入账类通知(钱变多), 不入支出账; 原文按隐私约定不落日志")
            DiagLog.record(this, "DROP_GATE", "收入方向门", "收入/入账类通知, 不计入支出账本", sbn.packageName)
            MonitorLog.mark(this, monitorId, MonitorLog.V_GATE_DROP)
            sendMonitorUpdated()
            return
        }

        // [学习规则放行] 用户在「规则」页登记过的商户名(如「高德」)——其支付弹窗原文不一定含支付关键词,
        // 若含已登记的商户名(忽略大小写)就放行进判断层, RuleJudge 的学习规则兜底会做最终决定。
        // 否则规则页设了「高德→交通」也会在门口被丢, 规则永远不生效。忽略型(@ignore:)规则不参与放行。
        val learnedGatePass = repo.learnedRules().any {
            !it.merchant.startsWith("@ignore:") &&
                it.merchant.trim().length >= 2 &&
                text.contains(it.merchant.trim(), ignoreCase = true)
        }

        // [关键词入口门] 只有带支付关键词的弹窗(或学习规则放行)才进判断层, 其他信息在门前就被忽略
        if (!PayNotifyParser.isPaymentRelated(text) && !learnedGatePass) {
            Log.d(TAG, "入口门未命中(非支付), 忽略; 原文按隐私约定不落日志")
            DiagLog.record(this, "DROP_GATE", "入口门", "弹窗不含支付关键词, 未进入判断层", sbn.packageName)
            MonitorLog.mark(this, monitorId, MonitorLog.V_GATE_DROP)
            sendMonitorUpdated()
            return
        }
        Log.d(TAG, "入口门命中, 进判断层; 原文按隐私约定不落日志")

        executor.execute {
            val source = PayNotifyParser.detectSource(text)
            val ignoreRules = repo.learnedRules().filter { it.merchant.startsWith("@ignore:") }.map { it.merchant.removePrefix("@ignore:") }
            when (val v = chain.judge(text, source, ignoreRules)) {
                is Verdict.Keep -> {
                    // 0.6.6 兜底: 金额 <= 0 一律不入账(判断层已挡, 这里再挡一次, 保证任何路径都不会写 0 元账)
                    if (v.entry.amount <= 0.0) {
                        Log.i(TAG, "放弃 [${v.via}] 金额为 0, 不入账 (原文按隐私约定不落日志)")
                        DiagLog.record(this, "DISCARD", v.via, "金额为 0, 不入账", source)
                        MonitorLog.mark(this, monitorId, MonitorLog.V_DISCARD)
                        sendBroadcast(Intent(ACTION_MONITOR_UPDATED))
                        return@execute
                    }
                    // 0.5.2: 不去重(用户要求 m01510) —— 每笔匹配到的支付都保留入账,
                    // 同一应用同一条内容也保留, 没有时间限制。
                    repo.insertEntry(v.entry)
                    Log.i(TAG, "入账 [${v.via}] ${v.entry.amount} ${v.entry.merchant ?: "-"} → ${v.entry.category}")
                    DiagLog.record(this, "KEEP", v.via, "入账 ${v.entry.amount} ${v.entry.merchant ?: "-"} → ${v.entry.category}", source)
                    MonitorLog.mark(this, monitorId, MonitorLog.V_KEPT)
                    // §4 修复: 通知入账后发本地广播, 主界面(前台时)静默刷新各页签 ——
                    // 用户 3 秒内切到账单/规则/分析页就能看到这笔新订单, 不需要手动刷新。
                    sendBroadcast(Intent(ACTION_ENTRY_ADDED))
                    sendBroadcast(Intent(ACTION_MONITOR_UPDATED))
                }
                is Verdict.Discard -> {
                    Log.i(TAG, "放弃 [${v.via}] ${v.reason} (原文按隐私约定不落日志)")
                    DiagLog.record(this, "DISCARD", v.via, v.reason, source)
                    MonitorLog.mark(this, monitorId, MonitorLog.V_DISCARD)
                    sendBroadcast(Intent(ACTION_MONITOR_UPDATED))
                }
                Verdict.Abstain -> {
                    MonitorLog.mark(this, monitorId, MonitorLog.V_ABSTAIN)
                    sendBroadcast(Intent(ACTION_MONITOR_UPDATED))
                }
            }
        }
    }

    /** 0.5.0: 每条判定结果都广播一次, 主界面监控小窗实时刷新(含非支付条目) */
    private fun sendMonitorUpdated() {
        sendBroadcast(Intent(ACTION_MONITOR_UPDATED))
    }

    /* ============ 0.5.1 加回过 2 分钟去重 → 0.5.2 按用户要求(m01510)再次全部移除 ============
       现状: 匹配即保留 —— 每一笔匹配到的支付都入账, 同一应用同一条内容也保留, 没有时间限制。 */

    override fun onListenerConnected() {
        Log.i(TAG, "通知监听已连接, 方向 B 自动记账生效")
        if (!KeepAliveService.isOn(this)) {
            // 0.5.6: 开关关(如系统重绑监听服务拉活 :monitor 后回调) → 状态显示「已断开」, 不覆盖为已连接;
            // onNotificationPosted 顶部门保证关态不识别, 此处只是让小窗/设置页状态与开关一致。
            Log.d(TAG, "常驻监控关, 监听待机(不识别)")
            MonitorLog.setStatus(this, MonitorLog.S_DISCONNECTED)
            sendMonitorUpdated()
            return
        }
        // 0.5.3: 状态落盘 + 广播, 监控小窗/规则页即时显示「已连接」
        MonitorLog.setStatus(this, MonitorLog.S_CONNECTED)
        sendBroadcast(Intent(ACTION_MONITOR_UPDATED))
    }

    override fun onListenerDisconnected() {
        Log.w(TAG, "通知监听已断开")
        // 0.5.3: 状态落盘 + 广播, 监控小窗/规则页即时显示「已断开」
        MonitorLog.setStatus(this, MonitorLog.S_DISCONNECTED)
        sendBroadcast(Intent(ACTION_MONITOR_UPDATED))
    }

    companion object {
        private const val TAG = "NotifyLedger"
        /** 本地广播 action: 通知入账成功后发出, MainActivity 前台时收到并静默刷新各页签 */
        const val ACTION_ENTRY_ADDED = "com.example.notifyledger.ENTRY_ADDED"

        /** 0.5.0: 监控小窗实时刷新广播(任一判定结果产生时发出) */
        const val ACTION_MONITOR_UPDATED = "com.example.notifyledger.MONITOR_UPDATED"
    }
}