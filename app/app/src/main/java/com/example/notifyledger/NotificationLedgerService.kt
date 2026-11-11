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
        Log.d(TAG, "onNotificationPosted pkg=" + sbn.packageName)
        val extras = sbn.notification?.extras ?: run { Log.d(TAG, "extras 空, 忽略"); return }
        val title = extras.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString().orEmpty()
        val body = extras.getCharSequence(android.app.Notification.EXTRA_TEXT)?.toString().orEmpty()
        val text = listOf(title, body).filter { it.isNotBlank() }.joinToString(" ").trim()
        if (text.isEmpty()) return

        // 0.5.0 测试版: 弹窗监控小窗 —— 记录这条弹窗的原文(不论支付/非支付)。
        // 只存本机 SharedPreferences, 绝不上传; 正式发布前删除 MonitorLog 及全部调用点。
        val monitorId = MonitorLog.record(this, sbn.packageName, text)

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
                    // 0.5.1: 去重 —— 同一应用 2 分钟内弹出同一条内容 = 同一条通知, 不重复入账;
                    // 监控小窗仍会显示这条(标「去重未入账」), 只有入账动作被拦。
                    if (isDuplicate(this, sbn.packageName, text)) {
                        Log.i(TAG, "去重: 同一应用 2 分钟内弹出同一条内容, 不重复入账")
                        DiagLog.record(this, "DEDUP", "去重", "同一应用 2 分钟内同一条内容, 未重复入账", source)
                        MonitorLog.mark(this, monitorId, MonitorLog.V_DEDUP)
                        sendMonitorUpdated()
                    } else {
                        recordKept(this, sbn.packageName, text)
                        repo.insertEntry(v.entry)
                        Log.i(TAG, "入账 [${v.via}] ${v.entry.amount} ${v.entry.merchant ?: "-"} → ${v.entry.category}")
                        DiagLog.record(this, "KEEP", v.via, "入账 ${v.entry.amount} ${v.entry.merchant ?: "-"} → ${v.entry.category}", source)
                        MonitorLog.mark(this, monitorId, MonitorLog.V_KEPT)
                        // §4 修复: 通知入账后发本地广播, 主界面(前台时)静默刷新各页签 ——
                        // 用户 3 秒内切到账单/规则/分析页就能看到这笔新订单, 不需要手动刷新。
                        sendBroadcast(Intent(ACTION_ENTRY_ADDED))
                        sendBroadcast(Intent(ACTION_MONITOR_UPDATED))
                    }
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

    /* ============ 0.5.1 重新加回去重: 同一应用 2 分钟内弹出同一条内容 = 同一条通知, 不重复入账 ============ */

    /** 只查是否重复(不刷新时间戳), 保证「2 分钟窗口」从第一次真实入账起算, 重复弹窗不会一直续期 */
    private fun isDuplicate(ctx: Context, pkg: String, text: String): Boolean {
        val last = ctx.getSharedPreferences(DEDUP_PREFS, Context.MODE_PRIVATE)
            .getLong(dedupKey(pkg, text), 0L)
        return System.currentTimeMillis() - last < DEDUP_WINDOW_MS
    }

    /** 真实入账时才刷新时间戳(与 isDuplicate 配对调用) */
    private fun recordKept(ctx: Context, pkg: String, text: String) {
        ctx.getSharedPreferences(DEDUP_PREFS, Context.MODE_PRIVATE).edit()
            .putLong(dedupKey(pkg, text), System.currentTimeMillis())
            .apply()
    }

    /** 去重键: 应用包名 + 通知内容 md5(不同应用同文案不算重复) */
    private fun dedupKey(pkg: String, text: String): String {
        val t = text.trim()
        val md5 = java.security.MessageDigest.getInstance("MD5")
            .digest(t.toByteArray())
            .joinToString("") { "%02x".format(it) }
        return "$pkg|$md5"
    }

    override fun onListenerConnected() {
        Log.i(TAG, "通知监听已连接, 方向 B 自动记账生效")
    }

    companion object {
        private const val TAG = "NotifyLedger"
        /** 本地广播 action: 通知入账成功后发出, MainActivity 前台时收到并静默刷新各页签 */
        const val ACTION_ENTRY_ADDED = "com.example.notifyledger.ENTRY_ADDED"

        /** 0.5.0: 监控小窗实时刷新广播(任一判定结果产生时发出) */
        const val ACTION_MONITOR_UPDATED = "com.example.notifyledger.MONITOR_UPDATED"

        /** 0.5.1: 去重新加回 —— 同一应用 2 分钟内同一条内容视为同一条通知, 不重复入账 */
        private const val DEDUP_PREFS = "notifyledger_dedup"
        private const val DEDUP_WINDOW_MS = 2 * 60 * 1000L
    }
}