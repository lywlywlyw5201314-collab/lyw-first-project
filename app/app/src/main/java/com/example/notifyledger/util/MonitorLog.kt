package com.example.notifyledger.util

import android.content.Context
import androidx.core.app.NotificationManagerCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 0.5.0 测试版专用: 「弹窗监控」日志(小窗的数据源)。
 *
 * 记录所有通知弹窗的原文(支付类 + 非支付类), 并在每个出口标记判定结果:
 * 已入账 / 非支付跳过 / 丢弃 / 未判定。
 * 隐私约定: 数据只存本机文件(filesDir/notifyledger_monitor.json), 绝不上传; 正式发布前必须整体删除本模块。
 *
 * 0.5.6: 由 SharedPreferences 改为「filesDir 下 JSON 文件 + 原子写(临时文件改名)」,
 * 每次访问都重新读盘 — 监听服务在独立 :monitor 进程写入, 主进程(监控小窗/规则页)读取,
 * 消除跨进程 SharedPreferences 缓存陈旧(主进程看到旧状态)的问题。API 保持不变。
 */
object MonitorLog {

    private const val FILE_NAME = "notifyledger_monitor.json"
    private const val KEY_ENTRIES = "entries"
    private const val KEY_STATUS = "service_status"
    private const val KEY_STATUS_TIME = "service_status_time"
    private const val MAX = 100

    /** verdict 取值(展示用中文) */
    const val V_PENDING = "等待判定"
    const val V_KEPT = "已入账"
    const val V_GATE_DROP = "非支付跳过"
    const val V_DISCARD = "丢弃"
    const val V_ABSTAIN = "未判定"

    /** 0.5.3: 监听服务状态取值(由 NotificationLedgerService 在连接/断开时写入) */
    const val S_CONNECTED = "已连接"
    const val S_DISCONNECTED = "已断开"

    data class Entry(
        val id: String,
        val time: Long,
        val pkg: String,
        val raw: String,
        var verdict: String
    )

    /** 0.5.6: 原子写 — 先写临时文件再改名, 避免读到写一半的内容 */
    private fun file(ctx: Context) = File(ctx.filesDir, FILE_NAME)
    private fun tmp(ctx: Context) = File(ctx.filesDir, FILE_NAME + ".tmp")

    /** 0.5.6: 每次调用都重新读盘(跨进程新鲜), 返回 (条目列表, 状态, 状态时间) */
    private fun readAll(ctx: Context): Triple<List<Entry>, String, Long> {
        val f = file(ctx)
        if (!f.exists()) return Triple(emptyList(), "", 0L)
        return try {
            val root = JSONObject(f.readText())
            val arr = root.optJSONArray(KEY_ENTRIES) ?: JSONArray()
            val entries = (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                Entry(
                    o.optString("id"),
                    o.optLong("t"),
                    o.optString("p"),
                    o.optString("r"),
                    o.optString("v", V_PENDING)
                )
            }
            Triple(entries, root.optString(KEY_STATUS, ""), root.optLong(KEY_STATUS_TIME, 0L))
        } catch (_: Exception) {
            Triple(emptyList(), "", 0L)
        }
    }

    private fun persist(ctx: Context, entries: List<Entry>, status: String, statusTime: Long) {
        val arr = JSONArray()
        for (e in entries) {
            val o = JSONObject()
            o.put("id", e.id)
            o.put("t", e.time)
            o.put("p", e.pkg)
            o.put("r", e.raw)
            o.put("v", e.verdict)
            arr.put(o)
        }
        val root = JSONObject()
        root.put(KEY_ENTRIES, arr)
        root.put(KEY_STATUS, status)
        root.put(KEY_STATUS_TIME, statusTime)
        val t = tmp(ctx)
        t.writeText(root.toString())
        if (!t.renameTo(file(ctx))) t.delete()
    }

    /** 记录一条通知原文(在入口门前调用, 保证非支付通知也有记录), 返回条目 id */
    @Synchronized
    fun record(ctx: Context, pkg: String, raw: String): String {
        val (entries, status, statusTime) = readAll(ctx)
        val id = "e" + System.currentTimeMillis() + "_" + entries.size
        val list = ArrayList(entries)
        list.add(0, Entry(id, System.currentTimeMillis(), pkg, raw, V_PENDING))
        if (list.size > MAX) list.subList(MAX, list.size).clear()
        persist(ctx, list, status, statusTime)
        return id
    }

    /** 按 id 标记判定结果(服务各出口调用; 后台线程安全) */
    @Synchronized
    fun mark(ctx: Context, id: String, verdict: String) {
        val (entries, status, statusTime) = readAll(ctx)
        var changed = false
        val list = ArrayList(entries)
        for (e in list) {
            if (e.id == id) {
                e.verdict = verdict
                changed = true
            }
        }
        if (changed) persist(ctx, list, status, statusTime)
    }

    /** 最新在前; 供监控小窗列表展示 */
    fun list(ctx: Context): List<Entry> = readAll(ctx).first

    fun clear(ctx: Context) {
        val (_, status, statusTime) = readAll(ctx)
        persist(ctx, emptyList(), status, statusTime)
    }

    /* ============ 0.5.3: 监听服务状态(已连接/已断开) ============ */

    /** 0.5.3: 由 NotificationLedgerService 在 onListenerConnected/onListenerDisconnected 调用 */
    @Synchronized
    fun setStatus(ctx: Context, status: String) {
        val (entries, _, _) = readAll(ctx)
        persist(ctx, entries, status, System.currentTimeMillis())
    }

    /** 0.5.3: 读状态, 返回 (状态, 最近变化时间 ms); 从未写过时状态为空串 */
    fun status(ctx: Context): Pair<String, Long> {
        val (_, s, t) = readAll(ctx)
        return Pair(s, t)
    }

    /** 0.5.5: 展示文本(监控小窗/规则页共用) — 四态, 修复 v0.5.4「服务未连接」三种根因混淆的问题:
     *  ①「通知使用权未开启」= 系统设置里未给本应用通知监听授权;
     *  ②「服务未启动」= 已授权但监听从未连上(从未连接过);
     *  ③「服务已断开」= 曾连接后被系统/ROM 断开; ④「服务已连接」。
     *  (v0.5.4 三者都显示「服务未连接」, 用户授权完成后仍见该文案 → 误判为故障) */
    fun statusLine(ctx: Context): String {
        val (s, t) = status(ctx)
        val head = when (s) {
            S_CONNECTED -> "服务已连接"
            S_DISCONNECTED -> "服务已断开"
            else -> if (isListenerGranted(ctx)) "服务未启动" else "通知使用权未开启"
        }
        return if (t > 0) {
            head + " · " + java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault()).format(java.util.Date(t))
        } else head
    }

    /** 0.5.3: 当前是否已连接(UI 着色用) */
    fun statusIsConnected(ctx: Context): Boolean = status(ctx).first == S_CONNECTED

    /** 0.5.5: 系统「通知使用权」是否已授予本应用(设置 → 通知使用权) */
    fun isListenerGranted(ctx: Context): Boolean =
        NotificationManagerCompat.getEnabledListenerPackages(ctx)
            .any { it == ctx.packageName }
}
