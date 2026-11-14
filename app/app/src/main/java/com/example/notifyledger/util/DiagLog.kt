package com.example.notifyledger.util

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 判定留痕(诊断用): 记录「最近 N 次通知在判断层的去向」, 供设置页「记账诊断」展示。
 *
 * 隐私边界(与 §3.5 一致): 只记 时间/来源包名/判定/途径/原因, 绝不落通知原文与金额明细;
 * 原因沿用判断层给出的通用文案(如「未识别到金额」), 不含商户与原文。
 *
 * 0.5.6: 由 SharedPreferences 改为「filesDir 下文本文件 + 原子写(临时文件改名)」,
 * 每次访问都重新读盘 — 监听服务在独立 :monitor 进程写入, 主进程(设置页诊断区)读取,
 * 消除跨进程 SharedPreferences 缓存陈旧的问题。API 与行格式保持不变。
 */
object DiagLog {
    private const val FILE_NAME = "notifyledger_diag.txt"
    private const val MAX = 20
    private const val TAG = "NotifyLedgerDiag"

    private fun file(ctx: Context) = File(ctx.filesDir, FILE_NAME)
    private fun tmp(ctx: Context) = File(ctx.filesDir, FILE_NAME + ".tmp")

    private fun read(ctx: Context): String = try {
        val f = file(ctx)
        if (f.exists()) f.readText() else ""
    } catch (e: Exception) {
        Log.w(TAG, "read failed: " + e.message)
        ""
    }

    private fun persist(ctx: Context, text: String) {
        val t = tmp(ctx)
        t.writeText(text)
        if (!t.renameTo(file(ctx))) t.delete()
    }

    /** verdict: KEEP / DISCARD / ABSTAIN / DEDUP / GATE_DROP */
    @Synchronized
    fun record(ctx: Context, verdict: String, via: String, reason: String, source: String?) {
        val ts = SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date())
        val line = "$ts|${source ?: "?"}|$verdict|$via|$reason"
        try {
            val cur = read(ctx)
            val next = if (cur.isEmpty()) line else "$line\n$cur"
            val kept = next.split("\n").take(MAX).joinToString("\n")
            persist(ctx, kept)
        } catch (e: Exception) {
            Log.w(TAG, "record failed: " + e.message)
        }
    }

    /** 最新在前, 最多 [MAX] 条。 */
    fun recent(ctx: Context): List<String> =
        try {
            read(ctx).split("\n").filter { it.isNotEmpty() }.take(MAX)
        } catch (e: Exception) {
            emptyList()
        }

    /** 清空(设置页「清除诊断记录」用)。 */
    @Synchronized
    fun clear(ctx: Context) {
        try {
            persist(ctx, "")
        } catch (e: Exception) {
            Log.w(TAG, "clear failed: " + e.message)
        }
    }
}
