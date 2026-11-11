package com.example.notifyledger.util

import android.content.Context
import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 判定留痕(诊断用): 记录「最近 N 次通知在判断层的去向」, 供设置页「记账诊断」展示。
 *
 * 隐私边界(与 §3.5 一致): 只记 时间/来源包名/判定/途径/原因, 绝不落通知原文与金额明细;
 * 原因沿用判断层给出的通用文案(如「未识别到金额」), 不含商户与原文。
 */
object DiagLog {
    private const val PREFS = "notifyledger_diag"
    private const val KEY = "lines"
    private const val MAX = 20
    private const val TAG = "NotifyLedgerDiag"

    /** verdict: KEEP / DISCARD / ABSTAIN / DEDUP / GATE_DROP */
    fun record(ctx: Context, verdict: String, via: String, reason: String, source: String?) {
        val ts = SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date())
        val line = "$ts|${source ?: "?"}|$verdict|$via|$reason"
        try {
            val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val cur = p.getString(KEY, "").orEmpty()
            val next = if (cur.isEmpty()) line else "$line\n$cur"
            val kept = next.split("\n").take(MAX).joinToString("\n")
            p.edit().putString(KEY, kept).apply()
        } catch (e: Exception) {
            Log.w(TAG, "record failed: " + e.message)
        }
    }

    /** 最新在前, 最多 [MAX] 条。 */
    fun recent(ctx: Context): List<String> =
        try {
            val cur = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "").orEmpty()
            cur.split("\n").filter { it.isNotEmpty() }.take(MAX)
        } catch (e: Exception) {
            emptyList()
        }

    /** 清空(设置页「清除诊断记录」用)。 */
    fun clear(ctx: Context) {
        try {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
        } catch (e: Exception) {
            Log.w(TAG, "clear failed: " + e.message)
        }
    }
}
