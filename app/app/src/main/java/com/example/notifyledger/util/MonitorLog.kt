package com.example.notifyledger.util

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * 0.5.0 测试版专用: 「弹窗监控」日志(小窗的数据源)。
 *
 * 记录所有通知弹窗的原文(支付类 + 非支付类), 并在每个出口标记判定结果:
 * 已入账 / 非支付跳过 / 去重 / 丢弃 / 未判定。
 * 隐私约定: 数据只存本机 SharedPreferences, 绝不上传; 正式发布前必须整体删除本模块。
 */
object MonitorLog {

    private const val PREFS = "notifyledger_monitor"
    private const val KEY_ENTRIES = "entries"
    private const val MAX = 100

    /** verdict 取值(展示用中文) */
    const val V_PENDING = "等待判定"
    const val V_KEPT = "已入账"
    const val V_GATE_DROP = "非支付跳过"
    const val V_DEDUP = "去重"
    const val V_DISCARD = "丢弃"
    const val V_ABSTAIN = "未判定"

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
