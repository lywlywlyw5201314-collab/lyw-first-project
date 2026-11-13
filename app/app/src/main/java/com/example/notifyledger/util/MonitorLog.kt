package com.example.notifyledger.util

import android.content.Context
import androidx.core.app.NotificationManagerCompat
import org.json.JSONArray
import org.json.JSONObject

/**
 * 0.5.0 测试版专用: 「弹窗监控」日志(小窗的数据源)。
 *
 * 记录所有通知弹窗的原文(支付类 + 非支付类), 并在每个出口标记判定结果:
 * 已入账 / 非支付跳过 / 丢弃 / 未判定。
 * 隐私约定: 数据只存本机 SharedPreferences, 绝不上传; 正式发布前必须整体删除本模块。
 */
object MonitorLog {

    private const val PREFS = "notifyledger_monitor"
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

    private var cache: List<Entry> = emptyList()
    private var cacheLoaded = false
    private var seq = 0

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun ensureLoaded(ctx: Context) {
        if (cacheLoaded) return
        val json = prefs(ctx).getString(KEY_ENTRIES, null)
        cache = parse(json)
        cacheLoaded = true
    }

    /** 记录一条通知原文(在入口门前调用, 保证非支付通知也有记录), 返回条目 id */
    @Synchronized
    fun record(ctx: Context, pkg: String, raw: String): String {
        ensureLoaded(ctx)
        val id = "e" + System.currentTimeMillis() + "_" + seq++
        val list = ArrayList(cache)
        list.add(0, Entry(id, System.currentTimeMillis(), pkg, raw, V_PENDING))
        if (list.size > MAX) list.subList(MAX, list.size).clear()
        cache = list
        persist(ctx)
        return id
    }

    /** 按 id 标记判定结果(服务各出口调用; 后台线程安全) */
    @Synchronized
    fun mark(ctx: Context, id: String, verdict: String) {
        ensureLoaded(ctx)
        var changed = false
        val list = ArrayList(cache)
        for (e in list) {
            if (e.id == id) {
                e.verdict = verdict
                changed = true
            }
        }
        if (changed) {
            cache = list
            persist(ctx)
        }
    }

    /** 最新在前; 供监控小窗列表展示 */
    @Synchronized
    fun list(ctx: Context): List<Entry> {
        ensureLoaded(ctx)
        return cache
    }

    @Synchronized
    fun clear(ctx: Context) {
        cache = emptyList()
        persist(ctx)
    }

    /* ============ 0.5.3: 监听服务状态(已连接/已断开) ============ */

    /** 0.5.3: 由 NotificationLedgerService 在 onListenerConnected/onListenerDisconnected 调用 */
    fun setStatus(ctx: Context, status: String) {
        prefs(ctx).edit()
            .putString(KEY_STATUS, status)
            .putLong(KEY_STATUS_TIME, System.currentTimeMillis())
            .apply()
    }

    /** 0.5.3: 读状态, 返回 (状态, 最近变化时间 ms); 从未写过时状态为空串 */
    fun status(ctx: Context): Pair<String, Long> {
        val p = prefs(ctx)
        return Pair(p.getString(KEY_STATUS, null) ?: "", p.getLong(KEY_STATUS_TIME, 0L))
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

    private fun persist(ctx: Context) {
        val arr = JSONArray()
        for (e in cache) {
            val o = JSONObject()
            o.put("id", e.id)
            o.put("t", e.time)
            o.put("p", e.pkg)
            o.put("r", e.raw)
            o.put("v", e.verdict)
            arr.put(o)
        }
        prefs(ctx).edit().putString(KEY_ENTRIES, arr.toString()).apply()
    }

    private fun parse(json: String?): List<Entry> {
        if (json == null) return emptyList()
        return try {
            val arr = JSONArray(json)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                Entry(
                    o.optString("id"),
                    o.optLong("t"),
                    o.optString("p"),
                    o.optString("r"),
                    o.optString("v", V_PENDING)
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }
}
